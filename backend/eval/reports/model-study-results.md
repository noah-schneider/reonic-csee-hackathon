# Which models to use for site visits

12 December 2026 · 12 paired generated visits · 71 photos · 144 completed Docker evaluations

**Keep the mixed pipeline and enable original photos for disputes.** Use 6.2 Astra at low effort for photo selection and placement and medium for detail reading. Keep 6.2 Sol medium for extraction, synthesis, conflict review and verification. The mix got every final meter ID right and correctly confirmed 65 of 66 photos for an estimated $0.634 per visit. Full 6.2 Astra is the quality option if twice that cost is acceptable. Its three additional key checks included one more supported conflict resolution. It confirmed one fewer correct placement and made one more extra placement.

## Results on the same twelve visits

The [protocol and benchmark predictions](model-study.md) were saved before the comparisons. The original mix used observations alone for disputes. “Mix + originals” changes image access in the detector and verifier. Every other row uses the named model across the inference pipeline with direct images, low triage and placement, and medium reading and reasoning. High Sol raises those efforts to high. Lightweight scope and repair stay low. A fixed GPT-5.5 medium judge is separate in every run.

| Inference | Keys /87 | Applicable /318 | Found /10 | Resolved /10 | False flags | Placed /74 + extra | OCR /24 | IDs /11 | USD/visit | Median s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Original mix | 75 | 294 | 6 | 4 | 3 | 66 +2 | 24 | 11 | $0.609 | 128.4 |
| Mix + originals | 75 | 294 | 6 | 4 | 3 | 66 +2 | 24 | 11 | $0.634 | warm |
| 6.2 Astra | 78 | 295 | 7 | 5 | 3 | 66 +3 | 24 | 11 | $1.267 | 117.5 |
| 6.3 Astra | 74 | 286 | 6 | 5 | 2 | 66 +6 | 24 | 9 | $1.504 | 119.6 |
| 6.2 Sol | 72 | 286 | 6 | 4 | 1 | 61 +4 | 24 | 9 | $0.347 | 120.5 |
| 6.2 Sol high | 71 | 279 | 6 | 4 | 3 | 65 +4 | 24 | 9 | $0.416 | 178.3 |
| 6.1 Terra | 70 | 288 | 6 | 5 | 0 | 62 +7 | 22 | 9 | $0.168 | 118.4 |
| 6 Luna | 63 | 254 | 5 | 5 | 3 | 59 +7 | 24 | 8 | $0.020 | 81.5 |

Keys are the suite’s weighted-by-count checks of specific answers, risk terms and unassigned distractions. Two item checks repeat. Applicable answers require matching status and value on expected filled, disputed or review items. A resolution requires a matching nonempty answer and conflict status, with both a cited photo and an actual passage from the transcript or an attached document. All flagged conflicts had both sources. These checks verify traceability and reference agreement. They cannot establish entailment or adjudicate inconsistent fixtures.

| Inference | Choices /179 | Free text /73 | Status /660 | Placement with status /74 | Correct confirmations | Photo quality /12 | All IDs correct /7 visits | Risks covered /16 | Warnings credited |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Original mix | 172 | 65 | 598 | 65 | 65/66 | 11 | 7 | 12 | 15/134 |
| Mix + originals | 172 | 65 | 598 | 65 | 65/66 | 11 | 7 | 12 | 15/134 |
| 6.2 Astra | 174 | 65 | 601 | 64 | 64/66 | 11 | 7 | 13 | 16/129 |
| 6.3 Astra | 171 | 65 | 587 | 57 | 57/60 | 11 | 6 | 16 | 18/166 |
| 6.2 Sol | 167 | 68 | 594 | 60 | 60/63 | 9 | 6 | 12 | 15/118 |
| 6.2 Sol high | 162 | 64 | 588 | 61 | 61/64 | 7 | 6 | 15 | 17/130 |
| 6.1 Terra | 171 | 68 | 596 | 56 | 56/60 | 9 | 6 | 11 | 14/93 |
| 6 Luna | 160 | 49 | 561 | 53 | 53/57 | 9 | 5 | 8 | 10/59 |

A placement is one filename and slot pair. A photo can serve multiple slots. Correct confirmations require both the pair and the filled status. The denominator is all confirmed pairs, including extras. OCR checks 24 declared strings in 10 photos against legible readings on the same image, including device IDs, codes and display values. It allows adjacent labels and units, preserves leading zeros and decimals and gives no partial credit. IDs count the exact final value separately from status. All variants selected the correct trade scope on all 12 visits. Warning credit is a one-to-one reference match. The low credited fractions warrant human review even when coverage is high.

## Does access to the photographs help?

The five paired review and diagnostic variants matched the original upstream request keys on **12/12 visits each** for extraction, photo analysis, OCR, scope and synthesis. With the full observations and original images, 166 of 184 inference calls were served from the application cache. All 184 original control calls were live.

| Conflict review | Found /10 | Resolved /10 | False flags | Keys /87 | Detector median s | Detector USD/visit |
|---|---:|---:|---:|---:|---:|---:|
| Original observations only | 6 | 4 | 3 | 75 | 1.77 | 0.014 |
| Sol medium with originals | 6 | 4 | 3 | 75 | 3.59 | 0.036 |
| Sol high with originals | 6 | 4 | 3 | 75 | 4.52 | 0.037 |
| 6.3 Astra medium with originals | 7 | 4 | 2 | 75 | 3.49 | 0.139 |
| Summaries withheld, no originals | 2 | 1 | 0 | 72 | 1.42 | 0.011 |
| Summaries withheld, with originals | 7 | 4 | 3 | 75 | 3.33 | 0.033 |

The original-image path is useful when the upstream reader misses evidence. **It produced no aggregate gain with intact observations.** In an additional Docker experiment, the detector alone lost descriptions, visual facts and OCR. The rest of the evidence pipeline stayed intact, with the corresponding image policy in the verifier. Restoring access to images recovered five detections and three resolutions while adding three reference false alarms. This artificial stress test does not measure typical production improvement. It cannot recover an image already rejected as unusable. Review prioritizes cited disputes, skips ambiguous filenames and stale associations, and caps attachments at 16 images and 24 MiB. Operator edits retain precedence.

The two reviewer swaps were exploratory follow-ups with Sol medium verification. The one extra detection and one fewer false alarm with 6.3 Astra both came from visit 09. It raised scaffolding for review while withholding the value, and avoided a tile-type flag. There was no additional supported resolution. Paying for this swap by default is hard to justify.

## Where the scores come from

| Inference | Earlier /23 | Regular /20 | Compressed /23 | Well-framed /21 | Visits won / lost vs original | Key change excluding one visit, pp |
|---|---:|---:|---:|---:|---:|---:|
| Original mix | 16 | 20 | 19 | 20 | 0 / 0 | 0.0 to 0.0 |
| 6.2 Astra | 18 | 20 | 19 | 21 | 4 / 1 | 2.5 to 5.1 |
| 6.3 Astra | 15 | 19 | 20 | 20 | 2 / 3 | -2.6 to 0.0 |
| 6.2 Sol | 16 | 19 | 18 | 19 | 1 / 3 | -5.1 to -1.3 |
| 6.2 Sol high | 17 | 18 | 16 | 20 | 1 / 4 | -6.6 to -2.5 |
| 6.1 Terra | 16 | 20 | 17 | 17 | 0 / 3 | -6.6 to -2.7 |
| 6 Luna | 11 | 16 | 17 | 19 | 0 / 6 | -15.4 to -11.4 |

The four earlier visits contain seven of ten conflict fields. The three regular visits have two, the three compressed visits have one, and the two well-framed visits have none. The latter supply 17 of 24 OCR targets. The final column shows the smallest and largest paired percentage-point change after omitting each visit in turn. These are sensitivity checks, not confidence intervals. The mixed configuration with originals tied the original in every visit on keys.

- **09, garage.** The speaker puts the meter inside the garage. [The photograph](../../../test-suite/cases/case-09/input/photos/IMG_2663.jpg) shows a cabinet on what appears to be the exterior wall beside its open door. Both registration forms repeat the location. Those two defensible questions plus a tile dispute account for all three default false flags. The missed reference conflicts concern scaffolding and precise neighbour clearance, which are difficult to resolve from perspective alone.
- **37, replacement meter.** The homeowner explains that the number belongs to last year’s bill and that the meter was replaced. The mixed pipeline returned the current number for both trades, although the reference expects two conflicts. Terra missed both serials on the exchange slip. The other models could read those strings yet some still withheld the final ID.
- **05 and 46, hot water.** The default caught both disagreements and declined to choose an answer. Full 6.2 Astra resolved 46 against the reference. High Sol also confirmed a shop vacuum as part of the current heating system on 46. It was the only full pipeline to confirm a designated distraction. Luna’s detector failed once on 09, so the pipeline retained the draft. The result remains in the scores.

No disputed reference was changed, removed or rescored to improve a result.

## What transferred from public evaluations

- **Reading digits.** [Roboflow RF-OCRv2](https://playground.roboflow.com/evals/ocr) reported 89.0% for high Sol, 88.3% for high 6.2 Astra and 84.4% for high Terra. Our Sol variants and both Astras tied at 24/24. Terra missed two strings. Luna also read 24/24 yet got only 8/11 final IDs. The reading test has little headroom and does not settle which model should associate a reading with a particular device. Only high Sol in this study used high OCR effort.
- **Joint reasoning.** The [6.3 release](https://openai.com/index/introducing-gpt-6-3-astra/) raised expectations for image interpretation. [Artificial Analysis MMMU-Pro](https://artificialanalysis.ai/evaluations/mmmu-pro), checked as a supplementary comparison, lists about 89% for 6.2 Astra and 88% for 6.3 at max. Neither name nor release order predicted a local improvement. 6.3 covered all 16 risk references but generated 166 warnings, of which 18 earned distinct credit. Its placement status fell by eight matches versus the mix.
- **Extraction and effort.** The warning in [ExtractBench](https://arxiv.org/abs/2602.12247) applies here. Every saved output validated while key checks varied from 63 to 78. Moving all Sol stages to high recovered four photo pairs, lost one key check, added two false alarms and took 58 seconds longer at the median. Greater effort did not resolve more disputes. The expectation of a bigger performance gap between compressed and well-framed photos than between models was inconclusive. The underlying tasks differ, and the mix placed 10/11 versus 17/17.
- **Cost.** Terra cost about 73% less than the image-backed default. It tied on the three regular visits, led jointly on free-text matches and had no false conflict flags. It lost five keys and made seven extra placements. It is the budget candidate for drafts with operator review. Luna cost about 97% less and lost 12 keys. Neither should autonomously confirm a meter or approve a photo. Model differences in a full pipeline can come from several stages, so an isolated Terra text substitution remains unproven.

## Independence and reproducibility

The grading design follows the bias concerns documented in [MT-Bench](https://arxiv.org/abs/2306.05685) and [JudgeBench](https://arxiv.org/abs/2410.12784). The evaluator opens answers and provenance only after inference. It rejects a judge matching a recorded fixture or candidate model, strips candidate identity, and keeps deterministic checks on IDs, numeric content, status, files, quotes and slots. Set `EVAL_GRADER_MODEL=off` for deterministic-only evaluation. Under that setting non-identical paraphrases and semantic flag matches earn no judge credit. No public benchmark establishes judge accuracy on these checklists.

A separate GPT-5.4 reader inspected the 71 photos with no case name, expected value, filename or candidate output. A later comparison checked the independent descriptions against claims. It matched 21/24 declared strings, confusing characters on the exchange slip in 37 and the decimal point in 54. It raised 40 image questions including six possible contradictions, plus nine transcript questions. Missing detail in a description does not prove a false reference. These findings are for adjudication only. The OCR matcher was clarified to accept a separate unit next to a complete token, uniformly across all saved readings. Neither the inference outputs nor reference values were changed.

Existing fixtures retain their original Sol and Astra provenance. New generation defaults to separate writing and auditing, and records the model names. All evaluators are still from one provider. Shared training and inherited fixture selection can still bias results. This is one pass per configuration on known generated inputs. A blinded field expert and unseen real visits would be necessary to claim real-world accuracy. The golden set was left untouched.

**Access.** All five project IDs accepted text and a high-detail image with strict JSON output on Chat Completions. The probes succeeded at low, medium, high and xhigh for `gpt-6.3-astra`, `gpt-6.2-astra`, `gpt-6.2-sol`, `gpt-6.1-terra` and `gpt-6-luna`. Only the latter two candidates accepted none. All five rejected max on this endpoint. The [protocol](model-study.md) links the API pages and documents missing comparisons. Effort availability does not imply a measured quality result at that effort.

**Timing and prices.** Cold medians exclude grading, container startup and fixture auditing. Concurrent workers and provider traffic can affect them. The 7.0 s mixed replay used a warm application cache and cannot be compared to cold times. Reused calls use the identical previously measured request for estimating standard inference cost. USD estimates use input, provider-cached input and output tokens at the dated short-context rates in [the summarizer](../analysis/metrics.py). Extra cache-write charges, failed partial work and other provider adjustments are excluded. The 144 completed evaluations account for an estimated $55.84 of live inference and $1.83 of semantic grading, excluding probes, independent audits and operator runs. This is an estimate, not an invoice.

**Reproduction.** Follow the [Docker commands](../README.md#paired-docker-model-study). The study used trace export off and matched the input fingerprints after all workers finished. Two slow workers were split across additional shards after their first four completed visits. Each variant contributed one completed evaluation per case. Full model swaps had no application cache hits. The runner now uses a study-specific key prefix in addition to the model, effort, prompt, schema and image identity. The five existing operator visits were run separately and replayed without credentials. All five produced identical fills without a live call. Progress counts the 12 image-backed default outputs and these five operator outputs only once each, retaining the previous observations on the other 38 visits.
