"""Geometry/file validation tests; the video runs are the integration acceptance test."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock

import numpy as np

from pipeline import count_splats, read_colmap_text, recover_cameras


class ReconstructionGeometryTests(unittest.TestCase):
    def test_mapper_recovers_from_failed_or_degenerate_initialization(self):
        for failed in (True, False):
            with self.subTest(failed=failed), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                sparse = root / "sparse"
                sparse.mkdir()
                runner = Mock()

                def map_frames(args, on_line=None):
                    output = Path(args[args.index("--output_path") + 1])
                    if output == sparse and failed:
                        on_line("No good initial image pair found.")
                        raise RuntimeError("no model")
                    model = output / "0"
                    model.mkdir()
                    # A zero exit code with no triangulated points also needs recovery.
                    n, points = (3, 0) if output == sparse else (48, 7994)
                    (model / "images.bin").write_bytes(n.to_bytes(8, "little"))
                    (model / "points3D.bin").write_bytes(points.to_bytes(8, "little"))

                runner.run.side_effect = map_frames
                result = recover_cameras(runner, "colmap", root / "db", root / "frames", sparse)
                self.assertEqual(result, (root / "sparse-forward/0", 1, True))
                self.assertEqual(runner.run.call_count, 2)
                self.assertIn("--Mapper.init_min_tri_angle", runner.run.call_args.args[0])

    def test_mapper_does_not_retry_unrelated_errors(self):
        runner = Mock()
        runner.run.side_effect = RuntimeError("database unavailable")
        with self.assertRaisesRegex(RuntimeError, "database unavailable"):
            recover_cameras(runner, "colmap", Path("db"), Path("frames"), Path("sparse"))
        self.assertEqual(runner.run.call_count, 1)

    def test_colmap_world_to_camera_is_inverted_and_three_up_is_negative_y(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            # Identity camera looks down +Z in COLMAP. Translation is world->camera.
            # Include an empty observation line: it must not consume the next camera.
            (path / "images.txt").write_text(
                "# Images\n1 1 0 0 0 -2 -3 -4 1 000001.jpg\n\n"
                "2 0.7071067811865476 0 0.7071067811865476 0 0 0 0 1 000002.jpg\n10 20 1\n")
            (path / "points3D.txt").write_text("# Points\n1 0 0 1 255 128 0 1.5 1 0 2 0\n")
            cameras, stats = read_colmap_text(path)
            self.assertEqual(len(cameras), 2)
            np.testing.assert_allclose(cameras[0]["position"], [2, 3, 4])
            np.testing.assert_allclose(cameras[0]["target"], [2, 3, 5])
            np.testing.assert_allclose(cameras[0]["up"], [0, -1, 0])
            np.testing.assert_allclose(cameras[1]["target"], [-1, 0, 0], atol=1e-12)
            self.assertEqual(stats["sparsePoints"], 1)
            self.assertEqual(stats["meanReprojectionError"], 1.5)
            self.assertEqual(stats["meanTrackLength"], 2)

    def test_sparse_point_cloud_cannot_pass_as_completed_gaussian_model(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "sparse.ply"
            path.write_bytes(b"ply\nformat binary_little_endian 1.0\nelement vertex 15000\nproperty float x\nproperty uchar red\nend_header\n")
            with self.assertRaisesRegex(ValueError, "Gauß-Splats"):
                count_splats(path)

    def test_truncated_splat_export_is_rejected(self):
        fields = "x y z f_dc_0 f_dc_1 f_dc_2 opacity scale_0 scale_1 scale_2 rot_0 rot_1 rot_2 rot_3".split()
        header = "ply\nformat binary_little_endian 1.0\nelement vertex 2\n"
        header += "".join(f"property float {name}\n" for name in fields) + "end_header\n"
        data = header.encode("ascii") + bytes(2 * len(fields) * 4)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "model.ply"
            path.write_bytes(data)
            self.assertEqual(count_splats(path), 2)
            path.write_bytes(data[:-1])
            with self.assertRaisesRegex(ValueError, "PLY-Dateigröße"):
                count_splats(path)


if __name__ == "__main__":
    unittest.main()
