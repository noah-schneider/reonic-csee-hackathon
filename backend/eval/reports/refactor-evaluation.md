# Checklist refactor and evidence fixes on 55 visits

12 December 2026 · All three builds returned 55 valid checklists. **The fixes recovered all ten lost registration answers, reduced manual reviews on missing fields by 70 and restored three supported conflict resolutions.** Overall accuracy returned to the [earlier release](planning-evaluation.md) level. The same 55 generated visits have been seen before. There is no unseen holdout in this comparison.

## Answer quality

| Pooled check | Earlier release | Refactor | Fixed |
| --- | ---: | ---: | ---: |
| Applicable answers, exact status and accepted value | 1,224/1,364 | 1,215/1,364 | 1,224/1,364 |
| Key checks | 333/394 | 326/394 | 336/394 |
| Nonempty choices by value | 662/705 | 652/705 | 657/705 |
| Shared fee and connection choices, PV | 34/36 | 24/36 | 34/36 |
| Shared fee and connection choices, heat pump | 43/43 | 43/43 | 43/43 |
| Free text | 317/361 | 323/361 | 326/361 |
| Image fields | 229/278 | 229/278 | 225/278 |
| Missing fields left missing | 411/506 | 363/506 | 434/506 |
| Missing fields sent to review | 52/506 | 98/506 | 28/506 |
| Missing fields filled | 43/506 | 45/506 | 44/506 |
| Expected manual reviews matched | 31/40 | 31/40 | 29/40 |
| Conflicts detected | 14/16 | 12/16 | 13/16 |
| Supported resolutions | 10/16 | 7/16 | 10/16 |
| Extra conflict flags | 7 | 9 | 10 |
| Meter identifiers by value | 48/48 | 48/48 | 47/48 |
| Reference warnings covered | 63/94 | 69/94 | 64/94 |

**Registration.** Matching single-choice questions in parallel trade sections now carry explicit project scope. Each answer still needs its own citations and option ID. Visits 01, 08, 26, 30 and 53 recovered both PV decisions. Visit 17 still deferred both.

**Missing evidence.** The photo pass distinguishes context from a failed attempt. The existing evidence review can now identify a deferral based only on background information. This reduced unnecessary reviews but missed four expected retake statuses on visits 32, 34 and 39. The affected slots were the feed-in register, roof tile and both sides of a wall penetration. The attachment count held at 296/331 correct placements with 20 extras. OCR still matched 47/47 targets. On visit 25 the pipeline withheld a provisional meter number whose transcription the homeowner questioned.

**Conflicts.** A verified short reply can inherit its subject from a current claim. The verifier still checks identifiers against the source quote and legible photo. Disputed checkbox options retain separate evidence for review. Both registration copies on visit 29 and the equipment dispute on visit 05 recovered. Visit 46 identified the tank but missed a second heater. Visit 09 lost a distance dispute. Both meter copies on visit 37 treated the explicitly withdrawn number as historical, while the reference expected a conflict. All 23 conflict flags cited both media. The grader credited 22/35 high-priority warnings, down from 23, and 109/771 predictions as relevant.

## Paired results

The refactor lost 33 applicable matches and gained 24 against the earlier release. The fixes regained ground with 21 gains and 12 losses against the refactor, including three grading changes on identical answers. Eleven visits improved, six declined and 38 tied. Pooled accuracy rose from 89.08% to 89.74%. Resampling 55 paired visits 10,000 times gives a 95% interval of −0.32 to +1.63 percentage points for the change. Model and grader variability remain possible.

| Visits | Earlier release | Refactor | Fixed |
| --- | ---: | ---: | ---: |
| Development, 20 visits | 491/527 | 476/527 | 485/527 |
| Other 35 visits | 733/837 | 739/837 | 739/837 |

The entire net gain over the refactor came from the development visits. In the other group, five visits improved and five declined.

## Runtime and estimated API cost

| Measure | Earlier release | Refactor | Fixed |
| --- | ---: | ---: | ---: |
| Elapsed time, ten workers including grading | 2m 49s | 16m 11s | 7m 32s |
| Live requests / total | 22/1,030 | 479/1,036 | 237/1,036 |
| Recorded inference per visit, median / p95 | 0.61s / 49.92s | 136.76s / 178.74s | 62.52s / 82.36s |
| Estimated live spend including grading | $0.66 | $18.74 | $9.72 |
| Modeled inference without Redis, median / p95 | 168.75s / 351.51s | 144.23s / 207.85s | 149.02s / 198.76s |
| Estimated inference without Redis | $37.95 | $39.60 | $39.63 |
| Estimated grading without Redis | $1.42 | $1.87 | $1.95 |
| Estimated total without Redis | $39.37 | $41.47 | $41.58 |

The fixed run reused 799 requests through Redis. Live inference cost an estimated $7.77 and grading $1.95 with no retries. Cache reuse explains much of the observed speed and cost difference. Without Redis the modeled median rose 3.3%, p95 fell 4.4% and estimated total cost rose 0.3% against the refactor.

## Reproduction

The runs used the same 580 inputs and references, ten workers and concurrency limits of three for photos and blocks. They used 6.2 Sol medium for text and conflict review, 6.2 Astra low for triage and placement, Astra medium for OCR and a 5.5 medium grader. Langfuse was off. No holdout data or separate adjudication was used.

Every cache hit was matched by exact request key, stage, model and effort to a logged live request through the preceding run. All 799 hits had identical historical measurements in the two latest builds. The uncached repairs were priced separately. [Study rates](../analysis/metrics.py) retain provider input discounts. Costs are estimates from recorded tokens. The timing model schedules each photo with its OCR and each block with its completion on three lanes per stage. It adds serial calls, overlaps photos and text in both newer builds, and excludes grading, local overhead and startup.

Local exports under `backend/data/eval/` use the following pinned images. The final run's parent contains the per-visit comparison and cost records. Three unrelated controller and voice-service files changed in the workspace while the workers ran. The pinned image, pipeline sources and mounted inputs remained stable.

| Run | Directory | Docker image prefix |
| --- | --- | --- |
| Earlier release | `planning-20261212-1018/release` | `38dd855e5316` |
| Refactor | `refactor-20261212-142617/release` | `238013b978e3` |
| Fixed | `evidence-20261212-145715/release` | `e03ef8924612` |

Regenerate the paired score report from the saved exports with Node 24 and Python 3.10+ in `backend/`.

```sh
node eval/cli.mjs report data/eval/evidence-20261212-145715/release/default \
  --before data/eval/refactor-20261212-142617/release/default
```
