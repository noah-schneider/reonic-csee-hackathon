# Generalization of the evidence fixes

The [frozen holdout](PROTOCOL.md) contains 24 new synthetic visits with 193 preselected checks. These are short visits with one photograph each. A later [matched comparison](views/PROTOCOL.md) changes the photograph on 16 of those same visits. The two experiments answer different questions. Do not pool the visits or reuse the results for model selection.

## First use of the 24 visits

| Exact status and value | Before | Fixed |
| --- | ---: | ---: |
| All selected fields | 171/193 | 181/193 |
| Excluding missing references | 128/142 | 131/142 |
| Common decisions across both registrations | 19/24 | 24/24 |
| Deliberately different decisions | 12/12 | 12/12 |
| One trade decided, the other pending | 10/12 | 10/12 |
| Single-trade decisions | 18/18 | 16/18 |
| Missing views left missing | 21/25 | 25/25 |
| All missing fields left missing | 43/51 | 50/51 |
| Explicitly pending choices and retakes | 20/23 | 21/23 |
| Disputes detected | 10/11 | 11/11 |
| Disputes with the correct resolution | 7/11 | 10/11 |
| Non-disputed device controls | 11/11 | 9/11 |
| Other ordinary decisions | 24/24 | 22/24 |

The rows overlap. The denominators count fields, including repeated registration copies. The fixes recovered all shared decisions in six households and eliminated seven extra review requests on missing fields. Both builds filled one missing field. Neither applied one trade's answer to a deferred trade, though both marked two pending choices inapplicable. On nine disputed visits the number with every affected field resolved rose from five to eight. Neither build falsely flagged a conflict on the 11 non-disputed device controls.

The net gain was 5.18 percentage points (88.60% to 93.78%). Sixteen fields improved and six regressed. Ten visits improved, two declined and twelve tied. Giving visits equal weight gives 89.14% and 94.35%. The paired visit bootstrap interval for the pooled change spans 0.00 to +10.20 points. Seven of the ten net gains were on missing fields. German checks went from 81/89 to 87/89, English from 90/104 to 94/104. The case mix differs by language.

The original photos made appliance identification particularly easy. The fixes gained three disputed hot-water answers and lost both copies of a corrected meter number on one visit. All visits have now been seen. The study has no human adjudication, no field photographs and no estimate of variation across repeated model calls.

## Do large equipment labels make this too easy?

**The clear photos overstated performance on the device questions.** On the same 16 visits with less explicit photographs, the fixed build scored 13/20 on the targeted device answers, behind the earlier build at 16/20. Other selected fields improved from 100/113 to 108/113, which makes the aggregate comparison look more favorable.

| Matched checks | Original before | Original fixed | Harder before | Harder fixed |
| --- | ---: | ---: | ---: | ---: |
| Water equipment | 5/8 | 8/8 | 4/8 | 5/8 |
| Meter identifiers | 11/12 | 9/12 | 12/12 | 8/12 |
| All device answers | 16/20 | 17/20 | 16/20 | 13/20 |
| Visits with all device answers correct | 12/16 | 14/16 | 12/16 | 10/16 |
| Disputed device answers | 6/10 | 9/10 | 7/10 | 8/10 |
| Non-disputed device answers | 10/10 | 8/10 | 9/10 | 5/10 |
| Registration decisions, all statuses | 42/48 | 46/48 | 40/48 | 46/48 |
| Missing fields left missing | 29/32 | 31/32 | 30/32 | 31/32 |
| All selected fields on the same visits | 117/133 | 124/133 | 116/133 | 121/133 |

**Equipment.** A separate GPT-5.4 reader saw individual photos without filenames, text or targets. It transcribed type or capacity markings in 8/8 original appliance views and none of the replacements. The fixes resolved four of four original equipment disputes and two of four with less explicit views. In 210 and 216 the fixed build withheld a subtype for an under-sink heater. In 211 it kept the tank and missed the disputed second device. The reference describes the intended installation. A photo alone may reasonably leave a subtype open. Compare [211 original](cases/case-211/input/photos/20260521_170052.jpg) and [211 replacement](views/case-211.jpg).

**Meters.** The independent reader recovered all eight serials in both sets. The fixed build resolved all six disputed meter fields on the harder views. Its other four misses contained no wrong serial. It marked one PV registration inapplicable (205) and withheld three answers after dismissing apparent disputes involving another property or a removed meter (207 and 208). The correct serial was present in the OCR output in all four cases. This tests realistic label density and placement, with limited evidence about unreadable meters.

**Interpretation.** Five of seven device misses on the harder photos were requests for review, one was an exclusion and one was an incomplete selection. Across the 133 selected fields, the fixed build gained eleven and lost six. The paired 95% interval for the change spans −3.73 to +10.29 percentage points. The photos were regenerated. Framing, lighting, occlusion and other visual details changed together, so this cannot isolate the effect of lettering. The same conversations and labels were reused. This second check adds no independent households.

## Verification and cost

[Scores by visit and field](scores.csv) include both builds. Empty replacement columns indicate visits outside the matched comparison. [Offline commands](../../backend/eval/README.md#frozen-holdout) verify the hashes, score populations, quotes, uploaded photos and conflicts. The original 55 visits and golden set remain separate. No pipeline or reference adjustments followed the scores.

Both pinned builds completed 24/24 original and 16/16 matched visits with valid checklists. They used 6.2 Sol medium for text and conflict review, 6.2 Astra low for triage and placement, Astra medium for OCR, eight workers, local deterministic scoring and no Langfuse. The first paired run took 8m 07s, the matched run 5m 25s. Combined estimated live pipeline spend was $12.88 at [study rates](../../backend/eval/analysis/metrics.py), excluding image generation and independent reading. Shared cache use makes elapsed times unsuitable for cold latency comparisons.
