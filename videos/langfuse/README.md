# Site Visit Copilot × Langfuse

[Watch the one-minute submission](Langfuse-Submission.mp4) · [English captions](Langfuse-Submission.srt)

The submission uses recordings and stills from our Langfuse Cloud project. The opening and closing shots show the full Site Visit Copilot window during a scripted visit. After Effects highlights the customer's correction, the two draft calls, and the measured results. The 1080p video includes optional English captions and a short end credit. Both voices are AI-generated. OpenAI’s Ash plays the homeowner and Marin narrates.

- **0:07** The production dashboard shows that new evidence replaced three of seven checklist runs.
- **0:15** The original trace shows two calls that started drafting the old checklist after the correction arrived.
- **0:23** The agent now checks for changed evidence before drafting. In the replay, the wait for the next run fell from 30.8 seconds to 2.1.
- **0:29** Langfuse estimated 37% lower model cost for the updated session than for the original.
- **0:32** Our online evaluator scores each checklist run in code without another model call.
- **0:38** The replaced run scored zero wasted drafts.
- **0:43** The published checklist passed validation and left one field for review.
- **0:49** The checklist shows why that review matters. The customer asked for 10 kWp, which fits both 7–10 and 10–15. The agent cited the correction and left the choice to the installer.

## How a correction exposed two wasted model calls

A homeowner changes the requested solar system from 8 to 10 kWp. Why is the copilot still writing the old checklist? Langfuse showed two model calls starting after the correction arrived. We now check for new evidence before drafting and interrupt obsolete writers. In one paired live-model replay the corrected run started in 2.1 seconds instead of 30.8, and estimated model cost fell 37%. Both versions cited the correction and left the overlapping ranges for the installer to decide. Langfuse now scores each operator checklist without another model call.

The visit is scripted. The timings, model calls and scores are measured. The wait is measured from the app's acknowledgement of the correction to the start of the replacement run.

## Evidence for the team

[Corrections and cost dashboard](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/dashboards/cmxkjo7qw01mjad0f1rjm1uip?dateRange=1796947200000-1797088500000) · [Online evaluator](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/evals/v2/cmxkjgk1x0dnvad0eiwe6kphq) · [Evaluator source](../../backend/eval/langfuse/visit-outcome.ts)

These links require project access. The film stands on its own. Only aggregate outcomes and timestamps from production appear in it. The transcript line and run IDs shown in the replay belong to synthetic visits.

Three of seven production checklist runs were replaced by new evidence. One ran for 45.7 seconds in total. To find out whether we could avoid any of that work, we added a correction during decision routing on two local builds, each with a fresh visit and a cold application cache. The original build used revision `5b3c052e`. The updated build used the same base with the cancellation and tracing changes. Both used `gpt-6.2-sol`.

| 12 December 2026, UTC | [Original session](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/sessions/c1cea200-8029-4f39-83f8-f44e60a76f2b) | [Updated session](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/sessions/e8f2fbf5-d248-4500-bc3b-83fcb1d758d8) |
|---|---:|---:|
| Correction acknowledged | 14:56:37.582 | 14:59:43.428 |
| Replacement started | 14:57:08.400 | 14:59:45.557 |
| Wait for replacement to start | 30.818 s | 2.129 s |
| Writers on replaced run | [2 calls](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/traces/8a3be957242642f982c95cd328d3eb56) | [0 calls](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/traces/a957a9b595dc4971b2d22d7fb0df0cdd) |
| Live calls across both runs | 11 | 9 |
| Langfuse cost estimate across both runs | $0.158236 | $0.099750 |
| Published checklist | [Valid, 1 review](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/traces/5ab62560614d41de97a706144be2f6f8) | [Valid, 1 review](https://cloud.langfuse.com/project/cmxjg00ae00ohad0jtgrz54py/traces/1f908a8859ef4aceaa6e19bae3aa0756) |

Both original writers started at 14:56:39.007, 1.425 seconds after the correction was acknowledged. They accounted for an estimated $0.060438. The overall difference was $0.058486 because the other calls varied. These are Langfuse generation estimates for one pair, with no Redis hits. Provider billing can differ. The wait ends when the application starts the next run. Finishing that checklist takes additional time.

The local checklist exports both cited transcript segment 2 at 0:15 and left the value unset with `needs_human`. Both 7–10 and 10–15 include 10 kWp. Reducing the review count here would hide a real ambiguity.

## Monitoring

The hosted rule evaluates 100% of root observations named `site-visit-checklist` tagged `visit`, across environments. It skips grading, fixture experiments and child observations. The evaluator reads structured summaries and performs no model inference. Eight earlier roots were backfilled, and the rule picked up three more automatically. The 11 roots produced 24 verified scores.

| Score | When to investigate |
|---|---|
| `visit_superseded` | Check repeated replacements in one session. A new upload can legitimately replace a run. A false value can also mean failure, so check the root error level. |
| `stale_draft_calls` | Open any nonzero value and compare writer start times with the update. Counts uncached logical block writes and completions anywhere in a replaced run, including interrupted requests. Older roots lack this counter. The original two calls were counted directly from generations. |
| `review_fields` | Inspect published conflicts and fields needing human review against their sources. Missing fields are separate. |
| `verification_valid` | Inspect a zero on a published checklist immediately. A one confirms structural validation only. Use the [separate reference evaluation](../../backend/eval/reports/langfuse-evaluation.md) for answer quality. |

The dashboard and evaluator are live. The new draft counter and cancellation behavior take effect wherever the updated backend is deployed. In-flight requests can still incur charges.

## Reproduce

From the repository root with Node 24, use the project's ignored `.env` with `LANGFUSE_BASE_URL`, `LANGFUSE_PUBLIC_KEY` and `LANGFUSE_SECRET_KEY`. The first command reads the recorded window from Langfuse and checks score attachment, parent links, usage and cost against the recorded pair. It uses saved application timestamps for the wait. The second runs the evaluator locally without credentials.

```sh
node --env-file=.env videos/langfuse/readback.mjs
node --test backend/eval/langfuse/visit-outcome.test.mjs
```

For a fresh paid replay, start the [backend](../../backend/README.md) with an isolated development database schema, an unused Redis database, a model key and Langfuse tracing enabled. Set `SERVER_ADDRESS=127.0.0.1`, `PORT=18612`, `DEPLOYMENT_ENVIRONMENT=challenge` and a distinct `APP_REVISION`. Run the following against that local instance. It creates a synthetic visit, appends the correction during synthesis, waits for the replacement and checks the field, its citation and the run states. Repeat with a separate cold cache for another build. Timing and model responses vary.

```sh
node backend/eval/langfuse/correction.mjs 18612
```
