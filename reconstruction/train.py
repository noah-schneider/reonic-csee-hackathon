"""Fit 3D Gaussians to a local video or a synchronized RGB-D capture."""
from __future__ import annotations

import argparse
import json
import math
from pathlib import Path
import random
import sys
import time

import numpy as np
from PIL import Image
from scipy.spatial import cKDTree
from scipy.spatial.transform import Rotation
import torch
import torch.nn.functional as F

from quality import frame_cameras

# If a local native extension was built, use it without running a compiler in
# the request handler. A prebuilt gsplat installation works without this file.
native = Path(__file__).parent / "tools" / "native"
if (native / "gsplat_cuda.pyd").is_file():
    sys.path.insert(0, str(native))
    import gsplat_cuda
    sys.modules["gsplat.csrc"] = gsplat_cuda

from gsplat import DefaultStrategy, rasterization
from gsplat.exporter import export_splats


def load_capture(folder):
    cameras = json.loads((folder / "cameras.json").read_text(encoding="utf-8"))["cameras"]
    k = frame_cameras(folder, cameras)
    intrinsics = torch.tensor([[[k["fx"], 0, k["cx"]], [0, k["fy"], k["cy"]], [0, 0, 1]]],
                              dtype=torch.float32, device="cuda")
    poses = np.tile(np.eye(4), (len(cameras), 1, 1))
    images = []
    lidar = (folder / "lidar.npz").is_file()
    depths = {}
    for i, cam in enumerate(cameras):
        w, x, y, z = cam["quaternionWxyz"]
        poses[i, :3, :3] = Rotation.from_quat([x, y, z, w]).as_matrix()
        poses[i, :3, 3] = cam["translation"]
        if i % 8 == 0:
            images.append(None)
            continue
        with Image.open(folder / "posed/images" / cam["name"]) as image:
            if image.size != (k["width"], k["height"]):
                raise ValueError(f"{cam['name']} has a different resolution than the calibrated camera")
            images.append(torch.from_numpy(np.array(image.convert("RGB"))).cuda())
        if lidar:
            with Image.open(folder / "depth" / Path(cam["name"]).with_suffix(".png")) as depth:
                depths[i] = torch.from_numpy(np.array(depth, dtype=np.float32)).cuda() * .001
    if lidar:
        with np.load(folder / "lidar.npz", allow_pickle=False) as data:
            seed = data["seed"]
    else:
        with (folder / "camera-model/points3D.txt").open(encoding="utf-8") as file:
            seed = np.array([line.split(maxsplit=7)[1:7] for line in file
                             if line.strip() and not line.startswith("#")], dtype=np.float32)
    return cameras, images, torch.tensor(poses, dtype=torch.float32, device="cuda"), intrinsics, k, seed, depths


def initialize(seed, degree, extent):
    # Initialize each covariance from the local reconstruction density.
    points = seed[:, :3]
    neighbors = cKDTree(points).query(points, k=4)[0][:, 1:]
    radius = np.sqrt(np.mean(neighbors**2, axis=1)).clip(extent * 1e-5, extent * .05)
    count = len(seed)
    params = {
        "means": (torch.from_numpy(points.copy()), .00016 * extent),
        "scales": (torch.from_numpy(np.log(radius)).float()[:, None].repeat(1, 3), .005),
        "quats": (torch.randn(count, 4), .001),
        "opacities": (torch.full((count,), math.log(.1 / .9)), .05),
        "sh0": (torch.from_numpy((seed[:, 3:6] / 255 - .5) / .2820947918)[:, None], .0025),
        "shN": (torch.zeros(count, (degree+1)**2 - 1, 3), .000125),
    }
    splats = torch.nn.ParameterDict({name: torch.nn.Parameter(tensor.contiguous().cuda())
                                     for name, (tensor, _) in params.items()})
    optimizers = {name: torch.optim.Adam([splats[name]], lr=lr, eps=1e-15, fused=True)
                  for name, (_, lr) in params.items()}
    return splats, optimizers


def appearance_loss(pred, target):
    # Structural similarity is computed over sliding patches on the luminance
    # channel. Full-resolution RGB L1 retains color and high-frequency details.
    x = pred.mean(dim=-1).unsqueeze(0)
    y = target.mean(dim=-1).unsqueeze(0)
    stats = F.avg_pool2d(torch.cat((x, y, x*x, y*y, x*y), dim=1), 7, stride=3)
    u, v, xx, yy, xy = stats.unbind(dim=1)
    ssim = ((2*u*v + .0001) * (2*(xy-u*v) + .0009) /
            ((u*u + v*v + .0001) * (xx + yy - u*u - v*v + .0009)))
    return .8 * F.l1_loss(pred, target) + .2 * (1 - ssim.mean())


def depth_loss(predicted, alpha, target):
    """Match expected camera Z to valid LiDAR pixels. Holes do not supply a target."""
    layers = torch.cat((predicted, alpha), dim=-1).permute(0, 3, 1, 2)
    estimate, opacity = F.interpolate(layers, size=target.shape, mode="bilinear", align_corners=False)[0]
    mask = target > 0
    relative = (estimate-target).abs() / target.clamp_min(.4)
    # A robust tail limits the influence of mirrors and pixels along object edges.
    error = .15 * torch.log1p(relative / .15) + .1 * (1-opacity)
    return torch.where(mask, error, 0.).sum() / mask.sum().clamp_min(1)


def train(folder, steps, limit, output):
    torch.manual_seed(42)
    rng = random.Random(42)
    print("Training with gsplat on", torch.cuda.get_device_name(), flush=True)
    cameras, images, poses, intrinsics, k, seed, depths = load_capture(folder)
    centers = np.array([cam["position"] for cam in cameras])
    radius = np.linalg.norm(centers - centers.mean(axis=0), axis=1).max()
    extent = max(1.1 * radius, .25 * np.median([np.linalg.norm(
        np.subtract(cam["position"], cam["target"])) for cam in cameras]))
    train_ids = [i for i in range(len(cameras)) if images[i] is not None]
    if not train_ids or len(seed) < 10:
        raise ValueError("Insufficient reconstructed points or training views")
    degree = 2 if steps >= 10000 else 1
    splats, optimizers = initialize(seed, degree, float(extent))
    growth_end = min(15000, int(steps * .65))
    strategy = DefaultStrategy(refine_start_iter=400, refine_stop_iter=growth_end,
                               grow_grad2d=.00009 if depths else .0002, reset_every=3000, refine_every=100)
    strategy.check_sanity(splats, optimizers)
    state = strategy.initialize_state(scene_scale=float(extent))
    start_lr = optimizers["means"].param_groups[0]["lr"]

    def render(idx, sh_degree):
        color, opacity, info = rasterization(
            render_mode="RGB+ED" if idx in depths else "RGB",
            means=splats["means"], quats=splats["quats"], scales=splats["scales"].exp(),
            opacities=splats["opacities"].sigmoid(), colors=torch.cat((splats["sh0"], splats["shN"]), dim=1),
            viewmats=poses[idx:idx+1], Ks=intrinsics, width=k["width"], height=k["height"],
            sh_degree=sh_degree, packed=False, near_plane=.01, far_plane=1e4)
        return color, opacity, info

    print(f"{len(train_ids)} training views, {len(cameras)-len(train_ids)} held out, "
          f"{len(seed)} seed points, {k['width']} x {k['height']}", flush=True)
    if depths:
        print(f"LiDAR depth supervision for {len(depths)} training views", flush=True)
    start = time.monotonic()
    for step in range(steps):
        if step % len(train_ids) == 0:
            rng.shuffle(train_ids)
        idx = train_ids[step % len(train_ids)]
        optimizers["means"].param_groups[0]["lr"] = start_lr * .01 ** (step / steps)
        pred, opacity, info = render(idx, min(step // 1000, degree))
        target = images[idx][None].float() / 255
        strategy.step_pre_backward(splats, optimizers, state, step, info)
        loss = appearance_loss(pred[..., :3], target)
        if depths:
            loss = loss + (.18 - .14 * step/steps) * depth_loss(pred[..., 3:4], opacity, depths[idx])
        loss.backward()
        for optimizer in optimizers.values():
            optimizer.step()
            optimizer.zero_grad(set_to_none=True)
        if len(splats["means"]) >= limit * .9:
            strategy.grow_grad2d = float("inf")
        strategy.step_post_backward(splats, optimizers, state, step, info, packed=False)
        if (step + 1) % 100 == 0 or step in (0, steps-1):
            scalar = loss.item()
            if not math.isfinite(scalar):
                raise ValueError("Non-finite training loss")
            print(f"Refine iter {step+1}, {len(splats['means'])} splats. "
                  f"Loss {scalar:.5f}, {time.monotonic()-start:.1f}s", flush=True)

    eval_dir = output / f"eval_{steps}"
    eval_dir.mkdir(exist_ok=True, parents=True)
    with torch.no_grad():
        for idx in range(0, len(cameras), 8):
            pred, _, _ = render(idx, min((steps-1) // 1000, degree))
            pixels = (pred[0].clamp(0, 1) * 255).round().byte().cpu().numpy()
            Image.fromarray(pixels).save(eval_dir / Path(cameras[idx]["name"]).with_suffix(".png"))
        export_splats(**dict(splats), format="ply", save_to=str(output / f"scene_{steps}.ply"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path)
    parser.add_argument("--steps", type=int, required=True)
    parser.add_argument("--limit", type=int, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    train(args.folder, args.steps, args.limit, args.output)
