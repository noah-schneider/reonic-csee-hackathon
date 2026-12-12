"""Geometry tests for observed floor plans; no network, server, or GPU needed."""
import json
from pathlib import Path
import tempfile
import unittest

import numpy as np

from floorplan import MAX_PLAN_POINTS, build_plan, _level_camera_axis


def write_ply(path, points, normals=None):
    names = ["x", "y", "z"] + (["nx", "ny", "nz"] if normals is not None else [])
    values = np.column_stack([points, normals]) if normals is not None else points
    header = "ply\nformat binary_little_endian 1.0\nelement vertex %d\n" % len(points)
    header += "".join("property float %s\n" % name for name in names) + "end_header\n"
    with path.open("wb") as handle:
        handle.write(header.encode("ascii"))
        handle.write(np.asarray(values, dtype="<f4").tobytes())


def room_points(gap=True, furniture=True):
    rng = np.random.default_rng(42)
    points, normals = [], []
    for axis, offset, length in [(0, 0, 4), (0, 6, 4), (1, 0, 6), (1, 4, 6)]:
        horizontal, height = np.meshgrid(np.linspace(0, length, 210), np.linspace(0, 2.8, 36))
        wall = np.zeros((horizontal.size, 3))
        wall[:, axis] = offset
        wall[:, 1-axis] = horizontal.ravel()
        wall[:, 2] = height.ravel()
        if gap and axis == 1 and offset == 0:
            wall = wall[(wall[:, 0] < 2.3) | (wall[:, 0] > 3.2)]
        normal = np.zeros_like(wall)
        normal[:, axis] = 1
        points.append(wall)
        normals.append(normal)
    x, y = np.meshgrid(np.linspace(0, 6, 100), np.linspace(0, 4, 100))
    floor = np.column_stack([x.ravel(), y.ravel(), np.zeros(x.size)])
    points.append(floor)
    normals.append(np.tile([0., 0., 1.], (len(floor), 1)))
    if furniture:
        x, z = np.meshgrid(np.linspace(1, 5, 180), np.linspace(0, 0.7, 45))
        front = np.column_stack([x.ravel(), np.full(x.size, 2.), z.ravel()])
        points.append(front)
        normals.append(np.tile([0., 1., 0.], (len(front), 1)))
    return np.concatenate(points) + rng.normal(0, 0.004, (sum(map(len, points)), 3)), np.concatenate(normals)


class FloorPlanTests(unittest.TestCase):
    def test_upright_turn_with_downward_pitch_recovers_vertical_axis(self):
        cameras = []
        for angle in np.linspace(0, np.pi / 2, 20):
            x, y = np.cos(angle), np.sin(angle)
            cameras.append({"position": [0, 0, 0], "target": [x, y, -.4], "up": [.4*x, .4*y, 1]})
        np.testing.assert_allclose(_level_camera_axis({"cameras": cameras}), [0, 0, 1], atol=1e-7)
        self.assertIsNone(_level_camera_axis({"cameras": [cameras[0]] * 20}))

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)

    def assert_basis(self, plan):
        basis = np.column_stack([plan["axisX"], plan["axisY"], plan["up"]])
        np.testing.assert_allclose(basis.T @ basis, np.eye(3), atol=1e-8)
        self.assertAlmostEqual(np.linalg.det(basis), 1.)
        json.dumps(plan, allow_nan=False)

    @staticmethod
    def world_walls(plan):
        origin, axis_x, axis_y = map(np.asarray, (plan["origin"], plan["axisX"], plan["axisY"]))
        return [(origin + axis_x*w["a"][0] + axis_y*w["a"][1],
                 origin + axis_x*w["b"][0] + axis_y*w["b"][1]) for w in plan["walls"]]

    def test_metric_rotated_room_keeps_door_gap_and_rejects_low_furniture(self):
        points, normals = room_points()
        azimuth, tilt = np.deg2rad(28), np.deg2rad(17)
        rz = np.array([[np.cos(azimuth), -np.sin(azimuth), 0], [np.sin(azimuth), np.cos(azimuth), 0], [0, 0, 1]])
        rx = np.array([[1, 0, 0], [0, np.cos(tilt), -np.sin(tilt)], [0, np.sin(tilt), np.cos(tilt)]])
        rotation = rz @ rx
        translation = np.array([3., -2., 8.])
        write_ply(self.directory / "model.ply", points @ rotation.T + translation, normals @ rotation.T)
        scene = {"up": rotation[:, 2].tolist(), "metersPerUnit": 1., "scaleSource": "Synthetic surveyed room",
                 "cameras": [{"position": (rotation @ [2., 2., 1.6] + translation).tolist(),
                              "target": (rotation @ [2., 0., 1.6] + translation).tolist()}]}
        plan = build_plan(self.directory, scene)
        self.assert_basis(plan)
        self.assertEqual(plan["metersPerUnit"], 1.)
        self.assertEqual(plan["scaleSource"], scene["scaleSource"])
        walls = [(rotation.T @ (a-translation), rotation.T @ (b-translation)) for a, b in self.world_walls(plan)]
        self.assertGreaterEqual(len(walls), 5)
        self.assertLessEqual(len(walls), 7)
        total_length = sum(np.linalg.norm(a-b) for a, b in walls)
        self.assertGreater(total_length, 17.5)
        self.assertLess(total_length, 20.)
        for a, b in walls:
            # A solid line must never bridge the unobserved doorway.
            if abs(a[1]) < 0.1 and abs(b[1]) < 0.1:
                self.assertFalse(min(a[0], b[0]) < 2.4 and max(a[0], b[0]) > 3.1)
            self.assertFalse(abs(a[1]-2) < 0.1 and abs(b[1]-2) < 0.1, "Low furniture became a wall")
        self.assertLessEqual(len(plan["points"]), MAX_PLAN_POINTS)

    def test_camera_up_is_refined_by_room_surfaces(self):
        points, normals = room_points(furniture=False)
        write_ply(self.directory / "model.ply", points, normals)
        tilted = [0., np.sin(np.deg2rad(12)), np.cos(np.deg2rad(12))]
        plan = build_plan(self.directory, {"cameras": [
            {"position": [2, 2, 1.6], "target": [2, 0, 1.6], "up": tilted},
            {"position": [3, 2, 1.6], "target": [3, 0, 1.6], "up": tilted}]})
        self.assert_basis(plan)
        self.assertGreater(np.dot(plan["up"], [0, 0, 1]), 0.995)
        self.assertIsNone(plan["metersPerUnit"])
        self.assertGreaterEqual(len(plan["walls"]), 5)

    def test_gaussian_covariance_axes_supply_surface_normals(self):
        points, normals = room_points(furniture=False)
        quaternions = np.zeros((len(points), 4))
        quaternions[:, 0] = 1
        y_normal = np.abs(normals[:, 1]) > 0.9
        z_normal = np.abs(normals[:, 2]) > 0.9
        quaternions[y_normal] = [np.sqrt(0.5), 0, 0, np.sqrt(0.5)]
        quaternions[z_normal] = [np.sqrt(0.5), 0, -np.sqrt(0.5), 0]
        names = ["x", "y", "z", "opacity", "scale_0", "scale_1", "scale_2",
                 "rot_0", "rot_1", "rot_2", "rot_3"]
        values = np.column_stack([points, np.full(len(points), 2.),
                                  np.tile([-4., -1., -1.], (len(points), 1)), quaternions])
        header = f"ply\nformat binary_little_endian 1.0\nelement vertex {len(points)}\n"
        header += "".join(f"property float {name}\n" for name in names) + "end_header\n"
        (self.directory / "model.ply").write_bytes(header.encode() + values.astype("<f4").tobytes())
        plan = build_plan(self.directory, {"cameras": [
            {"position": [2, 2, 1.6], "target": [2, 0, 1.6], "up": [0, 0.2, 1]}]})
        self.assert_basis(plan)
        self.assertGreater(np.dot(plan["up"], [0, 0, 1]), 0.995)
        self.assertGreaterEqual(len(plan["walls"]), 5)

    def test_lintel_and_floor_observations_do_not_close_a_doorway(self):
        points, _ = room_points(furniture=False)
        x, z = np.meshgrid(np.linspace(2.3, 3.2, 100), np.linspace(2.15, 2.8, 24))
        lintel = np.column_stack([x.ravel(), np.zeros(x.size), z.ravel()])
        write_ply(self.directory / "model.ply", np.concatenate([points, lintel]))
        plan = build_plan(self.directory, {"up": [0, 0, 1]})
        front = [(a, b) for a, b in self.world_walls(plan) if abs(a[1]) < 0.1 and abs(b[1]) < 0.1]
        self.assertGreaterEqual(len(front), 2)
        for a, b in front:
            self.assertFalse(min(a[0], b[0]) < 2.4 and max(a[0], b[0]) > 3.1)

    def test_tracked_metric_scene_prefers_sparse_geometry_over_gaussian_centres(self):
        points, _ = room_points(furniture=False)
        folder = self.directory / "camera-model"
        folder.mkdir()
        with (folder / "points3D.txt").open("w") as handle:
            for index, point in enumerate(points[::3]):
                handle.write(f"{index} {point[0]} {point[1]} {point[2]} 255 255 255 0.4 1 0 2 0\n")
        unrelated = np.random.default_rng(3).uniform(50, 100, (10_000, 3))
        write_ply(self.directory / "model.ply", unrelated)
        plan = build_plan(self.directory, {"up": [0, 0, 1], "metersPerUnit": 1})
        self.assertGreaterEqual(len(plan["walls"]), 3)
        self.assertLess(np.linalg.norm(plan["origin"]), 10)
        self.assertLess(np.max(np.abs(plan["points"])), 10)

    def test_random_volume_is_not_reported_as_walls(self):
        rng = np.random.default_rng(4)
        points = rng.uniform([0, 0, 0], [6, 4, 3], (35_000, 3))
        write_ply(self.directory / "model.ply", points)
        plan = build_plan(self.directory, {"up": [0, 0, 1]})
        self.assert_basis(plan)
        self.assertEqual(plan["walls"], [])
        self.assertGreater(len(plan["points"]), 100)

    def test_flat_floor_does_not_invent_vertical_walls(self):
        x, y = np.meshgrid(np.linspace(0, 6, 100), np.linspace(0, 4, 100))
        points = np.column_stack([x.ravel(), y.ravel(), np.zeros(x.size)])
        write_ply(self.directory / "model.ply", points)
        plan = build_plan(self.directory, {"up": [0, 0, 1]})
        self.assert_basis(plan)
        self.assertEqual(plan["walls"], [])

    def test_empty_and_malformed_geometry_produce_valid_empty_plan(self):
        (self.directory / "model.ply").write_bytes(b"not a model")
        plan = build_plan(self.directory, {"metersPerUnit": float("nan"), "up": [0, 0, 0], "cameras": [
            {"position": [float("nan"), 0, 0]},
            {"position": [1, 2, 3], "target": [1, 2, 4], "up": [0, 1, 0]}]})
        self.assert_basis(plan)
        self.assertEqual(plan["walls"], [])
        self.assertEqual(plan["points"], [])
        self.assertEqual(plan["cameras"][0]["index"], 1)
        self.assertIsNone(plan["metersPerUnit"])
        self.assertGreaterEqual(len(plan["warnings"]), 4)

    def test_sparse_colmap_fallback_and_camera_world_mapping(self):
        folder = self.directory / "camera-model"
        folder.mkdir()
        points, _ = room_points(furniture=False)
        with (folder / "points3D.txt").open("w") as handle:
            handle.write("# COLMAP points\n")
            for index, point in enumerate(points[::3]):
                handle.write(f"{index} {point[0]} {point[1]} {point[2]} 255 255 255 0.4 1 0 2 0\n")
            handle.write("999999 nan 0 0 255 255 255 0.1\n")
        position = np.array([2., 1., 1.6])
        plan = build_plan(self.directory, {"up": [0, 0, 1], "cameras": [
            {"position": position.tolist(), "target": [2., 0., 1.6]}]})
        self.assert_basis(plan)
        self.assertGreaterEqual(len(plan["walls"]), 3)
        camera = plan["cameras"][0]
        reconstructed = np.asarray(plan["origin"]) + np.asarray(plan["axisX"])*camera["position"][0] + np.asarray(plan["axisY"])*camera["position"][1]
        np.testing.assert_allclose(reconstructed[:2], position[:2], atol=1e-8)
        self.assertAlmostEqual(np.linalg.norm(camera["direction"]), 1.)


if __name__ == "__main__":
    unittest.main()
