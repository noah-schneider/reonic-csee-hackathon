"""Reproduce the captured camera framing and score the actual held-out renders."""
from __future__ import annotations

import math
import json
from pathlib import Path
import shutil
import struct

import numpy as np
from PIL import Image


def frame_cameras(directory: Path, cameras: list[dict]):
    """Use the undistorted intrinsics and center-region scene depth for orbit."""
    if (directory / "lidar.npz").is_file():
        k = json.loads((directory / "cameras.json").read_text(encoding="utf-8"))["lidarIntrinsics"]
        width, height, fx, fy, cx, cy = (k[name] for name in ("width", "height", "fx", "fy", "cx", "cy"))
        with np.load(directory / "lidar.npz", allow_pickle=False) as data:
            points = data["seed"][:, :3]
    else:
        with (directory / "posed/sparse/cameras.bin").open("rb") as stream:
            count, _, model, width, height = struct.unpack("<QIiQQ", stream.read(32))
            if count != 1 or model not in (0, 1):
                raise ValueError("Für dieses Kameramodell fehlt die entzerrte Brennweite.")
            if model == 1:  # PINHOLE
                fx, fy, cx, cy = struct.unpack("<4d", stream.read(32))
            else:  # SIMPLE_PINHOLE
                fx, cx, cy = struct.unpack("<3d", stream.read(24))
                fy = fx
        with (directory / "camera-model/points3D.txt").open(encoding="utf-8") as points_file:
            points = np.array([line.split(maxsplit=4)[1:4] for line in points_file
                               if line.strip() and not line.startswith("#")], dtype=np.float64)
    points = points[::max(1, len(points) // 20000)]
    fov = math.degrees(2 * math.atan(height / (2 * fy)))
    for camera in cameras:
        origin = np.array(camera["position"])
        forward = np.array(camera["target"]) - origin
        forward /= np.linalg.norm(forward)
        up = np.array(camera["up"])
        local = points - origin
        z = local @ forward
        x = local @ np.cross(forward, up)
        y = local @ up
        central = (z > 0) & (np.abs(x) * fx < z * width * .16) & (np.abs(y) * fy < z * height * .16)
        depth = float(np.median(z[central])) if central.sum() >= 10 else 1.0
        camera.update(target=(origin + forward * depth).tolist(), fov=fov, aspect=width / height)
    return {"width": width, "height": height, "fx": fx, "fy": fy, "cx": cx, "cy": cy}


def overview_camera(cameras):
    """Favor a level view into the room over a close-up of floor or ceiling."""
    def score(cam):
        direction = np.subtract(cam["target"], cam["position"])
        depth = float(np.linalg.norm(direction))
        pitch = direction[2]/max(depth, 1e-8)
        return min(depth, 8.) * max(0., cam["up"][2])**4 / (1 + 4*abs(pitch+.06))

    return max(range(len(cameras)), key=lambda index: score(cameras[index]))


def score_pair(original: Path, rendered: Path):
    """PSNR on 8-bit RGB. SSIM uses 8x8, non-overlapping luminance windows."""
    with Image.open(original) as a, Image.open(rendered) as b:
        if a.size != b.size:
            raise ValueError(f"Unterschiedliche Bildgrößen bei {original.name}: {a.size} und {b.size}.")
        x = np.asarray(a.convert("RGB"), dtype=np.float32)
        y = np.asarray(b.convert("RGB"), dtype=np.float32)
    mse = float(np.mean((x - y) ** 2, dtype=np.float64))
    psnr = 10 * math.log10(255**2 / max(mse, 1e-10))

    def blocks(image):
        h, w = image.shape[:2]
        gray = image[:h // 8 * 8, :w // 8 * 8] @ np.array([.299, .587, .114], dtype=np.float32)
        return gray.reshape(h // 8, 8, w // 8, 8).transpose(0, 2, 1, 3).reshape(-1, 64)

    a, b = blocks(x), blocks(y)
    ma, mb = a.mean(axis=1), b.mean(axis=1)
    da, db = a - ma[:, None], b - mb[:, None]
    c1, c2 = (0.01 * 255) ** 2, (0.03 * 255) ** 2
    ssim = ((2 * ma * mb + c1) * (2 * (da * db).mean(axis=1) + c2) /
            ((ma**2 + mb**2 + c1) * ((da**2 + db**2).mean(axis=1) + c2)))
    return {"psnr": round(psnr, 4), "ssim": round(float(ssim.mean()), 6)}


def evaluate(directory: Path, step: int, names: list[str]):
    renders = directory / "training" / f"eval_{step}"
    pairs = []
    for name in names:
        original = directory / "posed/images" / name
        rendered = renders / Path(name).with_suffix(".png")
        if original.is_file() and rendered.is_file():
            pairs.append({"name": name, **score_pair(original, rendered)})
    result = {"heldOutImages": names, "renderCount": len(pairs), "splitEvery": 8, "views": pairs,
              "protocol": "RGB PSNR and luma SSIM (8x8 blocks) averaged over matched held-out views. "
                          "All poses and initialization points were computed before the appearance split."}
    if pairs:
        for key in ("psnr", "ssim"):
            result[key] = round(float(np.mean([item[key] for item in pairs])), 5)
        # Stable middle view, chosen by capture order, independent of quality scores.
        name = pairs[len(pairs) // 2]["name"]
        result["comparisonImage"] = name
        shutil.copyfile(renders / Path(name).with_suffix(".png"), directory / "preview.png")
        shutil.copyfile(directory / "posed/images" / name, directory / "reference.jpg")
    return result
