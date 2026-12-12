"""Tiny offline fixtures for iOS camera conventions, depth, and file pairing."""
from io import BytesIO
import json
from pathlib import Path
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import Mock
from zipfile import ZipFile

import numpy as np
from PIL import Image

from arkitscenes import encode
import mushroom
import polycam
import rgbd


def sample(path, *, prefix="", bad=None):
    k = dict(width=256, height=192, fx=235, fy=235, cx=129, cy=95)
    depth = encode(Image.fromarray(np.full((192, 256), 2000, np.uint16)), "PNG")
    mask = np.full((192, 256), 255, np.uint8)
    mask[:, :80] = 127
    conf = encode(Image.fromarray(mask), "PNG")
    rgb = encode(Image.new("RGB", (256, 192), "green"), "JPEG")
    with ZipFile(path, "w") as archive:
        for i in reversed(range(16)):
            stamp = 1_000_000 + i * 300_000
            camera = np.eye(4)
            camera[0, 3] = i * .025
            if bad == "matrix" and i == 2:
                camera[1, 1] = -1.
            meta = {**k, **{f"t_{a}{b}": camera[a, b] for a in range(3) for b in range(4)}}
            base = "example/keyframes/"
            archive.writestr(base + f"{prefix}cameras/{stamp}.json", json.dumps(meta))
            archive.writestr(base + f"{prefix}images/{stamp}.jpg", rgb)
            if bad != "confidence":
                archive.writestr(base + f"confidence/{stamp}.png", conf)
            if bad != "missing" or i:
                archive.writestr(base + f"depth/{stamp}.png", depth)
        archive.writestr("example/raw.glb", "Ignored")
        if bad == "escape":
            archive.writestr("../keyframes/images/4.jpg", rgb)
        if bad == "second":
            archive.writestr("other/keyframes/images/1234.jpg", rgb)


class PolycamTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.file = self.folder / "scan.zip"

    def test_time_order_camera_axes_and_confidence(self):
        for prefix in ("", "corrected_"):
            sample(self.file, prefix=prefix)
            info = rgbd.probe_capture(self.file)
            self.assertEqual(info["codec"], "polycam-raw")
            self.assertEqual(info["durationSeconds"], 4.5)
            with ZipFile(self.file) as archive:
                manifest, read = polycam.open_polycam(archive)
                frame = manifest["frames"][4]
                cam = rgbd.camera(frame, "x")
                np.testing.assert_allclose(cam["position"], [.1, 0., 0.], atol=1e-10)
                np.testing.assert_allclose(cam["target"], [.1, 1., 0.], atol=1e-10)
                np.testing.assert_allclose(cam["up"], [0., 0., 1.], atol=1e-10)
                image, data, z = read(4)
                self.assertEqual(Image.open(BytesIO(data)).size, image.size)
                self.assertEqual(z[90, 90], 2000)
                self.assertEqual(z[90, 30], 0)
        runner = SimpleNamespace(directory=self.folder, update=Mock(), run=Mock(), cancelled=threading.Event())
        model = rgbd.prepare(self.file, runner)
        self.assertEqual(model["stats"]["depthViews"], 14)
        self.assertFalse((self.folder / "depth/000001.png").exists())
        points = rgbd.measured_surfaces(self.folder)[0]
        np.testing.assert_allclose(points[:, 1], 2., atol=1e-5)
        self.assertFalse((self.folder / "raw.glb").exists())

    def test_no_guessing_or_combining_different_scans(self):
        for bad in ("confidence", "missing", "escape", "second", "matrix"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                sample(self.file, bad=bad)
                rgbd.probe_capture(self.file)

    def test_z_up_camera_pose_round_trip(self):
        for q in ([0., 1., 0., 0.], [1., 0., 0., 0.], [1., 2., 3., -4.]):
            rot = rgbd.rotation(q)
            m = np.eye(4)
            m[:3, :3] = rot
            m[:3, 3] = [-.1, 4., 1.]
            result, t = polycam.world_to_camera(m, y_up=False)
            expected = np.diag([1., -1., -1.]) @ rot.T
            np.testing.assert_allclose(rgbd.rotation(result), expected, atol=1e-10)
            np.testing.assert_allclose(t, -expected @ m[:3, 3], atol=1e-10)

    def test_published_test_images_are_never_packed(self):
        for stem in ["depth", "images"]:
            (self.folder / stem).mkdir()
        frames = []
        for i in range(20):
            name = f"frame_{i:05d}"
            matrix = np.eye(4)
            matrix[0, 3] = i * .025
            frames.append({"file_path": f"images/{name}.jpg", "depth_file_path": f"depth/{name}.png",
                           "transform_matrix": matrix.tolist()})
            if i == 10:
                continue  # Attempting to read this reserved image would fail the test.
            Image.new("RGB", (256, 192)).save(self.folder / frames[-1]["file_path"])
            Image.fromarray(np.full((192, 256), 1500, np.uint16)).save(self.folder / frames[-1]["depth_file_path"])
        model = dict(w=256, h=192, fl_x=230, fl_y=230, cx=128, cy=96, frames=frames)
        (self.folder / "transformations_colmap.json").write_text(json.dumps(model))
        (self.folder / "test.txt").write_text("frame_00010\n")
        mushroom.convert(self.folder, self.file)
        with ZipFile(self.file) as archive:
            saved = rgbd.inspect_capture(archive)["frames"]
            self.assertEqual(len(saved), 19)
            self.assertNotIn("frame_00010", [frame["sourceFrame"] for frame in saved])
