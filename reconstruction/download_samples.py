"""Download and verify the two real videos used by the local reconstruction demo.

Run from any directory: python reconstruction/download_samples.py
The media stays under gitignored data/sources. No third-party Python packages
are needed. The expected byte counts and SHA-256 hashes pin the exact inputs.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import tempfile
from datetime import datetime, timezone
from pathlib import Path
from urllib.request import Request, urlopen


SAMPLES = (
    {
        "id": "exterior",
        "name": "Drone House in the Suburbs",
        "kind": "exterior",
        "author": "Jaxon Matthew Willis",
        "sourceUrl": "https://www.pexels.com/video/drone-house-in-the-suburbs-17170560/",
        "downloadUrl": "https://videos.pexels.com/video-files/17170560/17170560-hd_1920_1080_30fps.mp4",
        "file": "exterior_house.mp4",
        "bytes": 27660826,
        "sha256": "42706d3cd096d6fc74d4d8bc31b916f4aa44c6a2679c697461fb4cfda72f565b",
        "durationSeconds": 39.238333,
        "width": 1920,
        "height": 1080,
        "fps": "30000/1001",
        "coverage": "Drohnenflug über Vorgarten, Fassade und Dach. Rückseite und Innenräume sind nicht zu sehen.",
    },
    {
        "id": "interior",
        "name": "Tracking Shot of a Bedroom",
        "kind": "interior",
        "author": "Curtis Adams",
        "sourceUrl": "https://www.pexels.com/video/tracking-shot-of-a-bedroom-3773489/",
        "downloadUrl": "https://www.pexels.com/download/video/3773489/",
        "file": "interior_bedroom.mp4",
        "bytes": 3872475,
        "sha256": "c7846e0f9f8f05f825f8bf79239370c1844fcec11fb5e85ca5fc895aa3f51a35",
        "durationSeconds": 6.071667,
        "width": 1920,
        "height": 1080,
        "fps": "30000/1001",
        "coverage": "Fahrt durch die Tür zum Bett. Sichtbar sind Nachttische, Fenster und zwei Wände. Der Raum ist nur teilweise erfasst.",
    },
)
LICENSE_URL = "https://www.pexels.com/license/"
LICENSE_NOTE = "Pexels License. Free use and modification allowed. Do not redistribute as unaltered stock or imply endorsement. Author attribution retained."


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def verify(path: Path, sample: dict) -> None:
    if not path.is_file():
        raise RuntimeError(f"Missing sample: {path}")
    if path.stat().st_size != sample["bytes"] or sha256(path) != sample["sha256"]:
        raise RuntimeError(f"Sample verification failed: {path}. Existing files are never overwritten.")


def download(path: Path, sample: dict) -> None:
    if shutil.disk_usage(path.parent).free < sample["bytes"] + 100_000_000:
        raise RuntimeError("Not enough disk space for the sample and a 100 MB reserve.")
    request = Request(sample["downloadUrl"], headers={"User-Agent": "Reonic-local-demo/1.0"})
    temporary = None
    try:
        with urlopen(request, timeout=60) as response:
            mime = response.headers.get_content_type()
            if not (mime.startswith("video/") or mime == "application/octet-stream"):
                raise RuntimeError(f"Download returned {mime}, not a video.")
            length = response.headers.get("Content-Length")
            if length is not None and int(length) != sample["bytes"]:
                raise RuntimeError("The source size changed; refusing an unverified replacement.")
            with tempfile.NamedTemporaryFile(dir=path.parent, suffix=".part", delete=False) as target:
                temporary = Path(target.name)
                count = 0
                while block := response.read(1024 * 1024):
                    count += len(block)
                    if count > sample["bytes"]:
                        raise RuntimeError("Download exceeded the expected size.")
                    target.write(block)
        verify(temporary, sample)
        temporary.rename(path)
        temporary = None
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--only", choices=("exterior", "interior"))
    parser.add_argument("--verify-only", action="store_true", help="Check existing files without network access.")
    parser.add_argument("--output-dir", type=Path, default=Path(__file__).resolve().parent / "data" / "sources")
    args = parser.parse_args()
    args.output_dir.mkdir(parents=True, exist_ok=True)
    records = []
    for sample in SAMPLES:
        if args.only and args.only != sample["id"]:
            continue
        path = args.output_dir / sample["file"]
        if not path.exists() and not args.verify_only:
            print(f"Downloading {sample['file']} ({sample['bytes']:,} bytes)...", flush=True)
            download(path, sample)
        verify(path, sample)
        print(f"Verified {sample['file']} ({sample['bytes']:,} bytes)", flush=True)
        records.append({
            **sample,
            "licenseUrl": LICENSE_URL,
            "licenseNote": LICENSE_NOTE,
            "inputType": "Real filmed MP4 footage; no prebuilt 3D assets or rendered flythroughs.",
            "sceneRelationship": "Independent source scene; the indoor and outdoor videos depict different properties.",
            "inspection": "Contact sheets inspected for camera motion, cuts, blur and visible coverage. Reconstruction quality must be measured separately.",
            "verifiedAt": datetime.now(timezone.utc).isoformat(),
        })
    if not args.only:
        manifest = args.output_dir / "provenance.json"
        manifest.write_text(json.dumps(records, indent=2) + "\n", encoding="utf-8")
        print(f"Provenance: {manifest}")


if __name__ == "__main__":
    main()
