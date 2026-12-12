# Visit evaluations

Use Node 24 and Python 3.10+ from `backend/`. Run `node eval/cli.mjs --help` for all commands.
Paths in the shell examples are relative to `backend/` unless they start with `cd backend`.

## Check saved results offline

These commands run without credentials. A run directory contains matching
`case-NN.filled.json` and `case-NN.scored.json` exports. Use `report` for all
55 standard visits. It writes summaries and comparisons into the selected run.

```sh
node eval/cli.mjs test
node eval/cli.mjs audit data/eval/AFTER
node eval/cli.mjs photos data/eval/BEFORE data/eval/AFTER
node eval/cli.mjs review data/eval/AFTER
node eval/cli.mjs report data/eval/AFTER --before data/eval/BEFORE
```

[Checks](checks/) reuse the visualizer rules. [Analysis](analysis/) pools those
checks and reads saved measurements. [Langfuse](langfuse/) handles the optional
dataset export and review queue. Live inference, grading and study runs can incur charges.

## Recorded runs

The [refactor comparison](reports/refactor-evaluation.md) pairs all 55 visits
with the [previous planning release](reports/planning-evaluation.md). It reports
recorded runtime and spend alongside estimates without application cache reuse.

- [Claims and citations](reports/claims-evaluation.md) and [customer decisions](reports/decision-evaluation.md)
- [Model study design](reports/model-study.md) and [paired results](reports/model-study-results.md)
- [Langfuse pilot, export instructions and visualizer refresh](reports/langfuse-evaluation.md)

## Frozen holdout

Read the [holdout results](../../test-suite/holdout/README.md) and
[frozen protocol](../../test-suite/holdout/PROTOCOL.md) for the separate
24-visit comparison. These commands work offline. Each checks input and
reference hashes, requires both complete sets of exports, runs the normal
visualizer and source audits, and reports paired changes by visit and field.

```sh
study=data/eval/holdout-20261212-151049
node eval/cli.mjs holdout "$study/before/default" "$study/fixed/default"
views=data/eval/fieldviews-20261212-152842
node eval/cli.mjs holdout "$views/before/default" "$views/fixed/default" --views
```

Only the selected fields are labelled. Keep the 193-check denominator separate
from the regular 55-visit report. For a replication, use a fresh output directory
for each pinned image, mount `../test-suite/holdout` at `/study:ro`, and pass
`APP_TEST_SUITE_DIR=/study`, `EVAL_GRADER_MODEL=off` and `LANGFUSE_ENABLED=false`
to the evaluation service. For the matched device comparison, first run
`node eval/cli.mjs holdout --prepare-views DIR` with a new directory, then mount
that directory at `/study:ro`. Inference is paid. A repeat uses previously seen visits.

## Running Evaluations

The evaluation runner (`EvalCliRunner` / `EvalScoringService`) executes the pipeline against the visits listed in [the suite manifest](../../test-suite/manifest.json).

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

#### Interpreting offline comparisons

Use the same template, reference files and case IDs for both runs.
The comparison rejects failed visits and cross-checks the exported photo counts.
Use separate directories so a failed run cannot reuse an old fill.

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

Read [the benchmark rationale and fixed visit selection](reports/model-study.md) first.
The [paired results and recommendations](reports/model-study-results.md) include
the image recovery experiment, independent audit and per-stage tradeoffs.
Use a fresh label per study. Running every variant calls paid models. Each
inference run reads only the visit input, template and terminology. The runner
opens the reference and grading metadata after the visit has finished.

From `backend/`, with Python 3, Node 24 and Docker Compose available, run

```sh
docker compose up -d --wait postgres redis
docker compose --profile eval build eval
node eval/cli.mjs study comparison control --shards 3
node eval/cli.mjs study comparison direct --shards 3
node eval/cli.mjs study comparison astra62 astra63 terra luna sol sol-high --shards 3
node eval/cli.mjs study comparison review-astra review-sol --shards 3
node eval/cli.mjs summarize data/eval/comparison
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
run `node eval/cli.mjs probe comparison` after the paired arms
and before summarizing. It builds a separate Docker image that blanks
summaries, facts, OCR readings and derived comparisons for the detector alone. Its diagnostic
scores are separate from the model comparison.

The paired arms reuse identical requests for the unchanged stages. Check
`matchedUpstreamKeys` in the summary before interpreting an effect as a
review-only change. The full single-model runs disable application caching.
The script refuses to combine changed input hashes or overwrite worker
logs. To rerun, choose a new label. The [fixture audit](../../test-suite/README.md)
runs separately and never modifies a reference answer.

### Full-suite claim and abstention report

The [55-visit results](reports/claims-evaluation.md) include the paired comparison,
blind adjudication and remaining limitations.

Those scores predate decision routing and the distinction between an answer
and its underlying assumptions. The [20-visit follow-up](reports/decision-evaluation.md)
compares both revised passes with the same earlier visits and documents the
tradeoff between preserving customer requests and escalating physical uncertainty.

The [planning comparison](reports/planning-evaluation.md) separates reported plans
from physical assertions and shows both the 20 development visits and the other 35.
With `--before`, the local report lists recovered and lost fields in `fieldChanges`
and equally weighted visit means, gains and losses in `visitChanges`. It keeps
uncredited warnings and cautious deferrals visible in the official scores.
The [paired fixture instructions](../../test-suite/README.md#paired-decisions-and-physical-facts)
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
node eval/cli.mjs report "$out/default"
../test-suite/.venv/bin/python -B ../test-suite/adjudicate.py "$out/default" "$out/independent"
../test-suite/.venv/bin/python -B ../test-suite/summarize_reviews.py "$out/default" "$out/independent"
```

Use the [suite's Python environment](../../test-suite/README.md) for the two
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

Photo analysis and transcript extraction run concurrently. Claim comparison waits
for both and skips sets with only one distinct citation. The block writer omits
locked fields, skips empty blocks and includes instructions only for the field
types it requests. Conflict, placement and evidence reviews remain ordered
because a revised choice can change which photo slots are visible.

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

The [verified Docker evaluation](reports/planning-evaluation.md) scored all 55 standard visits with trace export disabled. The [Langfuse pilot and run instructions](reports/langfuse-evaluation.md) cover eight separately traced visits, versioned dataset items, restricted exports, score verification and the human review queue.

For operator visits, see [the recorded correction and online checks](../../videos/langfuse/README.md).
The hosted rule evaluates visit roots. Fixture runs keep their separate reference scores.

Export `LANGFUSE_PUBLIC_KEY`, `LANGFUSE_SECRET_KEY` and `LANGFUSE_BASE_URL`. Use a trace ID from the first command to inspect its generations and scores.

```sh
export LANGFUSE_HOST="$LANGFUSE_BASE_URL"
npx @langfuse/cli api observations list --name site-visit-checklist --is-root-observation --fields core,basic,trace_context --limit 10
npx @langfuse/cli api observations list --trace-id "$TRACE_ID" --type GENERATION --fields core,basic,usage,model --all
npx @langfuse/cli api scores list --trace-id "$TRACE_ID" --fields subject,details --all
```
