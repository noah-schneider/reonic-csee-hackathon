# Reonic Site Visit Copilot

Site Visit Copilot fills an installer’s checklist from site photos, a meeting transcript, voice notes and documents. It assigns photos to upload slots and links answers to the evidence behind them. Installers and planners can review missing information, resolve conflicting answers and correct the checklist as new evidence arrives.

This repository contains the operator app, API and evaluation tools built for the [Reonic track of the 2026 CSEE × OpenAI Hackathon](docs/site-visit-copilot-context.md).

## Quick start

Run each command block from the repository root. The operator app uses the API. To inspect checklist JSON without running either service, skip to the [standalone visualizer](#standalone-visualizer).

### Start the API

Install Docker with Compose v2. Compose builds the Java API (port 8080) and starts PostgreSQL (5432) and Redis (6379).

```sh
docker compose -f backend/compose.yaml -f backend/compose.api.yaml up -d --build --wait api
curl -fsS http://127.0.0.1:8080/api/v1/checklists
```

The response should include a template with `"isDefault": true`. You can now create appointments and edit checklists without a model key. [Swagger UI](http://127.0.0.1:8080/swagger-ui.html) lists the available endpoints.

### Run the operator app

Install rustup and your platform’s build tools, including Xcode on macOS. Rustup selects the [pinned Rust toolchain](frontend/rust-toolchain.toml).

```sh
cd frontend
cargo run --locked
```

The desktop and local web clients use `http://127.0.0.1:8080/api/v1`. Set `VISIT_API_URL` at build time to change it. Desktop also reads it at launch.

<details>
<summary>Browser and mobile builds</summary>

For the browser, build the WebAssembly client and serve it with Python 3.

```sh
cd frontend
rustup target add wasm32-unknown-unknown
cargo install wasm-bindgen-cli --version 0.2.129 --locked
./build-web.sh
python3 -m http.server 8000 --directory dist --bind 127.0.0.1
```

Open [localhost:8000](http://localhost:8000/). For a different origin, set `OPERATOR_ORIGINS` before starting Compose.

The iOS and Android build scripts default to the hosted API. To use the local API on an Apple silicon Mac with Xcode, build the iOS Simulator app with an explicit URL.

```sh
cd frontend
rustup target add aarch64-apple-ios-sim
VISIT_API_URL=http://127.0.0.1:8080/api/v1 ./build-ios-simulator.sh
```

Install the resulting `SiteVisitCopilot.app` on a booted simulator. For physical devices, see [iOS signing, Android prerequisites and voice support](docs/voice-assistant.md#builds-and-limits).

</details>

### Enable automatic filling

The local API defaults to cached responses. **A fresh Redis cache is empty.** New analysis needs a server-side OpenAI key unless all required responses are already cached. Live requests send visit material to the provider and can incur charges.

With `OPENAI_API_KEY` exported in your shell and Node.js 24 installed, restart the API with model access and import one generated visit.

```sh
export OPERATOR_OPENAI_API_KEY="$OPENAI_API_KEY"
docker compose -f backend/compose.yaml -f backend/compose.api.yaml up -d --wait api
node backend/scripts/ingest-visits.mjs case-01
```

The [importer](backend/scripts/ingest-visits.mjs) prints `case-01 verified` after checking the uploaded files, citations, exported answers and completion counts. Open the imported appointment in the app to review the checklist. Omit the case ID to import the five default visits. See the [backend guide](backend/README.md) for configuration, storage and deployment.

### Standalone visualizer

With Node.js 24 and npm, run the following without Docker or model credentials.

```sh
cd visualizer
npm ci
npm run dev
```

Open the URL Vite prints. The visualizer loads the [English template](datasets/checklist/checklist.example.en.json). Use **Load filled** with the [example JSON](visualizer/fixtures/filled.example.json) or an API export to check validity and completion.

## Repository layout

| Path | Responsibility |
| --- | --- |
| [frontend/](frontend/) | Rust and GPUI operator app for desktop, web, iOS and Android |
| [backend/](backend/) | Java 21 and Spring Boot 3.5 API, pipeline, persistence and voice relay |
| [visualizer/](visualizer/) | React and Vite checklist inspector and [validation rules](visualizer/src/lib/checklist.ts) |
| [datasets/](datasets/) | Checklist template, supplied media, [bilingual terminology](datasets/terminology/README.md) and [installation references](datasets/solar-reference/README.md) |
| [test-suite/](test-suite/README.md) | Generated visits, reference answers and fixture validation |
| [backend/eval/](backend/eval/README.md) | Evaluation runner, source audits, reports and optional Langfuse tracing |
| [docs/](docs/) | [Checklist types](docs/reference/checklist.types.ts), [design language](docs/reonic-design-language.md) and [voice assistant](docs/voice-assistant.md) |
| [videos/](videos/) | [App recording and credits](videos/site-visit/renders/One-More-Look-Share.md) and [Langfuse trace analysis](videos/langfuse/README.md) |

## Pipeline design

The API and evaluation runner share [one pipeline](backend/src/main/java/de/pitpath/sitevisit/pipeline/PipelineExecution.java). Photo analysis and text extraction run in parallel.

1. **Prepare sources.** Use the supplied transcript or transcribe audio. Preserve speaker timestamps and source filenames.
2. **Analyze photos.** Check sharpness, exposure and duplicates. Identify equipment and candidate photo slots. Run a second OCR pass on details such as meter readings and serial numbers.
3. **Extract claims.** Collect verbatim quotes, measurements, project scope and revisions from the transcript and documents. Use the German and English terminology lists to identify ambiguous wording.
4. **Fill the checklist.** Compare claims with photo observations, distinguish corrections from disagreements and draft answers for applicable blocks.
5. **Verify answers.** Check option IDs, quotes, filenames, measurements and conditional visibility. Separate model reviews assess photo placement and whether the sources support the answer.

Uploads with `updateChecklist=true` queue an incremental run. The [run coordinator](backend/src/main/java/de/pitpath/sitevisit/pipeline/PipelineOrchestrator.java) prevents superseded runs from publishing stale results. Manual corrections stay locked until restored. PostgreSQL stores visits and answers, the local `operator_media` volume holds uploads and Redis caches model responses.

### Output

`GET /api/v1/visits/{id}/checklist/export` returns JSON with `items` keyed by checklist item ID and a list of `flags`. Each answer can include a value, status, evidence, confidence and a note. Evidence points to a photo, a quoted transcript segment or a quoted document.

Radio values contain one option, checkboxes contain a list, text fields contain a string and image values map slot IDs to lists of filenames. Signatures stay empty.

The five statuses are `filled`, `missing`, `conflict`, `needs_human` and `not_applicable`. Completion counts required tasks on visible items, with each checkbox and photo slot counted separately. A task marked `not_applicable` counts as done. A populated field can still require review.

## Tests and evaluation

The following checks run without live model calls. Use Java 21 and Maven 3.9+ for the backend, the pinned Rust toolchain for the client, and Node.js 24 and Python 3.10+ for the remaining checks.

```sh
(cd backend && mvn test)
(cd frontend && cargo test --locked)
(cd visualizer && npm test)
node backend/eval/cli.mjs test
python3 test-suite/validate.py
```

The fixture validator includes file modification times in its fingerprint of the supplied data. A fresh clone can therefore report a fingerprint mismatch.

For a [full pipeline evaluation](backend/eval/README.md#1-docker-compose-preferred), the Docker runner reads `OPENAI_API_KEY` from the root or backend `.env`. Inference and grading can incur charges. Only each case’s `input/` and the template go to the pipeline. The evaluator uses `expected.json` and `meta.json` for scoring.

When changing pipeline behavior, update [progress.json](progress.json) from measured results and run the visualizer tests. See [AGENTS.md](AGENTS.md) for contribution guidelines.

## Known limitations and data use

- **Access control.** The API has no operator authentication. Anyone with access can modify visits and trigger paid requests. Use only fictional data on the [hosted instance](https://reonic.pitpath.net/).
- **Accuracy.** In the [55-visit evaluation](backend/eval/reports/refactor-evaluation.md), 1,224 of 1,364 applicable answers matched the reference status and value. The pipeline also filled 44 fields that should have stayed empty and missed 3 of 16 conflicts. A valid citation alone cannot establish that an answer is correct.
- **Test coverage.** The visits are synthetic. The [separate holdout study](test-suite/holdout/README.md) found more equipment identification errors with less legible photos. Performance on real visits and custom templates remains unverified.
- **Reuse.** Reonic supplied the checklist, photos and transcripts for this hackathon only. The generated test visits are separate. [Product screenshots](design-references/reonic/index.md) document the UI references. [Geist](frontend/assets/Geist-LICENSE.txt) and [Lucide](frontend/assets/icons/LICENSE) have their own licenses.
