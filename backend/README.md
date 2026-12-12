# Site Visit Copilot Backend

Java 21 / Spring Boot 3.5 backend implementing the swappable 5-stage multimodal checklist-filling pipeline, REST + SSE API, S3/MinIO photo proxy, Langfuse OTLP tracing, and the evaluation runner.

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

### Custom checklists

Use `GET /checklists` to list the original and the templates for this schedule. Practice links use `/checklists/days/{day}` for list and create, with the template UUID appended for a single template. The same day must be used for `POST /visits/days/{day}`. The seeded original is available in every schedule. Schedule separation is for rehearsals and does not provide user authentication.

- `POST /checklists/transcribe` takes one multipart field `file` with an audio recording up to 15 MiB and returns editable `text`.
- `POST /checklists/draft` takes `{"prompt":"Two photos of the meter and a text field for its serial number"}` and returns a proposed name and up to 80 tasks. The text limit is 12,000 characters. These two endpoints send the recording or description to the configured model provider. They use no visit or template repository, response cache or content trace. Do not include customer information.
- Save the reviewed template using `POST /checklists` with `name` and a validated `checklist`. This creates a separate template. Supply `summary.id` as `checklistTemplateId` when creating a visit, or omit it to use the original.

### Appointment details

`POST /visits` and `PUT /visits/{id}` accept optional `details` with `scope` (pv, hp or both), `start`, `end` (HH:mm) and a `speakers` map. Omit details to retain them on update. `PATCH /visits/{id}/items/{itemId}` keeps the original value and sources in `lockedOverrides`. `DELETE` on the same path restores that answer or clears an originally empty field. Overrides created before migration V2 have no original snapshot and cannot be restored automatically.

The operator app passes `updateChecklist=true` to photo, audio, multipart document and transcript uploads. An accepted change queues an incremental run in the same transaction. Repeated uploads share one waiting run. A running analysis stops at a checkpoint and reports `SUPERSEDED` when a newer request exists. The visit lock prevents outdated answers from being published. Completed photo observations and audio transcripts are reusable. Bulk imports that omit the parameter retain explicit run control.

Photo uploads return immediate sharpness, exposure and exact duplicate checks under `quality`. Multipart `POST /visits/{id}/documents` accepts UTF-8 text or a searchable PDF of up to 15 MB, 100 pages and 100,000 characters. Only the extracted text is stored. Use `photoId` to attach a written note. `POST /visits/{id}/transcript` appends JSON segments without renumbering earlier evidence. PUT still replaces the transcript.

Multipart `POST /visits/{id}/audio` accepts an optional on-device `transcript` and `contextPhotoId`. Otherwise the next run transcribes the audio. The context alone does not attach a recording to a photo. A reference to the current photo, a filename or an unambiguous supported subject can resolve a link. The resolved `photoFilename` appears in the source list.

For customer messages, select up to five IDs from `followUpQuestions` in the visit checklist and POST `{"channel":"whatsapp","language":"de","itemIds":["…"]}` to `/visits/{id}/follow-up`. Use `en` for English. The server rechecks the selection and returns an editable `message`. The built-in wording also works without model credentials. No message is sent. Omitting `channel` retains the email draft endpoint.

`followUpSiteChecks` lists open technical fields in checklist order for installer review. Their IDs are rejected in `itemIds`. When there are site checks, set `requestVisitTime` to `true` to ask about availability, alone or with up to four other questions. Only the scheduling question is added to the draft. No appointment is booked.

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

Start with the [evaluation guide](eval/README.md) for running visits, comparing
exports, interpreting scores and finding historical reports. From `backend/`,
run `node eval/cli.mjs --help` to list commands or `node eval/cli.mjs test` to
check the offline tools. The [Langfuse workflow](eval/reports/langfuse-evaluation.md)
covers the optional pilot and visualizer refresh. [The Langfuse walkthrough](../videos/langfuse/README.md)
shows how a production trace led to a change in the pipeline, with the live
dashboard, online evaluation rule and a reproducible timing and cost comparison.

The API and evaluation runner share the same pipeline. Photo analysis and text
extraction run concurrently. The writer and independent reviewers share
[the evidence rules](src/main/java/de/pitpath/sitevisit/pipeline/impl/PlanningEvidence.java).
The API and operator app use [one trade dictionary](src/main/resources/checklist-trades.json)
for exact template headings and appointment codes. Ambiguous speech uses the
[terminology datasets](../datasets/terminology/README.md).

Model requests are cached by content, including prompts and response schemas.
After changing either, run an approved [Docker evaluation](eval/README.md#1-docker-compose-preferred)
to populate the new keys before using cache-only analysis. Saved visits remain readable.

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
