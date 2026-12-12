"""Tiny synthetic RGB-D regressions. No CUDA, network, datasets or ffmpeg required."""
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

import arkitscenes
import pipeline
import quality
import rgbd
import verify_lidar


def fixture():
    # A pinhole camera translated along X looking at a textured plane two metres away.
    return {"format": rgbd.FORMAT, "device": "Lab", "sensor": "LiDAR", "units": "m", "depth": "z-mm",
            "width": 64, "height": 48, "depthWidth": 64, "depthHeight": 48, "fx": 80., "fy": 80.,
            "frames": [{"seconds": i/3, "q": [1., 0, 0, 0], "t": [-.025*i, 0, 0]} for i in range(16)]}


def packet(path, *, hole=False, extra=None, missing=None, bad_depth=False):
    data = fixture()
    with ZipFile(path, "w") as z:
        z.writestr("capture.json", json.dumps(data))
        for index in range(len(data["frames"])):
            held_out = index % 8 == 0
            color = (240, 0, 0) if held_out else (0, 240, 0)
            image = Image.new("RGB", (64, 48), color)
            depth = np.full((48, 64), 1000 if held_out else 2000, np.uint16)
            if hole:
                depth[:] = 0
            if bad_depth:
                depth = depth.astype(np.uint8)
            z.writestr(f"rgb/{index+1:06d}.jpg", arkitscenes.encode(image, "JPEG"))
            if missing != index:
                z.writestr(f"depth/{index+1:06d}.png", arkitscenes.encode(Image.fromarray(depth), "PNG"))
        if extra:
            z.writestr(extra, b"ignore")


class RgbdTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.path = self.folder / "scan.zip"
        self.runner = SimpleNamespace(directory=self.folder, update=Mock(), run=Mock(),
                                      cancelled=threading.Event())

    def test_device_is_metadata_not_authority(self):
        data = fixture()
        for key, value in (("sensor", "RGB"), ("units", "mm"), ("depth", "distance"),
                           ("width", False), ("width", 999999), ("depthWidth", 63),
                           ("device", None), ("fx", float("inf")), ("fx", True), ("fy", 1.),
                           ("format", "video"), ("frames", []), ("frames", [0] * 800)):
            with self.subTest(key=key, value=str(value)[:20]), self.assertRaises(ValueError):
                rgbd.validate_manifest({**data, key: value})

    def test_trajectory_must_be_metric_ordered_and_finite(self):
        for key, value in (("q", [0., 0, 0, 0]), ("q", [True, 0, 0, 0]), ("t", [0, 1]),
                           ("t", [4., 1, 0]), ("seconds", 0), ("seconds", float("nan")),
                           ("seconds", "0.66"), ("seconds", 2**4096)):
            data = fixture()
            data["frames"][2][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                rgbd.validate_manifest(data)
        still = fixture()
        for frame in still["frames"]:
            frame["t"] = [0., 0, 0]
        with self.assertRaises(ValueError):
            rgbd.validate_manifest(still)

    def test_archive_rejects_malformed_missing_nested_or_unlisted_data(self):
        self.path.write_bytes(b"not a zip")
        with self.assertRaises(ValueError):
            rgbd.probe_capture(self.path)
        for args in ({"missing": 6}, {"extra": "../out"}, {"extra": "other/scan.jpg"},
                     {"extra": "highres_depth/000001.png"}):
            packet(self.path, **args)
            with self.assertRaises(ValueError):
                rgbd.probe_capture(self.path)

    def test_no_geometry_when_depth_unusable(self):
        for args in ({"hole": True}, {"bad_depth": True}):
            packet(self.path, **args)
            with self.assertRaises(ValueError):
                rgbd.prepare(self.path, self.runner)
        self.assertFalse((self.folder / "surface.bin").exists())

    def test_held_out_color_and_depth_never_seed_gaussians(self):
        packet(self.path)
        info = rgbd.probe_capture(self.path)
        self.assertEqual((info["tracking"], info["pairs"]), ("lidar", 16))
        model = rgbd.prepare(self.path, self.runner)
        self.assertEqual(model["stats"]["depthViews"], 14)
        self.assertFalse((self.folder / "depth/000001.png").exists())
        self.assertFalse((self.folder / "depth/000009.png").exists())
        self.assertTrue((self.folder / "posed/images/000009.jpg").exists())
        self.assertEqual(model["cameras"][0]["target"], [0., 0., 1.])
        self.assertEqual(quality.frame_cameras(self.folder, model["cameras"])["fx"], 80)
        points, normals, weights = rgbd.measured_surfaces(self.folder)
        np.testing.assert_allclose(points[:, 2], 2.)
        np.testing.assert_allclose(normals[:, 2], -1.)
        np.testing.assert_allclose(weights, 1.)
        np.testing.assert_array_equal(points, np.fromfile(self.folder / "surface.bin", "<f4").reshape(-1, 3))
        with np.load(self.folder / "lidar.npz", allow_pickle=False) as data:
            self.assertLess(data["seed"][:, 3].max(), 5)
            self.assertGreater(data["seed"][:, 4].min(), 235)
        # Camera position, metric coordinate convention and normal direction.
        np.testing.assert_allclose(model["cameras"][4]["position"], [.1, 0, 0])
        # The orbit target now lies on the observed wall, two metres away.
        self.assertEqual(model["cameras"][0]["target"], [0., 0., 2.])

    def test_cancel_stops_before_decoding_or_launching_external_tools(self):
        packet(self.path)
        self.runner.cancelled.set()
        with self.assertRaises(pipeline.Cancelled):
            rgbd.prepare(self.path, self.runner)
        self.runner.run.assert_not_called()

    def test_pixels_from_one_frame_do_not_count_as_overlapping_views(self):
        points = np.zeros((1500, 9), dtype=np.float32)
        points[:, 0] = np.arange(len(points)) * .04
        points[:, 8] = 1.
        close = np.repeat(points, 2, axis=0)
        far = close.copy()
        far[:, 2] += 1.
        with self.assertRaisesRegex(ValueError, "überlappende"):
            rgbd.fuse([close, far], .02, 2000)
        seed, _, _ = rgbd.fuse([close, points.copy(), far], .02, 2000)
        self.assertEqual(len(seed), len(points))
        np.testing.assert_array_equal(seed[:, 2], 0.)

    def test_depth_holes_and_boundaries_do_not_leak_into_surface(self):
        z = np.full((11, 12), 1000, dtype=np.uint16)
        z[3, 3] = 0
        z[:, 7:] = 2000
        valid = rgbd.depth_interior(z)
        self.assertFalse(valid[:, 6:8].any())
        self.assertFalse(valid[3, 2:5].any())
        self.assertTrue(valid[3, 5])
        self.assertTrue(valid[5, 9])

    def test_arkit_rotation_and_reference_projection(self):
        q = arkitscenes.quaternion(np.array([0., np.pi/2, 0.]))
        np.testing.assert_allclose(rgbd.rotation(q) @ [0, 0, 1], [1, 0, 0], atol=1e-8)
        poses = np.array([[0., 0, 0, 0, 0, 0, 0], [.1, 0, 0, 0, -.2, 0, 0]])
        r, center = verify_lidar.extrinsics(poses, 50)
        np.testing.assert_allclose(center, [.1, 0, 0])
        cloud = np.array([[.1, 0, 3], [.1, 0, 2], [.1, 0, -1]], dtype=np.float32)
        z = verify_lidar.project(cloud, r, center, (16, 16, 24, 24, 8, 8))
        self.assertEqual(z[8, 8], 2)
        self.assertEqual(np.isfinite(z).sum(), 1)

    def test_overview_opens_on_room_instead_of_floor(self):
        cams = [{"position": [0., 0, 0], "target": [0., 0, -2.], "up": [0., 1., 0]},
                {"position": [0., 0, 0], "target": [0., 4, -.1], "up": [0., 0, 1.]}]
        self.assertEqual(quality.overview_camera(cams), 1)
