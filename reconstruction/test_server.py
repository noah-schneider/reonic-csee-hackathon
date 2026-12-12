"""Local API regressions. All jobs use temporary files and a fake GPU runner."""
import asyncio
from contextlib import ExitStack
import io
import json
from pathlib import Path
import queue
import subprocess
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from fastapi import HTTPException, UploadFile

import server


class FakeRunner:
    def __init__(self, directory, update, cancelled):
        self.directory = directory
        self.update = update
        self.cancelled = cancelled
        self.stopped = False

    def stop(self):
        self.stopped = True


class ServerTests(unittest.TestCase):
    def setUp(self):
        self.stack = ExitStack()
        self.addCleanup(self.stack.close)
        self.directory = Path(self.stack.enter_context(tempfile.TemporaryDirectory()))
        self.jobs = self.directory / "jobs"
        self.jobs.mkdir()
        for name, value in {
            "DATA": self.directory, "JOBS": self.jobs, "STATE": {}, "CANCEL": {},
            "RUNNERS": {}, "UPLOADING": set(), "PENDING": queue.Queue(),
            "STOP": threading.Event(), "LOCK": threading.RLock(), "WORKER_THREAD": None,
        }.items():
            self.stack.enter_context(patch.object(server, name, value))
        self.stack.enter_context(patch.object(server, "Runner", FakeRunner))
        self.stack.enter_context(patch.object(server, "tool_status", return_value={"ffprobe": True, "trainer": True}))
        self.stack.enter_context(patch.object(server.shutil, "disk_usage", return_value=SimpleNamespace(free=10 * 1024**3)))
        self.metadata = {"width": 1920, "height": 1080, "durationSeconds": 6.0, "codec": "h264"}
        self.probe = self.stack.enter_context(patch.object(server, "probe", return_value=self.metadata))
        self.threads = []
        self.releases = []

    def tearDown(self):
        server.STOP.set()
        for release in self.releases:
            release.set()
        for thread in self.threads:
            thread.join(timeout=3)
            self.assertFalse(thread.is_alive(), "Fake worker did not terminate")

    def job(self, identifier="job-one"):
        folder = self.jobs / identifier
        folder.mkdir()
        (folder / "source.mp4").write_bytes(b"video")
        return server.enqueue(folder, identifier, "interior", "preview", {
            "name": "clip.mp4", "storedName": "source.mp4", "bytes": 5,
            "sha256": "0" * 64, **self.metadata,
        })

    def start_worker(self):
        thread = threading.Thread(target=server.worker, daemon=True)
        self.threads.append(thread)
        thread.start()
        return thread

    def drain(self):
        deadline = time.monotonic() + 3
        while server.PENDING.unfinished_tasks and time.monotonic() < deadline:
            time.sleep(0.01)
        self.assertEqual(server.PENDING.unfinished_tasks, 0, "Queue did not drain")

    @staticmethod
    async def upload(file):
        return await server.create_job(file=file, title="Test", captureType="interior",
                                       preset="preview", sourceMetadata="{}")

    def test_lidar_uses_the_same_queue_without_requiring_colmap_or_serving_the_archive(self):
        from test_rgbd import packet
        upload = io.BytesIO()
        packet(upload)
        upload.seek(0)
        with patch.object(server, "tool_status", return_value={"ffmpeg": True, "trainer": True, "colmap": False}):
            job = asyncio.run(self.upload(UploadFile(filename="sample.zip", file=upload)))
        self.probe.assert_not_called()
        self.assertEqual(job["source"]["tracking"], "lidar")
        self.assertEqual(job["source"]["storedName"], "source.zip")
        self.assertNotIn("UNCALIBRATED_SCALE", {w["code"] for w in job["warnings"]})
        folder = self.jobs / job["id"]
        self.assertTrue(server.valid_saved_job(job, folder))
        with self.assertRaises(HTTPException):
            server.artifact(job["id"], "source.zip")
        with self.assertRaises(HTTPException):
            server.artifact(job["id"], "source")
        (folder / "capture.mp4").write_bytes(b"preview")
        (folder / "surface.bin").write_bytes(b"xyz")
        self.assertEqual(Path(server.artifact(job["id"], "source").path), folder / "capture.mp4")
        self.assertEqual(Path(server.artifact(job["id"], "surface.bin").path), folder / "surface.bin")

    def test_polycam_raw_is_accepted_but_a_mesh_only_export_is_rejected(self):
        from zipfile import ZipFile
        from test_polycam import sample
        mesh = io.BytesIO()
        with ZipFile(mesh, "w") as archive:
            archive.writestr("scan.glb", "mesh")
        mesh.seek(0)
        upload = io.BytesIO()
        sample(upload, prefix="corrected_")
        upload.seek(0)
        with patch.object(server, "tool_status", return_value={"ffmpeg": True, "trainer": True}):
            with self.assertRaises(HTTPException) as error:
                asyncio.run(self.upload(UploadFile(filename="mesh.zip", file=mesh)))
            self.assertEqual(error.exception.status_code, 422)
            self.assertFalse(server.STATE)
            job = asyncio.run(self.upload(UploadFile(filename="polycam.zip", file=upload)))
        self.assertEqual(job["source"]["codec"], "polycam-raw")
        self.assertEqual(job["source"]["pairs"], 16)
        self.assertEqual(job["source"]["tracking"], "lidar")
        self.probe.assert_not_called()

    def test_invalid_lidar_packet_never_enters_worker(self):
        with patch.object(server, "tool_status", return_value={"ffmpeg": True, "trainer": True}):
            with self.assertRaises(HTTPException) as error:
                asyncio.run(self.upload(UploadFile(filename="scan.zip", file=io.BytesIO(b"not RGB-D"))))
        self.assertEqual(error.exception.status_code, 422)
        self.assertFalse(server.STATE)
        self.assertFalse(server.UPLOADING)
        self.assertEqual(list(self.jobs.iterdir()), [])

    def test_plain_video_cannot_claim_lidar_measurements(self):
        job = asyncio.run(server.create_job(UploadFile(filename="clip.mp4", file=io.BytesIO(b"video")),
                                             "Demo", "interior", "quality",
                                             '{"tracking":"lidar","sensor":"LiDAR","units":"m"}'))
        self.assertNotIn("tracking", job["source"])
        self.assertIn("UNCALIBRATED_SCALE", {w["code"] for w in job["warnings"]})

    def test_cancelled_queued_retry_runs_exactly_once(self):
        self.job()
        old_token = server.CANCEL["job-one"]
        server.cancel("job-one")
        retried = server.retry("job-one")
        self.assertIsNone(retried["finishedAt"])
        self.assertIsNone(retried["startedAt"])
        self.assertIsNot(old_token, server.CANCEL["job-one"])
        calls = []

        def finish(job, runner):
            calls.append(job["id"])
            runner.update(status="complete", stage="complete", progress=100)

        with patch.object(server, "reconstruct", side_effect=finish):
            self.start_worker()
            self.drain()
        self.assertEqual(calls, ["job-one"])
        self.assertEqual(server.status("job-one")["status"], "complete")

    def test_running_cancel_blocks_retry_and_late_callbacks(self):
        self.job()
        started = threading.Event()
        release = threading.Event()
        self.releases.append(release)
        runners = []

        def delayed_finish(job, runner):
            runners.append(runner)
            started.set()
            release.wait(timeout=3)
            # A subprocess can finish just as the cancel request arrives.
            runner.update(status="complete", progress=100)

        with patch.object(server, "reconstruct", side_effect=delayed_finish):
            thread = self.start_worker()
            self.assertTrue(started.wait(timeout=2))
            self.assertEqual(server.cancel("job-one")["status"], "cancelled")
            self.assertTrue(runners[0].stopped)
            self.assertEqual(server.health()["activeJobs"], 1)
            with self.assertRaises(HTTPException) as raised:
                server.retry("job-one")
            self.assertEqual(raised.exception.status_code, 409)
            release.set()
            self.drain()
            server.STOP.set()
            thread.join(timeout=2)
        self.assertEqual(server.status("job-one")["status"], "cancelled")
        self.assertEqual(server.health()["activeJobs"], 0)
        server.retry("job-one")
        runners[0].update(status="complete", progress=100)
        self.assertEqual(server.status("job-one")["status"], "queued")
        self.assertEqual(server.status("job-one")["progress"], 0)

    def test_invalid_and_duplicate_queue_entries_do_not_run_jobs_twice(self):
        server.PENDING.put("old-format-entry")
        server.PENDING.put(("missing-job", threading.Event()))
        server.PENDING.put(([], threading.Event()))
        self.job()
        server.PENDING.put(("job-one", server.CANCEL["job-one"]))

        def finish(job, runner):
            runner.update(status="complete", progress=100)

        with patch.object(server, "reconstruct", side_effect=finish) as reconstruct:
            self.start_worker()
            self.drain()
        self.assertEqual(reconstruct.call_count, 1)
        self.assertEqual(server.status("job-one")["status"], "complete")

    def test_uploads_reserve_capacity_before_reading_media(self):
        async def scenario():
            release = asyncio.Event()
            started = asyncio.Event()
            reading = 0

            class BlockingUpload(UploadFile):
                async def read(inner, size=-1):
                    nonlocal reading
                    if not getattr(inner, "started", False):
                        inner.started = True
                        reading += 1
                        if reading == 3:
                            started.set()
                        await release.wait()
                    return await super().read(size)

            files = [BlockingUpload(filename="clip.mp4", file=io.BytesIO(b"video")) for _ in range(3)]
            tasks = [asyncio.create_task(self.upload(file)) for file in files]
            try:
                await asyncio.wait_for(started.wait(), timeout=2)
                self.assertEqual(server.health()["activeJobs"], 3)
                rejected = UploadFile(filename="fourth.mp4", file=io.BytesIO(b"video"))
                with self.assertRaises(HTTPException) as raised:
                    await self.upload(rejected)
                self.assertEqual(raised.exception.status_code, 429)
                self.assertTrue(rejected.file.closed)
            finally:
                release.set()
                await asyncio.gather(*tasks)
            self.assertFalse(server.UPLOADING)
            self.assertEqual(len(server.STATE), 3)
            self.assertTrue(all(file.file.closed for file in files))

        asyncio.run(scenario())

    def test_invalid_media_returns_actionable_client_errors_and_cleans_files(self):
        failures = [
            (ValueError("Die Datei enthält keine Videospur."), 422),
            (subprocess.TimeoutExpired("ffprobe", 60), 422),
            (KeyError("width"), 422),
            (TypeError("bad dimensions"), 422),
            (RuntimeError("ffprobe missing"), 503),
        ]
        for failure, expected in failures:
            with self.subTest(failure=type(failure).__name__):
                self.probe.side_effect = failure
                file = UploadFile(filename="clip.mp4", file=io.BytesIO(b"not a video"))
                with self.assertRaises(HTTPException) as raised:
                    asyncio.run(self.upload(file))
                self.assertEqual(raised.exception.status_code, expected)
                self.assertTrue(raised.exception.detail)
                self.assertTrue(file.file.closed)
                self.assertFalse(server.UPLOADING)
                self.assertFalse(server.STATE)
                self.assertEqual(list(self.jobs.iterdir()), [])

    def test_empty_and_malformed_media_metadata_are_rejected(self):
        invalid_metadata = [None, {}, {**self.metadata, "width": 0},
                            {**self.metadata, "durationSeconds": float("nan")}]
        for metadata in invalid_metadata:
            with self.subTest(metadata=metadata):
                self.probe.return_value = metadata
                with self.assertRaises(HTTPException) as raised:
                    asyncio.run(self.upload(UploadFile(filename="clip.mp4", file=io.BytesIO(b"video"))))
                self.assertEqual(raised.exception.status_code, 422)
        self.probe.reset_mock()
        with self.assertRaises(HTTPException) as raised:
            asyncio.run(self.upload(UploadFile(filename="empty.mp4", file=io.BytesIO())))
        self.assertEqual(raised.exception.status_code, 422)
        self.probe.assert_not_called()
        self.assertFalse(server.UPLOADING)
        self.assertEqual(list(self.jobs.iterdir()), [])

    def test_disconnected_upload_releases_slot_and_removes_partial_source(self):
        async def scenario():
            waiting = asyncio.Event()

            class InterruptedUpload(UploadFile):
                async def read(inner, size=-1):
                    if not getattr(inner, "started", False):
                        inner.started = True
                        return b"first chunk"
                    waiting.set()
                    await asyncio.Event().wait()

            file = InterruptedUpload(filename="clip.mp4", file=io.BytesIO())
            task = asyncio.create_task(self.upload(file))
            await asyncio.wait_for(waiting.wait(), timeout=2)
            task.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await task
            self.assertTrue(file.file.closed)

        asyncio.run(scenario())
        self.assertFalse(server.UPLOADING)
        self.assertFalse(server.STATE)
        self.assertEqual(list(self.jobs.iterdir()), [])

    def test_missing_source_cannot_be_retried(self):
        self.job()
        server.cancel("job-one")
        (self.jobs / "job-one" / "source.mp4").unlink()
        with self.assertRaises(HTTPException) as raised:
            server.retry("job-one")
        self.assertEqual(raised.exception.status_code, 422)
        self.assertEqual(server.status("job-one")["status"], "cancelled")

    def test_failed_retry_persistence_does_not_leave_phantom_active_job(self):
        self.job()
        server.cancel("job-one")
        old_token = server.CANCEL["job-one"]
        pending = server.PENDING.qsize()
        with patch.object(server, "persist", side_effect=OSError("disk unavailable")):
            with self.assertRaises(OSError):
                server.retry("job-one")
        self.assertEqual(server.status("job-one")["status"], "cancelled")
        self.assertEqual(server.PENDING.qsize(), pending)
        self.assertIs(server.CANCEL["job-one"], old_token)
        self.assertEqual(server.health()["activeJobs"], 0)

    def test_failed_cancel_persistence_leaves_original_attempt_runnable(self):
        self.job()
        with patch.object(server, "persist", side_effect=OSError("disk unavailable")):
            with self.assertRaises(OSError):
                server.cancel("job-one")
        self.assertEqual(server.status("job-one")["status"], "queued")
        self.assertFalse(server.CANCEL["job-one"].is_set())
        self.assertEqual(server.PENDING.qsize(), 1)

    def test_worker_failure_releases_capacity_even_if_disk_cannot_record_it(self):
        self.job()
        persist = server.persist

        def persist_until_failed(job):
            if job["status"] == "failed":
                raise OSError("disk unavailable")
            persist(job)

        with patch.object(server, "persist", side_effect=persist_until_failed), \
                patch.object(server, "reconstruct", side_effect=ValueError("Invalid media")), \
                self.assertLogs(server.LOG, level="ERROR"):
            thread = self.start_worker()
            self.drain()
        self.assertTrue(thread.is_alive())
        self.assertEqual(server.status("job-one")["status"], "failed")
        self.assertEqual(server.health()["activeJobs"], 0)

    def test_restart_skips_malformed_jobs_and_fails_interrupted_work(self):
        base = self.job()
        malformed = [[], {"status": "queued"}, {**base, "status": []},
                     {**base, "source": {"name": "clip", "storedName": "../outside.mp4"}},
                     {**base, "source": {"name": "clip", "storedName": []}},
                     {**base, "warnings": [None]}, {**base, "metrics": {"psnr": float("nan")}}]
        for index, value in enumerate(malformed):
            folder = self.jobs / f"invalid-{index}"
            folder.mkdir()
            if isinstance(value, dict):
                value["id"] = folder.name
            (folder / "job.json").write_text(json.dumps(value), encoding="utf-8")
        invalid_json = self.jobs / "invalid-json"
        invalid_json.mkdir()
        (invalid_json / "job.json").write_text("{", encoding="utf-8")

        async def scenario():
            async with server.lifespan(server.app):
                self.assertEqual(set(server.STATE), {"job-one"})
                self.assertEqual(server.status("job-one")["status"], "failed")
                self.assertEqual(server.health()["activeJobs"], 0)
                self.assertEqual(server.PENDING.qsize(), 0)
                json.dumps(server.list_jobs(), allow_nan=False)

        with patch.object(server, "reconstruct") as reconstruct:
            asyncio.run(scenario())
            reconstruct.assert_not_called()
        self.assertFalse(server.WORKER_THREAD.is_alive())


if __name__ == "__main__":
    unittest.main()
