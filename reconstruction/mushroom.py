"""Convert MuSHRoom's iPhone RGB-D data into an input accepted by the worker.

Use the supplied registered poses, so the short capture stays in the same
coordinate system. Never use reference mesh, completed depth or Kinect data.
"""
import argparse
import json
from pathlib import Path
import re
import tempfile
from zipfile import ZipFile

from PIL import Image

from arkitscenes import encode
from polycam import calibrated_packet, rectify, world_to_camera


def convert(capture, output):
    if output.exists():
        raise FileExistsError(output)
    model = json.loads((capture / "transformations_colmap.json").read_text(encoding="utf-8"))
    reserved = capture / "test.txt"
    skip = set(reserved.read_text(encoding="utf-8").split()) if reserved.is_file() else set()
    k = tuple(model[key] for key in ("w", "h", "fl_x", "fl_y", "cx", "cy"))
    pairs = []
    for frame in model["frames"]:
        name = Path(frame["file_path"]).stem
        if not re.fullmatch(r"frame_\d{5}", name) or Path(frame["depth_file_path"]).stem != name:
            raise ValueError("Invalid RGB-D frame pair")
        if name not in skip:
            pairs.append((name, world_to_camera(frame["transform_matrix"], y_up=False)))
    pairs.sort(key=lambda pair: pair[0])
    # Keyframes carry frame numbers, not timestamps. Use five keyframes per
    # second as the playback clock. This is not the recording duration.
    frames = [{"seconds": (int(name[-5:]) - int(pairs[0][0][-5:])) / 5,
               "q": q, "t": t, "sourceFrame": name} for name, (q, t) in pairs]
    info = calibrated_packet([k] * len(frames), frames, "iPhone · MuSHRoom " + capture.parent.name)
    output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        path = Path(tmp) / "rgbd.zip"
        with ZipFile(path, "w") as archive:
            archive.writestr("capture.json", json.dumps(info, allow_nan=False, separators=(",", ":")))
            for n, (name, _) in enumerate(pairs, 1):
                with Image.open(capture / "images" / (name + ".jpg")) as rgb, \
                        Image.open(capture / "depth" / (name + ".png")) as depth:
                    image, z = rectify(k, info, rgb, depth, None)
                archive.writestr(f"rgb/{n:06d}.jpg", encode(image, "JPEG", quality=96, subsampling=0))
                archive.writestr(f"depth/{n:06d}.png", encode(z, "PNG", compress_level=2))
                if n % 50 == 0:
                    print(f"Packed {n} of {len(pairs)}", flush=True)
        path.rename(output)
    print(f"{output}: {len(pairs)} registered RGB-D pairs, {len(skip)} test labels excluded where present")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("capture", type=Path, help="MuSHRoom iPhone long_capture or short_capture directory")
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    convert(args.capture, args.output)
