# Haus 27 walkthrough

This synthetic capture follows one continuous camera path from the facade through the living room and equipment room, then back toward the entrance. Reconstruction receives RGB images and an optional metric camera track. The renderer's meshes and room dimensions are not supplied to reconstruction.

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
