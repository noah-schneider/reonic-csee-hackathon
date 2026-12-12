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

`POST /visits` and `PUT /visits/{id}` accept optional `details` with `scope` (pv, hp or both), `start`, `end` (HH:mm) and a `speakers` map. Omit details to retain them on update. `PATCH /visits/{id}/items/{itemId}` keeps the original value and sources in `lockedOverrides`. `DELETE` on the same path restores that answer or clears an originally empty field. Overrides created before migration V2 have no original snapshot and cannot be restored automatically.

The operator app passes `updateChecklist=true` to photo, audio, multipart document and transcript uploads. An accepted change queues an incremental run in the same transaction. Repeated uploads share one waiting run. A running analysis stops at a checkpoint and reports `SUPERSEDED` when a newer request exists. The visit lock prevents outdated answers from being published. Completed photo observations and audio transcripts are reusable. Bulk imports that omit the parameter retain explicit run control.

Photo uploads return immediate sharpness, exposure and exact duplicate checks under `quality`. Multipart `POST /visits/{id}/documents` accepts UTF-8 text or a searchable PDF of up to 15 MB, 100 pages and 100,000 characters. Only the extracted text is stored. Use `photoId` to attach a written note. `POST /visits/{id}/transcript` appends JSON segments without renumbering earlier evidence. PUT still replaces the transcript.

Multipart `POST /visits/{id}/audio` accepts an optional on-device `transcript` and `contextPhotoId`. Otherwise the next run transcribes the audio. The context alone does not attach a recording to a photo. A reference to the current photo, a filename or an unambiguous supported subject can resolve a link. The resolved `photoFilename` appears in the source list.

For customer messages, select up to five IDs from `followUpQuestions` in the visit checklist and POST `{"channel":"whatsapp","language":"de","itemIds":["…"]}` to `/visits/{id}/follow-up`. Use `en` for English. The server rechecks the selection and returns an editable `message`. The built-in wording also works without model credentials. No message is sent. Omitting `channel` retains the email draft endpoint.

`followUpSiteChecks` lists open technical fields in checklist order for installer review. Their IDs are rejected in `itemIds`. When there are site checks, set `requestVisitTime` to `true` to ask about availability, alone or with up to four other questions. Only the scheduling question is added to the draft. No appointment is booked.

## Planner handover

`POST /visits/{id}/handover/share` creates a read-only link for the planner, or returns the active one. Add `rotate=true` to replace it. `DELETE` on the same path revokes it and returns the summary without a link. `GET /visits/{id}/handover` returns the summary, the link if one exists and ready-made WhatsApp, email and customer document texts. Nothing is sent.

Anyone with the link can open `GET /handover/{token}` (printable HTML) and `GET /handover/{token}.pdf` (A4, Geist embedded, `download=true` for an attachment) without logging in. Tokens are 256-bit random. Unknown links return 404, revoked links 410, and responses are never cached. Only the key photos of the summary are served, cropped to 3:2. Set `HANDOVER_PUBLIC_URL` when the API runs behind a proxy so links use the public host.

Values only said in the conversation, with no photo evidence, are marked "reported by customer". Floor plan, offer interest and funding total appear once a bean implements the matching interface in `handover/HandoverSources`. The funding section shows the total only.

The paperwork view (KfW 458, grid operator registration, Marktstammdatenregister) comes from `src/main/resources/handover/paperwork-rules.json`. It lists `asOf` and source URLs and needs a final check before anyone relies on it. Missing registration fields stay empty and are never guessed.

Use `node scripts/ingest-visits.mjs --appointments-only` to fill missing addresses
and time slots on previously imported visits. Supply case IDs after the flag
to limit it to those visits. It checks the date, title and transcript before
updating metadata. It skips unimported visits and cases without appointment
metadata, preserves existing scheduling values and leaves pipeline runs and media alone.

### Floor plans

A visit can hold any number of uploaded floor plans or sketches. They live in their own table (`visit_floor_plans`, migration V16), so photo analysis, checklist runs and the photo list never see them. There is no measurement or 3D processing.

| Method | Path | Result |
| --- | --- | --- |
| `GET` | `/api/v1/visits/{visitId}/floor-plans` | Plans of the visit, oldest first. 404 if the visit does not exist. |
| `POST` | `/api/v1/visits/{visitId}/floor-plans` | Multipart field `file`. 201 with the plan. |
| `GET` | `/api/v1/visits/{visitId}/floor-plans/{planId}/content` | The original bytes with `Content-Type` `image/svg+xml`, `image/png` or `image/jpeg`. Supports `ETag` / `If-None-Match`. |
| `DELETE` | `/api/v1/visits/{visitId}/floor-plans/{planId}` | 204. Removes the row and the stored file. |

Each plan returns `id`, `filename`, `contentType`, `sizeBytes`, `sha256`, `width`, `height`, `contentUrl` and `createdAt`. `width` and `height` are pixels for PNG and JPEG and the SVG's own size (from `width`/`height`, else the `viewBox`). Either can be `null` for an SVG without a usable size.

Uploads are limited to 15 MB, and PNG and JPEG images to 8192 pixels per side. The type is detected from the bytes, not from the filename or the multipart content type. SVGs must have an `<svg>` root and no DOCTYPE, `<script>`, `on*` attributes or `javascript:` links. Otherwise the API returns 400 with a message the app shows as is. Uploading the same bytes again to the same visit returns the existing plan. The content endpoint sends `X-Content-Type-Options: nosniff` and a sandboxed `Content-Security-Policy`, so opening an SVG directly in a browser runs no script. Deleting a visit deletes its plans.

For a handover document or export, call the list endpoint and fetch each `contentUrl` relative to the API origin. SVGs can be embedded unchanged. Use `width`/`height` for layout.

```sh
curl -F file=@../docs/samples/floorplan-sample.svg http://127.0.0.1:8080/api/v1/visits/$VISIT/floor-plans
curl http://127.0.0.1:8080/api/v1/visits/$VISIT/floor-plans
```

### Additional offers

`GET /visits/{id}/upsells` suggests extra products for the consultant only. Suggestions are rule-based: [`upsell-rules.json`](src/main/resources/upsell/upsell-rules.json) names facts over checklist answers, notes, quotes, flags and photo findings, and each offer lists the facts it requires, excludes and is supported by. No model is called. The server recomputes the list from the current checklist on every request. Every suggestion cites evidence (a photo or a transcript quote), except the paperwork service, which is always offered for PV and heat pump projects. Offers are ranked by how strongly the evidence supports them, weighted by the logarithm of the price midpoint (monthly fees count for 24 months). Services rank last.

The response carries `asOf`, `placeholder` and a `priceNote`. Prices are placeholder guide prices. One-off ranges (`oneOff`) and monthly fees (`monthly`) are separate. `summary.oneOff` adds the one-off ranges of the offers marked interested, `summary.monthly` lists their monthly fees, and `summary.text` holds a preliminary German and English text to copy for the customer.

`PATCH /visits/{id}/upsells` stores what the consultant did with one offer: `{"offerId":"battery","mentioned":true,"interested":"yes"}`. `interested` is `yes`, `no` or `unset`. `dismissed: true` hides an offer until it is restored. Omitted fields keep their value. An unknown `offerId` returns 400. Offers the consultant acted on stay listed with `suggested: false` when the checklist no longer supports them.

`UpsellEvalTest` scores the rules against hand-labelled expectations for 23 test visits in [`upsell-labels.json`](../test-suite/upsell-labels.json) (13 used for tuning, 10 labelled after the rules were frozen). It reads each case's reference checklist and photo descriptions, writes per-offer precision and recall to `target/upsell-eval.json`, and fails below 0.9. To score saved pipeline output instead, point it at a folder of `case-NN.filled.json` and optional `case-NN.photos.json` files:

```sh
mvn -q test -Dtest=UpsellEvalTest -Dupsell.fills=/path/to/fills   # writes target/upsell-eval-replay.json
```

## Customer WhatsApp survey

After a visit the consultant (or the voice assistant via the same API) asks the customer for open points over WhatsApp. Nothing is sent until the consultant approves the first message. After that the server's assistant answers the customer on its own.

1. Pick up to five item IDs from `followUpQuestions` in the visit checklist, optionally with the funding check, and create a draft:
   `POST /visits/{id}/customer-chat` with `{"topics":["…"],"includeFunding":true,"language":"de","phone":"+49…","plannedHeatPumpCostEur":32000}`. Only `topics` or `includeFunding` is required. `language` is `de` (default) or `en`. Returns `201` with `draftMessage`.
2. `POST /visits/{id}/customer-chat/{chatId}/approve` with an optional edited `{"message":"…"}` sends it.
3. `GET /visits/{id}/customer-chat` returns the latest chat (`204` when there is none). `GET …/{chatId}` returns one chat. `POST …/{chatId}/close` discards a draft or stops a running chat and hands over what has arrived.

The view lists each topic as `waiting`, `asked_again`, `answered`, `missing` or `needs_review` (with `reason`), the messages, and `funding.line`, for example "Funding check completed · approx. €19,600". Only one chat per visit can run at a time.

**Assistant.** The first message asks all selected questions at once. The customer can answer in any order, in several messages, with photos. Replies are collected for `APP_CUSTOMER_CHAT_REPLY_DELAY_SECONDS` (default 4) and then read by the assistant: `APP_CUSTOMER_CHAT_AGENT=auto` uses the model service when `OPENAI_API_KEY` is set and otherwise a deterministic keyword agent (`rules`). A failed model call falls back to the rules. The assistant returns structured updates only. The server composes every outgoing message itself, accepts follow-up questions only for selected, still-open topics and replaces any question that mentions prices, costs, funding, advice, links or internal wording with the built-in question. It asks back at most twice, then thanks the customer and stops. Visit notes and checklist values are never sent to the model.

**Checklist.** When the topics are done, the answers become the visit source `extra/Customer WhatsApp answers, <date>.txt` with each answer quoted verbatim and the customer's messages appended, and an incremental pipeline run is queued. Photos are stored as visit photos (`whatsapp-…`) and go through the normal photo processing. Unanswered points are listed as "no answer from the customer". Unusable photos and unclear answers are listed as "needs review" with the reason. There is no further round with the customer.

**Funding check (KfW 458).** With `includeFunding`, a heat pump visit (`scope` `hp`, `both` or unset) gets up to eight numbered questions after the topics: ownership and residence, building permit older than five years, number of homes, current heating (type, age, still working), household income band and child with Kindergeld. Questions that cannot change the result are skipped. The customer receives an estimate such as "Ihre Förderung: ca. 19.600 € (70 %). Unverbindliche Schätzung, verbindlich ist nur die Zusage der KfW." A PV-only visit gets "Für PV gibt es keinen Bundeszuschuss; regionale Programme sind möglich." The rules, including the climate bonus dropping from 16 % to 12 % on 1 Feb 2027, live in `src/main/resources/customerchat/funding-rules.json` with `asOf` and the KfW source URL. Without `plannedHeatPumpCostEur` the estimate uses the labelled assumption from that file.

**Privacy.** Funding replies are parsed on arrival by fixed rules and never stored as text or sent to the model. Only the structured answers (income as a band) are kept, in `customer_funding_answers`. No endpoint returns them. The consultant's chat view replaces the funding block with one line ("Funding check answered · answers hidden") and shows only the estimated total. Back-office code reads the answers through `FundingBackOfficeService.answersFor(chatId)`. `CustomerChatIT` asserts that the visit, checklist, export, source, photo and chat APIs never contain the band or the raw reply.

**Demo page.** With the default simulated channel, `GET /demo/whatsapp/{chatId}` (served by this API, not under `/api/v1`) plays the customer's phone: type replies, attach photos or add a dark or readable test photo. It is a presentation tool, clearly labelled, and not a page for customers. Disable it with `APP_CUSTOMER_CHAT_DEMO_ENABLED=false`.

### Real WhatsApp (Meta Cloud API)

No credentials exist for this project yet, so this adapter is untested against the live API. To enable it:

1. Create a Meta app with the WhatsApp product, add a business phone number and create a permanent system user token with `whatsapp_business_messaging`.
2. Start the API with `APP_WHATSAPP_MODE=meta`, `APP_WHATSAPP_PHONE_NUMBER_ID`, `APP_WHATSAPP_ACCESS_TOKEN`, `APP_WHATSAPP_APP_SECRET` (for the `X-Hub-Signature-256` check) and a random `APP_WHATSAPP_VERIFY_TOKEN`. The API refuses to start in this mode if one is missing. Optional: `APP_WHATSAPP_GRAPH_URL` (default `https://graph.facebook.com/v21.0`).
3. Point the app's webhook to `https://<api>/webhooks/whatsapp` with the same verify token and subscribe to `messages`. The webhook matches the sender to the running chat by the `phone` given in the draft request. Text, image captions and images are supported.
4. Pass `phone` in E.164 format when creating the draft.

WhatsApp only delivers free-form business messages within 24 hours of the customer's last message. Outside that window the first message needs a pre-approved template, which is not implemented yet. Disable the demo page in production.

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
- Main endpoints: `/api/v1/checklists`, `/api/v1/visits`, `/api/v1/visits/{id}/photos`, `/api/v1/visits/{id}/runs`, `/api/v1/visits/{id}/runs/{runId}/events` (SSE), `/api/v1/visits/{id}/checklist`, `/api/v1/visits/{id}/checklist/export`, `/api/v1/visits/{id}/upsells`, `/api/v1/eval/run`.
