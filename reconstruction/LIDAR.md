# LiDAR room scans

Start the [local worker and viewer](README.md#run-on-windows). Select **Neue Aufnahme** and choose one ZIP file. Use **Vorschau** for a first inspection. Use **Qualität** for the full input, up to 800 views. The ZIP remains local. The viewer plays a derived RGB preview. Only use captures you are entitled to process.

## Capture on a phone or tablet

1. On a LiDAR-equipped iPhone or iPad, enable the developer option **inside Polycam** before recording. Use LiDAR mode. Move slowly, revisit the starting area, keep several views of each wall, and include floor and ceiling. Revisit openings, equipment and both ends of a planned span from different angles.
2. On the same device, choose **Export → Raw Data**. Copy the original ZIP to the workstation. Open it directly in **Neue Aufnahme**. A regular MOV, GLB or textured mesh lacks the required data. See [Polycam's raw export guide](https://learn.poly.cam/hc/en-us/articles/38276871185044-How-to-Extract-Raw-Data-and-What-Is-Included) and [keyframe specification](https://github.com/PolyCam/polyform).
3. Confirm that the viewer reports LiDAR, inspect the route, then choose **Messen**. Pick two visible, solid surfaces. Check both endpoints from another angle. A rejected point remains unset. **Grundriss** shows horizontal projections and provisional rectangular spans. Rooms may include openings, recesses or furniture. Check installation clearances on site before committing an order.
4. Save the measurement locally in that browser or export an SVG. Loading the same model elsewhere starts a separate measurement history.

The Polycam reader matches numeric microsecond filenames in `keyframes/{images,cameras,depth,confidence}`. It prefers matching `corrected_images` and `corrected_cameras`. It uses row-major `t_ij` transforms, JPEG color, PNG depth in mm, and the high confidence value 255. It discards depths outside 0.2–5 m and resamples depth with nearest-neighbor sampling. A normal archive or a ZIP with only a mesh is rejected. Validation covers the documented format and synthetic archives. The research recordings below are separate, processed data releases. A fresh export from a physical Polycam device still needs field testing.

An ARKit app can instead export the normalized format below from [scene depth, intrinsics and camera transforms](https://developer.apple.com/documentation/arkit/displaying-a-point-cloud-using-scene-depth). For a professional scanner, retain registered color and metric geometry in a common coordinate system. For example, [NavVis panorama poses](https://knowledge.navvis.com/v1/docs/panorama-image-poses) describe the pose of each panorama. A NavVis adapter would need to reproject the panoramas into pinhole views and z-buffer the registered cloud for each view. Direct NavVis and E57 import remain outside this build.

## Reproduce the iPhone run

From the repository root in PowerShell, with the local worker running, use the public [MuSHRoom iPhone dataset](https://zenodo.org/records/10230733) by Xuqian Ren, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The reference data are optional. Both downloads go outside the Git checkout.

```powershell
$work = Join-Path $HOME 'ReonicScans'
New-Item -ItemType Directory -Force -Path $work | Out-Null
$tar = Join-Path $work 'coffee_room_iphone.tar.gz'
Invoke-WebRequest 'https://zenodo.org/api/records/10230733/files/coffee_room_iphone.tar.gz/content' -OutFile $tar
if ((Get-FileHash $tar -Algorithm MD5).Hash -ne 'cb467b3ad18d8f2c83dbf97a486d378b') { throw 'Unexpected iPhone archive' }
tar.exe -xzf $tar -C $work
$room = Join-Path $work 'room_datasets/coffee_room'
$py = 'reconstruction/.venv/Scripts/python.exe'
& $py reconstruction/mushroom.py "$room/iphone/long_capture" "$work/coffee.zip"
& $py reconstruction/submit.py "$work/coffee.zip" --title 'Pausenraum · iPhone LiDAR' --type interior --preset quality --metadata reconstruction/samples/mushroom.json --wait
```

`mushroom.py` uses the published registered iPhone camera poses from `transformations_colmap.json`, pairs images with the original depth maps and skips names from `test.txt`. The recording lacks true timestamps. Frame numbers at 5 Hz define the playback timeline. The short capture, Kinect and reference scan stay outside the training job. To evaluate the exported PLY on the second capture and compare both point clouds with the [MuSHRoom FARO reference](https://zenodo.org/records/10222321), replace `JOB_ID` with the returned identifier.

```powershell
$tar = Join-Path $work 'coffee_room_mesh_pd.tar.gz'
Invoke-WebRequest 'https://zenodo.org/api/records/10222321/files/coffee_room_mesh_pd.tar.gz/content' -OutFile $tar
if ((Get-FileHash $tar -Algorithm MD5).Hash -ne 'd051bb90179d53374c1bb0c6ec4b0745') { throw 'Unexpected reference archive' }
tar.exe -xzf $tar -C $work
& $py reconstruction/mushroom.py "$room/iphone/short_capture" "$work/test.zip"
$job = 'reconstruction/data/jobs/JOB_ID'
$gpu = 'reconstruction/tools/gs-env/Scripts/python.exe'
& $gpu reconstruction/verify_export.py $job
& $gpu reconstruction/verify_mushroom.py $job "$work/test.zip" $room
```

## Reproduce the iPad run

Use the [ARKitScenes raw release](https://github.com/apple-aiml-research/ARKitScenes/blob/main/DATA.md) from Apple, Baruch et al. Review the [upstream terms](https://github.com/apple-aiml-research/ARKitScenes/blob/main/LICENSE) before using or distributing any material. Use the official downloader for `raw/Training/42444574` or obtain the named assets from the corresponding official asset directory. Keep original ZIPs or extract them into their named directories.

```powershell
$scan = Join-Path $work '42444574'
New-Item -ItemType Directory -Force -Path $scan | Out-Null
$source = 'https://docs-assets.developer.apple.com/ml-research/datasets/arkitscenes/v1/raw/Training/42444574'
foreach ($name in '42444574.mov','lowres_wide.traj','lowres_wide.zip','lowres_wide_intrinsics.zip','lowres_depth.zip','confidence.zip','highres_depth.zip') {
    $out = Join-Path $scan $name
    if (!(Test-Path -LiteralPath $out)) { Invoke-WebRequest "$source/$name" -OutFile $out }
}
& $py reconstruction/arkitscenes.py $scan "$work/room.zip" --start 2.0 --end 74.4
& $py reconstruction/submit.py "$work/room.zip" --title 'Wohnküche · iPad LiDAR' --type interior --preset quality --metadata reconstruction/samples/arkitscenes.json --wait
$job = 'reconstruction/data/jobs/JOB_ID'
& $py reconstruction/verify_lidar.py $scan $job
& $gpu reconstruction/verify_export.py $job
```

The converter checks MOV frame indices against the provided low-resolution color frames, uses synchronized camera intrinsics and keeps high-confidence iPad depth only. It supports the raw landscape orientation and verifies the image clock. Only the optional verification command reads `highres_depth`. The resulting `faro.json` describes axial depth at overlapping pixels, with explicit coverage. The separate iPhone evaluation measures nearest point distances after the supplied similarity transform. The two metrics have different meanings.

## Normalized RGB-D ZIP

`capture.json` at the root and exactly one pair of `rgb/000001.jpg`, `depth/000001.png`, etc. per frame. Indices start at 1. No nested root or extra members. Store or Deflate compression. The following illustrates a single frame of a longer manifest.

```json
{
  "format": "reonic-rgbd/1", "sensor": "LiDAR", "device": "Field scanner",
  "units": "m", "depth": "z-mm",
  "width": 1280, "height": 960, "depthWidth": 256, "depthHeight": 192,
  "fx": 1105, "fy": 1105,
  "frames": [{"seconds": 0, "q": [1, 0, 0, 0], "t": [0, 0, 0]}]
}
```

- Use 12–800 paired views, starting at zero seconds, strictly increasing over 3–1800 seconds, and a moving camera. File size limit 2 GiB. Keep RGB dimensions at most 1600 per axis and 2 million pixels, depth at most 512 per axis.
- Use rectified RGB JPEG and co-registered 16-bit grayscale PNG with equal aspect ratio. Depth means camera Z in millimetres. Zero marks missing or unreliable depth. Centered principal point and equal focal lengths in RGB pixel units. Match pixel centers after scaling.
- World is right-handed and +Z up. Camera +X right, +Y down, +Z forward. `X_camera = R(q) X_world + t` with unit WXYZ quaternion and translation in metres. Convert source axes and camera-to-world transforms before packaging. The format checks consistency. It cannot authenticate the sensor or prove scale.
- Every eighth selected view stays out of color training, seed fusion and depth supervision. The pose track remains shared. Depth boundaries are masked. The worker requires multi-view voxel support, seeds 3DGS from the measured cloud and adds a masked expected-depth loss to the image loss. Preview uses 7,000 updates and quality uses 36,000.
- The trained Gaussians may move. The metric picker uses the separate fixed `surface.bin` (little-endian float32 XYZ, up to 480,000 points). It checks visibility and local geometric support. It rejects ambiguous, occluded or unsupported points and never estimates a missing LiDAR point from a learned splat. Plan mode can also measure arbitrary positions in the horizontal plane. No generated dimension enters a checklist automatically.

## Portable local viewer

From `visualizer`, after `npm ci`, supply the completed job folder and a **new** file name. The optional third argument replaces the color preview with a smaller MP4 of the same capture. It must not include audio or footage you do not want in the export.

```powershell
npm run build:scan -- "../reconstruction/data/jobs/JOB_ID" "$HOME/ReonicScans/room.html"
```

The page embeds the SPZ, camera poses, plan, measured points, comparison frames and video. It omits the original ZIP and logs. A recipient can see the interior and extract the embedded data. Check rights and privacy first. A WebGL 2 browser with enough GPU memory is required for 3D. A CUDA installation or running worker is unnecessary for viewing. The original demonstration remains available via `npm run build:demo`.
