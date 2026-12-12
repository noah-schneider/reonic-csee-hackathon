"""Optional metric tracking sidecar. Positions alone never supply a surface or a wall."""
from contextlib import closing
import math
from pathlib import Path
import sqlite3

import numpy as np


def trajectory_outliers(cameras):
    """Find short excursions away from both adjacent, mutually consistent camera paths.

    Never bridge a cut, missing frames, or a genuine transition to a different
    part of the building. A contiguous video should have support on both sides.
    """
    if len(cameras) < 14:
        return []
    positions = np.asarray([cam["position"] for cam in cameras])
    sequence = np.array([int(Path(cam["name"]).stem) for cam in cameras])
    steps = np.diff(positions, axis=0)
    speeds = np.linalg.norm(steps, axis=1)
    outliers = set()
    for left in range(3, len(positions) - 5):
        for right in range(left+2, min(left+7, len(positions)-3)):
            if sequence[right+3]-sequence[left-3] != right-left+6:
                continue
            before, after = steps[left-2:left], steps[right:right+2]
            scale = max(float(np.median(speeds[left-2:left])),
                        float(np.median(speeds[right:right+2])), 1e-8)
            if max(np.linalg.norm(before[1]-before[0]), np.linalg.norm(after[1]-after[0])) > scale*.55:
                continue
            if max(speeds[left], speeds[right-1]) < 2.2 * scale:
                continue
            velocity = (positions[right] - positions[left]) / (right - left)
            if (np.linalg.norm(velocity - np.median(before, axis=0)) > scale * .85 or
                    np.linalg.norm(velocity - np.median(after, axis=0)) > scale * .85):
                continue
            for idx in range(left+1, right):
                error = np.linalg.norm(positions[idx] - positions[left] - (idx-left)*velocity)
                if error > 1.15 * scale:
                    outliers.add(idx)
    return sorted(outliers)


def validate_track(track, media, max_frames, digest):
    """Require a hash-bound, synchronised pinhole trajectory in metres, +Z up."""
    if not isinstance(track, dict) or track.get("videoSha256") != digest:
        raise ValueError("Kameraspur und Video haben unterschiedliche Prüfsummen.")
    width, height = media["width"], media["height"]
    if (track.get("width"), track.get("height")) != (width, height) or track.get("units") != "m":
        raise ValueError("Kameraspur muss in Metern vorliegen und zum Bildformat passen.")
    poses, focal, fps = track.get("poses"), track.get("focal"), track.get("fps")
    if (not isinstance(poses, list) or not 12 <= len(poses) <= max_frames
            or type(fps) not in (int, float) or not .1 <= fps <= 30
            or abs(len(poses) - fps * media["durationSeconds"]) > .49
            or type(focal) not in (int, float) or not width*.1 <= focal <= width*10):
        raise ValueError("Anzahl, Bildrate oder Brennweite der Kameraspur ist ungültig.")
    clean = []
    for pose in poses:
        if not isinstance(pose, dict):
            raise ValueError("Ungültige Kameraposition.")
        q, t = pose.get("q"), pose.get("t")
        if (not isinstance(q, list) or len(q) != 4 or not isinstance(t, list) or len(t) != 3
                or not all(type(v) in (float, int) and abs(v) < 1e5 for v in q+t)
                or abs(math.hypot(*q)-1) > 1e-4):
            raise ValueError("Ungültige Kamerarotation oder Verschiebung.")
        clean.append({"q": q, "t": t})
    return {"poses": clean, "fps": fps, "width": width, "height": height,
            "focal": focal, "units": "m", "videoSha256": digest}


def triangulate(runner, colmap: str, database: Path, frames: Path, sparse: Path, track: dict):
    """Resolve COLMAP's database IDs by filename, then triangulate actual matched features."""
    model = sparse.parent / "tracked-poses"
    model.mkdir(exist_ok=True)
    with closing(sqlite3.connect(database)) as db:
        ids = {row[1]: (row[0], row[2]) for row in db.execute("SELECT image_id,name,camera_id FROM images")}
        cameras = db.execute("SELECT camera_id,width,height FROM cameras").fetchall()
    if len(cameras) != 1 or len(ids) != len(track["poses"]):
        raise ValueError("Die Kameraspur passt nicht zu den extrahierten Bildern.")
    camera, width, height = cameras[0]
    f = track["focal"] * width / track["width"]
    (model / "cameras.txt").write_text(f"{camera} PINHOLE {width} {height} {f} {f} {width/2} {height/2}\n",
                                      encoding="ascii")
    with (model / "images.txt").open("w", encoding="ascii") as file:
        for index, pose in enumerate(track["poses"], 1):
            name = f"{index:06d}.jpg"
            image_id, camera_id = ids[name]
            values = " ".join(str(x) for x in pose["q"] + pose["t"])
            file.write(f"{image_id} {values} {camera_id} {name}\n\n")
    (model / "points3D.txt").write_text("", encoding="ascii")
    output = sparse / "tracked"
    output.mkdir(exist_ok=True)
    runner.run([colmap, "point_triangulator", "--database_path", str(database),
                "--image_path", str(frames), "--input_path", str(model), "--output_path", str(output),
                "--Mapper.num_threads", "12", "--Mapper.tri_ignore_two_view_tracks", "0",
                "--Mapper.tri_min_angle", "1.5", "--Mapper.filter_max_reproj_error", "2.5"])
    return output


def verify_track(cameras, track):
    """Check that the triangulator preserved the supplied metric world coordinates."""
    if len(cameras) != len(track["poses"]):
        raise ValueError("Unvollständige Rekonstruktion der Kameraspur.")
    for cam, pose in zip(cameras, track["poses"]):
        if (abs(abs(np.dot(cam["quaternionWxyz"], pose["q"])) - 1) > .0001
                or not np.allclose(cam["translation"], pose["t"], atol=.001, rtol=0)):
            raise ValueError("Die rekonstruierte Kamera weicht von der metrischen Spur ab.")
