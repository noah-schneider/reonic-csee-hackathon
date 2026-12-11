# Site Visit Copilot Backend

Java 21 / Spring Boot 3.5 backend implementing the swappable 5-stage multimodal checklist-filling pipeline, REST + SSE API, S3/MinIO photo proxy, Langfuse OTLP tracing, and the 30-case evaluation runner.

## Coolify production

Use the Dockerfile build pack on branch `deploy/reonic-api` with repository root
as the build context and `/backend/Dockerfile.coolify` as the Dockerfile.
Cyclone builds `registry.pitpath.net/prod/reonic-api`. Tempest serves port 8080
at `https://reonic-api.pitpath.net` and checks `/actuator/health` internally.
Coolify's proxy handles HTTP Basic auth. Use username `reonic` and the password
stored as `API_PASSWORD`. When rotating it, update the proxy setting too.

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
