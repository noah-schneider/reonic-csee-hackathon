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

A visit can hold any number of uploaded floor plans or sketches. They live in their own table (`visit_floor_plans`, migration V8), so photo analysis, checklist runs and the photo list never see them. There is no measurement or 3D processing.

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

The evaluation runner (`EvalCliRunner` / `EvalScoringService`) executes the pipeline against the visits listed in [the suite manifest](../test-suite/manifest.json).

- **Holdout isolation:** Each case feeds **only** `test-suite/cases/case-NN/input/` (`transcript.json`, `photos/*`, `extra/*`) and the template `datasets/checklist/checklist.example.en.json` into the pipeline. In Docker mode, `datasets/photos/` and `datasets/transcripts/` are not even mounted into the container.

### 1. Docker Compose (Preferred)

Compose starts PostgreSQL and Redis for the evaluation. Redis caches vision, OCR and text results across runs. The runner stores files temporarily inside the evaluation container and reads `OPENAPI_PLATFORM_KEY` / `OPENAI_API_KEY` and `LANGFUSE_*` from `../.env` or `backend/.env`. No local Java or Maven installation is required.

**Run specific cases:**

```sh
cd backend
docker compose --profile eval run --rm --build eval \
  --cases=case-01,case-05 --label=docker-smoke
```

**Run all manifest cases (omit `--cases`):**

```sh
cd backend
docker compose --profile eval run --rm --build eval \
  --label=full-baseline
```

After the first build, you can drop `--build` unless you changed Java code:

```sh
cd backend
docker compose --profile eval run --rm eval --cases=case-01,case-05 --label=docker-rerun
```

For concurrent runs, give each worker a disjoint list of cases. The Compose
evaluation service limits its pool to three PostgreSQL connections per worker
so parallel runs can share the database with the operator API.

**Keep the filled checklists and the score reports**

Use a new directory per run. In the visualizer, choose **Load filled** and select a
`case-NN.filled.json` file. The corresponding `case-NN.scored.json` includes the
trace ID, per-item results, photo counts, grader decisions and verification notes.

```sh
cd backend
out="$PWD/data/eval/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$out"
docker compose --profile eval run --rm --build -v "$out:/reports" eval \
  --cases=case-02,case-08,case-10,case-12,case-13,case-16,case-25,case-29 \
  --label=grounding-8 --output-dir=/reports
```

**Compare two saved runs offline**

Use Node 24 from `backend/` with the same template, reference files and case IDs
for both runs. The script reuses the visualizer's validation and visibility rules,
rejects failed visits and cross-checks the exported photo counts. It makes no
model calls. Use separate directories so a failed run cannot reuse an old fill.

```sh
node scripts/audit-eval.mjs data/eval/AFTER > data/eval/AFTER/summary.json
node scripts/compare-photos.mjs data/eval/BEFORE data/eval/AFTER > data/eval/AFTER/comparison.json
node --test scripts/*.test.mjs
```

The audit checks the visualizer fill, resolves each photo citation, checks each
quote in its original segment or document and verifies that every uploaded file
has a citation on its own field. It pools counts across cases and gives the case
IDs behind each field's results. `repeatedItemChecks` counts repeated assertions
with identical item IDs, statuses and serialized values. The published key score
still uses every assertion. The audit cannot prove a quote supports an inference.

`scopeVisits` counts visits where every block agrees on whether all its
reference-visible fields are `not_applicable`. `inactiveFields` counts individual
fields correctly excluded in wholly excluded blocks. `retainedFields` checks
that a field expected to be in scope was not marked `not_applicable`. A retained
field may still be missing. These diagnostics use strict statuses and leave
the published scores unchanged. `imageCitationsOnly` counts each image field
and photo pair cited without an upload on that field, including failed retakes.

The conflict audit separates `detectedConflicts` (correct field and status)
from `correctConflicts` (also the correct value), `falseConflicts` and
`expectedConflicts`. `twoSourceConflicts` counts predictions citing both a
photo and written or spoken evidence. Repeated registration items are scored
per field. The independent evidence audit checks that these sources resolve.

The comparison pools (slot, filename) pairs across visits. `confirmedPrecision`
uses the predicted `filled` pairs as its denominator. `confirmedRecall` uses the
reference `filled` pairs. Both require a matching filename, slot and filled status.
Missing denominators give null in the comparison. Inspect
`visits[].photos` to distinguish a misplaced photo from a review request.
In `visits[].quality`, null means the inspection was unanswered, an empty array
means exact agreement, and a list names the options that differed.

`qualityOptions` counts each shared quality option once per visit. A false pass
means the pipeline approved a check the reference failed. A false alarm means
it rejected a passing check. Unanswered and conflicting inspections are tracked
separately. A conflict can include an incorrect approval. `distractorsAssigned`
counts distinct files per visit that violated `must_stay_unassigned`.
`distractorsConfirmed` isolates the subset marked filled in at least one slot.

For a generalization check, choose the new case IDs before reading their
references, keep development runs separate, and freeze the pipeline before
inspecting the new scores. Compare identical inputs and report regressions too.
`pairedChanges` shows the pooled change and the range after omitting each visit
in turn. If that range crosses zero, one visit can reverse the conclusion.
This is a sensitivity check. Generated visits may share conventions or biases.

Each scored file includes `photoSlots`. Follow a filename through `candidates`
(individual photo analysis), `proposed` (synthesis) and `assigned` (final review)
and compare it with `expected`. A view can be useful for several slots. A visit
can also have useful evidence in a citation without a confirmed assignment.

**Disable Langfuse export** (model calls still use the configured provider)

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

**Run all manifest cases (omit `--cases`):**

```sh
cd backend
mvn -Dspring-boot.run.profiles=test \
  '-Dspring-boot.run.arguments=--eval --label=full-baseline --app.langfuse.enabled=true' \
  spring-boot:test-run
```

### 3. Trigger eval via HTTP API

If the backend server is already running (default `http://localhost:8080`):

```sh
# Selected cases
curl -X POST http://localhost:8080/api/v1/eval/run \
  -H 'Content-Type: application/json' \
  -d '{"cases": ["case-01", "case-05"], "label": "api-eval"}'

# All manifest cases
curl -X POST http://localhost:8080/api/v1/eval/run \
  -H 'Content-Type: application/json' \
  -d '{"label": "full"}'
```

### CLI Options & Useful Overrides

| Flag / Property | Description | Default |
|---|---|---|
| `--eval` | Activates CLI evaluation mode and exits after completion | off |
| `--cases=case-01,case-05` | Comma-separated case IDs (e.g. `case-31`, `case-40`) | all manifest cases |
| `--label=my-run` | Run label used in CLI output and as the Langfuse `sessionId` | `eval-<timestamp>` |
| `--output-dir=/reports` | Write one score report and, on success, one visualizer fill per case | disabled |
| `--app.langfuse.enabled=true\|false` | Enable/disable Langfuse OTLP trace & score export | `true` (`false` in `test` profile) |
| `--app.pipeline.cache-ai-responses=true\|false` | Enable/disable SHA-256 stage response caching | `true` |
| `--app.pipeline.image-strategy=...` | Swap the `ImageAnalysisPipeline` strategy bean | `staged-openai` |
| `--app.pipeline.enable-second-pass-ocr=true\|false` | Toggle Stage 2B high-detail OCR second pass | `true` |
| `--app.pipeline.enable-auto-repair=true\|false` | Toggle Stage 5 bounded 1x item auto-repair | `true` |
| `--app.openai.text-model=...` | Override text/synthesis model | `gpt-6.2-sol` |
| `--app.openai.vision-model=...` | Override vision triage model | `gpt-6.2-astra` |
| `--app.openai.ocr-model=...` | Override Stage 2B detail OCR model | `gpt-6.2-astra` |
| `--app.openai.reasoning-effort=...` | Extraction, synthesis and evidence review | `medium` |
| `--app.openai.vision-effort=...` | Triage and cross-photo placement | `low` |
| `--app.openai.ocr-effort=...` | Detail reading | `medium` |
| `--app.openai.conflict-images=false` | Compare observations alone in both dispute checks | `true` for direct access |
| `--app.openai.conflict-model=...` | Override the conflict detector only | text model |
| `--app.openai.conflict-effort=...` | Override detector effort | reasoning effort |
| `--app.grading.model=...` | Offline semantic judge or `off` | `gpt-5.5` |
| `--app.grading.effort=...` | Judge effort | `medium` |

### Paired Docker model study

Read [the benchmark rationale and fixed visit selection](model-study.md) first.
The [paired results and recommendations](model-study-results.md) include
the image recovery experiment, independent audit and per-stage tradeoffs.
Use a fresh label per study. Running every variant calls paid models. Each
inference run reads only the visit input, template and terminology. The runner
opens the reference and grading metadata after the visit has finished.

From this directory, with Python 3, Node 24 and Docker Compose available, run

```sh
docker compose up -d --wait postgres redis
docker compose --profile eval build eval
python3 scripts/model-study.py comparison control --shards 3
python3 scripts/model-study.py comparison direct --shards 3
python3 scripts/model-study.py comparison astra62 astra63 terra luna sol sol-high --shards 3
python3 scripts/model-study.py comparison review-astra review-sol --shards 3
python3 scripts/summarize-study.py data/eval/comparison
```

The two review-only runs are an optional follow-up. They keep the evidence
verifier on Sol medium. The other single-model runs change the entire
inference stack. The study keeps the same GPT-5.5 medium grader for all
arms and disables trace export. Visit reports include raw legible OCR fields
and inference time excluding grading. JSON and CSV summaries separate grader
spend, elapsed time and application-cache hits. Rates in the script are a
dated estimate for standard short-context API calls and exclude extra
cache-write charges. The study runner uses a separate Redis key prefix per
study label. Regular evaluations continue to share the default cache.
To test how the detector behaves when upstream descriptions are missing,
run `python3 scripts/probe-visual-recovery.py comparison` after the paired arms
and before summarizing. It builds a separate Docker image that blanks
summaries, facts, OCR readings and derived comparisons for the detector alone. Its diagnostic
scores are separate from the model comparison.

The paired arms reuse identical requests for the unchanged stages. Check
`matchedUpstreamKeys` in the summary before interpreting an effect as a
review-only change. The full single-model runs disable application caching.
The script refuses to combine changed input hashes or overwrite worker
logs. To rerun, choose a new label. The [fixture audit](../test-suite/README.md)
runs separately and never modifies a reference answer.

### Full-suite claim and abstention report

The [55-visit results](claims-evaluation.md) include the paired comparison,
blind adjudication and remaining limitations.

Those scores predate decision routing and the distinction between an answer
and its underlying assumptions. The [20-visit follow-up](decision-evaluation.md)
compares both revised passes with the same earlier visits and documents the
tradeoff between preserving customer requests and escalating physical uncertainty.

The [latest 55-visit comparison](planning-evaluation.md) separates reported plans
from physical assertions and shows both the 20 development visits and the other 35.
With `--before`, the local report lists recovered and lost fields in `fieldChanges`
and equally weighted visit means, gains and losses in `visitChanges`. It keeps
uncredited warnings and cautious deferrals visible in the official scores.
The [paired fixture instructions](../test-suite/README.md#paired-decisions-and-physical-facts)
use a separate manifest and exact checks on one field per visit.

To check the router offline, point Maven at a successful export directory
containing the saved source claims. From `backend/` run

```sh
mvn -Dreplay.dir=data/eval/claims-55-20261212-0910/default -Dtest=SavedEvidenceReplayTest test
```

The test captures the actual routing request with a mock client. On 55 saved
visits it checked 1,722 statements, including 265 marked ambiguous and 113
undecided. It checks source identity and certainty. It cannot measure destination
selection or answer quality. A live run records each routed claim index and
whether the verified answer cites overlapping text at the same source location
in `verification.notes`. A citation alone does not establish semantic coverage.
An assumption disputed by a photo may appear in an item note without changing
the plan. The contextual photo is separate from evidence supporting that plan.

From the backend directory, choose a fresh output directory and omit
`--cases` to score the full manifest. The evaluation and the separate
source review both call paid models. The two report commands run locally.

```sh
out="$PWD/data/eval/claims-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$out/default"
docker compose --profile eval run --rm --build -T -v "$out/default:/results" \
  -e LANGFUSE_ENABLED=false eval --output-dir=/results --label=claims \
  --logging.level.de.pitpath.sitevisit.ai.OpenAiClient=DEBUG >"$out/default-0.log" 2>&1
python3 -B scripts/report-claims.py "$out/default"
../test-suite/.venv/bin/python -B ../test-suite/adjudicate.py "$out/default" "$out/independent"
../test-suite/.venv/bin/python -B ../test-suite/summarize_reviews.py "$out/default" "$out/independent"
```

Use the [suite's Python environment](../test-suite/README.md) for the two
source review commands. `results.json` contains the strict counts and
`visits.csv` has the per-visit breakdown. Optional `--before DIR [DIR ...]`
on the first report command pairs disjoint earlier exports with the new run by
visit ID. Compare only unchanged inputs. In `paired.json`, `fieldChanges` lists
fixed and lost applicable answers by field and visit, plus unexpected results
on missing or inapplicable fields. `sameAnswer` identifies score changes where
the entire saved field stayed identical. These remain in the raw totals.
Request logs are optional. If supplied,
name each log after its output directory and a numeric worker suffix as above.
The usage parser uses the model-study prices and expects the study grader.
Costs exclude application cache hits and the separate source review.

The second report writes `independent/summary.json` and `independent/review.csv`.
It distinguishes supported deferrals, missed conflicts, available answers
and unresolved cases. A blind reader's opinion is a review signal only.
Neither report alters the fixture labels or the strict scores.

### Metrics, Output & Exit Codes

The runner prints the case ID, category, visit trace ID, 15 normalized metrics
(`0.0` to `1.0`), failed key assertions and mismatching fields.

The default strategy applies the requested trade to planning and registration.
Registration blocks can share a heading, so their segment identifies the trade.
If one trade is active and the other is unclear, `stage3b-project-scope` checks
the transcript and extra documents for an actual request or later correction.
Unknown scope or a failed review keeps uncertain fields open. Excluded trades
are recorded on `stage-4-checklist-synthesis` and skip block synthesis.

`stage4-compare-claims` runs before checklist mapping. Verified quotes, their
transcript times, document references, usable photo facts and legible readings
form an indexed set of claims. The comparison receives no question list or
draft. It distinguishes corrections, active contradictions, complementary
evidence and insufficient evidence. Only a later, definite statement can
withdraw an earlier claim automatically. Undated documents keep their source
and have no invented time. A failed comparison leaves the raw claims available.
Each scored JSON export includes the claims and their comparisons under `evidence`.

`stage4-conflict-review` compares numbered speaker passages and document lines
with usable, distinct photo observations and the matching original images.
Cited disputes take priority within a 16-image and 24 MiB attachment budget.
The prompt explicitly maps attachments to evidence indices. Duplicate,
stale and unavailable files are skipped. The verifier independently
reopens the cited images when checking a disputed value. When no originals
are available the reviews use observations alone. The detector can select existing radio or
checkbox options and cite original photos and statements. It can flag a new
free-text dispute even when the draft is empty. It can only retain existing
prose or leave the answer open. The OCR check
can still resolve an exact identifier from a legible photo. A withdrawn
statement does not provide evidence of a current contradiction.

The verifier requires both a valid quote and a photo before it keeps a
conflict. The evidence reviewer separately judges the disagreement and the
answer. A real dispute with no supported resolution stays `conflict` with
an empty value. An unconfirmed disagreement goes to `needs_human`. Locked
answers bypass these checks. If the optional conflict review fails, normal
verification still checks the original draft.

The default synthesis strategy reviews cited answers after quote verification
and repairs. It can select original warnings and retain supported answers.
Checkbox options are judged separately against the parent field's citations.
If only some survive, the supported subset stays visible and the field remains
in conflict or needs human review. Conditions are evaluated again afterward.
Rejected values require review, and a missing cabinet identifier stays empty.
Operator edits bypass the model review. A separate grading call runs after the
visit trace closes. Only this offline grader sees reference text and flags.
The grader receives numbered answer pairs and flags without candidate
identities. It rejects a grader that matches an inference model or a model
recorded in the fixture metadata. With `EVAL_GRADER_MODEL=off`, only exact
free-text matches receive credit and semantic flag votes are empty. Do not
compare those flag metrics with judged runs. Numeric checks remain mandatory.
Explicit compatible units are converted with decimal arithmetic before
semantic grading. Bare numbers, identifiers, register codes and leading zeros
are kept literal. `grade.newlyAcceptedMeasurements` lists approved paraphrases
that the former literal-number check would have blocked.

Redis keys include the model, effort, actual message content, images and
schema. Old keys miss on the first run after upgrading. Rewarm the cases
needed by a credential-free operator instance with a normal Docker evaluation.
Incremental visits reuse stored photo observations only with matching vision
and OCR settings. Older observations remain available for display.

With the default `staged-openai` strategy, `stage5-photo-review` adds one cached
vision request per eligible visit. It compares previews of the relevant, distinct
photos with the visit context and original observations. Failed OCR can leave a
useful cabinet overview. A meter close-up needs a legible matching register,
number and reading for confirmation. Ambiguous views stay in `needs_human`.
Only byte-identical copies are automatically excluded as duplicates. A similar
frame can show a changed display, but does not by itself establish a new camera
angle. An unusable attempt or an incomplete meter reading prompts a retake and
stays in evidence without satisfying an upload task. A clear replacement
keeps that evidence and removes the retake request. A useful photo whose
intended location is uncertain can still be attached for human confirmation.
Photos that only provide context remain citations without completing an
upload task. For example, an exterior view can support the assessment of
access while leaving the scaffolding photo missing. The same photo may
directly document a different slot.
The English photo quality check covers the visit and may explicitly select zero
options. Locked edits are preserved. If the request fails or returns invalid
indices, the ordinary evidence review handles the draft. Custom image strategies
can implement their own review without this extra model call.

| Metric | What it measures |
|---|---|
| `key_assertion_score` | Pass rate on `meta.json -> key_assertions` (key items, `flags_any_of`, and `must_stay_unassigned` distractors) |
| `status_accuracy` | Match rate on item statuses across all visible items (lenient on out-of-scope general PV items per `test-suite/README.md`) |
| `choice_accuracy` | Exact option match on Radio and Checkbox items with a nonempty reference selection |
| `slot_accuracy` | Exact filename set per applicable slot with expected or assigned files. Photo metrics ignore `optional_duplicates`. |
| `slot_f1` | Twice the number of correct (slot, filename) pairs divided by expected plus predicted pairs. Extra and missing assignments both cost credit. |
| `slot_precision` | Fraction of assigned pairs present in the reference, including attempts held for review |
| `slot_recall` | Fraction of reference pairs assigned, including attempts held for review |
| `slot_status_f1` | Same denominator as `slot_f1`. A correct pair earns credit only when the item's status also matches. |
| `photo_quality_accuracy` | Exact status and option set for completed reference inspections, including an explicit empty selection. An unanswered check fails. |
| `freetext_accuracy` | Status and content match for reference free-text fields marked filled, conflict or needs_human. Nonidentical wording requires semantic agreement and matching reference numbers. |
| `flag_recall` | Keyword recall against `meta.json -> key_assertions.flags_any_of` (or `expected.json -> flags` when none are listed) |
| `flag_precision` | Fraction of predictions that contribute a distinct reference finding. Valid observations outside the reference can lower this score. |
| `flag_reference_recall` | Fraction of reference findings covered by the combined predictions, including findings split across flags. |
| `flag_f1` | Harmonic mean of reference precision and reference recall. |
| `verification_valid` | Final checklist passed structural validation. This does not guarantee factual correctness. |

- Exit code is `0` when all selected cases finish without runtime errors, and `1` if any case errors out.
- The visualizer can count an uploaded photo as complete while its item still requires review. Check status and evidence before accepting a placement. A metric with no applicable examples can default to 1. Use pooled counts for comparisons.
- Langfuse groups visit and grading traces under the same session label. The visit trace carries all numeric scores. Grading traces use the `grading` tag and reference the visit trace ID.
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
- Main endpoints: `/api/v1/checklists`, `/api/v1/visits`, `/api/v1/visits/{id}/photos`, `/api/v1/visits/{id}/runs`, `/api/v1/visits/{id}/runs/{runId}/events` (SSE), `/api/v1/visits/{id}/checklist`, `/api/v1/visits/{id}/checklist/export`, `/api/v1/visits/{id}/upsells`, `/api/v1/eval/run`.
