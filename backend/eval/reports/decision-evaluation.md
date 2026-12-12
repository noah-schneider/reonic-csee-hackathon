# Customer decisions and photo disagreements

12 December 2026 · Docker Compose · 20 previously scored visits

**Keep the decision routing and require operator confirmation for disputed or physically uncertain answers.** The final pass preserved substantially more free text. It raised fewer false alarms but missed more expected conflicts. The first pass had the highest count of applicable answers, and the final pass recovered important measurements. Neither is a clear winner on every measure.

The primary comparison uses the same 17 visits as the [previous paired analysis](claims-evaluation.md#same-17-visits-before-and-after). A separate diagnostic group uses visits 07, 20 and 30, selected because all three previously raised extra disputes about merging meters. Both groups were fixed before this run. The baseline is the most recent 55-visit export. These are development results on synthetic cases, with one run per version. The first pass improved narrative coverage but lost measurements and warning details. I revised the block writing instructions once to keep units, separate dimensions, qualifications and actionable warnings, and distinguish physical feasibility from intent. The final pass used the same visits. The table shows both passes to expose this selection effect. These results cannot establish generalization to new visits or separate the effects of individual changes.

## Same 17 visits

| Measure | Previous | First pass | Final |
|---|---:|---:|---:|
| Applicable answers | 401/450 | 411/450 | 405/450 |
| Free-text answers | 83/109 | 94/109 | 96/109 |
| Nonempty choices by value | 243/248 | 241/248 | 233/248 |
| Expected conflicts found | 9/12 | 8/12 | 7/12 |
| Supported resolutions | 6/12 | 6/12 | 5/12 |
| Extra conflict flags | 6 | 6 | 4 |
| Key checks passed | 99/117 | 95/117 | 98/117 |
| Reference warnings covered | 19/25 | 14/25 | 18/25 |
| Matched missing fields | 144/185 | 144/185 | 141/185 |
| Unexpected fills on missing fields | 22 | 21 | 22 |
| Photo placements | 93/107 | 93/107 | 93/107 |
| Extra photo placements | 5 | 5 | 4 |
| Declared OCR strings | 24/24 | 24/24 | 24/24 |
| Exact final meter IDs | 13/15 | 14/15 | 14/15 |
| Median inference seconds | 69.9 | 60.3 | 60.9 |

Free text improved from 76.1% to 88.1%. On visit 53 the final answer included the indoor location by the red toolbox, the outdoor gravel area by the white gate, and the undecided wall entry. On visit 44 it preserved the instruction to leave the house roof empty. The revised wording recovered the staircase and doorway widths and ceiling height on 05 and distinguished the main roof pitch from the flat garage on 25.

Conflict recall fell from 9/12 to 7/12. Precision against the field labels moved from 9/15 to 7/11. On 05 and 09 the final answer requested human review for hot water and scaffolding. On 37 the replacement meter ID still appeared in both registration fields after the previous number was withdrawn. Both count as misses under the unchanged reference. On 38 the indoor notes were filled without a conflict. On 46 the dispute was detected but the selected hot-water options were incomplete.

**Most of the choice regression concerns scaffolding.** On the primary visits the field matched 10/11 previously and 2/11 after the final change. Eight previously matched answers now request review, as do the three diagnostic visits. The references often accept homeowner permission as sufficient. The final model also asks for physical feasibility evidence. On 09 the first pass answered yes despite describing an obstructed site. The final pass requested review and preserved the obstruction in the note. Separate permission from physical feasibility in the template or establish a consistent labeling rule with installers before automating this decision. The scores above keep every original label.

## Three diagnostic visits

On 07, 20 and 30 both revised passes matched the meter-merging decision while retaining the disputed count in a note. The final pass matched all three meter IDs including the printed label on 07. Extra conflict flags fell from four to zero, but the only expected dispute, cabinet replacement on 07, became a request for review. Overall the final pass matched 61/77 applicable answers and 10/16 key checks, compared with 58/77 and 8/16. This group was selected for known failures and should not be used to estimate performance on new visits.

## Source coverage

All 20 final exports validated. The previous and revised runs had identical source claims, comparison links and OCR readings for each visit. All 515 valued answers had citations. The audit resolved 717 quoted passages and 625 photo references. All 11 disputed fields had both a photo and a statement. Reference warnings still had gaps, with 22/33 covered and 37/207 emitted warnings credited.

Both passes directed the same 160 statements to the same fields. The final answers cited overlapping text at the same source location for 138/160, including 21/23 ambiguous and 10/18 undecided claims. Seven premise notes survived into the final checklist. Quote overlap does not establish that the answer preserved the intended meaning. The 55-visit offline replay tested the inputs to this stage, without generating or scoring fresh answers.

## What changed

- Before filling a block, a separate request selects indices of statements relevant to each narrative field. The writer sees the original source, time, interpreted meaning and certainty. A request can still be meaningful when the equipment name is vague. Conditional wishes and open decisions must retain their qualifications. An ambiguous destination only affects the statement in question. The router cannot set answers or verify them.
- A disagreement about the assumption behind a decision goes into a source-referenced note. It cannot change the decision or add supporting evidence. A direct dispute takes precedence. Partial withdrawals use a verbatim excerpt for the remaining assertion. The verifier still checks citations and the proposed resolution separately.
- Meter comparisons recognize separated number labels without dropping serial prefixes. Current document claims participate in the comparison. Disagreements repeated in notes with the same statement and covered photographs are deduplicated regardless of image order.

## Run controls and cost

All three runs used Sol 6.2 medium for text and source comparison, Astra 6.2 low for triage and placement, Astra 6.2 medium for OCR and GPT-5.5 medium for grading. No new blind adjudication was used to change scores. The earlier failed attempt produced no scores and was isolated in a separate directory. After the spending limit was raised the original project key worked. No credentials were replaced.

The first pass logged 139 live requests of 380 total and an estimated $4.93 including grading. The final pass logged 120 live requests of 381 total and an estimated $4.82. The combined estimate is $9.75 using the study rates. It excludes previously cached work, failed attempts, connectivity checks and any cache-write fees. No retries were logged on either successful pass. Median timings exclude grading and reflect warm caches and different contention, so they do not establish an uncached speed improvement.

The first and final Docker image IDs were `628edc507d5dd035f972c830d7ae22cfdc94c94d24c8b1ec42e8a14ddfd2f6b8` and `dfbf0b29da6ee506365949ccb7126485ec4df904fdec7684977a593561e72a7f`. The [Docker instructions](../README.md#1-docker-compose-preferred) describe the worker and output format. The results archive contains the frozen cohort and environment settings in `run.json`, source and fixture hashes, the baseline and both sets of revised exports, per-field changes, route citations, usage totals and checksums. No API credentials or raw logs are included.
