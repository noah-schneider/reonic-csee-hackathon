# Video reconstruction test report

Local run on 12 December 2026 using an NVIDIA GeForce RTX 5080, COLMAP 4.2.1, PyTorch 2.11.0+cu128 and gsplat 1.5.3. See [setup and reproduction](README.md) for the upload commands. The viewer links refer to the runs on this computer.

## Haus 27 connected walkthrough

[Open the 3D model](http://127.0.0.1:5173/?job=d0b8164a-1650-4042-bbb6-97364d453ee3) · [Open the floor plan](http://127.0.0.1:5173/?job=d0b8164a-1650-4042-bbb6-97364d453ee3&view=plan) · [Recreate the input](demo/README.md)

A synthetic video follows one continuous path from the exterior through the entrance and living room into the equipment room and back. The 96.33 s MP4 contains 289 distinct 1280 × 720 RGB views. The main run used a synchronized metric pinhole camera track. No mesh, depth image, wall location or room dimensions were given to the reconstruction. The input MP4 SHA-256 is `22e6c9f7d3f310ccd4fa9a2c3f8f34c94cd1a52c2c764b0d69240e00d1907228`.

COLMAP triangulated 94,721 points from 289 registered views with 0.506 px mean reprojection error. Gaussian training used 252 images and 30,000 steps. The complete job took 515 seconds after the source video had been rendered. The 234,977,145-byte PLY has 1,545,896 Gaussians. Independent re-rendering from that export reproduced the means on all 37 withheld images. RGB PSNR was 27.56275 dB (19.0241–32.2923) and luminance SSIM was 0.89620 (0.68015–0.95508). Quality varies across the route.

| Interior space | Reference clear dimensions | Inferred spans | Approximate area |
| --- | ---: | ---: | ---: |
| Living room | 5.50 × 5.00 m | 5.49 × 4.99 m | 27.42 m² |
| Equipment room | 3.40 × 5.00 m | 3.40 × 4.99 m | 16.97 m² |

Areas use the unrounded estimated spans. The two rectangles are hypotheses based on observed wall segments, vertical support, the two sides of the partition and camera coverage. Gaps remain unverified. These results describe one level, with orthogonal walls and known motion. They are not an accuracy guarantee for field footage.

A separate **camera and plan experiment** reused the RGB feature matches with COLMAP's pinhole mapper and no supplied poses. All 289 views registered with 72,739 points and 0.638 px mean reprojection error. The trajectory check removed six jumps. One remaining position was about 39 cm off after similarity alignment. A cabinet initially displaced one room boundary. Checking upper-wall support and camera roll resolved the two rooms on this example. Inferred spans were 5.475 × 4.974 and 3.386 × 4.974 in arbitrary units. Using a single known 5.00 m depth as a reference gives 5.503 and 3.403 m widths. This experiment used the same scene during development. It did not repeat Gaussian training. Ordinary video uploads also estimate radial distortion.

In Chrome, playback, pause, reset and both room links worked. Camera 270 looks into the living room and camera 237 looks through the partition from the equipment room. Two selected points on the entrance posts produced a 1.45 m 3D line, also labeled 1.45 m on the plan. The clear opening is 1.40 m and the post centers are 1.486 m apart. Endpoint choice matters. Clicking through the opening instead produced a much longer line to the back wall and a depth warning. A separate 4.71 m plan segment survived a reload and was then removed. The standalone SVG was parsed as XML and checked for both room labels and areas.

## Separate real captures

| Measurement | [House exterior](http://127.0.0.1:5173/?job=ac2218aa-369f-4276-9916-bb35dbfa6054) | [Bedroom](http://127.0.0.1:5173/?job=6ecf47dd-389c-4cee-8d0b-3b1c4102d4e0) |
| --- | ---: | ---: |
| Input duration | 39.238 s | 6.072 s |
| Frames sampled per second | 3.000 | 7.906 |
| Registered / sampled | 118 / 118 | 48 / 48 |
| Triangulated points | 49,952 | 8,039 |
| Mean reprojection error | 0.582 px | 0.913 px |
| Training / withheld views | 103 / 15 | 42 / 6 |
| Optimization steps | 30,000 | 30,000 |
| Exported Gaussians | 1,540,734 | 154,652 |
| Binary PLY size | 234,192,521 bytes | 23,508,056 bytes |
| Mean RGB PSNR | 32.16828 dB | 38.43205 dB |
| Per-view PSNR range | 29.2546–34.9968 dB | 36.4375–39.6106 dB |
| Mean luminance SSIM | 0.94909 | 0.97698 |
| Per-view SSIM range | 0.931511–0.964997 | 0.969104–0.979868 |
| Saved comparison frame | 000057.jpg | 000025.jpg |

## Inputs and coverage

- [Drone House in the Suburbs](https://www.pexels.com/video/drone-house-in-the-suburbs-17170560/) by Jaxon Matthew Willis covers the front elevation, garage, lawn and roof. The rear elevation and interior are unseen. The facade and roof are recognizable from the recovered viewpoints. Trees and image edges show streaks when orbiting away from the flight path.
- [Tracking Shot of a Bedroom](https://www.pexels.com/video/tracking-shot-of-a-bedroom-3773489/) by Curtis Adams covers a short path through a doorway, with the bed, lamps, window and parts of two walls. The default camera initialization failed. The worker retried with a smaller triangulation angle and allowed forward motion. Sideways movement has greater depth uncertainty in this capture.

Both videos are real 1920 × 1080 recordings from Pexels. See the [Pexels license](https://www.pexels.com/license/) and the [pinned input hashes](download_samples.py). They show **different properties**. These runs test exterior and interior reconstruction separately. Neither of these partial captures had sufficient evidence for a closed room. A real, complete inside/outside walkthrough still needs independent validation.

## How to interpret the checks

For the two real captures, COLMAP used all selected images for pose estimation and initial 3D points. Every eighth registered image, starting at index zero, was then excluded from Gaussian appearance training. The service compared 1588 × 893 renders with the matching undistorted originals. Scores are arithmetic means across views. SSIM uses non-overlapping 8 × 8 luminance windows. Nearby training frames are correlated with the withheld frames.

[verify_export.py](verify_export.py) reloads the actual PLY attributes and the poses from `scene.json`, renders the test views again on CUDA and compares them with the retained originals. All 21 rendered views were scored again. Both exported models reproduced the training-time mean PSNR and SSIM to five decimal places.

The measurements evaluate captured-view appearance. They do not determine dimensions, guarantee hidden geometry or establish survey accuracy. The two real captures have no supplied metric scale. The models are viewable Gaussian splats without a watertight surface mesh.

## Application checks

The worker recovered all three finished jobs on restart. The Vite proxy served byte-identical copies of all models, derived plans, videos, camera manifests, logs and comparison image pairs. Range requests worked for the PLY files.

Chrome rendered both scenes. Checks included switching jobs, orbiting the facade, moving the camera slider to the roof, looking around the bedroom, resetting the view, and comparing frame 25 against the saved image. Matching the black training background and depth ordering in the viewer corrected bright patches on the headboard and pillows. Moving outside the captured angles can still reveal streaks or missing surfaces at the doorway and around foliage.

The numerical scores above describe CUDA renders. Browser rendering can differ slightly because of display resolution, quantization and blending.

## Local artifacts

Run data is kept outside Git. Each directory includes the input copy, recovered cameras, individual scores, source credits, logs, 3D export and a comparison pair selected by frame order.

- Haus 27 — [PLY](data/jobs/d0b8164a-1650-4042-bbb6-97364d453ee3/model.ply) · [scene](data/jobs/d0b8164a-1650-4042-bbb6-97364d453ee3/scene.json) · [floor plan](data/jobs/d0b8164a-1650-4042-bbb6-97364d453ee3/plan.json) · [SVG](data/jobs/d0b8164a-1650-4042-bbb6-97364d453ee3/grundriss.svg)
- Exterior — [PLY](data/jobs/ac2218aa-369f-4276-9916-bb35dbfa6054/model.ply) · [scene](data/jobs/ac2218aa-369f-4276-9916-bb35dbfa6054/scene.json) · [render](data/jobs/ac2218aa-369f-4276-9916-bb35dbfa6054/preview.png) · [reference](data/jobs/ac2218aa-369f-4276-9916-bb35dbfa6054/reference.jpg)
- Interior — [PLY](data/jobs/6ecf47dd-389c-4cee-8d0b-3b1c4102d4e0/model.ply) · [scene](data/jobs/6ecf47dd-389c-4cee-8d0b-3b1c4102d4e0/scene.json) · [render](data/jobs/6ecf47dd-389c-4cee-8d0b-3b1c4102d4e0/preview.png) · [reference](data/jobs/6ecf47dd-389c-4cee-8d0b-3b1c4102d4e0/reference.jpg)

| Export | SHA-256 |
| --- | --- |
| Haus 27 | `959fd73a7429970bf1f4aaf4cc1116dbf4327ecd3bcbdd319602e5269c1341dd` |
| Exterior | `9cfd3984e0c625920126b9f5aa1ea56b0ff31172831b1c4bd954c575257ee401` |
| Interior | `5671d2261e99e82eddf7f5ed04a5265d2496ffe793fc7f860c54890e0e6c6d65` |
