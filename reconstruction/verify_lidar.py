"""Measure iPad axial depth and the fused measurement surface against reserved FARO images.

Run after reconstruction with the raw ARKitScenes folder and a job directory.
Apple supplies only selected reference views, registered to the camera trajectory.
This measures agreement on visible surfaces, not an independent tape survey.
"""
import argparse
from contextlib import ExitStack
from io import BytesIO
import json
from pathlib import Path
from zipfile import ZipFile

import numpy as np
from PIL import Image

from arkitscenes import Asset, quaternion
from rgbd import measured_surfaces, rotation


def extrinsics(poses, stamp):
    """Interpolate camera centers and the short arc between adjacent rotations."""
    clock = poses[:, 0] * 1000
    right = int(np.clip(np.searchsorted(clock, stamp), 1, len(clock) - 1))
    a, b = poses[right - 1:right + 1]
    if b[0] - a[0] > .2:
        raise ValueError("Reference falls in a tracking gap")
    f = float(np.clip((stamp/1000 - a[0])/(b[0]-a[0]), 0, 1))
    qa, qb = np.array(quaternion(a[1:4])), np.array(quaternion(b[1:4]))
    if qa @ qb < 0:
        qb = -qb
    ra, rb = rotation(qa), rotation(qb)
    center = -(1-f) * ra.T @ a[4:] - f * rb.T @ b[4:]
    return rotation((1-f)*qa+f*qb).astype(np.float32), center.astype(np.float32)


def project(points, r, center, k):
    """Z-buffer the fixed scan. No filling, reference-based selection or alignment."""
    w, h, fx, fy, cx, cy = k
    xyz = (points-center) @ r.T
    x, y, z = xyz[xyz[:, 2] > .01].T
    u, v = np.floor(fx*x/z + cx).astype(int), np.floor(fy*y/z + cy).astype(int)
    valid = (u >= 0) & (v >= 0) & (u < w) & (v < h)
    depth = np.full((int(h), int(w)), np.inf, np.float32)
    np.minimum.at(depth, (v[valid], u[valid]), z[valid])
    return depth


def load(asset, t):
    with Image.open(BytesIO(asset.get(t))) as img:
        return np.asarray(img)


def summary(deltas, total):
    delta = np.concatenate(deltas)
    if len(delta) < 1000 or not np.isfinite(delta).all():
        raise ValueError("No usable reference overlap")
    err = np.abs(delta)
    med, p90, p95 = np.percentile(err, [50, 90, 95])
    return {"pixels": len(err), "coverage": round(len(err)/total, 5), "medianAbsMm": round(float(med), 2),
            "p90AbsMm": round(float(p90), 2), "p95AbsMm": round(float(p95), 2),
            "medianSignedMm": round(float(np.median(delta)), 2), "within50mm": round(float((err <= 50).mean()), 5)}


def evaluate(raw, job, packet):
    with ZipFile(packet) as z:
        info = json.loads(z.read("capture.json"))
    saved = json.loads((job / "cameras.json").read_text(encoding="utf-8"))
    times = np.array([frame["timestampMs"] for frame in info["frames"]], dtype=int)
    if info["device"] != "iPad Pro · ARKitScenes " + raw.name or len(times) != len(saved["cameras"]):
        raise ValueError("Use the original ARKitScenes capture and the matching full-resolution job")
    for cam, rec in zip(saved["cameras"], info["frames"]):
        if cam["quaternionWxyz"] != rec["q"] or cam["translation"] != rec["t"]:
            raise ValueError("Pose mismatch")
    poses = np.loadtxt(raw / "lowres_wide.traj")
    xyz, _, _ = measured_surfaces(job)
    samples, raw_errors, surface_errors, reserved_errors = [], [], [], []
    total = reserved = 0
    with ExitStack() as stack:
        d = Asset(stack, raw, "lowres_depth", "png")
        c = Asset(stack, raw, "confidence", "png")
        k = Asset(stack, raw, "lowres_wide_intrinsics", "pincam")
        ref = Asset(stack, raw, "highres_depth", "png")
        for t in sorted(ref.index):
            if t < times[0] or t > times[-1] or not all(t in a.index for a in (k, d, c)):
                continue
            intr = np.fromstring(k.get(t), sep=" ")
            r, center = extrinsics(poses, t)
            lidar = load(d, t).astype(np.float32)
            confidence = load(c, t)
            faro = load(ref, t)
            # Sample reference pixels at the center of the iPad depth pixels.
            h, w = lidar.shape
            rows = ((np.arange(h)+.5)*faro.shape[0]/h).astype(int)
            cols = ((np.arange(w)+.5)*faro.shape[1]/w).astype(int)
            target = faro[np.ix_(rows, cols)].astype(np.float32)
            valid = (target >= 200) & (target <= 5000)
            raw_valid = valid & (confidence == 2) & (lidar >= 200) & (lidar <= 5000)
            surface = project(xyz, r, center, intr) * 1000
            seen = valid & np.isfinite(surface)
            total += int(valid.sum())
            delta = (surface-target)[seen]
            surface_errors.append(delta)
            raw_errors.append((lidar-target)[raw_valid])
            # Independently report the subset closest to a held-out product view.
            offset = int(np.abs(times[::8]-t).min())
            if offset <= 35:
                reserved += int(valid.sum())
                reserved_errors.append(delta)
            samples.append({"timestampMs": t, "holdoutOffsetMs": offset, "valid": int(valid.sum()),
                            "observed": len(delta), "medianAbsMm": round(float(np.median(np.abs(delta))), 2)
                            if len(delta) else None})
    return {"frames": len(samples), "referencePixels": total, "iPad": summary(raw_errors, total),
            "surface": summary(surface_errors, total), "nearHeldOutFrames": len(reserved_errors),
            "surfaceNearHeldOut": summary(reserved_errors, reserved) if reserved else None,
            "protocol": ("FARO depth projected into the original ARKitScenes cameras. "
                         "Axial differences over 0.2–5 m reference depths. Fused points use a 256×192 "
                         "nearest Z-buffer, no hole filling or fitting. Shared poses, selected reference frames. "
                         "Near-held-out means within 35 ms. This is not a tolerance for room dimensions."),
            "perFrame": samples}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("raw", type=Path)
    parser.add_argument("job", type=Path)
    args = parser.parse_args()
    result = evaluate(args.raw, args.job, args.job / "source.zip")
    (args.job / "faro.json").write_text(json.dumps(result, indent=2, allow_nan=False), encoding="utf-8")
    print(json.dumps({k: v for k, v in result.items() if k != "perFrame"}))
