# Haus 27 walkthrough

This synthetic capture follows one continuous camera path from the facade through the living room and equipment room, then back toward the entrance. Reconstruction receives RGB images and an optional metric camera track. The renderer's meshes and room dimensions are not supplied to reconstruction.

## Run the pretrained demo

For a presentation, sign into GitHub with repository access and [download Reonic-Haus27-3DGS.html](https://github.com/noah-schneider/reonic-csee-hackathon/releases/download/3dgs-haus27-v1/Reonic-Haus27-3DGS.html) (about 66 MB). Open the downloaded file in a current desktop browser with WebGL 2 and hardware acceleration. The video, model, floor plan, fonts and viewer are bundled together. The demo runs without a reconstruction service, CUDA, API keys or an internet connection. If your browser restricts local HTML, use the local server below.

To run from source, install Git and Node.js 24 with npm. Run these commands from a new directory.

```sh
git clone --depth 1 --single-branch --branch experimental/video-to-3d https://github.com/noah-schneider/reonic-csee-hackathon.git
cd reonic-csee-hackathon/visualizer
npm ci
npm run demo
```

The development server opens [the viewer](http://127.0.0.1:4173/) on this computer. Stop it with Ctrl+C. If port 4173 is busy, use `npm run demo -- --port 4175`. On Windows, `npm.cmd` also works if PowerShell blocks `npm.ps1`.

Run `npm run build:demo` in `visualizer/` to create **one portable file**, `dist-demo/index.html`. Copy or rename that file freely. The regular `npm run build` still targets the local reconstruction service and excludes the demo assets.

- **Rundgang starten** follows the 289 recorded camera positions. Drag the slider to jump to a view.
- **Grundriss** shows the two inferred rooms. Pick a room to open it in 3D.
- **Messen** in 3D or **Strecke messen** in the plan measures between two points. Saved measurements belong to the browser. Use **SVG exportieren** to take the annotated plan with you.

The [fixture](../../visualizer/fixtures/haus-27/) contains a lossy Spark SPZ v3 export of all 1,545,896 splats and a smaller H.264 video with the same 289 views. Quality scores and the reference comparison describe the original training run. Dimensions are estimates. Uploading new video and training another model require the [full reconstruction service](../README.md).

## Regenerate the synthetic capture

Complete the [reconstruction setup](../README.md) first. Generation also needs Blender on PATH, an NVIDIA GPU supported by Cycles OptiX, and FFmpeg on PATH. The renderer uses AgX, the Blender 4+ Principled BSDF inputs, GPU rendering, and OptiX denoising. `setup.ps1` does not install Blender. The encoding script needs Python 3.11 or newer.

Run these commands from the repository root. Rendering all frames can take substantial time and uses the GPU.

```powershell
reconstruction/.venv/Scripts/python.exe reconstruction/demo/materials.py
blender --background --factory-startup --python-exit-code 1 --python reconstruction/demo/render.py --
reconstruction/.venv/Scripts/python.exe reconstruction/demo/encode.py
```

Outputs are written under the gitignored `reconstruction/data/walkthrough/` directory. The renderer produces 289 PNG frames at 1280 × 720, sampled at 3 Hz, and `track.json`. Encoding produces a roughly 96.3-second `haus-27.mp4` at 24 fps by repeating frames, plus `metric.json` and source credits in `source.json`. Encoding requires every frame. Rerunning the renderer overwrites the selected frames; optional frame indices after `--` render only those frames.

`metric.json` contains synchronized pinhole intrinsics and world-to-camera poses in metres, with +Z up. Its SHA-256 binds it to the generated MP4. Keep that video and track together; this track cannot calibrate another recording.

Start the reconstruction service in a separate terminal.

```powershell
./reconstruction/start.ps1
```

Submit the generated capture to the local worker at `127.0.0.1:8090`.

```powershell
reconstruction/.venv/Scripts/python.exe reconstruction/submit.py reconstruction/data/walkthrough/haus-27.mp4 --track reconstruction/data/walkthrough/metric.json --metadata reconstruction/data/walkthrough/source.json --type mixed --preset quality --title "Haus 27" --wait
```

Use `quality` for the complete track. Its 320-frame limit accommodates all 289 poses; `preview` allows only 150. Quality mode uses up to 1600 px, 30,000 training steps, and 1.8 million splats. The CLI prints the job ID and progress, then exits successfully only when reconstruction completes.

Omitting `--track` exercises ordinary video camera recovery. A monocular recording alone has no known metric scale, and short baselines, blank walls, reflections, occlusions, or disconnected views can leave unreliable geometry. The synthetic track supplies camera motion and scale; surfaces still come from matched image observations and training. Neither the demo nor its inferred floor plan certifies survey accuracy or unseen areas.

The downloader obtains 2K assets from Poly Haven and checks each download against the API's size and MD5. Upstream assets use [CC0](https://polyhaven.com/license). They are [wooden_floor_01](https://polyhaven.com/a/wooden_floor_01), [wood_planks](https://polyhaven.com/a/wood_planks), [beige_wall_002](https://polyhaven.com/a/beige_wall_002), [brick_pavement](https://polyhaven.com/a/brick_pavement), [stone_brick_wall_001](https://polyhaven.com/a/stone_brick_wall_001), [rough_linen](https://polyhaven.com/a/rough_linen), [leafy_grass](https://polyhaven.com/a/leafy_grass), and the [meadow HDRI](https://polyhaven.com/a/meadow).
