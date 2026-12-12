"""Loopback-only reconstruction API. One GPU job at a time; durable metadata."""
from __future__ import annotations

import asyncio
from contextlib import asynccontextmanager
from datetime import datetime, timezone
import json
import logging
import math
import mimetypes
import os
from pathlib import Path
import queue
import shutil
import subprocess
import threading
import uuid

from fastapi import FastAPI, File, Form, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, JSONResponse
from starlette.middleware.trustedhost import TrustedHostMiddleware

from pipeline import Cancelled, DATA, PRESETS, Runner, probe, reconstruct, sha256, tool_status, write_plan
from tracking import validate_track
from rgbd import probe_capture

JOBS = DATA / "jobs"
MAX_UPLOAD = 2 * 1024**3
ALLOWED_EXTENSIONS = {".zip", ".mp4", ".mov", ".m4v", ".mkv", ".webm", ".avi"}
LOCK = threading.RLock()
PENDING = queue.Queue()
STATE: dict[str, dict] = {}
CANCEL: dict[str, threading.Event] = {}
RUNNERS: dict[str, Runner] = {}
UPLOADING: set[str] = set()
STOP = threading.Event()
WORKER_THREAD: threading.Thread | None = None
LOG = logging.getLogger(__name__)
TERMINAL = {"complete", "failed", "cancelled"}


def now():
    return datetime.now(timezone.utc).isoformat()


def persist(job):
    folder = JOBS / job["id"]
    folder.mkdir(parents=True, exist_ok=True)
    temp = folder / "job.json.tmp"
    temp.write_text(json.dumps(job, indent=2, ensure_ascii=False), encoding="utf-8")
    temp.replace(folder / "job.json")


def snapshot(job):
    return json.loads(json.dumps(job))


def update(job_id, **changes):
    with LOCK:
        job = STATE[job_id]
        if "metrics" in changes:
            changes["metrics"] = {**job.get("metrics", {}), **changes["metrics"]}
        candidate = {**job, **changes, "updatedAt": now()}
        persist(candidate)
        job.update(candidate)


def active_jobs():
    # Called with LOCK held. A cancelled process still occupies its slot until
    # the worker releases it; uploads reserve slots before their first await.
    return len({key for key, job in STATE.items() if job["status"] in {"queued", "running"}}
               | set(RUNNERS) | UPLOADING)


def update_attempt(job_id, token, **changes):
    with LOCK:
        if CANCEL.get(job_id) is not token or token.is_set():
            return
        update(job_id, **changes)


def finish_attempt(job_id, token, **changes):
    with LOCK:
        if job_id not in STATE or CANCEL.get(job_id) is not token:
            return
        try:
            update(job_id, **changes)
        except OSError:
            # Keep the worker available even when the disk cannot record a
            # terminal status. Restart recovery handles the older saved state.
            STATE[job_id].update(**changes, updatedAt=now())
            LOG.exception("Could not persist job completion: %s", job_id)


def enqueue(folder: Path, title: str, capture_type: str, preset: str, source: dict) -> dict:
    identifier = folder.name
    job = {"id": identifier, "title": title or source["name"], "captureType": capture_type,
           "preset": preset, "status": "queued", "stage": "queued", "progress": 0,
           "message": "Wartet auf die lokale GPU.", "createdAt": now(), "updatedAt": now(),
           "source": source, "metrics": {}, "warnings": [
               {"code": "UNCALIBRATED_SCALE", "message": "Visuelles 3D-Modell ohne kalibrierten Maßstab. Keine verlässlichen Längen oder Abstände."},
               {"code": "CAPTURED_SURFACES_ONLY", "message": "Das Modell zeigt aufgenommene Oberflächen. Verdeckte oder nicht gefilmte Bereiche sind nicht verifiziert."}
           ], "artifacts": {"sourceUrl": f"/api/v1/reconstructions/{identifier}/artifacts/source",
                             "logUrl": f"/api/v1/reconstructions/{identifier}/artifacts/log.txt"}}
    with LOCK:
        if source.get("tracking") in {"metric", "lidar"}:
            job["warnings"] = [w for w in job["warnings"] if w["code"] != "UNCALIBRATED_SCALE"]
        if identifier in STATE:
            raise HTTPException(409, "Diese Rekonstruktion existiert bereits.")
        if identifier not in UPLOADING and active_jobs() >= 3:
            raise HTTPException(429, "Die Warteschlange ist voll.")
        persist(job)
        STATE[identifier] = job
        token = CANCEL[identifier] = threading.Event()
        PENDING.put((identifier, token))
        return snapshot(job)


def worker():
    while not STOP.is_set():
        try:
            entry = PENDING.get(timeout=0.5)
        except queue.Empty:
            continue
        job_id = None
        token = None
        runner = None
        try:
            if not isinstance(entry, tuple) or len(entry) != 2:
                continue
            job_id, token = entry
            with LOCK:
                job = STATE.get(job_id)
                if (STOP.is_set() or not job or CANCEL.get(job_id) is not token
                        or token.is_set() or job["status"] != "queued" or job_id in RUNNERS):
                    continue
                runner = Runner(JOBS / job_id,
                                lambda _id=job_id, _token=token, **kwargs: update_attempt(_id, _token, **kwargs), token)
                RUNNERS[job_id] = runner
                update(job_id, status="running", startedAt=now())
                job = snapshot(job)
            reconstruct(job, runner)
            if token.is_set():
                raise Cancelled()
            update_attempt(job_id, token, finishedAt=now())
        except Cancelled:
            finish_attempt(job_id, token, status="cancelled", message="Rekonstruktion abgebrochen.", finishedAt=now())
        except Exception as error:
            with LOCK:
                if isinstance(job_id, str) and job_id in STATE and CANCEL.get(job_id) is token:
                    if token.is_set():
                        finish_attempt(job_id, token, status="cancelled", message="Rekonstruktion abgebrochen.", finishedAt=now())
                    else:
                        finish_attempt(job_id, token, status="failed", message=str(error), finishedAt=now(),
                                       error={"message": str(error), "stage": STATE[job_id].get("stage", "queued")})
                else:
                    LOG.warning("Ignoring invalid queue entry")
        finally:
            with LOCK:
                if isinstance(job_id, str) and runner is not None and RUNNERS.get(job_id) is runner:
                    RUNNERS.pop(job_id, None)
            PENDING.task_done()


def valid_saved_job(job, folder):
    if not isinstance(job, dict) or job.get("id") != folder.name:
        return False
    if any(not isinstance(job.get(key), str) for key in
           ("id", "title", "stage", "message", "createdAt", "updatedAt", "status", "preset", "captureType")):
        return False
    if (job.get("status") not in TERMINAL | {"queued", "running"}
            or job.get("preset") not in PRESETS or job.get("captureType") not in {"interior", "exterior", "mixed"}):
        return False
    if (not isinstance(job.get("progress"), (int, float)) or not math.isfinite(job["progress"])
            or not 0 <= job["progress"] <= 100):
        return False
    if any(not isinstance(job.get(key), dict) for key in ("source", "metrics", "artifacts")):
        return False
    source = job["source"]
    warnings = job.get("warnings")
    return (isinstance(warnings, list) and all(isinstance(item, dict)
            and isinstance(item.get("code"), str) and isinstance(item.get("message"), str) for item in warnings)
            and all(isinstance(value, str) for value in job["artifacts"].values())
            and isinstance(source.get("name"), str) and isinstance(source.get("storedName"), str)
            and source["storedName"] in {"source" + extension for extension in ALLOWED_EXTENSIONS})


@asynccontextmanager
async def lifespan(app):
    global WORKER_THREAD
    JOBS.mkdir(parents=True, exist_ok=True)
    with LOCK:
        if WORKER_THREAD is not None and WORKER_THREAD.is_alive():
            raise RuntimeError("Der vorherige Rekonstruktionsprozess wird noch beendet.")
        STATE.clear()
        CANCEL.clear()
        RUNNERS.clear()
        UPLOADING.clear()
        while True:
            try:
                PENDING.get_nowait()
                PENDING.task_done()
            except queue.Empty:
                break
        STOP.clear()
    for path in JOBS.glob("*/job.json"):
        try:
            job = json.loads(path.read_text(encoding="utf-8"))
            # Python accepts NaN/Infinity in JSON, but HTTP JSON responses do not.
            json.dumps(job, allow_nan=False)
            if not valid_saved_job(job, path.parent):
                continue
            if job["status"] in {"running", "queued"}:
                job.update(status="failed", message="Der lokale Dienst wurde während dieses Laufs beendet.",
                           error={"message": "Dienst unterbrochen; Lauf kann erneut gestartet werden.", "stage": job["stage"]})
                persist(job)
            if (job["status"] == "complete" and (path.parent / "scene.json").is_file()
                    and ("planUrl" not in job["artifacts"] or not (path.parent / "plan.json").is_file())):
                # Upgrade older runs without re-training a model or losing the original artifacts.
                try:
                    scene = json.loads((path.parent / "scene.json").read_text(encoding="utf-8"))
                    write_plan(path.parent, scene)
                    job["artifacts"]["planUrl"] = f"/api/v1/reconstructions/{job['id']}/artifacts/plan.json"
                    persist(job)
                except Exception:
                    LOG.exception("Plan unavailable for %s", path.parent.name)
            STATE[job["id"]] = job
            CANCEL[job["id"]] = threading.Event()
        except (ValueError, KeyError, TypeError, OverflowError, OSError):
            continue
    thread = threading.Thread(target=worker, daemon=True, name="reconstruction-gpu")
    WORKER_THREAD = thread
    thread.start()
    try:
        yield
    finally:
        with LOCK:
            STOP.set()
            for event in CANCEL.values():
                event.set()
            runners = list(RUNNERS.values())
        for runner in runners:
            try:
                runner.stop()
            except OSError:
                LOG.exception("Could not stop reconstruction process")
        thread.join(timeout=10)


app = FastAPI(title="Reonic Video Reconstruction", version="1.0.0", lifespan=lifespan)
app.add_middleware(TrustedHostMiddleware, allowed_hosts=["localhost", "127.0.0.1", "testserver"])


@app.middleware("http")
async def local_requests(request: Request, call_next):
    # Prevent arbitrary websites from submitting work to the local GPU.
    origin = request.headers.get("origin")
    port = int(os.environ.get("RECONSTRUCTION_PORT", "8090"))
    if origin and origin not in {f"http://{host}:{value}" for host in ("localhost", "127.0.0.1")
                                 for value in (5173, port)}:
        return JSONResponse({"detail": "Diese Herkunft ist für den lokalen Dienst nicht freigegeben."}, status_code=403)
    if request.method == "POST":
        length = request.headers.get("content-length")
        if length:
            try:
                if int(length) < 0:
                    raise ValueError()
                if int(length) > MAX_UPLOAD + 1024**2:
                    return JSONResponse({"detail": "Die Aufnahme darf höchstens 2 GB groß sein."}, status_code=413)
            except ValueError:
                return JSONResponse({"detail": "Ungültige Inhaltslänge."}, status_code=400)
    return await call_next(request)


BASE = "/api/v1/reconstructions"


@app.get(BASE + "/health")
def health():
    tools = tool_status()
    with LOCK:
        active = active_jobs()
    return {"status": "ok" if all(tools.values()) else "unavailable", "tools": tools,
            "freeDiskBytes": shutil.disk_usage(DATA).free, "maxUploadBytes": MAX_UPLOAD,
            "presets": PRESETS, "activeJobs": active}


@app.get(BASE)
def list_jobs():
    with LOCK:
        return snapshot(sorted(STATE.values(), key=lambda j: j["createdAt"], reverse=True))


@app.post(BASE, status_code=202)
async def create_job(file: UploadFile = File(...), title: str = Form(""),
                     captureType: str = Form("mixed"), preset: str = Form("quality"),
                     sourceMetadata: str = Form("{}")):
    identifier = str(uuid.uuid4())
    folder = None
    source = None
    committed = False
    try:
        if captureType not in {"interior", "exterior", "mixed"} or preset not in PRESETS:
            raise HTTPException(422, "Ungültiger Aufnahmetyp oder Qualitätsmodus.")
        if len(title) > 160:
            raise HTTPException(422, "Der Titel darf höchstens 160 Zeichen lang sein.")
        extension = Path(file.filename or "").suffix.lower()
        if extension not in ALLOWED_EXTENSIONS:
            raise HTTPException(422, "Bitte ein Video oder ein LiDAR-Paket (ZIP) hochladen.")
        lidar = extension == ".zip"
        tools = tool_status()
        required = ("ffmpeg", "trainer") if lidar else tools.keys()
        if not all(tools.get(k) for k in required):
            raise HTTPException(503, "Die Rekonstruktionsprogramme fehlen. setup.ps1 ausführen.")
        try:
            provenance = json.loads(sourceMetadata)
            if not isinstance(provenance, dict):
                raise ValueError()
            raw_track = provenance.pop("cameraTrack", None)
            provenance = {k: v for k, v in provenance.items() if k in {
                "sourceUrl", "author", "licenseUrl", "licenseNote", "sampleName", "description"} and isinstance(v, str) and len(v) <= 4000}
        except ValueError:
            raise HTTPException(422, "Ungültige Quellenangabe.")
        with LOCK:
            if active_jobs() >= 3:
                raise HTTPException(429, "Es sind bereits drei Rekonstruktionen aktiv oder vorgemerkt.")
            UPLOADING.add(identifier)
        folder = JOBS / identifier
        folder.mkdir(parents=True)
        source = folder / ("source" + extension)
        size = 0
        with source.open("wb") as handle:
            while chunk := await file.read(1024 * 1024):
                size += len(chunk)
                if size > MAX_UPLOAD:
                    raise HTTPException(413, "Die Aufnahme darf höchstens 2 GB groß sein.")
                if shutil.disk_usage(folder).free < 2 * 1024**3:
                    raise HTTPException(507, "Zu wenig freier Speicher: mindestens 2 GB für die Verarbeitung freihalten.")
                handle.write(chunk)
        if size == 0:
            raise HTTPException(422, "Die hochgeladene Datei ist leer.")
        try:
            if lidar and raw_track is not None:
                raise ValueError("Ein LiDAR-Paket enthält bereits eine eigene Kameraspur.")
            metadata = await asyncio.to_thread(probe_capture if lidar else probe, source)
            if (not isinstance(metadata, dict) or
                    any(not isinstance(metadata.get(key), int) or metadata[key] <= 0 for key in ("width", "height")) or
                    not isinstance(metadata.get("durationSeconds"), (int, float)) or
                    not math.isfinite(metadata["durationSeconds"]) or not 3 <= metadata["durationSeconds"] <= 1800):
                raise ValueError("Die Datei enthält keine gültigen Videodaten.")
        except subprocess.TimeoutExpired:
            raise HTTPException(422, "Die Videodatei konnte nicht innerhalb einer Minute geprüft werden.")
        except (ValueError, KeyError, TypeError, OverflowError) as error:
            detail = str(error) if isinstance(error, ValueError) else "Die Datei enthält keine gültigen Videodaten."
            raise HTTPException(422, detail)
        except (RuntimeError, OSError):
            raise HTTPException(503, "Die Videoprüfung ist nicht verfügbar. ffprobe und setup.ps1 prüfen.")
        checksum = await asyncio.to_thread(sha256, source)
        if raw_track is not None:
            track = validate_track(raw_track, metadata, PRESETS[preset]["frames"], checksum)
            (folder / "capture-track.json").write_text(json.dumps(track, allow_nan=False), encoding="utf-8")
            provenance["tracking"] = "metric"
        job = enqueue(folder, title.strip(), captureType, preset,
                      {"name": Path(file.filename).name, "storedName": source.name,
                       "bytes": size, "sha256": checksum, **metadata, **provenance})
        committed = True
        return job
    except OSError as error:
        if error.errno == 28:
            raise HTTPException(507, "Zu wenig freier Speicher für die Aufnahme.")
        raise HTTPException(503, "Die Aufnahme konnte nicht lokal gespeichert werden.")
    finally:
        with LOCK:
            UPLOADING.discard(identifier)
        try:
            if not committed and folder is not None:
                # This is our freshly generated job directory, never a user path.
                if source is not None:
                    source.unlink(missing_ok=True)
                (folder / "capture-track.json").unlink(missing_ok=True)
                if folder.exists() and not any(folder.iterdir()):
                    folder.rmdir()
        except OSError:
            LOG.warning("Could not clean incomplete upload %s", identifier)
        finally:
            await file.close()


def get_job(job_id):
    with LOCK:
        job = STATE.get(job_id)
        if not job:
            raise HTTPException(404, "Rekonstruktion nicht gefunden.")
        return snapshot(job)


@app.get(BASE + "/{job_id}")
def status(job_id: str):
    return get_job(job_id)


@app.post(BASE + "/{job_id}/cancel")
def cancel(job_id: str):
    with LOCK:
        job = get_job(job_id)
        if job["status"] in TERMINAL:
            return job
        runner = RUNNERS.get(job_id)
        update(job_id, status="cancelled", message="Rekonstruktion abgebrochen.", finishedAt=now())
        CANCEL[job_id].set()
    # Stopping a process may block. Progress callbacks also acquire LOCK.
    if runner:
        try:
            runner.stop()
        except OSError:
            LOG.exception("Could not stop reconstruction process: %s", job_id)
    return get_job(job_id)


@app.post(BASE + "/{job_id}/retry", status_code=202)
def retry(job_id: str):
    with LOCK:
        job = get_job(job_id)
        if job["status"] not in {"failed", "cancelled"} or job_id in RUNNERS:
            raise HTTPException(409, "Dieser Lauf kann momentan nicht neu gestartet werden.")
        if active_jobs() >= 3:
            raise HTTPException(429, "Die Warteschlange ist voll.")
        if not (JOBS / job_id / job["source"]["storedName"]).is_file():
            raise HTTPException(422, "Die ursprüngliche Datei fehlt. Bitte die Aufnahme erneut hochladen.")
        update(job_id, status="queued", stage="queued", progress=0, message="Wartet auf erneute Verarbeitung.",
               error=None, startedAt=None, finishedAt=None)
        token = CANCEL[job_id] = threading.Event()
        PENDING.put((job_id, token))
        return get_job(job_id)


@app.get(BASE + "/{job_id}/artifacts/{name}")
def artifact(job_id: str, name: str):
    job = get_job(job_id)
    lidar = job["source"].get("tracking") == "lidar"
    player_source = "capture.mp4" if lidar else job["source"]["storedName"]
    mapping = {"model.ply": "model.ply", "scene.json": "scene.json", "log.txt": "log.txt",
               "plan.json": "plan.json",
               "preview.png": "preview.png", "reference.jpg": "reference.jpg",
               "source": player_source, "source.mp4": player_source}
    if lidar:
        mapping["surface.bin"] = "surface.bin"
    filename = mapping.get(name)
    if not filename:
        raise HTTPException(404, "Datei nicht gefunden.")
    path = JOBS / job_id / filename
    if not path.is_file():
        raise HTTPException(404, "Die Datei ist noch nicht verfügbar.")
    media = "application/octet-stream"
    if name.startswith("source") or name in {"preview.png", "reference.jpg"}:
        media = mimetypes.guess_type(path)[0] or media
    elif name == "scene.json":
        media = "application/json"
    elif name == "log.txt":
        media = "text/plain; charset=utf-8"
    return FileResponse(path, media_type=media, filename=filename, content_disposition_type="inline")


@app.exception_handler(ValueError)
async def invalid_media(request, exc):
    return JSONResponse({"detail": str(exc)}, status_code=422)


if __name__ == "__main__":
    import uvicorn
    uvicorn.run(app, host="127.0.0.1", port=int(os.environ.get("RECONSTRUCTION_PORT", "8090")), access_log=False)
