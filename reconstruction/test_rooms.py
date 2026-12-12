from pathlib import Path
import tempfile
from unittest import TestCase

import numpy as np

from rooms import infer_rooms, rectangles


def fixture():
    lines = [((x, 0), (x, 4)) for x in (0, 4, 4.2, 8)] + [((0, y), (8, y)) for y in (0, 4)]
    return {"walls": [{"a": a, "b": b} for a, b in lines], "metersPerUnit": 1,
            "cameras": [{"position": [i, 2], "direction": [1., 0.], "index": i*3} for i in range(1,8)]}


class RoomTests(TestCase):
    def test_ceiling_evidence_excludes_cabinet_and_preserves_observed_wall_gaps(self):
        plan = fixture()
        plan["walls"].append({"a": [0, 1], "b": [8, 1]})
        plan["metersPerUnit"] = None
        # A tall cabinet hides the lower part of the actual rear wall.
        plan["walls"][4] = {"a": [0, 0], "b": [1.5, 0]}
        points = []
        for y, top in [(0, 3), (1, 2.2), (4, 3)]:
            points.extend((x, y, z) for x in np.linspace(0, 8, 220) for z in np.linspace(0, top, 24))
        rooms = rectangles(plan, np.array(points))
        self.assertEqual(len(rooms), 2)
        self.assertTrue(all(room["min"][1] == 0 for room in rooms))
        self.assertEqual(plan["walls"][4]["b"], [1.5, 0])

    def test_lidar_ceiling_above_cabinet_cannot_make_it_a_wall(self):
        plan = fixture()
        plan.update(origin=[0, 0, 0], axisX=[1, 0, 0], axisY=[0, 1, 0], up=[0, 0, 1])
        plan["walls"][4] = {"a": [0, 0], "b": [1.5, 0]}
        plan["walls"].append({"a": [0, 1], "b": [8, 1]})
        points, normals = [], []
        for y, top in [(0, 3), (1, 2.2), (4, 3)]:
            for x in np.linspace(0, 8, 220):
                for z in np.linspace(0, top, 24):
                    points.append([x, y, z])
                    normals.append([0, 1, 0])
                # The ceiling is horizontal, including right over a cabinet.
                for dy in (-.03, 0, .03):
                    points.append([x, y+dy, 3])
                    normals.append([0, 0, 1])
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            np.savez(path / "lidar.npz", seed=points, normals=normals, weights=np.ones(len(points)))
            result = infer_rooms(path, plan)
        self.assertEqual(len(result), 2)
        self.assertTrue(all(room["min"][1] == 0 for room in result))
        self.assertEqual(plan["walls"][4]["b"], [1.5, 0])

    def test_adjacent_rooms_have_different_faces_and_true_camera_indices(self):
        rooms = rectangles(fixture())
        self.assertEqual(len(rooms), 2)
        self.assertEqual(rooms[0]["min"], [0, 0])
        self.assertEqual(rooms[0]["max"], [4, 4])
        self.assertEqual(rooms[1]["min"], [4.2, 0])
        self.assertEqual(rooms[1]["max"], [8, 4])
        self.assertIn(rooms[1]["cameraIndex"], [15,18,21])

    def test_room_opens_a_level_camera_when_available(self):
        plan = fixture()
        for cam in plan["cameras"]:
            cam["vertical"] = .83
        plan["cameras"][1]["vertical"] = -.06
        plan["cameras"][1]["direction"] = [1., 0.]
        plan["cameras"][1]["position"] = [1.5, 2]
        self.assertEqual(rectangles(plan)[0]["cameraIndex"], 6)

    def test_unvisited_bounds_or_missing_wall_are_not_rooms(self):
        plan = fixture()
        plan["cameras"] = plan["cameras"][:3]
        self.assertEqual(len(rectangles(plan)), 1)
        plan["walls"].pop()
        self.assertEqual(rectangles(plan), [])
