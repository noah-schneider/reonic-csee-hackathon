# Site Visit Copilot Backend

Java 21 / Spring Boot 3.5 backend implementing the swappable 5-stage multimodal checklist-filling pipeline, REST + SSE API, S3/MinIO photo proxy, Langfuse OTLP tracing, and the 30-case evaluation runner.

## Local operator API

Run from `backend/` with Docker Compose and Node 24.

```sh
docker compose -f compose.yaml -f compose.api.yaml up -d --build --wait api
node scripts/ingest-visits.mjs
```

The API binds to `127.0.0.1:8080`. It shares the local Redis evaluation cache, uses the separate PostgreSQL schema `operator` and stores files in the `operator_media` volume. Tracing is disabled. Browser origins default to `http://localhost:8000` and `http://127.0.0.1:8000`. Override them with `OPERATOR_ORIGINS`.

By default the API has no model credentials. Ingestion needs an existing Redis cache for the same inputs, pipeline version and model configuration. Cache misses fail the run. Only if the visit data is approved for external processing, setting `OPERATOR_OPENAI_API_KEY` when starting the API enables live requests for missing stages. Keep credentials out of the frontend. Ordinary reads and edits of saved visits need no model access.

The importer defaults to cases 02, 08, 16 and 25, plus case 38 when present. To choose visits explicitly, pass distinct IDs such as `node scripts/ingest-visits.mjs case-02 case-08`. With all five visits imported, run `(cd ../frontend && cargo test --locked read_five_ingested_visits -- --ignored)` to check the frontend against the API.

The importer uses `VISIT_API_URL` (default `http://127.0.0.1:8080/api/v1`). It uploads original photos, transcript and text documents via the visit endpoints. Appointment and speaker labels are display metadata. No answer key is uploaded. Repeating the command matches visits by date and meeting title, resumes missing uploads, waits for active runs and checks existing completed results. It verifies photo bytes, source text, citations, exported answers and required-task counts using the visualizer rules.

`POST /visits` and `PUT /visits/{id}` accept optional `details` with `scope` (pv, hp or both), `start`, `end` (HH:mm) and a `speakers` map. Omit details to retain them on update. `PATCH /visits/{id}/items/{itemId}` keeps the original value and sources in `lockedOverrides`. `DELETE` on the same path restores that answer or clears an originally empty field. Overrides created before migration V2 have no original snapshot and cannot be restored automatically.

Use `node scripts/ingest-visits.mjs --appointments-only` to fill missing addresses
and time slots on previously imported visits. Supply case IDs after the flag
to limit it to those visits. It checks the date, title and transcript before
updating metadata. It skips unimported visits and cases without appointment
metadata, preserves existing scheduling values and leaves pipeline runs and media alone.

## Coolify production

Use the Dockerfile build pack on branch `main` with repository root
as the build context and `/backend/Dockerfile.coolify` as the Dockerfile.
Cyclone builds `registry.pitpath.net/prod/reonic-api`. Tempest serves port 8080
at `https://reonic-api.pitpath.net` and checks `/actuator/health` internally.
The API is public. Anyone can read, modify or delete visits and start paid
pipeline runs. Use only data suitable for public access.

Use the private PostgreSQL and Redis connections for `DB_URL` (JDBC),
`DB_USERNAME`, `DB_PASSWORD` and `REDIS_URL`. Set `APP_DATASETS_DIR=/datasets`,
`CONTENT_LOCAL_DIR=/storage`, `OPENAI_API_KEY` and the optional Langfuse
variables below at runtime. Keep secrets out of builds.

Production uses an existing Cloudflare R2 bucket. Set
`CONTENT_STORAGE_MODE=s3`, `CONTENT_S3_REGION=auto`, `CONTENT_S3_AUTO_CREATE_BUCKET=false`,
`CONTENT_S3_ENDPOINT` (the account S3 URL without the bucket name),
`CONTENT_S3_BUCKET`, `CONTENT_S3_ACCESS_KEY` and `CONTENT_S3_SECRET_KEY`.
Use bucket-scoped object read/write credentials. Before switching, pause writes
and copy any existing uploads with their relative paths preserved as object keys.
Redeploy and verify a photo upload and download. Health alone does not check R2.

## Prerequisites

- Java 21+ and Maven 3.9+
- An OpenAI API key in `../.env` (repo root) or `backend/.env`:
  - `OPENAI_API_KEY` (automatically falls back to `OPENAPI_PLATFORM_KEY`)
- Optional Langfuse keys in `../.env` or `backend/.env` for trace and score logging:
  - `LANGFUSE_PUBLIC_KEY`
  - `LANGFUSE_SECRET_KEY`
  - `LANGFUSE_BASE_URL` (defaults to `https://cloud.langfuse.com`)

`application.yml` automatically imports `optional:file:.env[.properties]` and `optional:file:../.env[.properties]`, so no manual `export` is needed when keys are in the repo root `.env`.

---

## Running Evaluations

The evaluation runner (`EvalCliRunner` / `EvalScoringService`) executes the pipeline against cases from `../test-suite/cases/case-01` through `case-30`.

- **Holdout isolation:** Each case feeds **only** `test-suite/cases/case-NN/input/` (`transcript.json`, `photos/*`, `extra/*`) and the template `datasets/checklist/checklist.example.en.json` into the pipeline. In Docker mode, `datasets/photos/` and `datasets/transcripts/` are not even mounted into the container.

### 1. Docker Compose (Preferred)

Compose starts PostgreSQL and Redis for the evaluation. Redis caches vision, OCR and text results across runs. The runner stores files temporarily inside the evaluation container and reads `OPENAPI_PLATFORM_KEY` / `OPENAI_API_KEY` and `LANGFUSE_*` from `../.env` or `backend/.env`. No local Java or Maven installation is required.

**Run specific cases:**

```sh
cd backend
docker compose --profile eval run --rm --build eval \
  --cases=case-01,case-05 --label=docker-smoke
```

**Run all 30 cases (omit `--cases`):**

```sh
cd backend
docker compose --profile eval run --rm --build eval \
  --label=full-30-baseline
```

After the first build, you can drop `--build` unless you changed Java code:

```sh
cd backend
docker compose --profile eval run --rm eval --cases=case-01,case-05 --label=docker-rerun
```

**Disable Langfuse for a local-only run:**

```sh
cd backend
docker compose --profile eval run --rm eval \
  --cases=case-01,case-05 --app.langfuse.enabled=false
```

### 2. Local Maven CLI without Docker (H2 + local storage)

Useful when Docker is unavailable. Note that the `test` profile disables Langfuse by default, so pass `--app.langfuse.enabled=true` when you want traces and scores sent to Langfuse.

**Run specific cases:**

```sh
cd backend
mvn -Dspring-boot.run.profiles=test \
  '-Dspring-boot.run.arguments=--eval --cases=case-01,case-05 --label=smoke-test --app.langfuse.enabled=true' \
  spring-boot:test-run
```

**Run all 30 cases (omit `--cases`):**

```sh
cd backend
mvn -Dspring-boot.run.profiles=test \
  '-Dspring-boot.run.arguments=--eval --label=full-30-baseline --app.langfuse.enabled=true' \
  spring-boot:test-run
```

### 3. Trigger eval via HTTP API

If the backend server is already running (default `http://localhost:8080`):

```sh
# Selected cases
curl -X POST http://localhost:8080/api/v1/eval/run \
  -H 'Content-Type: application/json' \
  -d '{"cases": ["case-01", "case-05"], "label": "api-eval"}'

# All 30 cases
curl -X POST http://localhost:8080/api/v1/eval/run \
  -H 'Content-Type: application/json' \
  -d '{"label": "full-30"}'
```

### CLI Options & Useful Overrides

| Flag / Property | Description | Default |
|---|---|---|
| `--eval` | Activates CLI evaluation mode and exits after completion | off |
| `--cases=case-01,case-05` | Comma-separated case IDs (`case-01` .. `case-30`) | all 30 cases |
| `--label=my-run` | Run label used in CLI output and as the Langfuse `sessionId` | `eval-<timestamp>` |
| `--app.langfuse.enabled=true\|false` | Enable/disable Langfuse OTLP trace & score export | `true` (`false` in `test` profile) |
| `--app.pipeline.cache-ai-responses=true\|false` | Enable/disable SHA-256 stage response caching | `true` |
| `--app.pipeline.image-strategy=...` | Swap the `ImageAnalysisPipeline` strategy bean | `staged-openai` |
| `--app.pipeline.enable-second-pass-ocr=true\|false` | Toggle Stage 2B high-detail OCR second pass | `true` |
| `--app.pipeline.enable-auto-repair=true\|false` | Toggle Stage 5 bounded 1x item auto-repair | `true` |
| `--app.openai.text-model=...` | Override text/synthesis model | `gpt-6.2-sol` |
| `--app.openai.vision-model=...` | Override vision triage model | `gpt-6.2-astra` |
| `--app.openai.ocr-model=...` | Override Stage 2B detail OCR model | `gpt-6.2-astra` |

### Metrics, Output & Exit Codes

For each case, the runner prints the case ID, category, Langfuse trace ID, 6 normalized metrics (`0.0` to `1.0`), any failed key assertions, and every item whose status or value differed from `expected.json`:

| Metric | What it measures |
|---|---|
| `key_assertion_score` | Pass rate on `meta.json -> key_assertions` (key items, `flags_any_of`, and `must_stay_unassigned` distractors) |
| `status_accuracy` | Match rate on item statuses across all visible items (lenient on out-of-scope general PV items per `test-suite/README.md`) |
| `choice_accuracy` | Exact option `partId` match rate on Radio and Checkbox items |
| `slot_accuracy` | Exact assigned filename set match rate per Image upload slot (ignoring `optional_duplicates`) |
| `flag_recall` | Keyword recall against `meta.json -> key_assertions.flags_any_of` (or `expected.json -> flags` when none are listed) |
| `verification_valid` | `1.0` if Stage 5 `DeterministicVerifier` passed with zero remaining schema/grounding errors, else `0.0` |

- Exit code is `0` when all selected cases finish without runtime errors, and `1` if any case errors out.
- When Langfuse is enabled, each case creates one trace tagged `["eval", "<category>", "<caseId>"]`, grouped under `sessionId = <label>`, with all 6 numeric scores and failure comments attached automatically.
- After running an evaluation, update `../progress.json` based on measured results and verify it with `cd ../visualizer && npm test`.

### Inspecting Eval Traces in Langfuse

With `LANGFUSE_PUBLIC_KEY`, `LANGFUSE_SECRET_KEY`, and `LANGFUSE_BASE_URL` exported:

```sh
npx @langfuse/cli api traces list --tags eval --limit 10
npx @langfuse/cli api traces get <traceId>
npx @langfuse/cli api scores list --trace-id <traceId>
```

---

## Running the Backend Server & Tests

### Unit & Integration Tests (no Docker required)

```sh
cd backend
mvn test
```

### Local Server with PostgreSQL, Redis & MinIO

```sh
cd backend
docker compose up -d
mvn spring-boot:run
```

- OpenAPI / Swagger UI: `http://localhost:8080/swagger-ui.html`
- Health endpoint: `http://localhost:8080/actuator/health`
- Main endpoints: `/api/v1/checklists`, `/api/v1/visits`, `/api/v1/visits/{id}/photos`, `/api/v1/visits/{id}/runs`, `/api/v1/visits/{id}/runs/{runId}/events` (SSE), `/api/v1/visits/{id}/checklist`, `/api/v1/visits/{id}/checklist/export`, `/api/v1/eval/run`.
