# Claim reconciliation on 55 site visits

12 December 2026 · Docker Compose · 349 photographs · 5,623 transcript segments

**The pipeline found more disputed fields and also raised more false alarms.** Keep operator confirmation for disputed answers. On the 17 visits with comparable earlier exports, the new pipeline passed two more key checks but lost 12 applicable answers overall. The largest loss was in free text.

## What changed

The pipeline collects verified passages, transcript times, document lines, photo facts and legible readings before it maps answers to the checklist. A separate comparison step checks chronology, active disagreement, compatible evidence and insufficient evidence. Its 4,347 source claims yielded 10 corrections, 5 proposed contradictions, 206 complementary pairs and 110 uncertain comparisons. These are leads for downstream reviewers. They concern pairs of raw claims and need not correspond one-to-one to checklist conflicts.

The field reviewer now checks blank and previously undisputed free-text fields against statements and original photographs. It may keep existing prose or withhold the value. The evidence verifier evaluates checkbox options independently, preserves supported choices, rechecks dependent fields and protects operator edits. The grader converts compatible metric measurements with decimal arithmetic while keeping register codes and IDs exact. It still requires a positive semantic judgment for paraphrases.

## Strict results

| Measure | Result | Interpretation |
|---|---:|---|
| Valid exports | 55/55 | Trade scope also matched on all 55 |
| Key checks | 326/394 (82.7%) | Includes 10 repeated item checks |
| Applicable answers | 1,171/1,364 (85.9%) | Status and value both matched |
| Nonempty choices | 663/705 (94.0%) | Value only |
| Free text | 283/361 (78.4%) | Status and value |
| Missing fields | 408/506 (80.6%) | 59 sent to review, 39 filled |
| Detected disagreements | 13/16 (81.3%) | 17 more fields flagged outside the reference |
| Supported resolutions | 9/16 (56.3%) | Matching conflict status and nonempty value, with two sources |
| Conflict precision | 13/30 (43.3%) | Reference agreement on fields flagged as disputed |
| Correct photo placements | 284/331 (85.8%) | 28 extra filename and slot pairs |
| Correct confirmations | 260/282 (92.2%) | Both slot and filled status must match |
| Photo quality checks | 40/55 | Every quality option matched for that visit |
| Declared OCR strings | 47/47 | Only predefined readings, often repeated across views |
| Exact final meter IDs | 44/48 | Two withheld, two correct strings with additional qualifiers |
| Reference warnings covered | 62/94 | Only 97 of 581 output warnings received distinct reference credit |

The audit resolved every citation for 1,324 valued answers, 1,615 quoted passages and 1,663 photo references. All 30 disputed fields cited a statement or document and a photograph. A valid citation proves the evidence exists. It does not prove that the interpretation is correct.

The three missed reference fields came from two visits. On 05, the pipeline flagged the disagreement about a water tank in notes while leaving the supply question for review. On 37, both registration fields used the correct replacement ID after the old number was withdrawn. The reference still expected two active disputes. On 46 both hot-water options matched, where the previous verifier withheld both. On 09 the new reviewer detected both scaffolding and clearance concerns without claiming a safe value for either.

The independent option check was exercised in the run, but no final checkbox required pruning a subset. The new numeric guard did not add credit to any semantic match in this run. Both mechanisms have targeted tests. The earlier doorway example on 09 now uses 2.00 m directly. The new score there cannot be attributed to conversion. One designated distraction on 39 was confirmed as a scaffolding view. Two other distractions stayed under review.

## Same 17 visits before and after

The comparison uses the 12 image-backed mixed-model exports and five operator exports from the earlier study. It excludes other model variants, duplicate replays and earlier visits graded under different configurations. Both groups used Sol 6.2 medium for text, Astra 6.2 low for triage and placement and medium for OCR, and GPT-5.5 medium for grading. References are unchanged. This is a paired observational comparison, with one run per version and no claim of statistical significance.

| Measure | Earlier | Updated |
|---|---:|---:|
| Key checks | 97/117 | 99/117 |
| Applicable answers | 413/450 | 401/450 |
| Expected conflicts found | 7/12 | 9/12 |
| Supported resolutions | 5/12 | 6/12 |
| Extra conflict flags | 3 | 6 |
| Choice values | 240/248 | 243/248 |
| Free text | 97/109 | 83/109 |
| Photo placements | 93/107 + 5 extra | 93/107 + 5 extra |
| Exact meter IDs | 14/15 | 13/15 |

Of the 16 formerly passing free-text fields that failed this time, some omitted material facts during synthesis. On 53 the extracted claims explicitly state the requested indoor and outdoor locations. The final notes instead describe obstacles and equipment. Other misses warrant grader review. For example, on 37 the new answer still requests coordinated installations and staggered crew arrivals, yet it received no credit. Two previously failed free-text checks passed.

The next priorities are preserving explicit customer decisions in the destination fields and separating a physical observation from the decision it might influence. Six extra flags were on the meter-merging question. Evidence of distinct meters does not by itself establish what should be merged.

## Independent source review

After each visit finished, a separate GPT-5.4 reader received the original photographs, speaker statements, documents and relevant question wording. It saw no candidate answers, expected values, statuses, filenames or model identities. Selection covered disputes and review statuses on either side plus unexpected fills of missing fields. Across 55 visits it reviewed 214 fields. Four visits had no selected fields. All request hashes were verified. This is a second opinion from the same provider on synthetic inputs. It cannot catch a conflict both the candidate and the reference missed outside selection.

- Of the 16 reference conflicts the reader supported 9 active disagreements, saw 3 corrections, judged 3 compatible and found 1 inconclusive.
- Of the 17 extra conflict flags it supported 2 and considered 15 compatible. Among the 3 missed reference fields it found 1 active disagreement and 2 corrections.
- Of 120 explicit empty deferrals, 80 had a matching independent basis and overlapping cited sources. The reader thought 25 were answerable. Another 15 remained unverified. One ruling on 10 called a question undecided yet answerable through a “Not sure” option. The consistency check left that ruling unverified.
- The reader classified both old meter references on 37 as corrected, yet misread a character in the current ID. Exact values and strict labels stayed unchanged.

## Reproduction and limits

Follow the [Docker and source review instructions](../README.md#full-suite-claim-and-abstention-report). All 55 manifest visits completed once in the same built image with trace export disabled. The original source, template, terminology and fixture hashes are in the results archive. The golden holdout passed its fingerprint check. Two local configuration defaults for grading and transcription changed during the running evaluation, after image build. Only those default identifiers differed at verification. The workers used explicit fixed grading settings and supplied transcripts. The runs do not evaluate speech recognition or a different default grader.

Median inference time was 156.9 seconds per visit, including contention and retries, excluding grading. After a T3 restart, the workers continued and the completed checks were preserved. One worker finished before its final usage log could be recovered. The 54 complete logs contain 968 stage requests including grading, 183 application-cache hits and 21 retries. Estimated live charges at the study's standard token rates were $30.21 for inference and $1.47 for grading on those 54 visits only. The estimates exclude case 49, independent review, cache-write charges and any unreported failed work. The separate review used 845,549 input and 111,815 output tokens across 51 requests. These figures are not a bill.

The full results include saved fills, per-visit scores, comparison records, citations, blind decisions, strict summaries, measured usage coverage, input hashes and a CSV of the 55 visits. Progress uses each updated default output once. No reference was relabeled, excluded or changed on the basis of these results.
