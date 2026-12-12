"""Encode RGB-only frames. Bind optional camera observations to this exact MP4."""
import hashlib
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[1] / "data/walkthrough"
video = ROOT / "haus-27.mp4"
raw = ROOT / "track.json"
track = json.loads(raw.read_text(encoding="utf-8"))
if not all((ROOT / "frames" / f"{n:06}.png").is_file() for n in range(len(track["poses"]))):
    raise SystemExit("Render all frames before encoding.")
subprocess.run(["ffmpeg", "-v", "error", "-y", "-framerate", str(track["fps"]), "-start_number", "0",
                "-i", str(ROOT / "frames/%06d.png"), "-an", "-c:v", "libx264", "-preset", "fast",
                "-crf", "12", "-pix_fmt", "yuv420p", "-g", "24", "-r", "24", "-movflags", "+faststart",
                str(video)], check=True)
with video.open("rb") as stream:
    track.update(videoSha256=hashlib.file_digest(stream, "sha256").hexdigest(), units="m")
(ROOT / "metric.json").write_text(json.dumps(track), encoding="utf-8")
metadata = {
    "sampleName": "Haus 27", "author": "Lokale Blender-Simulation mit Materialien von Poly Haven",
    "sourceUrl": "https://polyhaven.com/a/meadow", "licenseUrl": "https://polyhaven.com/license",
    "description": "Synthetische Testaufnahme mit metrischer Kameraspur. Ein durchgehender Weg von der Fassade durch den Wohnraum in den Technikraum und zurück.",
}
(ROOT / "source.json").write_text(json.dumps(metadata), encoding="utf-8")
print(video, track["videoSha256"])
