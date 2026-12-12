# Checklist regressions after decision routing

12 December 2026 · Docker Compose · 55 standard visits and a separate test of eight paired decisions

**Coverage was 55/55.** Every visit in the standard manifest produced a filled checklist and a valid scored result in `planning-20261212-1018/release/default`. The 24-visit replay (15 new visits and nine earlier conflict cases) belongs to an older build. Field-level totals count applicable checks.

**Keep the changes to planning, conflict review and photo verification. Keep operator review for disputed site conditions, uncertain locations and photo quality.** The steepest regression in the previous 20 visits was treating explicit permission for scaffolding as an unanswered engineering question. It recovered from 2/14 to 13/14. On the other 35 visits the largest gain was in free text. Photo quality and choice accuracy still fell on those visits.

## What generalized

The 20 visits used during development had a more recent baseline than the other 35. The first comparison below uses the [latest 20-visit version](decision-evaluation.md) on those 20 and the [previous full version](claims-evaluation.md) on the other 35. The all-55 comparison always uses the previous full version. Adding the first two baseline columns would mix software versions.

Pass 8 was selected on the 20. The other 35 stayed outside the eight passes. I inspected the first full run, fixed the structural bugs described below, then ran **one verification pass** on all 55 and froze the pipeline. The first score on the other 35 best describes transfer from the eight passes. These are familiar synthetic visits. The separate golden set was never used.

| Per-visit mean | Development 20, prior → verified | Other 35, prior → pass 8 → verified | All 55, prior → verified |
|---|---:|---:|---:|
| Applicable answers | 87.9% → 92.7% | 83.8% → 86.2% → 86.4% | 84.8% → 88.7% |
| Nonempty choices by value | 92.0% → 96.1% | 93.2% → 92.2% → 92.2% | 94.2% → 93.6% |
| Free text | 89.6% → 92.4% | 73.1% → 83.8% → 83.4% | 73.7% → 86.6% |
| Image fields | 77.0% → 85.7% | 77.6% → 77.0% → 78.4% | 77.3% → 81.0% |
| Key checks | 76.8% → 82.7% | 82.3% → 80.3% → 83.3% | 79.9% → 83.1% |

Each visit gets equal weight above. The next table pools individual checks, so visits with many applicable fields count more. Applicable answers require the right status and value on a field whose reference is neither missing nor inapplicable. Nonempty choices measure value only. A matching photo placement requires the right file in the right slot. A complete image field also requires the expected status and set of photos.

| Pooled measure | Development 20, prior → verified | Other 35, prior → verified | All 55, prior → pass 8 → verified |
|---|---:|---:|---:|
| Applicable answers | 466 → 491 / 527 | 712 → 733 / 837 | 1,171 → 1,225 → 1,224 / 1,364 |
| Choices by value | 272 → 284 / 294 | 381 → 378 / 411 | 663 → 662 → 662 / 705 |
| Free text | 113 → 115 / 127 | 186 → 202 / 234 | 283 → 319 → 317 / 361 |
| Image fields | 80 → 90 / 104 | 131 → 139 / 174 | 211 → 228 → 229 / 278 |
| Missing fields left missing | 154 → 156 / 200 | 251 → 255 / 306 | 408 → 411 → 411 / 506 |
| Conflicts found | 7 → 11 / 13 | 3 → 3 / 3 | 13 → 14 → 14 / 16 |
| Supported resolutions | 5 → 7 / 13 | 3 → 3 / 3 | 9 → 11 → 10 / 16 |
| Extra conflict flags | 4 → 3 | 7 → 4 | 17 → 7 → 7 |
| Correct photo placements | 106 → 114 / 126 | 177 → 182 / 205 | 284 → 296 → 296 / 331 |
| Extra placements | 7 → 5 | 20 → 15 | 28 → 27 → 20 |
| Whole-visit photo quality | 17 → 17 / 20 | 23 → 20 / 35 | 40 → 37 → 37 / 55 |
| Meter identifiers | 17 → 18 / 18 | 29 → 30 / 30 | 44 → 48 → 48 / 48 |
| Reference warnings covered | 22 → 25 / 33 | 38 → 38 / 61 | 62 → 63 → 63 / 94 |
| Key checks | 108 → 112 / 133 | 219 → 221 / 261 | 326 → 328 → 333 / 394 |

In the verified run on the 20, 29 applicable checks recovered and four regressed compared with the most recent version. Fourteen visits improved overall, six tied and none fell. Among the 35, 43 checks recovered and 22 regressed. Eighteen visits improved, five tied and **12 fell**. Among all 55, 79 checks recovered and 26 regressed against the older full baseline. The 10 repeated key assertions remain in the official totals.

Outside development the number of conflict flags fell from ten to seven. All three expected conflicts were found in both runs. Precision rose from 3/10 to 3/7, still below half. With only three positive examples in this group there is little information about recall on new disputes.

## What changed

- **Plans and physical facts.** An explicit offer or refusal to let the crew set up at this site answers a planning question. A conditional offer, an unknown load limit and a claim that the area is unobstructed each mean something different. The pipeline records reported permission, keeps technical feasibility open and can flag a fixed obstruction without claiming that all solutions are impossible.
- **Disputes and resolutions.** A direct contradiction can support a replacement value. A disputed site condition can warrant a conflict with no safe replacement. An incorrect premise for a decision goes into a source-referenced note. For a reported radio choice, the earlier generated explanation moves to the audit and the operator sees the reviewed caveat. The original source quotes remain available. A rejected choice keeps the premise warning for follow-up.
- **Independent checks.** The writer's original and the proposed conflict have separate indices and citations. Restoring an unchanged, verified answer requires independent support for the original and rejection of the dispute. A confirmed conflict cannot authorize a withheld choice. A checkbox keeps only individually supported options. Dismissed conflicts lose their matching flag. Confirmed disagreements sort before routine reminders at the same severity.
- **Photos.** The reviewer distinguishes the primary subject of an image, another documented use, an uncertain view and contextual evidence. Strong complementary views can coexist. An isolated point-of-use water heater cannot establish the space-heating installation. Meter checks accept grouped display digits, distinguish a serial number from a reading and reject the wrong register. A readable serial by itself cannot certify a register photo.

## Eight development passes on the same 20 visits

The previous [decision study](decision-evaluation.md) selected 17 visits for comparison and three more to diagnose false meter-merging disputes. I reused those 20 for development. They are part of the 55. Each row represents one pass with stage caching. The rows are dependent, and selection on these examples makes their gains optimistic.

| Pass | Applicable /527 | Choices /294 | Text /127 | Disputes /13 | Resolved /13 | Extra disputes | Photos /126 | Extra photos | Risks /33 | Warnings | Key checks /133 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Previous | 466 | 272 | 113 | 7 | 5 | 4 | 106 | 7 | 22 | 207 | 108 |
| 1 · Field meaning | 480 | 282 | 117 | 11 | 8 | 3 | 106 | 8 | 22 | 219 | 112 |
| 2 · Recovery and meter checks | 484 | 284 | 117 | 11 | 8 | 3 | 108 | 8 | 19 | 203 | 111 |
| 3 · Primary photo subjects | 495 | 284 | 117 | 11 | 8 | 3 | 114 | 9 | 25 | 230 | 114 |
| 4 · Separate citations and tighter placement | 491 | 283 | 116 | 11 | 8 | 3 | 114 | 5 | 25 | 229 | 113 |
| 5 · Stricter warning review | 491 | 284 | 115 | 11 | 8 | 5 | 114 | 5 | 22 | 175 | 113 |
| 6 · Shorter handover at drafting | 488 | 282 | 114 | 11 | 6 | 5 | 114 | 5 | 28 | 196 | 111 |
| 7 · Separate warning filter | 491 | 283 | 116 | 11 | 8 | 3 | 114 | 5 | 22 | 201 | 111 |
| **8 · Selected** | **492** | **284** | **116** | **11** | **8** | **3** | **114** | **5** | **25** | **229** | **113** |

Pass 3 gave the highest raw count but included a distractor and four more extra placements than the selected version. All ten workers completed both of their assigned visits. The end-of-run check saw unrelated visit-service source changes in the working directory. The image ID and all 213 mounted evaluation inputs checked out. Subsequent runs pinned the immutable image ID explicitly and recorded source drift separately.

Filtering warnings changed more than their count. Pass 5 lost three reference findings and added two conflict flags. Pass 6 raised warning coverage but lost two supported resolutions and cited only 118 of 160 routed statements. Pass 7 preserved all 1,099 saved item values, statuses and citations from pass 4. One explanatory note changed and the filter removed four warnings that had earned reference credit. I discarded all three filters. The selected version retains more operator follow-up work. Across the 20 visits, 39 of 229 warnings earned distinct reference credit. A warning absent from a short reference list may still be useful.

**Compared with the previous version on these 20**, 30 applicable answers improved and four regressed. The regressions involved the steepness of the main roof on 25, the tank position on 29, exposure on 38 and the review status of the correct tile image on 47. Scaffolding improved from 2/14 to 13/14. For the obstructed location the output withheld a categorical answer. All 18 meter identifiers matched. All three diagnostic visits retained the reported decision against merging. On the 17 primary visits, applicable matches rose from 405 to 424 of 450. The three diagnostics rose from 61 to 68 of 77.

The two missed reference disputes are both registrations on visit 37. The speaker explicitly withdrew the old meter number. Both answers used the newly installed meter's ID. The three extra flags were on visit 09, for tile type and two copies of meter location. The earlier blind reader considered the tile dispute active and the meter locations compatible. The official scores count all three extras.

The semantic grader can change a judgment on identical field content when another part of the visit changes. Between passes 3 and 4, the hot-water note on 09 changed score while its value, status, note and citations were identical. The paired report exposes these cases under `fieldChanges.sameAnswer`. They stay in the published totals.

## One verification pass after the first 55

I kept the same prompts for complete responses, the same model settings, the same source claims and the same grading rules. Four structural checks changed what reached the operator.

- Scope parsing now recognizes a numbered checklist heading only when the index and trade agree. A generic registration heading cannot close a trade by substring. Scope returned to 55/55 from 54/55 on pass 8.
- Omitted or repeated field IDs trigger at most one bounded completion request per block when automatic repair is enabled. Every requested output key has one permitted field ID. The retry sees the relevant field definitions, routed statements and evidence. It cannot change a different field or a locked entry. If the retry fails, the unresolved field goes to human review. On visit 02, scope handling removed the need to infer an excluded registration field. The only live retry was on 17. It recovered a field and cited the statement about a meter application but left the heat-pump application missing. The reference applies the answer to both trades. This remains a loss.
- An unreadable equipment plate stays available in evidence, with a retake request when there is no usable replacement. A failed detail shot can still provide the only layout view. A separate verified layout takes precedence. A legible OCR result is a minimum check and can still describe the wrong device.
- When the reviewer explicitly reports an obstruction, the blocked view cannot independently confirm a scaffolding work area. The photo and a request for another view remain accessible. Clear views still count. An obstruction elsewhere in the image can cause an unnecessary retake.

Across the 55 the verification pass removed seven extra placements. One of 39 distractors was attached for review and none were confirmed. In the first full run five were attached and two confirmed. The verified version confirmed 274 correct placements among 292 confirmations and matched 296/331 across all statuses. All 47 declared OCR strings and 48 meter identifiers matched. The meter identifiers represent 36 visits because PV and heat-pump registration can share a meter.

The fixes changed downstream requests on some visits. They recovered two applicable checks and lost three compared with pass 8. The verified version gained five net key checks, including fewer distractor assignments. One fewer conflict earned resolution credit. The changed note on 38 still warns about visible moisture damage. On 14 the proposed backyard location remained visible but was held for review. These losses remain in the totals. Selective recomputation and the visit-level grader prevent assigning every change to one code path.

## Where review is still needed

**Keep the review queue conservative.** A permission recorded from a conversation leaves load capacity and installation safety open. Preserve explicit refusals, retake requests, unresolved site conditions and warnings, even when a short reference would give more credit for an unqualified answer. Review missed issues and unsupported confident answers first. Rank and group warnings for the installer before considering whether to suppress any.

- **Photo quality.** The 35 outside development accounted for all three lost whole-visit quality checks. Across the 55, 169 options correctly passed and 31 correctly failed. Ten incorrect approvals and ten false alarms remained. A blocked view can legitimately require follow-up even if the reference calls the photograph acceptable. Exposure and distinct angles are unresolved. The 5 deliberately well-photographed visits matched all 35 placements and all 48 key checks. In the compressed 31–40 group choice matches fell from 76 to 72 of 79 and whole-visit quality from 6 to 4 of 10.
- **Changed decisions.** On the 35, key checks declined on visits 22, 40 and 48. A missing power-of-attorney or bank-details reminder cost one on 22. Photo quality cost one on 40. An extra roof view held for review and the missed angle check cost three on 48, including a repeated roof assertion. The earlier heat-pump and PV registration fields still repeat some questions.
- **Narrative answers.** The general indoor notes field matched only 14/28 overall. On the 35 it gained three and lost five. Other customer wishes gained five and lost three there. Roof-surface sets gained and lost three each. Across the 55, 382/433 routed statements overlapped a verified citation. Only 24/41 undecided statements had such a citation. Overlap says nothing about whether the note retained all qualifications.
- **Warnings.** Coverage rose from 62 to 63 of 94 references and from 21 to 22 of 35 high-priority references. Keyword coverage fell from 63 to 62 of 68. Only 104 of 593 output warnings earned distinct reference credit. The benchmarks have incomplete warning lists. Neither the uncredited warnings nor the 43 answers filled against a missing reference should automatically be dismissed as false.

### Which losses could mislead an operator?

Of the 26 previously correct applicable answers that lost credit, 18 still showed a filled answer. Nine were narrative answers that missed or changed content, four were different photo sets and five were photo-quality checkboxes. Two of those five approved exposure where the reference called it deficient. The other three withheld a quality check. There were no newly incorrect filled radio choices among the 26. Four fields became missing, three asked for review and one flagged a conflict. Among the eight new unexpected results outside applicable fields, six asked for review, one was missing and one attached a location photo that the independent reader considered compatible.

I also inspected all 13 high-priority reference warnings without semantic credit. Ten have a related output warning, with varying completeness. All four that previously earned credit belong to this group. For example, visit 10 explicitly flags possible asbestos at high priority. Visit 22 requests the authorized signers and missing bank information but leaves a specific signature unconfirmed. The missing authorization keyword on that visit is a scoring loss even though the issue appears in the handover.

On 19 the checklist answers cover the meter consolidation plan. On 37 both meter answers explain the exchange. Neither issue had a matching standalone warning. On 27 the output mentions ponding, drainage and the no-penetration request but omits the combined roof-load check for ballast and standing water. This is the clearest missed follow-up. The manual inspection does not award credit. The export includes all 13 warnings by reference index in `uncredited-high-priority.csv` and every newly failed or unexpected field in `regressions.csv`.

## Independent checks

The offline audit verified 1,811 verbatim source references and 1,548 photo references. Every one of the 1,340 valued answers had a citation. All 21 disputed fields cited both written or spoken evidence and a photo. Resolution credit requires a flagged conflict, a matching non-null value and the two sources. Citation existence cannot establish correctness by itself.

A separate GPT-5.4 reader saw the underlying visit sources and questions without the pipeline outputs or reference answers. Its judgments never changed the score. I verified the source request hashes of the previous review and reused 179 decisions, adding 14 questions across 13 requests for the first full run. Those checks cover 193 of the 194 questions selected after verification, including every reference and predicted conflict. The newly deferred outdoor-area note on 14 lacks a separate judgment. The sample targets disputes, abstentions and unexpected fills. It cannot estimate a population error rate, and the models share a provider.

- The reader judged nine of the sixteen reference disputes active, three compatible, three corrected and one insufficient. The system flagged all nine active ones. It also flagged one additional active dispute and six extra cases the reader considered compatible. Source overlap on the ten active detections verified both sides. The two official misses on 37 remain in the 14/16 recall figure.
- Among 43 fills against a missing reference, the reader saw insufficient evidence for nine, compatible sources for 30, corrections for two and active conflicts for two. The last two merit inspection even though the checklist contains an answer. Sixteen empty deferrals appeared answerable to the reader.

## Eight new controlled pairs

The [separate contrast suite](../../../test-suite/README.md#paired-decisions-and-physical-facts) holds the opening conversation, question and photos fixed within each pair. The final statement or email changes. These 16 synthetic visits use 18 photo occurrences from previously generated material. They each test exactly one question and use exact status and value checks with the semantic grader disabled. A conflict also requires both source types. They are separate from the 55.

The pre-loop image matched 12/16 targets and both endings of five pairs. The selected pass-8 image matched 16/16 and both endings of all eight pairs. All four recoveries were about access for scaffolding. They covered explicit consent, silence, a physical denial contradicted by a visible obstacle, and permission accompanied by a caution. The remaining pairs cover the presence of equipment, a superseded meter record, property identity, a metering decision and a corrected description. The independent reader identified the same five active disputes. I kept these outcomes sealed until the verification image was fixed. I did not rerun these 16 on the later structural patch. This is a focused sensitivity test built around known failure modes and reused photos.

## Reproduction and limits

Use the [Docker instructions](../README.md#full-suite-claim-and-abstention-report). For an existing set of exports, from the backend directory, run the following local checks. The first command compares the 55 with the previous full run. A shorter baseline matches only common visit IDs. Save the first paired report before running another comparison in the same folder.

```sh
node eval/cli.mjs report "$verified/default" --before "$previous55/default"
cp "$verified/default/paired.json" "$verified/paired-all.json"
node eval/cli.mjs report "$verified/default" --before "$previous20/default"
node eval/cli.mjs test
```

The development set was 02, 05, 07, 08, 09, 16, 20, 25, 29, 30, 37, 38, 41, 43, 44, 46, 47, 50, 53 and 54. The 35 are the complement. The paired report lists field-level recoveries and losses, unexpected results and unchanged-answer grade flips in `fieldChanges`. The `visitChanges` section computes means only over visits with that measure and lists gains and losses. It rejects changed denominators.

The regular Docker runs used GPT-6.2 Sol at medium effort for synthesis and conflict review with source images, GPT-6.2 Astra at low effort for vision and medium for OCR, and GPT-5.5 at medium for semantic grading. The 580 mounted evaluation files matched the previous full run. All 55 upstream claim sets and OCR outputs were identical. The immutable verification image was `sha256:38dd855e5316502d5cd4653d69e1a3b262b4e9393cf45d69741bf69144f46418`. No errors, missing outputs or source drift appeared in that run.

The first full run took 6 minutes 46 seconds and verification took 2 minutes 49 seconds with ten workers. Only 22 of 1,030 verification requests were live, including four grading calls. Those durations describe a warm cache. The eight development passes, two full runs and both contrast arms used 954 live calls with one retry. At the repository's study rates the estimated incremental cost was $30.87 including $3.38 for grading and $0.66 for the verification pass. The independent checks additionally consumed 232,687 input and 15,638 output tokens across 29 calls, excluded from the estimate. These figures are estimates from recorded usage and exclude earlier work and unmeasured overhead. No production latency or invoice claim follows from them.
