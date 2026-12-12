from unittest import TestCase

import numpy as np

from rooms import rectangles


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

    def test_adjacent_rooms_have_different_faces_and_true_camera_indices(self):
        rooms = rectangles(fixture())
        self.assertEqual(len(rooms), 2)
        self.assertEqual(rooms[0]["min"], [0, 0])
        self.assertEqual(rooms[0]["max"], [4, 4])
        self.assertEqual(rooms[1]["min"], [4.2, 0])
        self.assertEqual(rooms[1]["max"], [8, 4])
        self.assertIn(rooms[1]["cameraIndex"], [15,18,21])

    def test_unvisited_bounds_or_missing_wall_are_not_rooms(self):
        plan = fixture()
        plan["cameras"] = plan["cameras"][:3]
        self.assertEqual(len(rectangles(plan)), 1)
        plan["walls"].pop()
        self.assertEqual(rectangles(plan), [])
