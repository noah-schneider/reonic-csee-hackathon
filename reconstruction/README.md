# Video and LiDAR reconstruction

Local video → sampled images → COLMAP camera recovery → CUDA training with gsplat → interactive Spark viewer. The existing checklist application remains available in the second tab.

For a measured indoor walkthrough, see **[LiDAR capture, training, evaluation and offline export](LIDAR.md)**. The same worker accepts Polycam Raw and normalized RGB-D ZIPs. The additional route uses measured depth and a supplied camera track. The ordinary video route below remains available.

## Run on Windows

The tested host has an RTX 5080 with 16 GB VRAM, Python 3.13 for the service and Python 3.11 for training. Use 64-bit Windows, an NVIDIA GPU with a current driver, FFmpeg and ffprobe on PATH, Node 24, Python 3.11–3.13, and either uv or the Python 3.11 launcher. Install Visual Studio C++ Build Tools with the Windows SDK for the initial native build. Allocate space for the CUDA build, PyTorch, videos, intermediate images and exported models. The Spring backend and Docker services run independently.

```powershell
# From the repository root, once:
./reconstruction/setup.ps1

# Terminal 1:
./reconstruction/start.ps1

# Terminal 2:
cd visualizer
npm ci
npm run dev -- --host 127.0.0.1 --port 5173 --strictPort
```

Open http://127.0.0.1:5173/. The Vite proxy forwards reconstruction requests to the loopback-only worker at port 8090. The worker API documentation is at http://127.0.0.1:8090/docs.

The setup script installs the COLMAP CUDA distribution and creates a separate training environment. It builds gsplat for the detected GPU using pinned NVIDIA CUDA 12.8 and Microsoft C++ compiler packages. The first run downloads several GB if PyTorch is not already available. To reuse an existing Python 3.11 environment with PyTorch 2.11.0+cu128, pass its python.exe path with the -TorchPython option on first setup. Run tools/gs-env/Scripts/python.exe build_cuda.py --force from this directory after changing the GPU architecture.

`RECONSTRUCTION_DATA` changes the data directory. `RECONSTRUCTION_FFMPEG`, `RECONSTRUCTION_FFPROBE`, and `RECONSTRUCTION_COLMAP` can specify executable paths. Set `RECONSTRUCTION_GSPLAT_PYTHON` to supply a compatible Python environment with native gsplat support. No OpenAI key or cloud GPU subscription is needed for reconstruction.

## Connected walkthrough and measurements

The [Haus 27 demo](demo/README.md) provides one synthetic RGB video with a synchronized metric camera track. It connects the exterior, entrance, living room and equipment room. The reconstruction receives no building mesh, depth maps or room dimensions. Open its [3D viewer](http://127.0.0.1:5173/?job=d0b8164a-1650-4042-bbb6-97364d453ee3) or [floor plan](http://127.0.0.1:5173/?job=d0b8164a-1650-4042-bbb6-97364d453ee3&view=plan) on this machine.

1. For a new capture choose **Innen & außen** and upload an uncut walkthrough. For a registered camera track use the CLI described in the demo. Without a track the worker estimates poses from features and filters short, isolated excursions from a continuous trajectory.
2. Select **Rundgang starten** to follow the registered cameras. Pause or use the slider to inspect a particular view.
3. **Grundriss** opens a horizontal projection of reconstructed points and supported wall segments. The worker estimates a dominant level and orthogonal wall directions. It proposes rectangular rooms only where complementary wall evidence and interior camera coverage support them. The estimates can span openings. Clutter, non-rectangular rooms, partial views and multiple floors can produce missing or incorrect boundaries. Select a room or a camera to see the corresponding 3D view.
4. Use **Messen** in 3D for spatial distances or **Strecke messen** on the plan for horizontal distances. Select two points. A detected edge can also be selected directly in exploration mode. In 3D the picker estimates depth from visible Gaussian opacity and verifies neighboring pixels. Check endpoints from another angle, especially around openings. A spatial length can exceed the projected line on the plan.
5. For ordinary video select a long known distance and enter its measured length in metres under **Mit Referenz kalibrieren**. Use a horizontal reference in the plan. Until then distances are in scene units (SE). A supplied metric camera track sets the initial scale. Calibration and saved measurements are local to the job and browser. **SVG exportieren** downloads the plan with dimensions and the current selection.

## Try the two real recordings

See the [measured results and coverage limits](RESULTS.md). To repeat the run, download and verify the source videos, then submit them to the running worker. The direct links, SHA-256 digests and authors are in [download_samples.py](download_samples.py). The drone and bedroom clips show different homes. They generate independent models. The command-line client includes the source credits automatically for matching files.

```powershell
python reconstruction/download_samples.py
python reconstruction/submit.py reconstruction/data/sources/exterior_house.mp4 --type exterior --title "Haus · Fassade und Dach"
python reconstruction/submit.py reconstruction/data/sources/interior_bedroom.mp4 --type interior --title "Innenraum · Schlafzimmer"
```

## What is computed

1. Validate/decode the uploaded video and record its SHA-256, dimensions and duration.
2. Extract evenly sampled overlapping frames, preserving the aspect ratio.
3. Extract and match visual features, estimate camera poses and a sparse scene, then undistort images. If standard initialization yields no usable camera group, retry with a smaller triangulation angle and allow forward motion. A warning identifies that case. If camera recovery produces several disconnected models, use the largest and report the missing coverage.
4. Optimize Gaussian position, shape, opacity, and spherical harmonic coefficients on the local GPU. After camera recovery and sparse initialization, every eighth registered view is withheld from appearance training.
5. Export the trained Gaussian PLY, recovered cameras, capture provenance, measured quality and logs. Derive a separate `plan.json` in the same scene coordinates with projected observations, wall candidates, room estimates, camera references and scale provenance. A sparse point cloud cannot satisfy the completion check.

Quality mode uses up to 320 frames at 1600 px, 30,000 training steps and 1.8 million splats. Preview mode uses up to 150 frames at 960 px, 7,000 steps and 600,000 splats. Training time depends on scene complexity and GPU. One GPU job runs at a time; up to three jobs may be queued/running. State is persisted under `reconstruction/data/jobs/`; interrupted jobs can be retried, reusing completed camera recovery.

The viewer supports orbit and first-person navigation, a slider along the recovered cameras, reset, the input video, and PLY/scene/log downloads. The original/render comparison uses the middle withheld camera in capture order. The scene file records per-view RGB PSNR and luma SSIM (8×8 windows), the averaged scores, intrinsics, and camera poses. Nearby training frames and shared camera recovery make this a test of appearance along the recorded path. It cannot certify geometry or unseen viewpoints.

## Capture for a useful building model

- Move the camera through space slowly. A tripod pan does not provide the parallax needed for reliable geometry.
- Keep adjacent views overlapping. Film exterior walls and roof surfaces from several angles where access permits.
- For an interior, walk around rooms and revisit surfaces from different positions. Keep focus/exposure stable; avoid motion blur and people moving through the shot.
- For one connected inside/outside model, record a continuous overlapping path through a doorway. Independent clips of unrelated buildings do not establish a shared coordinate frame.
- Mirrors, windows, blank walls, moving foliage, and surfaces never seen by the camera can remain incomplete or unstable.

A calibrated distance sets a global scale. It cannot correct local drift, occlusion or faulty depth. Verify dimensions on site before installation or design work. Appearance scores cannot establish geometric accuracy or complete coverage.

## API and command line

`POST /api/v1/reconstructions` accepts multipart `file`, `title`, `captureType` (`interior|exterior|mixed`), `preset` (`preview|quality`), and optional `sourceMetadata` JSON with source, author, license and an optional `cameraTrack` object. Files must be 3 seconds–30 minutes, at most 2 GB. Supported inputs include MP4, MOV, M4V, MKV, WebM, AVI and [LiDAR ZIP](LIDAR.md).

The list/status endpoints expose real stage, nullable progress, metrics, warnings, artifacts, and an initial camera. `POST /{id}/cancel` stops the process tree; `POST /{id}/retry` retries a stopped/failed job. Files are served from an explicit artifact allowlist. Failed training never becomes a successful model.

```powershell
reconstruction/.venv/Scripts/python reconstruction/submit.py path/to/video.mp4 --type interior --preset quality --title 'Innenaufnahme' --wait
reconstruction/.venv/Scripts/python -m unittest discover -s reconstruction -p 'test_*.py'
```

To check a completed download against the retained run data, run the following command at the repository root with the actual job ID. It loads the binary PLY, renders every withheld view from `scene.json` on CUDA, and scores the renders against the undistorted originals. It exits with an error on discrepancies above 0.05 dB PSNR or 0.001 SSIM.

```powershell
reconstruction/tools/gs-env/Scripts/python reconstruction/verify_export.py reconstruction/data/jobs/<job-id>
```

The track format uses `videoSha256`, `width`, `height`, `units` set to `m`, `focal` in pixels, `fps` and a synchronized array of `poses`. Each pose has a unit quaternion `q` in WXYZ order and translation `t` in metres, mapping world points into pinhole camera coordinates (+Z forward, +Y down). The world has +Z up. See [tracking.py](tracking.py) for validation and [demo/encode.py](demo/encode.py) for an example.

Source media, tools and generated models are gitignored. Each run has its own ID. The viewer can open a specific result via `http://127.0.0.1:5173/?job=<job-id>`.

## Upstream projects

- [COLMAP](https://colmap.github.io/) — camera recovery and image undistortion.
- [gsplat](https://github.com/nerfstudio-project/gsplat) — differentiable CUDA rendering, Gaussian optimization and export.
- [Spark](https://sparkjs.dev/) — browser Gaussian rendering.

These are separate tools with their own licenses. The downloadable Windows tools are pinned by the installation script. Video rights are independent of software licenses.
