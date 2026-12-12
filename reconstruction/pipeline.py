"""Local video -> COLMAP cameras -> trained Gaussian splats.

External processes are always executed as argument lists, never through a shell.
Only captured images enter training. A fixed camera split measures appearance.
"""
from __future__ import annotations

import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess
import threading
import time
from typing import Callable

import numpy as np
from quality import evaluate, frame_cameras, overview_camera
from tracking import trajectory_outliers, triangulate, verify_track

ROOT = Path(__file__).resolve().parent
DATA = Path(os.environ.get("RECONSTRUCTION_DATA", str(ROOT / "data"))).resolve()
TOOLS = ROOT / "tools"
PRESETS = {
    "preview": {"frames": 150, "resolution": 960, "steps": 7000, "splats": 600000},
    "quality": {"frames": 320, "resolution": 1600, "steps": 30000, "splats": 1800000},
}
CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0
ANSI = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")


def find_tool(name: str) -> str | None:
    override = os.environ.get(f"RECONSTRUCTION_{name.upper()}")
    if override:
        return override if Path(override).is_file() else None
    portable = TOOLS / "colmap/bin/colmap.exe"
    if name == "colmap" and portable.is_file():
        return str(portable)
    return shutil.which(name)


def cuda_trainer():
    override = os.environ.get("RECONSTRUCTION_GSPLAT_PYTHON")
    if override:
        return override if Path(override).is_file() else None
    local = TOOLS / "gs-env/Scripts/python.exe"
    if local.is_file() and (TOOLS / "native/gsplat_cuda.pyd").is_file():
        return str(local)
    return None


def tool_status() -> dict:
    tools = {name: find_tool(name) is not None for name in ("ffmpeg", "ffprobe", "colmap")}
    tools["trainer"] = bool(cuda_trainer())
    return tools


def probe(path: Path) -> dict:
    exe = find_tool("ffprobe")
    if not exe:
        raise RuntimeError("ffprobe fehlt. Bitte zuerst setup.ps1 ausführen.")
    result = subprocess.run([exe, "-v", "error", "-show_streams", "-show_format", "-of", "json", str(path)],
                            capture_output=True, timeout=60, creationflags=CREATE_NO_WINDOW)
    if result.returncode:
        raise ValueError("Die Datei konnte nicht als Video gelesen werden.")
    metadata = json.loads(result.stdout)
    video = next((s for s in metadata.get("streams", []) if s.get("codec_type") == "video"), None)
    if not video:
        raise ValueError("Die Datei enthält keine Videospur.")
    duration = float(metadata.get("format", {}).get("duration") or video.get("duration") or 0)
    if not math.isfinite(duration) or duration < 3 or duration > 1800:
        raise ValueError("Bitte ein Video zwischen 3 Sekunden und 30 Minuten verwenden.")
    return {"durationSeconds": duration, "width": int(video["width"]), "height": int(video["height"]),
            "codec": video.get("codec_name")}


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


class Cancelled(Exception):
    pass


class Runner:
    def __init__(self, directory: Path, update: Callable, cancelled: threading.Event):
        self.directory = directory
        self.update = update
        self.cancelled = cancelled
        self.process: subprocess.Popen | None = None

    def stop(self):
        process = self.process
        if process and process.poll() is None:
            if os.name == "nt":
                subprocess.run(["taskkill", "/PID", str(process.pid), "/T", "/F"],
                               capture_output=True, creationflags=CREATE_NO_WINDOW)
            else:
                process.terminate()

    def run(self, args: list[str], on_line: Callable | None = None, timeout: int = 7200):
        if self.cancelled.is_set():
            raise Cancelled()
        log_path = self.directory / "log.txt"
        started = time.monotonic()
        with log_path.open("a", encoding="utf-8") as log:
            log.write("\n$ " + subprocess.list2cmdline(args) + "\n")
            log.flush()
            env = dict(os.environ, NO_COLOR="1", QT_QPA_PLATFORM="offscreen")
            colmap_plugins = TOOLS / "colmap" / "plugins"
            if colmap_plugins.exists():
                env["QT_PLUGIN_PATH"] = str(colmap_plugins)
            self.process = subprocess.Popen(args, cwd=str(self.directory), env=env,
                                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                            text=True, encoding="utf-8", errors="replace",
                                            bufsize=1, creationflags=CREATE_NO_WINDOW)
            timed_out = threading.Event()

            def terminate_late():
                timed_out.set()
                self.stop()

            timer = threading.Timer(timeout, terminate_late)
            timer.daemon = True
            timer.start()
            try:
                for raw in self.process.stdout:
                    line = ANSI.sub("", raw).strip()
                    if line:
                        log.write(line + "\n")
                        log.flush()
                        if on_line:
                            on_line(line)
                    if self.cancelled.is_set():
                        self.stop()
                code = self.process.wait()
            finally:
                timer.cancel()
            if self.cancelled.is_set():
                raise Cancelled()
            if timed_out.is_set():
                raise RuntimeError(f"Zeitlimit für {Path(args[0]).name} erreicht ({timeout // 60} Minuten).")
            if code:
                raise RuntimeError(f"{Path(args[0]).name} ist mit Code {code} abgebrochen. Details stehen im Prozessprotokoll.")
            log.write(f"Completed in {time.monotonic() - started:.1f}s\n")
        return code


def read_colmap_text(path: Path) -> tuple[list[dict], dict]:
    """COLMAP world-to-camera quaternion -> Three camera position/forward/up."""
    lines = (path / "images.txt").read_text(encoding="utf-8").splitlines()
    cameras = []
    i = 0
    while i < len(lines):
        line = lines[i].strip()
        i += 1
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if len(parts) < 10:
            raise ValueError("Ungültiges COLMAP-Kameramodell.")
        q = np.array([float(v) for v in parts[1:5]])
        q /= np.linalg.norm(q)
        w, x, y, z = q
        rotation = np.array([
            [1 - 2*y*y - 2*z*z, 2*x*y - 2*w*z, 2*x*z + 2*w*y],
            [2*x*y + 2*w*z, 1 - 2*x*x - 2*z*z, 2*y*z - 2*w*x],
            [2*x*z - 2*w*y, 2*y*z + 2*w*x, 1 - 2*x*x - 2*y*y],
        ])
        translation = np.array([float(v) for v in parts[5:8]])
        position = -rotation.T @ translation
        forward = rotation.T @ np.array([0., 0., 1.])
        up = rotation.T @ np.array([0., -1., 0.])
        cameras.append({"name": " ".join(parts[9:]), "position": position.tolist(),
                        "target": (position + forward).tolist(), "up": up.tolist(),
                        "quaternionWxyz": q.tolist(), "translation": translation.tolist()})
        # Every registered image is followed by a (possibly empty) 2D observations line.
        i += 1
    cameras.sort(key=lambda c: c["name"])
    errors = []
    track_lengths = []
    points = 0
    with (path / "points3D.txt").open(encoding="utf-8") as handle:
        for line in handle:
            if not line.strip() or line.startswith("#"):
                continue
            fields = line.split()
            points += 1
            errors.append(float(fields[7]))
            track_lengths.append((len(fields) - 8) // 2)
    return cameras, {"sparsePoints": points,
                     "meanReprojectionError": float(np.mean(errors)) if errors else None,
                     "meanTrackLength": float(np.mean(track_lengths)) if track_lengths else None}


def count_splats(path: Path) -> int:
    with path.open("rb") as handle:
        header = []
        for _ in range(100):
            line = handle.readline(1024).decode("ascii", errors="strict").strip()
            header.append(line)
            if line == "end_header":
                break
        else:
            raise ValueError("Unvollständiger PLY-Header.")
        body_start = handle.tell()
    # gsplat writes one binary record of float32 attributes per Gaussian.
    required = {"x", "y", "z", "opacity", "f_dc_0", "f_dc_1", "f_dc_2",
                "scale_0", "scale_1", "scale_2", "rot_0", "rot_1", "rot_2", "rot_3"}
    attributes = [v.removeprefix("property float ") for v in header if v.startswith("property ")]
    if not required.issubset(attributes):
        raise ValueError("Die Ausgabe enthält keine trainierten Gauß-Splats.")
    elements = [v for v in header if v.startswith("element ")]
    if (header[:2] != ["ply", "format binary_little_endian 1.0"]
            or len(elements) != 1 or not re.fullmatch(r"element vertex \d+", elements[0])
            or any(" " in attr for attr in attributes) or len(set(attributes)) != len(attributes)):
        raise ValueError("Unerwartetes PLY-Format für Gauß-Splats.")
    count = int(elements[0].split()[-1])
    if path.stat().st_size != body_start + count * len(attributes) * 4:
        raise ValueError("Die PLY-Dateigröße stimmt nicht mit der Anzahl der Gauß-Splats überein.")
    return count


def recover_cameras(runner: Runner, colmap: str, database: Path, frames: Path, sparse: Path):
    """Keep normal initialization first. Retry short, mostly forward camera paths."""
    command = [colmap, "mapper", "--database_path", str(database), "--image_path", str(frames),
               "--Mapper.num_threads", "12"]
    no_pair = False

    def inspect_line(line):
        nonlocal no_pair
        if "No good initial image pair found" in line:
            no_pair = True

    def count(path):
        with path.open("rb") as handle:
            return int.from_bytes(handle.read(8), "little")

    def viable_models(directory):
        # A successful COLMAP exit can still leave a three-camera model with no points.
        models = {}
        for path in directory.iterdir():
            images, points = path / "images.bin", path / "points3D.bin"
            if images.is_file() and points.is_file() and count(points) >= 4:
                cameras = count(images)
                if cameras >= 12:
                    models[path] = cameras
        return models

    try:
        runner.run([*command, "--output_path", str(sparse)], inspect_line)
    except RuntimeError:
        if not no_pair:
            raise
        candidates = {}
    else:
        candidates = viable_models(sparse)
    relaxed = not candidates
    if relaxed:
        runner.update(progress=25, message="Wenig seitliche Bewegung. Kameras werden mit kleinerem Startwinkel gesucht.")
        sparse = sparse.with_name("sparse-forward")
        sparse.mkdir(exist_ok=True)
        try:
            runner.run([*command, "--output_path", str(sparse), "--Mapper.init_max_forward_motion", "1.0",
                        "--Mapper.init_min_tri_angle", "4", "--Mapper.max_focal_length_ratio", "2"])
        except RuntimeError as error:
            raise RuntimeError("Kameras konnten auch mit kleinerem Startwinkel nicht verbunden werden. "
                               "Seitlich versetzt mit überlappenden Ansichten filmen. Details im Protokoll.") from error

        candidates = viable_models(sparse)
    if not candidates:
        raise RuntimeError("Zu wenige zusammenhängende Kameras gefunden. Die Aufnahme benötigt mehr Überlappung und räumliche Kamerabewegung.")
    return max(candidates, key=candidates.get), len(candidates), relaxed


def training_settings(job):
    cfg = PRESETS[job["preset"]]
    if job["source"].get("tracking") == "lidar":
        if job["preset"] == "preview":
            return {**cfg, "frames": 240, "resolution": 832, "depthSupervision": True}
        return {**cfg, "frames": 800, "steps": 36000, "depthSupervision": True}
    return cfg


def prepare_video(job, runner, source, tools, cfg):
    directory = runner.directory
    track = None
    if job["source"].get("tracking") == "metric":
        track = json.loads((directory / "capture-track.json").read_text(encoding="utf-8"))
    metadata = probe(source)
    runner.update(source={**job["source"], **metadata})
    frames = directory / "frames"
    frames.mkdir(exist_ok=True)
    marker = directory / "frames.json"
    runner.update(stage="extracting_frames", progress=2, message="Überlappende Videobilder werden extrahiert.")
    if not marker.exists():
        duration = metadata["durationSeconds"]
        fps = track["fps"] if track else min(8.0, max(3.0, 48 / duration), cfg["frames"] / duration)
        edge = min(cfg["resolution"], max(metadata["width"], metadata["height"]))
        runner.run([tools["ffmpeg"], "-hide_banner", "-loglevel", "warning", "-y", "-i", str(source),
                    "-vf", f"fps={fps:.8f},scale={edge}:{edge}:force_original_aspect_ratio=decrease:force_divisible_by=2",
                    "-frames:v", str(cfg["frames"]), "-q:v", "2", str(frames / "%06d.jpg")], timeout=900)
        frame_count = len(list(frames.glob("*.jpg")))
        if frame_count < 12:
            raise RuntimeError("Zu wenige nutzbare Videobilder. Bitte eine längere Aufnahme mit Bewegung verwenden.")
        marker.write_text(json.dumps({"count": frame_count, "fps": fps}), encoding="utf-8")
    frame_count = json.loads(marker.read_text())["count"]
    runner.update(metrics={"framesExtracted": frame_count}, progress=8, stage="estimating_cameras",
                  message="Kamerapositionen und gemeinsame Bildmerkmale werden berechnet.")
    database = directory / "colmap.db"
    sparse = directory / "sparse"
    sparse.mkdir(exist_ok=True)
    posed = directory / "posed"
    model_marker = directory / "cameras.json"
    if not model_marker.exists():
        runner.run([tools["colmap"], "feature_extractor", "--database_path", str(database), "--image_path", str(frames),
                    "--ImageReader.single_camera", "1", "--ImageReader.camera_model", "PINHOLE" if track else "SIMPLE_RADIAL",
                    "--FeatureExtraction.max_image_size", str(cfg["resolution"]), "--SiftExtraction.max_num_features", "8192",
                    "--FeatureExtraction.use_gpu", "1", "--FeatureExtraction.num_threads", "12"])
        runner.update(progress=15, message="Bildpaare werden abgeglichen.")
        runner.run([tools["colmap"], "sequential_matcher", "--database_path", str(database),
                    "--SequentialMatching.overlap", "15", "--FeatureMatching.use_gpu", "1",
                    "--FeatureMatching.guided_matching", "1", "--FeatureMatching.num_threads", "12"])
        runner.update(progress=22, message="Die zusammenhängende Kameratrajektorie wird rekonstruiert.")
        if track:
            runner.update(message="Bildmerkmale werden entlang der metrischen Kameraspur trianguliert.")
            best = triangulate(runner, tools["colmap"], database, frames, sparse, track)
            components, relaxed = 1, False
        else:
            best, components, relaxed = recover_cameras(runner, tools["colmap"], database, frames, sparse)
        runner.update(progress=30, message="Registrierte Bilder werden für das Training entzerrt.")
        runner.run([tools["colmap"], "image_undistorter", "--image_path", str(frames), "--input_path", str(best),
                    "--output_path", str(posed), "--output_type", "COLMAP", "--max_image_size", str(cfg["resolution"])])
        text_model = directory / "camera-model"
        text_model.mkdir(exist_ok=True)
        runner.run([tools["colmap"], "model_converter", "--input_path", str(best), "--output_path", str(text_model),
                    "--output_type", "TXT"])
        cameras, stats = read_colmap_text(text_model)
        if track:
            verify_track(cameras, track)
            if stats["sparsePoints"] < 100:
                raise ValueError("Zu wenige gemeinsame Bildpunkte für die angegebene Kameraspur.")
        model_marker.write_text(json.dumps({"cameras": cameras, "stats": stats, "components": components,
                                            "relaxedInitialization": relaxed}, indent=2), encoding="utf-8")
    model = json.loads(model_marker.read_text())
    cameras = model["cameras"]
    if not track and "excludedFrames" not in model:
        rejected = set(trajectory_outliers(cameras))
        if rejected and len(cameras) - len(rejected) >= max(12, .9 * len(cameras)):
            model["excludedFrames"] = [cameras[index]["name"] for index in sorted(rejected)]
            cameras = model["cameras"] = [cam for i, cam in enumerate(cameras) if i not in rejected]
            model_marker.write_text(json.dumps(model, indent=2), encoding="utf-8")
    return model, frame_count


def reconstruct(job: dict, runner: Runner):
    directory = runner.directory
    cfg = training_settings(job)
    lidar = job["source"].get("tracking") == "lidar"
    required = ("ffmpeg",) if lidar else ("ffmpeg", "ffprobe", "colmap")
    tools = {name: find_tool(name) for name in required}
    trainer = cuda_trainer()
    tools["trainer"] = trainer
    missing = [k for k, v in tools.items() if not v]
    if missing:
        raise RuntimeError("Fehlende Programme: " + ", ".join(missing) + ". setup.ps1 ausführen.")
    if shutil.disk_usage(directory).free < 2 * 1024**3:
        raise RuntimeError("Für die Rekonstruktion sind mindestens 2 GB freier Speicher erforderlich.")
    source = directory / job["source"]["storedName"]
    if lidar:
        from rgbd import prepare
        model = prepare(source, runner, preview=job["preset"] == "preview")
        frame_count = len(model["cameras"])
        runner.update(metrics={"framesExtracted": frame_count})
    else:
        model, frame_count = prepare_video(job, runner, source, tools, cfg)
    cameras = model["cameras"]
    registered = len(cameras)
    if registered < 12:
        raise RuntimeError(f"Nur {registered}/{frame_count} Kameras registriert. Das reicht nicht für eine belastbare 3D-Rekonstruktion.")
    warnings = [w for w in job.get("warnings", []) if w["code"] in
                {"UNCALIBRATED_SCALE", "CAPTURED_SURFACES_ONLY"}]
    if job["source"].get("tracking") in {"metric", "lidar"}:
        warnings = [w for w in warnings if w["code"] != "UNCALIBRATED_SCALE"]
    if lidar:
        warnings.append({"code": "LIDAR_CHECK", "message": "Abstände sind Schätzungen aus dem Scan. "
                         "Glas, Spiegel und Lücken können Messungen verfälschen. Einbaumaße vor Ort prüfen."})
    if model.get("excludedFrames"):
        warnings.append({"code": "TRAJECTORY_OUTLIERS",
                         "message": f"{len(model['excludedFrames'])} Bilder mit sprunghaften Kamerapositionen wurden ausgelassen."})
    if registered / frame_count < 0.85:
        warnings.append({"code": "LOW_REGISTRATION", "message": f"Nur {registered} von {frame_count} Bildern räumlich verbunden.",
                         "action": "Fehlende Bereiche langsamer und aus überlappenden Blickwinkeln aufnehmen."})
    if model.get("relaxedInitialization"):
        warnings.append({"code": "NARROW_BASELINE", "message": "Die Kameras wurden mit kleinerem Startwinkel verbunden. "
                         "Bei seitlichen Perspektivwechseln kann die Tiefe ungenau sein.",
                         "action": "Für mehr Tiefeninformation aus mehreren seitlichen Positionen filmen."})
    if model["components"] > 1 and registered < frame_count:
        warnings.append({"code": "DISCONNECTED_CAMERAS", "message": f"{model['components']} getrennte Kameragruppen gefunden; die größte wird verwendet."})
    if (model["stats"].get("meanReprojectionError") or 0) > 2:
        warnings.append({"code": "CAMERA_ERROR", "message": "Der mittlere Kamerafehler ist größer als 2 Pixel. Geometrie sorgfältig prüfen."})
    runner.update(metrics={"framesRegistered": registered, "cameraCount": registered, **model["stats"],
                           "iterations": cfg["steps"], "iteration": 0}, warnings=warnings,
                  progress=35, stage="training", message="Die GPU trainiert die 3D-Gauß-Splats aus den registrierten Bildern.")
    output = directory / "training"
    output.mkdir(exist_ok=True)
    last_progress = 0.0

    def training_line(line):
        nonlocal last_progress
        # Training reports actual steps, independent of the GPU speed.
        match = re.search(r"(?:Refine|Eval) iter (\d+)", line)
        metrics = {}
        if match:
            step = min(int(match.group(1)), cfg["steps"])
            metrics["iteration"] = step
        counts = re.search(r"(\d+) splats\.", line)
        if counts:
            metrics["splatCount"] = int(counts.group(1))
        if metrics and time.monotonic() - last_progress > 1:
            changes = {"metrics": metrics}
            if "iteration" in metrics:
                changes["progress"] = round(35 + 60 * metrics["iteration"] / cfg["steps"], 1)
            runner.update(**changes)
            last_progress = time.monotonic()

    command = [trainer, "-u", str(ROOT / "train.py"), str(directory),
               "--steps", str(cfg["steps"]), "--limit", str(cfg["splats"]), "--output", str(output)]
    job["trainer"] = "gsplat"
    job["warnings"] = warnings
    job["metrics"]["framesExtracted"] = frame_count
    runner.update(trainer=job["trainer"])
    runner.run(command, training_line, timeout=14400)
    finalize(job, runner)


def finalize(job: dict, runner: Runner):
    """Verify exported files and derive the viewer metadata independently of console output."""
    directory = runner.directory
    cfg = training_settings(job)
    output = directory / "training"
    model = json.loads((directory / "cameras.json").read_text(encoding="utf-8"))
    cameras = model["cameras"]
    registered = len(cameras)
    frame_count = job["metrics"]["framesExtracted"]
    warnings = [w for w in job.get("warnings", []) if w["code"] not in
                {"EVALUATION_MISSING", "LOW_RENDER_QUALITY"}]
    runner.update(stage="exporting", progress=96, message="Modell und Prüfmetriken werden gespeichert.")
    exported = output / f"scene_{cfg['steps']}.ply"
    if not exported.exists():
        raise RuntimeError("Das Training hat kein finales Gauß-Splat-Modell ausgegeben. Prozessprotokoll prüfen.")
    splat_count = count_splats(exported)
    if splat_count < 1000:
        raise RuntimeError("Das trainierte Modell enthält zu wenige Gauß-Splats.")
    target = directory / "model.ply"
    if target.exists():
        target.unlink()
    # Keep one physical copy of the large final model.
    try:
        os.link(exported, target)
    except OSError:
        shutil.copyfile(exported, target)
    intrinsics = frame_cameras(directory, cameras)
    start = len(cameras) // (20 if job.get("captureType") == "mixed" else 4)
    if job["source"].get("tracking") == "lidar":
        start = overview_camera(cameras)
    view = {key: cameras[start][key] for key in ("position", "target", "up", "fov", "aspect")}
    heldout = [c["name"] for i, c in enumerate(cameras) if i % 8 == 0]
    evaluation = evaluate(directory, cfg["steps"], heldout)
    if runner.cancelled.is_set():
        raise Cancelled()
    if evaluation["renderCount"] != len(heldout):
        warnings.append({"code": "EVALUATION_MISSING", "message": "Keine vollständige Prüfung zurückgehaltener Kamerabilder verfügbar. Die Bildqualität muss visuell geprüft werden."})
    elif evaluation["psnr"] < 25:
        warnings.append({"code": "LOW_RENDER_QUALITY", "message": f"Zurückgehaltene Ansichten erreichen {evaluation['psnr']:.1f} dB PSNR. Details und verdeckte Bereiche sorgfältig prüfen."})
    scene = {"format": "gaussian-splat-ply", "method": "3D Gaussian Splatting / " + job["trainer"], "source": job["source"],
             "preset": job["preset"], "parameters": cfg, "scale": "uncalibrated", "view": view,
             "cameras": cameras, "intrinsics": intrinsics, "evaluation": evaluation,
             "metrics": {"framesExtracted": frame_count, "framesRegistered": registered,
                         "splatCount": splat_count, **model["stats"]}, "warnings": warnings}
    if job["source"].get("tracking") == "metric":
        scene.update(scale="metric", metersPerUnit=1.0, up=[0, 0, 1],
                     scaleSource="Metrische Kameraspur der Aufnahme")
    elif job["source"].get("tracking") == "lidar":
        scene.update(scale="metric", metersPerUnit=1.0, up=[0, 0, 1],
                     scaleSource="LiDAR · Tiefenbilder und Kameraspur in Metern")
        evaluation["protocol"] = ("Mean RGB PSNR and luma SSIM (8x8 blocks). Every eighth view excluded "
                                  "from depth fusion, depth supervision and appearance optimization. "
                                  "Camera tracking is shared.")
    (directory / "scene.json").write_text(json.dumps(scene, indent=2, ensure_ascii=False), encoding="utf-8")
    base = f"/api/v1/reconstructions/{job['id']}/artifacts/"
    artifacts = {"splatUrl": base + "model.ply", "sceneUrl": base + "scene.json",
                 "logUrl": base + "log.txt", "sourceUrl": base + "source"}
    if job["source"].get("tracking") == "lidar":
        artifacts.update(surfaceUrl=base + "surface.bin")
    runner.update(progress=99, message="Aus den rekonstruierten Oberflächen entsteht der Grundriss.")
    try:
        write_plan(directory, scene)
        artifacts["planUrl"] = base + "plan.json"
    except Exception as error:
        with (directory / "log.txt").open("a", encoding="utf-8") as log:
            log.write(f"\nGround plan: {error}\n")
        warnings.append({"code": "PLAN_UNAVAILABLE", "message": "Der Grundriss konnte nicht erstellt werden."})
    if evaluation.get("comparisonImage"):
        artifacts.update(previewUrl=base + "preview.png", referenceUrl=base + "reference.jpg")
    runner.update(status="complete", stage="complete", progress=100, message="3D-Modell rekonstruiert. Abdeckung und Details im Viewer prüfen.",
                  metrics={"splatCount": splat_count, "iteration": cfg["steps"],
                           "psnr": evaluation.get("psnr"), "ssim": evaluation.get("ssim"),
                           "heldOutViews": len(heldout), "evaluationRenders": evaluation["renderCount"]},
                  warnings=warnings, view=view, artifacts=artifacts, error=None)


def write_plan(directory: Path, scene: dict):
    from floorplan import build_plan
    from rooms import infer_rooms
    plan = build_plan(directory, scene)
    plan["rooms"] = infer_rooms(directory, plan)
    temporary = directory / "plan.json.tmp"
    temporary.write_text(json.dumps(plan, ensure_ascii=False, allow_nan=False), encoding="utf-8")
    temporary.replace(directory / "plan.json")
