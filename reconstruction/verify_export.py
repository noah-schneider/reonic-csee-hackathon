"""Re-render the exported PLY using only scene.json for poses. No training required."""
import argparse
import json
import math
from pathlib import Path
import tempfile

import numpy as np
from PIL import Image
from scipy.spatial.transform import Rotation
import torch

from pipeline import count_splats, sha256
from quality import score_pair
from train import rasterization


def load_export(path: Path):
    count = count_splats(path)
    with path.open("rb") as stream:
        fields = []
        for line in stream:
            if line.startswith(b"property float "):
                fields.append(line.decode("ascii").split()[-1])
            if line.strip() == b"end_header":
                break
        data = np.fromfile(stream, dtype="<f4").reshape(count, len(fields))
    if not np.isfinite(data).all():
        raise ValueError("Non-finite splat parameters")
    values = torch.from_numpy(data).cuda()

    def columns(*names):
        return values[:, [fields.index(name) for name in names]].contiguous()

    def group(name):
        size = sum(key.startswith(name + "_") for key in fields)
        return columns(*(f"{name}_{i}" for i in range(size)))

    dc = group("f_dc").view(count, 1, 3)
    rest = group("f_rest").view(count, 3, -1).transpose(1, 2)
    colors = torch.cat([dc, rest], dim=1)
    degree = math.isqrt(colors.shape[1]) - 1
    if (degree + 1)**2 != colors.shape[1]:
        raise ValueError("Unexpected spherical harmonic coefficient count")
    return dict(means=columns("x", "y", "z"), quats=group("rot"), scales=group("scale").exp(),
                opacities=columns("opacity").flatten().sigmoid(), colors=colors, sh_degree=degree)


def camera_matrix(k):
    return torch.tensor([[[k["fx"], 0, k["cx"]], [0, k["fy"], k["cy"]], [0, 0, 1]]],
                         dtype=torch.float32, device="cuda")


@torch.no_grad()
def render_view(splats, intrinsics, k, cam):
    w, x, y, z = cam["quaternionWxyz"]
    pose = np.eye(4)
    pose[:3, :3] = Rotation.from_quat([x, y, z, w]).as_matrix()
    pose[:3, 3] = cam["translation"]
    rgb, _, _ = rasterization(
        **splats, viewmats=torch.tensor(pose[None], dtype=torch.float32, device="cuda"),
        Ks=intrinsics, width=k["width"], height=k["height"], packed=False,
        near_plane=.01, far_plane=1e4)
    pixels = (rgb[0].clamp(0, 1) * 255).round().byte().cpu().numpy()
    return Image.fromarray(pixels)


@torch.no_grad()
def verify(folder: Path):
    scene = json.loads((folder / "scene.json").read_text(encoding="utf-8"))
    model = folder / "model.ply"
    splats = load_export(model)
    if len(splats["means"]) != scene["metrics"]["splatCount"]:
        raise ValueError("Splat count mismatch")
    evaluation = scene["evaluation"]
    heldout = scene["cameras"][::evaluation["splitEvery"]]
    if not heldout or [cam["name"] for cam in heldout] != evaluation["heldOutImages"]:
        raise ValueError("Invalid held-out camera list")
    k = scene["intrinsics"]
    intrinsics = camera_matrix(k)
    scores = []
    with tempfile.TemporaryDirectory() as temp:
        render = Path(temp) / "render.png"
        for cam in heldout:
            render_view(splats, intrinsics, k, cam).save(render)
            scores.append(score_pair(folder / "posed/images" / cam["name"], render))
    averages = {key: round(float(np.mean([s[key] for s in scores])), 5) for key in ("psnr", "ssim")}
    if (len(scores) != evaluation["renderCount"] or abs(averages["psnr"] - evaluation["psnr"]) > 0.05
            or abs(averages["ssim"] - evaluation["ssim"]) > .001):
        raise ValueError(f"Export disagrees with training-time evaluation: {averages}")
    return {"job": folder.name, "plySha256": sha256(model), "views": len(scores), **averages}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folders", type=Path, nargs="+")
    for folder in parser.parse_args().folders:
        print(json.dumps(verify(folder)), flush=True)
