"""Stream a local video or a synchronized LiDAR packet through the same HTTP upload API used by the browser."""
import argparse
import http.client
import json
from pathlib import Path
import time
import uuid

from download_samples import LICENSE_NOTE, LICENSE_URL, SAMPLES, sha256


def sample_metadata(video: Path) -> dict:
    """Credit only verified copies of the pinned examples."""
    for sample in SAMPLES:
        if (video.name == sample["file"] and video.stat().st_size == sample["bytes"]
                and sha256(video) == sample["sha256"]):
            return {"sourceUrl": sample["sourceUrl"], "author": sample["author"],
                    "licenseUrl": LICENSE_URL, "licenseNote": LICENSE_NOTE,
                    "sampleName": sample["name"], "description": sample["coverage"]}
    return {}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("video", type=Path)
    parser.add_argument("--port", type=int, default=8090, help="Local reconstruction worker port")
    parser.add_argument("--title", default="")
    parser.add_argument("--type", choices=["interior", "exterior", "mixed"], default="mixed")
    parser.add_argument("--preset", choices=["preview", "quality"], default="quality")
    parser.add_argument("--metadata", type=Path, help="JSON object with sourceUrl/author/licenseUrl/licenseNote")
    parser.add_argument("--track", type=Path, help="Synchronized metric pinhole camera track in JSON")
    parser.add_argument("--wait", action="store_true")
    args = parser.parse_args()
    boundary = "reonic" + uuid.uuid4().hex
    metadata = (args.metadata.read_text(encoding="utf-8-sig") if args.metadata
                else json.dumps(sample_metadata(args.video)))
    if args.track:
        source = json.loads(metadata)
        track = json.loads(args.track.read_text(encoding="utf-8-sig"))
        source["cameraTrack"] = track
        metadata = json.dumps(source, allow_nan=False)
    fields = {"title": args.title, "captureType": args.type, "preset": args.preset, "sourceMetadata": metadata}
    prefix = b""
    for name, value in fields.items():
        prefix += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
    safe_name = args.video.name.replace('"', '_').replace('\r', '').replace('\n', '')
    prefix += f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{safe_name}"\r\nContent-Type: application/octet-stream\r\n\r\n'.encode()
    ending = f"\r\n--{boundary}--\r\n".encode()
    connection = http.client.HTTPConnection("127.0.0.1", args.port, timeout=600)
    connection.putrequest("POST", "/api/v1/reconstructions")
    connection.putheader("Content-Type", f"multipart/form-data; boundary={boundary}")
    connection.putheader("Content-Length", str(len(prefix) + args.video.stat().st_size + len(ending)))
    connection.endheaders()
    connection.send(prefix)
    with args.video.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            connection.send(chunk)
    connection.send(ending)
    response = connection.getresponse()
    job = json.loads(response.read())
    connection.close()
    if response.status != 202:
        raise SystemExit(f"HTTP {response.status}: {job}")
    print(json.dumps(job, ensure_ascii=False), flush=True)
    previous = None
    while args.wait:
        connection = http.client.HTTPConnection("127.0.0.1", args.port, timeout=30)
        connection.request("GET", f"/api/v1/reconstructions/{job['id']}")
        job = json.loads(connection.getresponse().read())
        connection.close()
        report = {key: job.get(key) for key in ("id", "status", "stage", "progress", "message", "metrics")}
        if report != previous:
            print(json.dumps(report, ensure_ascii=False), flush=True)
            previous = report
        if job["status"] in {"complete", "failed", "cancelled"}:
            raise SystemExit(0 if job["status"] == "complete" else 1)
        time.sleep(5)


if __name__ == "__main__":
    main()
