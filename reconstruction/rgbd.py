"""Calibrated RGB-D capture interchange for the local reconstruction worker.

Index paths are determined by the format. No archive member is unpacked as a
filesystem path. Depth is optical-axis distance, never Euclidean ray length.
"""
from __future__ import annotations

from io import BytesIO
import json
import math
from pathlib import Path
from zlib import error as ZlibError
from zipfile import BadZipFile, ZipFile, ZIP_DEFLATED, ZIP_STORED

import numpy as np
from PIL import Image

FORMAT = "reonic-rgbd/1"
MAX_BYTES = 2 * 1024**3


def _finite(value):
    return type(value) in (float, int) and -1e6 < value < 1e6


def rotation(q):
    w, x, y, z = np.asarray(q, dtype=float) / np.linalg.norm(q)
    return np.array([[1-2*y*y-2*z*z, 2*x*y-2*w*z, 2*x*z+2*w*y],
                     [2*x*y+2*w*z, 1-2*x*x-2*z*z, 2*y*z-2*w*x],
                     [2*x*z-2*w*y, 2*y*z+2*w*x, 1-2*x*x-2*y*y]])


def validate_manifest(info):
    if (not isinstance(info, dict) or info.get("format") != FORMAT or info.get("sensor") != "LiDAR"
            or info.get("units") != "m" or info.get("depth") != "z-mm"):
        raise ValueError("LiDAR-Paket mit capture.json und Tiefen in Millimetern erwartet.")
    if not isinstance(info.get("device"), str) or not 1 <= len(info["device"].strip()) <= 120:
        raise ValueError("Die Geräteangabe fehlt oder ist zu lang.")
    dims = [info.get(key) for key in ("width", "height", "depthWidth", "depthHeight")]
    if not all(type(v) is int and 32 <= v <= 1600 for v in dims):
        raise ValueError("Ungültige Bildgröße im LiDAR-Paket.")
    w, h, dw, dh = dims
    if (dw > w or dh > h or w*dh != h*dw or max(dw, dh) > 512 or w*h > 2_000_000
            or not all(_finite(info.get(k)) and max(w, h)*.1 < info[k] < max(w, h)*5 for k in ("fx", "fy"))
            or abs(info["fx"] - info["fy"]) > .001):
        raise ValueError("Bild- und Tiefenkamera müssen zueinander ausgerichtet sein.")
    frames = info.get("frames")
    if not isinstance(frames, list) or not 12 <= len(frames) <= 800:
        raise ValueError("Ein LiDAR-Paket braucht 12 bis 800 Bildpaare.")
    positions = []
    previous = None
    for frame in frames:
        if not isinstance(frame, dict):
            raise ValueError("Ungültiger Eintrag in der Kameraspur.")
        q, t, seconds = (frame.get(k) for k in ("q", "t", "seconds"))
        if (not isinstance(q, list) or len(q) != 4 or not isinstance(t, list) or len(t) != 3
                or not all(_finite(x) for x in q + t) or abs(np.linalg.norm(q)-1) > 1e-4
                or not _finite(seconds) or not 0 <= seconds <= 1800
                or (previous is None and seconds != 0) or (previous is not None and seconds <= previous)):
            raise ValueError("Kameraposen und aufsteigende Zeitstempel im LiDAR-Paket prüfen.")
        center = -rotation(q).T @ t
        if previous is not None and np.linalg.norm(center-positions[-1]) > .3 + 5*(seconds-previous):
            raise ValueError("Sprung in der Kameraspur. Tracking und Maßeinheit prüfen.")
        positions.append(center)
        previous = seconds
    if previous < 3 or np.linalg.norm(np.ptp(positions, axis=0)) < .1:
        raise ValueError("Die LiDAR-Aufnahme braucht mindestens drei Sekunden und verschiedene Standpunkte.")
    return info


def inspect_capture(archive: ZipFile):
    infos = archive.infolist()
    if (len(infos) > 1603 or sum(m.file_size for m in infos) > MAX_BYTES or
            any(m.flag_bits & 1 or m.compress_type not in (ZIP_DEFLATED, ZIP_STORED) for m in infos)):
        raise ValueError("LiDAR-Paket zu groß, verschlüsselt oder nicht unterstützt.")
    members = {member.filename: member for member in infos}
    if (len(members) != len(infos) or "capture.json" not in members
            or members["capture.json"].file_size > 1024**2):
        raise ValueError("Eine eindeutige capture.json fehlt im LiDAR-Paket.")
    manifest = validate_manifest(json.loads(archive.read("capture.json")))
    names = {"capture.json"}
    for i in range(1, len(manifest["frames"]) + 1):
        for name, limit in ((f"rgb/{i:06d}.jpg", 8 * 1024**2), (f"depth/{i:06d}.png", 1024**2)):
            if name not in members or not 0 < members[name].file_size <= limit:
                raise ValueError(f"{name} fehlt oder ist zu groß.")
            names.add(name)
    if set(members) - names - {"rgb/", "depth/"}:
        raise ValueError("Zusätzliche Dateien im LiDAR-Paket. Bitte nur Bildpaare und capture.json einfügen.")
    return manifest


def _open(archive):
    if "capture.json" in archive.namelist():
        manifest = inspect_capture(archive)
        return manifest, lambda i: _images(archive, i+1, manifest), FORMAT
    from polycam import open_polycam
    info, read_pair = open_polycam(archive)
    return info, read_pair, "polycam-raw"


def probe_capture(path: Path):
    try:
        with ZipFile(path) as archive:
            m, _, codec = _open(archive)
            return {"tracking": "lidar", "device": m["device"], "codec": codec, "width": m["width"],
                    "height": m["height"], "durationSeconds": m["frames"][-1]["seconds"],
                    "pairs": len(m["frames"])}
    except (BadZipFile, ZlibError, EOFError, RuntimeError, RecursionError, UnicodeError, json.JSONDecodeError,
            OverflowError, NotImplementedError) as error:
        raise ValueError("Dieses ZIP ist kein lesbares LiDAR-Paket.") from error


def _images(z, index, info):
    raw = z.read(f"rgb/{index:06d}.jpg")
    with Image.open(BytesIO(raw), formats=("JPEG",)) as img:
        if img.size != (info["width"], info["height"]) or img.mode != "RGB":
            raise ValueError(f"Farbbild {index} passt nicht zur angegebenen Kamera.")
        image = img.copy()
    with Image.open(BytesIO(z.read(f"depth/{index:06d}.png")), formats=("PNG",)) as img:
        if img.size != (info["depthWidth"], info["depthHeight"]) or img.mode != "I;16":
            raise ValueError(f"Tiefenbild {index} braucht 16 Bit und die angegebene Auflösung.")
        zmm = np.asarray(img)
    if np.any((zmm > 0) & ((zmm < 100) | (zmm > 30000))):
        raise ValueError(f"Tiefenbild {index} enthält unplausible Werte. Millimeter und Null für Lücken verwenden.")
    return image, raw, zmm


def camera(frame, name):
    r = rotation(frame["q"])
    origin = -r.T @ frame["t"]
    return {"name": name, "position": origin.tolist(), "target": (origin+r[2]).tolist(),
            "up": (-r[1]).tolist(), "quaternionWxyz": frame["q"], "translation": frame["t"],
            "seconds": frame["seconds"]}


def rays(info):
    w, h = info["depthWidth"], info["depthHeight"]
    u = (np.arange(w, dtype=np.float32)+.5-w/2) * (info["width"]/w/info["fx"])
    v = (np.arange(h, dtype=np.float32)+.5-h/2) * (info["height"]/h/info["fy"])
    return np.dstack((*np.meshgrid(u, v), np.ones((h, w), dtype=np.float32)))


def depth_interior(z):
    """Exclude holes and mixed pixels near depth discontinuities."""
    meters = z.astype(np.float32) * .001
    valid = meters > 0
    for axis in (0, 1):
        for direction in (-1, 1):
            other = np.roll(meters, direction, axis)
            valid &= (other > 0) & (np.abs(other-meters) < .035 + .035*meters)
    valid[[0, -1]] = False
    valid[:, [0, -1]] = False
    return valid


def backproject(zmm, grid, rgb, frame, valid, phase=0):
    """Return world XYZ, observed RGB and unit normals in the gravity frame."""
    xyz = grid * (zmm.astype(np.float32)[..., None] * .001)
    # Bound total memory even for very dense sensors. Vary sample phase across views.
    stride = max(1, math.ceil(math.sqrt(zmm.size / 13000)))
    y, x = np.nonzero(valid[phase % stride::stride, (phase // stride) % stride::stride])
    y = y * stride + phase % stride
    x = x * stride + (phase // stride) % stride
    dx = xyz[y, x+1] - xyz[y, x-1]
    dy = xyz[y+1, x] - xyz[y-1, x]
    n = np.cross(dy, dx)
    n /= np.maximum(np.linalg.norm(n, axis=1, keepdims=True), 1e-10)
    r = rotation(frame["q"]).astype(np.float32)
    points = (xyz[y, x] - np.array(frame["t"], dtype=np.float32)) @ r
    return np.hstack((points, rgb[y, x], n @ r))


def fuse(observations, cell, limit):
    """One centroid per small metric voxel. No interpolation across unobserved holes."""
    # Neighboring pixels in a single depth map are correlated. Require
    # observations from different cameras before exposing a voxel for use.
    frame = np.repeat(np.arange(len(observations), dtype=np.int16), [len(v) for v in observations])
    data = np.concatenate(observations)
    observations.clear()
    if len(data) < 1000:
        raise ValueError("Zu wenige gültige LiDAR-Messpunkte.")
    ijk = np.floor((data[:, :3] - data[:, :3].min(axis=0)) / cell).astype(np.int64)
    if ijk.max() >= 2**21:
        raise ValueError("Unplausible räumliche Ausdehnung des Scans.")
    code = (ijk[:, 0] << 42) | (ijk[:, 1] << 21) | ijk[:, 2]
    del ijk
    codes, inverse, counts = np.unique(code, return_inverse=True, return_counts=True)
    del code, codes
    first = np.full(len(counts), np.iinfo(np.int16).max, dtype=np.int16)
    last = np.full(len(counts), -1, dtype=np.int16)
    np.minimum.at(first, inverse, frame)
    np.maximum.at(last, inverse, frame)
    use = np.flatnonzero(last > first)
    del first, last, frame
    if len(use) < 1000 or counts[use].sum() < .05 * len(data):
        raise ValueError("Zu wenig überlappende Tiefendaten. Den Raum aus mehreren Blickwinkeln scannen.")
    if len(use) > limit:
        use = np.random.default_rng(42).choice(use, limit, replace=False)
    mean = np.stack([(np.bincount(inverse, weights=v)[use] / counts[use]).astype(np.float32)
                     for v in data.T], axis=1)
    n = mean[:, 6:]
    coherence = np.linalg.norm(n, axis=1)
    n /= np.maximum(coherence[:, None], 1e-8)
    return mean[:, :6].copy(), n.copy(), coherence


def vertical_surfaces(normals, up):
    """Exclude floors, ceilings, table tops and surfaces with unknown orientation."""
    return ((np.linalg.norm(normals, axis=1) > .8) &
            (np.abs(normals @ np.asarray(up, dtype=float)) < .33))


def measured_surfaces(directory):
    with np.load(Path(directory) / "lidar.npz", allow_pickle=False) as cloud:
        return cloud["seed"][:, :3], cloud["normals"], cloud["weights"]


def prepare(source, runner, preview=False):
    """Build the training views, depth targets and the fixed measurement cloud."""
    directory = runner.directory
    images = directory / "posed/images"
    depths = directory / "depth"
    for path in (images, depths):
        path.mkdir(parents=True, exist_ok=True)
    runner.update(progress=2, stage="extracting_frames", message="Farb- und Tiefenbilder werden geprüft.")
    cameras, observations = [], []
    usable = valid_pixels = 0
    with ZipFile(source) as archive:
        info, read_pair, _ = _open(archive)
        total = len(info["frames"])
        count = min(total, 240 if preview else 800)
        chosen = np.rint(np.linspace(0, total-1, count)).astype(int)
        grid = rays(info)
        w, h = info["width"], info["height"]
        if preview and max(w, h) > 832:
            factor = math.ceil(max(w, h) / 832)
            if w % factor == h % factor == 0:
                w, h = w // factor, h // factor
        k = {"width": w, "height": h, "fx": info["fx"]*w/info["width"], "fy": info["fy"]*h/info["height"],
             "cx": w/2, "cy": h/2}
        for i, index in enumerate(chosen):
            if runner.cancelled.is_set():
                from pipeline import Cancelled
                raise Cancelled()
            if i % 20 == 0:
                runner.update(progress=round(2 + 22*i/count, 1),
                              message=f"LiDAR und Farbe zuordnen · {i} von {count}")
            frame = info["frames"][index]
            rgb, raw, zmm = read_pair(index)
            name = f"{i+1:06d}.jpg"
            if rgb.size == (w, h):
                (images / name).write_bytes(raw)
            else:
                rgb.resize((w, h), Image.Resampling.LANCZOS).save(images / name, quality=95, subsampling=0)
            cameras.append(camera(frame, name))
            valid = depth_interior(zmm)
            if i % 8 == 0:
                # The held-out frame contributes neither color, depth targets nor seed geometry.
                continue
            valid_pixels += int(valid.sum())
            if valid.mean() >= .03:
                usable += 1
            color = np.asarray(rgb.resize((zmm.shape[1], zmm.shape[0]), Image.Resampling.BOX))
            observations.append(backproject(zmm, grid, color, frame, valid, i))
            Image.fromarray(np.where(valid, zmm, 0).astype(np.uint16)).save(
                depths / f"{i+1:06d}.png", compress_level=1)
    training = count - len(cameras[::8])
    if usable < .7 * training:
        raise ValueError("Zu viele Bilder ohne verwertbare LiDAR-Tiefe. Erneut scannen und näher herangehen.")
    runner.update(progress=25, stage="estimating_cameras", message="Gemessene Oberflächen zusammenführen.")
    cell = .035 if preview else .02
    seed, normals, weights = fuse(observations, cell, 180000 if preview else 480000)
    if runner.cancelled.is_set():
        from pipeline import Cancelled
        raise Cancelled()
    np.savez(directory / "lidar.npz", seed=seed, normals=normals, weights=weights)
    seed[:, :3].astype("<f4").tofile(directory / "surface.bin")
    stats = {"lidarPoints": len(seed), "depthViews": usable, "depthSamples": valid_pixels,
             "voxelMeters": cell, "depthCoverage": valid_pixels / (training * grid.shape[0] * grid.shape[1])}
    model = {"cameras": cameras, "stats": stats, "components": 1, "lidarIntrinsics": k}
    runner.update(progress=30, message="Vorschau der synchronisierten Farbbilder erstellen.")
    # Only an RGB preview is served by the video player. Keep original packet local.
    fps = (len(cameras)-1)/cameras[-1]["seconds"]
    from pipeline import find_tool
    runner.run([find_tool("ffmpeg"), "-nostdin", "-v", "error", "-y", "-framerate", f"{fps:.7f}",
                "-start_number", "1", "-i", str(images / "%06d.jpg"), "-frames:v", str(count),
                "-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2", "-c:v", "libx264", "-pix_fmt", "yuv420p",
                "-threads", "4", "-preset", "veryfast", "-crf", "19", "-movflags", "+faststart",
                str(directory / "capture.mp4")], timeout=900)
    (directory / "frames.json").write_text(json.dumps({"count": count, "fps": fps}), encoding="utf-8")
    (directory / "cameras.json").write_text(json.dumps(model, allow_nan=False), encoding="utf-8")
    return model
