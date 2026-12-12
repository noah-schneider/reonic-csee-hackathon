"""Convert one untouched, landscape ARKitScenes raw capture to a portable RGB-D zip.

Use the ARKit trajectory clock, verify full-resolution RGB frame indexing against
the provided synchronized thumbnails, and rectify to a common pinhole camera.
FARO/highres_depth is deliberately never opened here.
"""
from __future__ import annotations

import argparse
from contextlib import ExitStack
from io import BytesIO
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

import numpy as np
from PIL import Image

from rgbd import FORMAT, validate_manifest


class Asset:
    """Read an original Apple asset zip or an already unpacked directory."""

    def __init__(self, stack: ExitStack, root: Path, key: str, suffix: str):
        self.archive = None
        self.folder = root / key
        if self.folder.is_dir():
            names = [p.name for p in self.folder.glob("*." + suffix)]
        else:
            self.archive = stack.enter_context(ZipFile(root / (key + ".zip")))
            names = [n for n in self.archive.namelist() if n.startswith(key + "/") and n.endswith("." + suffix)]
        self.index = {round(float(Path(name).stem.split("_")[-1]) * 1000): name for name in names}
        if not self.index or len(self.index) != len(names):
            raise ValueError(f"Missing or ambiguous timestamps in {key}")

    def get(self, stamp: int) -> bytes:
        name = self.index[stamp]
        return self.archive.read(name) if self.archive else (self.folder / name).read_bytes()


def quaternion(axis_angle):
    angle = float(np.linalg.norm(axis_angle))
    return ([float(np.cos(angle / 2))] + (np.sinc(angle / (2 * np.pi)) * 0.5 * axis_angle).tolist())


def affine(intrinsics, target_focal, size):
    """Output to input in pixel-edge coordinates, for Pillow resampling."""
    w, h, fx, fy, cx, cy = intrinsics
    return (fx / target_focal, 0, (cx - fx / target_focal * w / 2) * size[0] / w,
            0, fy / target_focal, (cy - fy / target_focal * h / 2) * size[1] / h)


def aligned_rgb(movie: Path, dest: Path, indices, total: int, width: int):
    probe = subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
        "stream=width,height,nb_frames", "-of", "json", str(movie)])
    stream = json.loads(probe)["streams"][0]
    if (stream["width"] * 3 != stream["height"] * 4 or int(stream["nb_frames"]) != total):
        raise ValueError("RGB timestamps do not match a 4:3 wide camera stream.")
    # Use frame indices, not rounded frame rates. Apple movie PTS are not uniform.
    # A long left-associated expression exceeds FFmpeg's expression depth limit.
    terms = [f"eq(n\\,{i})" for i in indices]
    while len(terms) > 1:
        terms = ["(" + "+".join(terms[i:i+2]) + ")" for i in range(0, len(terms), 2)]
    select = terms[0]
    subprocess.run(["ffmpeg", "-v", "error", "-nostdin", "-noautorotate", "-i", str(movie),
                    "-map", "0:v:0", "-vf", f"select={select},scale={width}:-2:flags=lanczos",
                    "-fps_mode", "passthrough", "-threads", "4", "-compression_level", "1",
                    str(dest / "%06d.png")], check=True)
    if len(list(dest.glob("*.png"))) != len(indices):
        raise ValueError("Unexpected number of decoded RGB frames.")


def encode(image, fmt, **kwargs):
    out = BytesIO()
    image.save(out, format=fmt, **kwargs)
    return out.getvalue()


def convert(root: Path, output: Path, *, width=1280, start=0., end=None, limit=800):
    if output.exists():
        raise FileExistsError(output)
    if width not in (640, 1024, 1280, 1536) or not 12 <= limit <= 800:
        raise ValueError("Invalid output dimensions or frame limit")
    if not shutil.which("ffmpeg") or not shutil.which("ffprobe"):
        raise ValueError("ffmpeg and ffprobe are required")
    root = root.resolve()
    movie = root / (root.name + ".mov")
    poses = np.loadtxt(root / "lowres_wide.traj", dtype=np.float64, ndmin=2)
    if poses.shape[1] != 7 or not np.isfinite(poses).all() or np.any(np.diff(poses[:, 0]) <= 0):
        raise ValueError("Invalid trajectory")
    timestamps = np.rint(poses[:, 0] * 1000).astype(int)
    elapsed = poses[:, 0] - poses[0, 0]
    output.parent.mkdir(exist_ok=True, parents=True)
    with ExitStack() as stack:
        tmp = Path(stack.enter_context(tempfile.TemporaryDirectory(dir=output.parent)))
        color = Asset(stack, root, "lowres_wide", "png")
        intr = Asset(stack, root, "lowres_wide_intrinsics", "pincam")
        depth = Asset(stack, root, "lowres_depth", "png")
        confidence = Asset(stack, root, "confidence", "png")
        index = {t: i for i, t in enumerate(sorted(color.index))}
        chosen = [i for i, t in enumerate(timestamps) if elapsed[i] >= start
                  and (end is None or elapsed[i] <= end)
                  and all(t in asset.index for asset in (color, intr, depth, confidence))]
        if len(chosen) < 12:
            raise ValueError("Insufficient synchronized RGB-D observations")
        if len(chosen) > limit:
            chosen = [chosen[i] for i in np.rint(np.linspace(0, len(chosen) - 1, limit)).astype(int)]
        ks = np.stack([np.fromstring(intr.get(timestamps[i]), sep=" ") for i in chosen])
        if (ks.shape[1] != 6 or not np.all(ks[:, :2] == (256, 192)) or not np.isfinite(ks).all()
                or not np.all((ks[:, 2:4] > 100) & (ks[:, 2:4] < 500))):
            raise ValueError("Unsupported wide camera calibration")
        # Slight crop so all frames have a common, centered field of view.
        distances = np.minimum(ks[:, 4:], ks[:, :2] - ks[:, 4:]) - 1
        if distances.min() < 60:
            raise ValueError("Principal point outside supported range")
        f = float(np.ceil(np.max(ks[:, 2:4] * ks[:, :2] / (2 * distances))))
        frames = [dict(seconds=float(poses[i, 0]-poses[chosen[0], 0]),
                       q=quaternion(poses[i, 1:4]), t=poses[i, 4:].tolist(), timestampMs=int(timestamps[i]))
                  for i in chosen]
        manifest = {"format": FORMAT, "sensor": "LiDAR", "units": "m", "depth": "z-mm",
                    "device": "iPad Pro · ARKitScenes " + root.name,
                    "width": width, "height": width * 3 // 4, "depthWidth": 256, "depthHeight": 192,
                    "fx": f * width / 256, "fy": f * width / 256, "frames": frames}
        validate_manifest(manifest)
        print(f"Decoding {len(chosen)} synchronized views from {movie.name}", flush=True)
        aligned_rgb(movie, tmp, [index[timestamps[i]] for i in chosen], len(index), width)
        checks = []
        with ZipFile(tmp / "capture.zip", "w") as out:
            out.writestr("capture.json", json.dumps(manifest, allow_nan=False, separators=(",", ":")))
            for n, (frame, k) in enumerate(zip(frames, ks), 1):
                t = frame["timestampMs"]
                rgb_path = tmp / f"{n:06d}.png"
                with Image.open(rgb_path) as image, Image.open(BytesIO(color.get(t))) as ref:
                    original = image.convert("RGB")
                    small = original.resize((256, 192), Image.Resampling.BOX)
                    error = np.abs(np.asarray(small, dtype=float) - np.asarray(ref.convert("RGB"))).mean()
                    if not np.isfinite(error) or error > 12:
                        raise ValueError(f"RGB clock or orientation mismatch at timestamp {t}")
                    checks.append(float(error))
                    rgb = original.transform(original.size, Image.Transform.AFFINE,
                                             affine(k, f, original.size), Image.Resampling.BICUBIC)
                rgb_path.unlink()
                with Image.open(BytesIO(depth.get(t))) as z, Image.open(BytesIO(confidence.get(t))) as conf:
                    z = np.asarray(z)
                    conf = np.asarray(conf)
                    if z.shape != (192, 256) or z.dtype != np.uint16 or z.shape != conf.shape:
                        raise ValueError(f"Invalid depth at {t}")
                    # Invalid, low-confidence and out-of-range pixels stay missing.
                    kept = np.where((conf == 2) & (z >= 200) & (z <= 5000), z, 0).astype(np.uint16)
                measured = Image.fromarray(kept).transform((256, 192), Image.Transform.AFFINE,
                                                            affine(k, f, (256, 192)), Image.Resampling.NEAREST)
                out.writestr(f"rgb/{n:06d}.jpg", encode(rgb, "JPEG", quality=96, subsampling=0))
                out.writestr(f"depth/{n:06d}.png", encode(measured, "PNG", compress_level=2))
                if n % 50 == 0:
                    print(f"Packed {n} of {len(chosen)}", flush=True)
        if np.median(checks) > 4:
            raise ValueError("Synchronized thumbnails disagree with the high-resolution movie")
        (tmp / "capture.zip").rename(output)
        print(f"{output}: {len(chosen)} frames, visual sync MAE {np.mean(checks):.2f}/255, "
              f"max {np.max(checks):.2f}/255")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path, help="Raw ARKitScenes folder named after the video ID")
    parser.add_argument("output", type=Path, help="New .zip file")
    parser.add_argument("--width", type=int, default=1280)
    parser.add_argument("--start", type=float, default=0, help="Seconds after the first pose")
    parser.add_argument("--end", type=float)
    parser.add_argument("--limit", type=int, default=800)
    args = parser.parse_args()
    convert(args.folder, args.output, width=args.width, start=args.start, end=args.end, limit=args.limit)
