import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import contrast


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


class ContrastTest(unittest.TestCase):
    def test_only_the_final_statement_or_attachment_changes_within_a_pair(self):
        with TemporaryDirectory() as tmp:
            suite = Path(tmp) / "visits"
            contrast.build(suite)
            visits = read(suite / "manifest.json")["cases"]
            self.assertEqual(len(visits), 2 * len(contrast.PAIRS))
            normal = {v["id"] for v in read(contrast.HERE / "manifest.json")["cases"]}
            self.assertTrue(normal.isdisjoint(v["id"] for v in visits))
            for first, second in zip(visits[::2], visits[1::2]):
                with self.subTest(pair=first["pair"]):
                    self.assertEqual(first["pair"], second["pair"])
                    self.assertEqual(first["appointment"], second["appointment"])
                    a, b = [suite / "cases" / v["id"] for v in (first, second)]
                    left, right = [read(root / "expected.json")["items"] for root in (a, b)]
                    self.assertEqual(len(left), 1)
                    self.assertEqual(left.keys(), right.keys())
                    self.assertNotEqual(left, right)
                    inputs = []
                    for root in (a, b):
                        source = root / "input"
                        files = {str(f.relative_to(source)): f.read_bytes()
                                 for f in source.rglob("*") if f.is_file()}
                        self.assertTrue(any(f.startswith("photos/") for f in files))
                        self.assertTrue(all(f == "transcript.json" or f.startswith(("photos/", "extra/"))
                                            for f in files))
                        for name, contents in files.items():
                            if not name.startswith("photos/"):
                                self.assertNotIn(next(iter(left)).encode(), contents)
                        inputs.append(files)
                    self.assertEqual(inputs[0].keys(), inputs[1].keys())
                    changes = [f for f in inputs[0] if inputs[0][f] != inputs[1][f]]
                    self.assertEqual(len(changes), 1)
                    if changes[0] == "transcript.json":
                        segments = [json.loads(data["transcript.json"])["segments"] for data in inputs]
                        self.assertEqual(segments[0][:-1], segments[1][:-1])
                    else:
                        self.assertTrue(changes[0].startswith("extra/"))

    def test_cannot_overwrite_an_existing_suite(self):
        with TemporaryDirectory() as tmp:
            with self.assertRaises(FileExistsError):
                contrast.build(Path(tmp))


if __name__ == "__main__":
    unittest.main()
