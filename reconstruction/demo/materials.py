"""Download CC0 surfaces and daylight for the synthetic walkthrough test fixture."""
import hashlib
import json
from pathlib import Path
from urllib.request import Request, urlopen

OUT = Path(__file__).resolve().parents[1] / "data/walkthrough/materials"
SURFACES = ("wooden_floor_01", "wood_planks", "beige_wall_002", "brick_pavement",
            "stone_brick_wall_001", "rough_linen", "leafy_grass", "meadow")


def fetch(url):
    with urlopen(Request(url, headers={"User-Agent": "Reonic local reconstruction example/1.0"}), timeout=40) as f:
        return f.read()


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for key in SURFACES:
        environment = key == "meadow"
        target = OUT / (key + (".hdr" if environment else ".jpg"))
        if target.is_file():
            continue
        record = json.loads(fetch(f"https://api.polyhaven.com/files/{key}"))
        entry = record["hdri" if environment else "Diffuse"]["2k"]["hdr" if environment else "jpg"]
        data = fetch(entry["url"])
        if len(data) != entry["size"] or hashlib.md5(data).hexdigest() != entry["md5"]:
            raise RuntimeError(f"Download verification failed for {key}")
        target.write_bytes(data)
        print(target.name, len(data), flush=True)


if __name__ == "__main__":
    main()
