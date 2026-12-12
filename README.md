# Reonic Site Visit Copilot

Challenge materials for the Reonic track of the 2026 CSEE × OpenAI Hackathon. Build a copilot that fills an installer's checklist from site visit photos and a transcript, shows the evidence for each answer, and flags gaps and conflicts.

## Video reconstruction

**Try Haus 27** — [Download the standalone 3D walkthrough](https://github.com/noah-schneider/reonic-csee-hackathon/releases/download/3dgs-haus27-v1/Reonic-Haus27-3DGS.html) and open the HTML file in a browser with WebGL 2. To build it yourself, use Node.js 24 and run `npm ci` followed by `npm run demo` in `visualizer/` on this branch. See [running and packaging the demo](reconstruction/demo/README.md#run-the-pretrained-demo) for the offline build and controls.

The [local video-to-3D workflow](reconstruction/README.md) reconstructs visible exterior and interior surfaces from moving video using COLMAP and 3D Gaussian Splatting. Open the reconstruction tab in the visualizer to upload a capture, inspect the recovered views and compare rendered details to held-out camera images. Use the checklist tab for the existing checklist demo.

The [connected walkthrough demo](reconstruction/demo/README.md) includes an automatically derived floor plan, room areas and two-point measurements in the plan and 3D model. Ordinary uploads need a known length to obtain metric scale.

The [reconstruction test report](reconstruction/RESULTS.md) records the source footage, per-scene results and limitations.

## Backend & evaluation

The Java 21 / Spring Boot 3.5 backend lives in [backend/](backend/) (see [backend/README.md](backend/README.md) for server setup, API endpoints, and all evaluation options).

Docker Compose is the preferred way to run evaluations. It uses PostgreSQL, a Redis stage cache, temporary local file storage, and keys from `.env`. The held-out photos and transcripts stay outside the container.

```sh
cd backend
docker compose --profile eval run --rm --build eval \
  --cases=case-01,case-05 --label=docker-smoke
```

Omit `--cases=...` to evaluate all 30 visits in `test-suite/cases/`.

## What to read

1. **Start here.** The one-pager covers the task and minimum deliverable. [Challenge one-pager](docs/site-visit-copilot-one-pager.pdf)
2. **Before building.** Sections 5–7 cover the checklist, expected output, and goals. Sections 9–10 cover judging, the demo, and submission. [Detailed challenge context](docs/site-visit-copilot-context.md)
3. **For the demo and schedule.** Slides 7–10 cover the challenge, demo flow, and weekend schedule. [Reonic kickoff deck](docs/reonic-kickoff-deck.pdf#page=7)

## While building

Use the supplied TypeScript definitions when working with checklist fields and conditional rules. [Checklist types](docs/reference/checklist.types.ts)

## Datasets

| Files | Contents |
| --- | --- |
| [Photos](datasets/photos/) | 48 AI-generated site visit images |
| [Transcripts](datasets/transcripts/) | 3 fictional site visit conversations |
| [Checklist template](datasets/checklist/checklist.example.en.json) | 1 example checklist in English |

The photos and transcripts are unpaired examples. The organizers supplied these datasets for use in this hackathon.
