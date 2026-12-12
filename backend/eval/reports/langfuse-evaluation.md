# Using Langfuse for visit evaluations

**12 December 2026 · Pilot verified.** Docker scored eight synthetic visits. Langfuse returned eight distinct visit roots, eight separate linked grading traces and 120 matching numeric scores. All 145 inference generations were cache hits. This checks the export and scoring workflow. It cannot establish fresh model performance, latency or cost.

- [Langfuse session](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/sessions/visits-pilot-a594ccb0) · [Evidence review queue](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/annotation-queues/cmxkcmyph01auad0k0v0wr4fv) · [Local visualizer](http://127.0.0.1:5173/#pilot)
- The [verified release](planning-evaluation.md) remains **55/55**. Its score files have no trace IDs. This pilot is a separately traced subset of eight. Four visits came from each split. No other dataset items were uploaded.
- The pilot matched 187/216 applicable answers, 48/66 key checks and 15/15 OCR targets. It flagged 3/5 reference conflicts with one supported resolution. Four of seven high-priority reference warnings lacked grader credit. Five of 42 confirmed photo placements were extra. All eight visits were queued for human review. Keep the distinction between disagreements and established errors.

## Run from the repository root

Use Node 24, Python 3.10+, Docker Compose and the project credentials in the root environment file. The launcher checks the local draft against the files again before publishing and running. Each run needs a fresh output directory. Review a new draft before publishing. The approved scope here covers the eight pilot visits.

```sh
run="backend/data/eval/langfuse/pilot-$(date +%Y%m%d-%H%M%S)"
node backend/eval/cli.mjs langfuse draft "$run"
# Inspect "$run/draft.json" before publishing.
node --env-file=.env backend/eval/cli.mjs langfuse publish "$run"
docker compose -f backend/compose.yaml up -d --wait postgres redis
docker compose -f backend/compose.yaml build eval
export EVAL_IMAGE=$(docker image inspect backend-eval --format '{{.Id}}')
node --env-file=.env backend/eval/cli.mjs langfuse run "$run"
node --env-file=.env backend/eval/cli.mjs langfuse verify "$run"
node --env-file=.env backend/eval/cli.mjs langfuse queue "$run"
```

The example image tag assumes the default Compose project name. The launcher pins the image ID and uses the existing Redis cache with the separate PostgreSQL schema `visit_eval`. The commit identifies the checkout base. The image ID identifies the actual build, including local edits. Model and effort settings can be overridden with the existing environment variables. For a paired comparison, keep item versions, cache policy and grader fixed and change one stage. The launcher uses one Docker worker per run.

If ingestion is still catching up, repeat only `verify`. It reads hosted results and checks item versions, visit roots, sanitized inputs and outputs, child content, grading links and every API score. A duplicate, absent, malformed or changed result fails verification. The local `verified.json` holds inference stage time, cache hits, calls and reported cost. A live call without pricing has null cost. Stage times sum call durations and can overlap. `groups.json` pools counts within the two splits. `review.json` records field IDs and zero-based reference warning indices. The launcher keeps raw results under the ignored backend data folder.

## Review and refresh

Open the queue, identify the case by its fixture reference and compare the saved filled checklist to the corresponding local input directory. Inspect sources before looking at expected answers. In the queue record the most serious issue with the categorical score `visit_evidence_review`. Include field IDs and warning coverage in the comment. Check the matched sample as a control. Keep customer names, quotes and filenames out of comments. Any correction to the reference requires a separate reviewed revision. The publisher refuses to silently overwrite an existing item with different content.

The queue command reuses existing entries and refreshes the saved review states. Regenerate the visualizer snapshot after refreshing, specifying the complete baseline and the verified pilot directory. The visualizer imports only counts, identifiers and links. It never uses project credentials. Loading a local filled checklist is optional.

```sh
node backend/eval/cli.mjs snapshot backend/data/eval/planning-20261212-1018/release/default "$run"
(cd visualizer && npm test && npm run build)
```

## What goes into a dataset

- **Standard visits.** Mirror the [manifest](../../../test-suite/manifest.json) into one [versioned dataset](https://langfuse.com/docs/evaluation/experiments/datasets), `site-visits/standard`, with one item per synthetic visit. Record the original split of 20 development and 35 comparison visits. Both groups have now been inspected. Keep the golden material offline and reserve fresh blind visits for future generalization claims.
- **Paired tests.** Keep the [eight contrast pairs](../../../test-suite/README.md) in `site-visits/contrast` with pair ID, side and target field. Score whether the answer changes appropriately on both sides. Never add the 16 variants to standard coverage.
- **Inputs and references.** Store an opaque fixture reference and input digest. Pin the fixture revision, template hash, reference revision, split and case ID in metadata. Resolve the fixture locally and feed only its input files to the pipeline. Load expected fields, source checks and grading rules after inference. Keep approved, sanitized references in the dataset's expected output. Keep raw photos, addresses, transcripts, filenames and unrestricted free text out of hosted items. The experiment exporter omits generation content, child span payloads, status messages and score comments. Regular eval tracing without an experiment file still captures fixture payloads.

## What should change a release decision

Use the [local audit](planning-evaluation.md) for counts and keep the existing scorer fixed across variants. Follow [Langfuse's guidance on metric selection](https://langfuse.com/academy/evaluate/choosing-what-to-evaluate). A mismatch starts a review. It does not establish that the answer was unsafe.

| Priority | Status | Metric | Source or evidence | Decision | Measurability |
|---|---|---|---|---|---|
| P0 | New | Missed high-priority warnings | 13 of 35 lacked grader credit. Ten had related warnings and two had notes only. | Investigate every omission, including the combined roof-load concern on visit 27. Preserve useful extra warnings. | Compare reference IDs, then classify each disputed warning as covered, partial, notes only or absent. |
| P0 | New | Unsupported filled answers | 76 of 140 mismatches were filled. Separately, 43 fields expected missing were filled. | Prefer review when evidence is weak. Keep abstentions distinct from confident errors. | Count by status, then have a reviewer check support against original sources. Report reviewed and pending counts. |
| P0 | Existing local audit | Conflict detection and supported resolution | 14/16 detected, 10 supported resolutions, seven extra flags. Both misses concern a corrected serial. | Preserve chronology and both sources. Inspect missed disputes before trying to reduce flag volume. | Keep strict scores alongside independent labels for active, corrected, compatible and insufficient evidence. |
| P1 | Existing local audit | Photo placement, quality and identifier accuracy | 18 extra confirmed placements out of 292, 10 false approvals and 10 false alarms across 220 quality decisions, 48/48 meter identifiers matched. | Check false approvals first. Keep retake requests visible. | Compare files, status and normalized identifiers separately. Count shared quality options once per visit. |
| P1 | Existing | Checklist and verification scores | The Java runner emits 15 numeric scores on traced visits. | Identify changed fields and invalid outputs. | Retain case results and sum matched and applicable counts for each split. Avoid averaging visit percentages. |
| P2 | New | Cost and elapsed time by stage | Docker can reuse cached model responses. | Compare model and effort settings at equivalent cache conditions. | Separate hits and live calls. Report unknown cost as unavailable. |

## Experiment design

1. Use a fixed diagnostic selection of visits **09, 30, 37, 54** from development and **17, 27, 35, 48** from comparison. They cover permissions, capacity, corrected and clean serials, obstructed views, warnings, unreadable equipment and roof angles. Report coverage as **8 selected out of 55**, with scored and traced counts separate. This selection cannot estimate overall quality.
2. Extend the existing Java exporter with [OpenTelemetry experiment attributes](https://langfuse.com/integrations/native/opentelemetry/experiments). Give all Docker workers one experiment ID and name per run. Record dataset ID, pinned item ID and version, commit, image digest, model and effort per stage, prompt hashes, grader version and cache policy. Set `langfuse.experiment.item.root_observation_id` to the actual visit root span ID and propagate the item context to child spans. Keep grading on its own linked trace outside the experiment.
3. Give the visit root a sanitized output with field IDs, statuses, option IDs and evidence counts. Keep the visit trace ID in each saved score. Reconcile distinct manifest IDs, scored outputs, visit roots and score sets. Require one matched set per selected visit. Surface missing exports and duplicates explicitly.
4. On the next planned comparison, change one stage at a time and [compare the same item versions](https://langfuse.com/docs/evaluation/experiments/compare-experiments). Send disputed high-risk answers and a sample of agreements to an [annotation queue](https://langfuse.com/docs/evaluation/evaluation-methods/annotation-queues). Reviewers should inspect local sources before seeing the reference verdict. Record reference corrections in a new reviewed revision, preserving the original scores.

The default is the pilot. For a separately reviewed expansion, append `standard` to the draft, publish, run and verify commands. For contrast, first generate the paired suite with `test-suite/contrast.py`, then append `contrast PATH_TO_SUITE` to each of those commands. Contrast disables semantic grading and requires both sides of each pair to pass the target check. Queue creation is restricted to the pilot. Keep the checklist tied to the latest complete verified run even when a smaller experiment is newer.
