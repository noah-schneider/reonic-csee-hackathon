"""Move iOS RGB-D observations into the worker's gravity-aligned pinhole frame."""
from __future__ import annotations

from io import BytesIO
import json
import math
from pathlib import PurePosixPath
import re
from zipfile import ZIP_DEFLATED, ZIP_STORED

import numpy as np
from PIL import Image


def world_to_camera(pose, *, y_up):
    """OpenGL camera-to-world to OpenCV world-to-camera, with +Z up in world."""
    m = np.asarray(pose, dtype=float)
    if (m.shape != (4, 4) or not np.isfinite(m).all() or not np.allclose(m[3], [0, 0, 0, 1])
            or not np.allclose(m[:3, :3].T @ m[:3, :3], np.eye(3), atol=1e-4)
            or abs(np.linalg.det(m[:3, :3]) - 1) > 1e-4):
        raise ValueError("Ungültige Kamerapose. Starre Kameratransformation in Metern erwartet.")
    world = np.array([[1., 0, 0], [0, 0, -1.], [0, 1., 0]]) if y_up else np.eye(3)
    r = np.diag([1., -1., -1.]) @ m[:3, :3].T @ world.T
    t = -r @ world @ m[:3, 3]
    # The largest eigenvector of this symmetric matrix is the WXYZ
    # quaternion, including at a half turn where trace formulas are unstable.
    trace = np.trace(r)
    skew = np.array([r[2, 1] - r[1, 2], r[0, 2] - r[2, 0], r[1, 0] - r[0, 1]])
    k = np.empty((4, 4))
    k[0, 0] = trace
    k[0, 1:] = k[1:, 0] = skew
    k[1:, 1:] = r + r.T - trace * np.eye(3)
    q = np.linalg.eigh(k)[1][:, -1]
    return (q if q[0] >= 0 else -q).tolist(), t.tolist()


def calibrated_packet(intrinsics, frames, device):
    from rgbd import FORMAT, validate_manifest
    if not 12 <= len(frames) <= 800 or len(frames) != len(intrinsics):
        raise ValueError("12 bis 800 synchronisierte Bildpaare erforderlich.")
    ks = np.asarray(intrinsics, dtype=float)
    if ks.shape != (len(frames), 6) or not np.isfinite(ks).all():
        raise ValueError("Unvollständige Kamerakalibrierung.")
    w, h = ks[0, :2]
    if (min(w, h) < 192 or max(w, h) < 256 or max(w, h) > 4096 or not np.all(ks[:, :2] == (w, h))
            or abs(max(w, h) / min(w, h) - 4 / 3) > .09
            or np.min(ks[:, 2:4]) < .25 * max(w, h)):
        raise ValueError("Durchgehend 4:3 oder 3:4 mit bekannter Brennweite aufnehmen.")
    # Slightly crop borders and rectify changing intrinsics. No interpolation
    # of depth across invalid or occluding pixels. Never upscale the RGB stream.
    size = min(int(min(w, h) // 3), int(max(w, h) // 4), 320) // 16 * 16
    width, height = (4*size, 3*size) if w > h else (3*size, 4*size)
    dw, dh = (256, 192) if w > h else (192, 256)
    half = np.minimum(ks[:, 4:], ks[:, :2] - ks[:, 4:]) - 3
    if half.min() <= 0:
        raise ValueError("Ungültiger Hauptpunkt der Kamera.")
    focal = math.ceil(np.max(ks[:, 2:4] * (width, height) / (2 * half)))
    return validate_manifest({"format": FORMAT, "sensor": "LiDAR", "units": "m", "depth": "z-mm",
                              "device": device, "width": width, "height": height,
                              "depthWidth": dw, "depthHeight": dh, "fx": focal, "fy": focal,
                              "frames": frames})


def rectify(k, info, rgb, depth, confidence):
    w, h, fx, fy, cx, cy = k
    if (rgb.size != (w, h) or rgb.mode != "RGB" or depth.mode != "I;16"
            or max(depth.size) > 4096 or min(depth.size) < 96
            or abs(depth.width / depth.height - w / h) > .05):
        raise ValueError("RGB und 16-Bit-Tiefe passen nicht zur Kalibrierung.")
    z = np.asarray(depth)
    mask = (z >= 200) & (z <= 5000)
    if confidence is not None:
        if confidence.size != depth.size or confidence.mode != "L":
            raise ValueError("Die LiDAR-Konfidenz passt nicht zur Tiefenkarte.")
        mask &= np.asarray(confidence) == 255
    valid = Image.fromarray(np.where(mask, z, 0).astype(np.uint16))

    def warp(image, size, mode):
        sx = fx * image.width / w / info["fx"] * info["width"] / size[0]
        sy = fy * image.height / h / info["fy"] * info["height"] / size[1]
        transform = (sx, 0, cx * image.width / w - sx * size[0] / 2,
                     0, sy, cy * image.height / h - sy * size[1] / 2)
        return image.transform(size, Image.Transform.AFFINE, transform, mode)

    return (warp(rgb, (info["width"], info["height"]), Image.Resampling.BICUBIC),
            warp(valid, (info["depthWidth"], info["depthHeight"]), Image.Resampling.NEAREST))


def _index(archive):
    """Only numeric, time-matched files are ever read. Ignore meshes and previews."""
    infos = archive.infolist()
    if (len(infos) > 25000 or sum(item.file_size for item in infos) > 6 * 1024**3
            or len({i.filename for i in infos}) != len(infos)):
        raise ValueError("Zu großes oder mehrdeutiges Polycam-Archiv.")
    groups, roots = {}, set()
    for entry in infos:
        path = PurePosixPath(entry.filename)
        if path.is_absolute() or ".." in path.parts or "\\" in entry.filename:
            raise ValueError("Ungültiger Pfad im Scan.")
        if len(path.parts) < 3 or path.parts[-3] != "keyframes" or "__MACOSX" in path.parts:
            continue
        category = path.parent.name
        if category not in ("images", "cameras", "corrected_images", "corrected_cameras", "depth", "confidence"):
            continue
        if path.name.startswith(".") or entry.is_dir():
            continue
        ext = (".jpg", ".jpeg") if category.endswith("images") else (
            (".json",) if category.endswith("cameras") else (".png",))
        if path.suffix.lower() not in ext:
            continue
        if (not re.fullmatch(r"[0-9]{1,19}", path.stem) or entry.flag_bits & 1
                or entry.compress_type not in (ZIP_DEFLATED, ZIP_STORED)
                or not 0 < entry.file_size <= (32768 if category.endswith("cameras") else 16*1024**2)):
            raise ValueError("Unzulässige Datei in den Polycam-Schlüsselbildern.")
        roots.add(path.parts[:-3])
        group = groups.setdefault(category, {})
        stamp = int(path.stem)
        if stamp in group:
            raise ValueError("Doppelter Zeitstempel im Polycam-Paket.")
        group[stamp] = entry
    if len(roots) != 1 or not {"depth", "confidence"} <= groups.keys():
        raise ValueError("LiDAR-Rohdaten fehlen. Polycam Raw mit Tiefen und Konfidenzen oder RGB-D-Paket wählen.")
    # Prefer an optimized pair only when image and calibration belong together.
    for prefix in ("corrected_", ""):
        images = groups.get(prefix + "images", {})
        cameras = groups.get(prefix + "cameras", {})
        if (len(cameras) >= 12 and images.keys() == cameras.keys()
                and cameras.keys() <= groups["depth"].keys()
                and cameras.keys() <= groups["confidence"].keys()):
            return images, cameras, groups["depth"], groups["confidence"]
    raise ValueError("Mindestens zwölf passende RGB-, Kamera-, Tiefen- und Konfidenzdateien erforderlich.")


def open_polycam(archive):
    """Read the documented Polycam keyframe layout on the original iOS clock."""
    images, cameras, depths, confidences = _index(archive)
    keys = sorted(cameras)
    if len(keys) > 800:
        keys = [keys[i] for i in np.rint(np.linspace(0, len(keys)-1, 800)).astype(int)]
    poses, intrinsics = [], []
    try:
        for timestamp in keys:
            meta = json.loads(archive.read(cameras[timestamp]))
            k = tuple(meta[key] for key in ("width", "height", "fx", "fy", "cx", "cy"))
            pose = [[meta[f"t_{row}{col}"] for col in range(4)] for row in range(3)]
            if not all(type(v) in (float, int) for v in (*k, *sum(pose, []))):
                raise TypeError("numeric metadata required")
            q, t = world_to_camera(pose + [[0, 0, 0, 1]], y_up=True)
            intrinsics.append(k)
            poses.append({"q": q, "t": t, "seconds": (timestamp-keys[0])/1_000_000})
    except (KeyError, TypeError, ValueError, OverflowError) as error:
        raise ValueError("Die Kameradaten des Polycam-Scans sind unvollständig oder ungültig.") from error
    manifest = calibrated_packet(intrinsics, poses, "Polycam · iOS LiDAR")

    def read_pair(index):
        from arkitscenes import encode
        stamp = keys[index]
        with Image.open(BytesIO(archive.read(images[stamp])), formats=("JPEG",)) as rgb, \
                Image.open(BytesIO(archive.read(depths[stamp])), formats=("PNG",)) as z, \
                Image.open(BytesIO(archive.read(confidences[stamp])), formats=("PNG",)) as conf:
            image, depth = rectify(intrinsics[index], manifest, rgb, z, conf)
            return image, encode(image, "JPEG", quality=96, subsampling=0), np.asarray(depth)

    return manifest, read_pair
