# Local reconstruction workspace and checklist visualizer

The default workspace uploads one video to the local reconstruction service, follows actual processing status, and displays its trained Gaussian PLY model. The checklist tab preserves the original JSON visualizer. See [../AGENTS.md](../AGENTS.md#checklist-visualizer-visualizer) for the checklist format and `progress.json`.

```powershell
npm ci
npm run dev -- --host 127.0.0.1 --port 5173 --strictPort
```

Vite proxies `/api/v1/reconstructions` to `http://127.0.0.1:8090`. Start the Python reconstruction service separately. Its health endpoint controls whether uploads are available; existing jobs are read from the service, with no sample data fabricated in the frontend. A direct link such as `http://127.0.0.1:5173/?job=<id>` selects that job.

The 3D viewer requires WebGL 2 and loads Spark/Three.js only when a trained model is available. Use **Umkreisen** to orbit, **Erkunden** with WASD and Q/E to move freely, or the camera slider to revisit recovered capture positions. Mouse drag changes the view; Shift increases movement speed. Reset returns to the initial capture camera. Model/scene downloads remain available if the browser cannot render WebGL.

Uploads accept MP4, MOV, M4V, MKV, WebM, and AVI, up to 2 GB and 3 seconds–30 minutes. Browser video playback depends on its codec support; the server validates and processes the actual input. Reconstruction quality and camera coverage are reported from measured job fields. Ordinary uploads use scene units until a known reference distance is entered. Metric camera tracks can provide scale. Select **Grundriss** or open `?job=<id>&view=plan` for the derived floor plan. Select a room to jump to its 3D camera. Two-point measurements, local saving and annotated SVG export are described in the [reconstruction guide](../reconstruction/README.md).

```powershell
npm run build
npm test
npm run lint
```
