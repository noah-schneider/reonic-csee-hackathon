"""Tests for the optional synchronized trajectory. Untracked clips retain relative units."""
from copy import deepcopy
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import Mock

from tracking import trajectory_outliers, triangulate, validate_track, verify_track


class TrackingTests(unittest.TestCase):
    def setUp(self):
        self.media = dict(width=1280, height=720, durationSeconds=4)
        self.track = dict(width=1280, height=720, focal=720, fps=3, units="m", videoSha256="a"*64,
                          poses=[dict(q=[1, 0, 0, 0], t=[.1*i, 0, 0]) for i in range(12)])

    def validate(self, track):
        return validate_track(track, self.media, 320, "a"*64)

    def test_short_off_path_poses_are_excluded_but_a_real_transition_is_not(self):
        cameras = [{"name": f"{i:06d}.jpg", "position": [i, 0, 0]} for i in range(30)]
        self.assertEqual(trajectory_outliers(cameras), [])
        cameras[9]["position"][1] = 15
        cameras[10]["position"][1] = 7
        self.assertEqual(trajectory_outliers(cameras), [9, 10])
        for cam in cameras[9:]:
            cam["position"][1] = 15
        self.assertEqual(trajectory_outliers(cameras), [])

    def test_hash_units_intrinsics_and_timebase(self):
        self.assertEqual(self.validate(self.track), self.track)
        for key, value in [("fps", 4), ("units", "ft"), ("width", 640), ("height", 360),
                           ("focal", -2), ("focal", float("nan")), ("videoSha256", "b"*64)]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.validate({**self.track, key: value})

    def test_bad_poses_and_rescaled_result_are_rejected(self):
        for key, value in [("q", [0, 0, 0, 0]), ("t", [0, 1]), ("t", [0, float("inf"), 0])]:
            test = deepcopy(self.track)
            test["poses"][2][key] = value
            with self.assertRaises(ValueError):
                self.validate(test)
        cameras = [dict(quaternionWxyz=[-1, 0, 0, 0], translation=r["t"]) for r in self.track["poses"]]
        verify_track(cameras, self.track)
        cameras[1]["translation"] = [.15, 0, 0]
        with self.assertRaises(ValueError):
            verify_track(cameras, self.track)

    def test_database_image_order_is_not_frame_order(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "sparse").mkdir()
            db = sqlite3.connect(root / "test.db")
            db.executescript("CREATE TABLE cameras(camera_id,width,height);INSERT INTO cameras VALUES(7,640,360);"
                             "CREATE TABLE images(image_id,name,camera_id);")
            db.executemany("INSERT INTO images VALUES(?,?,7)", [(13-i, f"{i:06}.jpg") for i in range(1,13)])
            db.commit()
            db.close()
            runner = Mock()
            triangulate(runner, "colmap", root / "test.db", root / "frames", root / "sparse", self.track)
            model = root / "tracked-poses"
            self.assertEqual((model / "cameras.txt").read_text().split(), "7 PINHOLE 640 360 360.0 360.0 320.0 180.0".split())
            self.assertTrue((model / "images.txt").read_text().startswith("12 1 0 0 0 0.0 0 0 7 000001.jpg"))
            self.assertEqual((model / "points3D.txt").stat().st_size, 0)
            self.assertIn("point_triangulator", runner.run.call_args.args[0])


if __name__ == "__main__":
    unittest.main()
