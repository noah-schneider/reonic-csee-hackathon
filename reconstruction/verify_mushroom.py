"""Evaluate the iPhone room on the second capture and the registered FARO points.

Use the gs-env interpreter. Pass a completed job, the separately converted
short_capture packet, and the folder containing gt_pd.ply and icp_iphone.json.
"""
import argparse
import json
from pathlib import Path
import tempfile
from zipfile import ZipFile

import numpy as np
from scipy.spatial import cKDTree

from quality import score_pair
from rgbd import camera, inspect_capture
from verify_export import camera_matrix, load_export, render_view


def distances(tree, points):
    distance = tree.query(points, workers=4)[0]
    med, p90, p95 = np.percentile(distance * 1000, [50, 90, 95])
    return {"points": len(distance), "medianMm": round(float(med), 2), "p90Mm": round(float(p90), 2),
            "p95Mm": round(float(p95), 2), "within50mm": round(float(np.mean(distance <= .05)), 5)}


def geometry(job, reference):
    with (reference / "gt_pd.ply").open("rb") as stream:
        header = []
        for line in stream:
            if line.strip() == b"end_header":
                break
            header.append(line.decode("ascii").strip())
        else:
            raise ValueError("Invalid FARO PLY")
        properties = [s for s in header if s.startswith("property ")]
        if ("format binary_little_endian 1.0" not in header
                or properties != [f"property double {v}" for v in ("x", "y", "z", "nx", "ny", "nz")]
                + [f"property uchar {v}" for v in ("red", "green", "blue")]):
            raise ValueError("Expected the original MuSHRoom reference point cloud")
        count = int(next(line.split()[-1] for line in header if line.startswith("element vertex ")))
        dtype = [("xyz", "<f8", 3), ("normals", "<f8", 3), ("rgb", "u1", 3)]
        target = np.fromfile(stream, dtype=dtype, count=count)["xyz"].copy()
        if not len(target) or len(target) != count:
            raise ValueError("Incomplete FARO point cloud")
    matrix = json.loads((reference / "icp_iphone.json").read_text(encoding="utf-8"))["gt_transformation"]
    t = np.asarray(matrix, dtype=float)
    scale = np.linalg.det(t[:3, :3])**(1/3)
    raw = np.fromfile(job / "surface.bin", dtype="<f4").reshape(-1, 3)
    if not len(raw) or not np.isfinite(scale) or not .9 < scale < 1.1:
        raise ValueError("Check scale and input data")
    # Use the provided similarity transform only for evaluation. This includes
    # a scale factor. Never transfer the fitted correction to the user model.
    scan = raw @ t[:3, :3].T + t[:3, 3]
    return {"providedScale": float(scale), "scanToFaro": distances(cKDTree(target), scan),
            "faroToScan": distances(cKDTree(scan), target),
            "protocol": "Bidirectional nearest point after supplied similarity alignment. "
                        "Sampling density and occlusion affect the result. Not a tolerance for lengths."}


def second_pass(job, packet):
    scene = json.loads((job / "scene.json").read_text(encoding="utf-8"))
    with ZipFile(packet) as archive, tempfile.TemporaryDirectory() as temp:
        info = inspect_capture(archive)
        if not info["device"].startswith("iPhone · MuSHRoom ") or info["device"] != scene["source"]["device"]:
            raise ValueError("Use the matching MuSHRoom second pass")
        training = {tuple(c["translation"]) for c in scene["cameras"]}
        if any(tuple(f["t"]) in training for f in info["frames"]):
            raise ValueError("Repeated camera in second pass")
        k = {key: info[key] for key in ("width", "height", "fx", "fy")}
        k.update(cx=k["width"]/2, cy=k["height"]/2)
        intrinsics = camera_matrix(k)
        splats = load_export(job / "model.ply")
        scores = []
        actual, expected = Path(temp) / "render.png", Path(temp) / "target.jpg"
        for index, frame in enumerate(info["frames"], 1):
            name = f"{index:06d}.jpg"
            render_view(splats, intrinsics, k, camera(frame, name)).save(actual)
            expected.write_bytes(archive.read("rgb/" + name))
            scores.append({**score_pair(expected, actual), "name": frame.get("sourceFrame", name)})
    means = {key: round(float(np.mean([v[key] for v in scores])), 5) for key in ("psnr", "ssim")}
    return {"views": len(scores), **means, "scores": scores,
            "protocol": "All registered short-capture views, published camera poses. "
                        "No pose optimization or color matching against the model."}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("job", type=Path)
    parser.add_argument("short", type=Path)
    parser.add_argument("reference", type=Path)
    args = parser.parse_args()
    result = {"geometry": geometry(args.job, args.reference),
              "secondPass": second_pass(args.job, args.short)}
    (args.job / "mushroom.json").write_text(json.dumps(result, indent=2, allow_nan=False), encoding="utf-8")
    del result["secondPass"]["scores"]
    print(json.dumps(result))
