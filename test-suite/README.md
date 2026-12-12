# Site-visit case suite

55 residential PV and heat pump visits with 5,623 transcript segments and 349 generated photos.
Each visit includes a reference checklist. Some answers deliberately require a second visit or a better photo.

The manifest and every `meta.json` include `visit_date` and an `appointment` with local
`start` and `end` times (HH:MM) and a full `address`. These scheduling details are fictional
and stay outside the pipeline input. Previously unscheduled visits use the town from the
brief and a 75-minute appointment, or 90 minutes for both trades, starting on the
quarter hour at or before recording. Existing appointments are preserved.

```
specs.json            the case definitions (hand-written, the source of truth)
generate.py           specs -> transcripts, photos, expected.json, meta.json, manifest.json
validate.py           checks every case, the realism lint and the golden-set fingerprint
manifest.json         index of all cases
cases/case-NN/
  input/              ONLY this folder goes to the pipeline
    transcript.json   { meetingName, segments[{ timeSeconds, speaker, text }] }
    photos/*.jpg      unsorted, camera-style names (IMG_4821.jpg, PXL_…, DJI_…, WhatsApp_Image_…)
    extra/*           further sources where the case has them (25: follow-up email, 26: consultant's
                      voice note, 27: forwarded quote, 35: measurements, 39: revised location)
  expected.json       ground truth as a FilledChecklist (visualizer/src/lib/checklist.ts)
  meta.json           category, edge cases, what each photo shows, key assertions for scoring
```

## Run

```sh
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt   # Pillow only; API calls use urllib
.venv/bin/python generate.py          # resumable: skips transcripts and photos already on disk
.venv/bin/python validate.py          # exit code 1 on any failure
```

`generate.py` reads `OPENAPI_PLATFORM_KEY` from `../.env`. Options: `--cases case-01,case-07`,
`--redo-transcripts`, `--redo-photos`, `--workers N`. To redo one photo, delete the file and re-run.
The original 55 visits used `gpt-6.2-sol` for transcript writing and audit,
`gpt-image-2.6-sunburst` for photos and `gpt-6.2-astra` for image checks.
New generations default to `gpt-5.4` for both audits. The writer and image generator
are unchanged.

- **Photo quality** is per photo: `medium` by default, `high` automatically for everything that has to be
  read (meter 1.8.0 / 2.8.0, nameplates, power of attorney, house connection box, open meter cabinet, roof
  tile close-up). A photo's `"quality"` in the spec overrides this; blurred, darkened and the other
  deliberately unusable shots of case 16 stay `medium`.
- **Transcript length** is 100 to 140 segments by default; a spec's `"segments": [lo, hi]` overrides it
  (case 04, the landlord in a hurry: 65 to 85; cases 09 and 16: 80 to 110).
- Both are recorded in `.state.json`, so a plain re-run regenerates exactly the photos and transcripts
  whose target changed and nothing else.
- Cases 01, 02, 03, 06, 07, 19, 21, 22 and 23 carry one or two extra camera angles (roof, meter cabinet,
  outdoor unit location). Cases 04, 16, 18 and 20 deliberately do not: they probe single-angle, unusable
  or missing photos.

## Frozen generalization check

The [December holdout](holdout/README.md) has its own manifest, 24 new visits
and 193 preselected checks. It is separate from the 55 full checklists and the
golden set. Do not regenerate or tune against it. [Compare the saved runs](../backend/eval/README.md#frozen-holdout)
to see which answers changed.

## Paired decisions and physical facts

`contrast.py` creates eight isolated pairs of visits in a new directory. Each
pair uses the same opening conversation and photos. The last statement or
email changes the answer to one question. The cases cover permission, a
physical obstruction, an equipment denial, an old record, a different
property, an undecided action and a correction. Their photos come from the
generated visits. They test sensitivity to context with the pixels held
fixed. They do not measure performance on new cameras or real visits.

Run from the repository root with Docker Compose and Node 24. Generating
and checking the fixtures is local. The Docker step makes paid inference
requests. It mounts the separate suite read-only. The ordinary 55 visits
and the golden set stay unchanged.

```sh
python3 -B test-suite/test_contrast.py
out="$PWD/backend/data/eval/contrast-$(date +%Y%m%d-%H%M%S)"
python3 -B test-suite/contrast.py "$out/suite"
mkdir "$out/results"
(
  cd backend
  docker compose --profile eval run --rm --build -T \
    -v "$out/suite:/contrast:ro" -v "$out/results:/results" \
    -e APP_TEST_SUITE_DIR=/contrast -e EVAL_GRADER_MODEL=off \
    -e LANGFUSE_ENABLED=false eval --label=contrast --output-dir=/results
)
node backend/eval/cli.mjs audit "$out/results" "$out/suite" > "$out/audit.json"
```

Each visit has one target. Check the target's status and exact value in
`audit.json` and inspect the corresponding evidence in the filled output.
For an unresolved conflict, also check that the value is absent. A pair
passes only if both endings pass. Other fields and warnings have no
reference labels here. Keep these results separate from the full suite.

## Independent evidence audit

Run the following from the repository root with the suite's Python environment.
The audit reads the final stored images, including compression and any defects,
and writes only to the separate output directory. It makes paid API requests.

```sh
test-suite/.venv/bin/python -B test-suite/audit_evidence.py \
  --cases case-05,case-41,case-46,case-53,case-09,case-43,case-47,case-54,case-29,case-44,case-50,case-37 \
  --output backend/data/eval/comparison/independent
test-suite/.venv/bin/python -B test-suite/test_evidence.py
```

The first call receives a single original image and a fixed instruction. It
has no filename, target digits, expected subject, other views or candidate
answers. Its description and character readings are saved by content hash.
A separate call compares the saved description with the intended content.
The script checks whole OCR tokens in code and audits the transcript against
the spoken facts and open topics. The output folder contains one JSON file
per visit and a `summary.json` with missed readings and review counts.
A disagreement is a review request. Inspect
the original before changing a label, and never edit references during a study.

Set `FIXTURE_AUDIT_MODEL` to change the independent checker for new fixtures
and re-audits, or `FIXTURE_WRITER_MODEL` to change the writer. Use a checker
different from both the writer and the models being evaluated. The existing
55 visits keep their original provenance. A checker from the same API provider
can still share mistakes with the pipeline and cannot substitute for human
adjudication.

## Blind review of uncertain answers

[Run the Docker evaluation and source review](../backend/eval/README.md#full-suite-claim-and-abstention-report)
to examine all fields marked disputed or requiring review on either side,
plus unexpected fills on missing fields. The set of questions is
selected locally after inference. The reader sees their wording, numbered
statements, extra documents and original photos. It receives no answers,
expected statuses, visit IDs, filenames or candidate model names. Results
stay outside the fixtures. Identical request hashes permit resuming a run.

A disagreement needs both a photo and a statement. For a justified
abstention, the pipeline must have cited a source in common with the reader
(both source types for a conflict) and withheld the value,
and the independent reader must agree that the answer is undecided,
insufficiently supported or disputed without a safe resolution. A partial
selection is reported separately from an empty answer. The review does
not measure conflicts missed by both the references and the pipeline.
The default reader uses GPT-5.4. Choose a different `--model` when it
overlaps the fixture models, grader or inference stack. The shared provider
and absence of independent human labels still limit conclusions.

## Golden-set holdout

`datasets/photos/` and `datasets/transcripts/` are a held-out golden set. Nothing here reads them, and
nobody should look at them while building the pipeline. `validate.py` compares a fingerprint of their
file names, sizes and mtimes (`golden.fingerprint`, taken before the first generation, metadata only)
to prove they are unchanged. Everything in `cases/` was generated from `specs.json` alone.

## Realism rules

Models behave differently when they notice an input is made up, so nothing under `input/` may say so.

- No words such as fictional, synthetic, test, mock, simulated, hypothetical, dummy, placeholder, fake,
  scenario, eval, benchmark, demo, John/Jane Doe, example.com, ACME. `validate.py` enforces this on all
  input text and file names.
- Photo names follow real camera patterns only; a descriptive name fails validation.
- Case folders are named `case-NN` so the path carries no hint. **Give the pipeline the contents of
  `input/` only**: the parent path contains `test-suite`, and `expected.json` / `meta.json` are the answers.

## The 55 cases

| Case | Category | Scope | What it probes |
|---|---|---|---|
| 01 | core | PV + HP | Clean combined visit, all sources agree |
| 02 | core | PV | PV only: heat pump blocks `not_applicable` |
| 03 | core | HP | Heat pump only: PV blocks `not_applicable`, separate HP meter (Module 2), signed power of attorney |
| 04 | core | PV + HP | Landlord of a three-flat house, "Owner only", no boiler room access, many genuinely missing items |
| 05 | conflict | HP | Says under-sink instantaneous heater only; photos show a 200 l tank at the boiler |
| 06 | conflict | PV | Says flat clay tiles; close-ups show Frankfurt pan |
| 07 | conflict | PV | Says cabinet was modernised; photos show bakelite board with Diazed screw-in fuses and a Ferraris meter |
| 08 | conflict | PV + HP | Says no PV at all; photo shows balcony PV. Solar thermal present |
| 09 | conflict | PV + HP | Says plenty of space, neighbours far; photos show conservatory, retaining wall, neighbour wall ~3 m |
| 10 | hazard | PV | Barn roof of "old corrugated panels" = suspected asbestos cement, never named |
| 11 | hazard | PV + HP | Listed building only implied ("because of the heritage office") |
| 12 | hazard | PV + HP | Terraced house: connection box in the neighbour's cellar, 35 A, wants PV + HP + wallbox; combi boiler without tank |
| 13 | hazard | HP | 4,000 l steel oil tank and crumbling fibrous pipe lagging |
| 14 | hazard | HP | 68 cm door, 1.76 m beam, steep winding stairs: indoor unit cannot be carried in |
| 15 | hazard | PV | Lightning protection system, oak shading, cracked mossy tiles |
| 16 | photo quality | PV | Motion blur, flash glare over the LCD, finger in frame, underexposed photo: meter unreadable |
| 17 | photo quality | PV + HP | Camera roll with dog, car, coffee mug, pocket shot and duplicate shots |
| 18 | photo quality | PV | Closed cabinet door photographed instead of the open cabinet |
| 19 | metering | PV | Two Ferraris meters (household + night-storage dual tariff): merge, both numbers, meter change |
| 20 | metering | PV | Existing PV: inverter type and meter number only on photos, 2.8.0 photo missing |
| 21 | novel | PV | Couple contradicts each other; size, timeline, competing offer and energy management all revised |
| 22 | novel | PV | Inherited house in probate; power of attorney without IBAN/BIC and second signature |
| 23 | novel | PV + HP | § 14a Module 1 vs 2 and EEBUS vs relay left undecided (`needs_human`) |
| 24 | novel | HP | R290 outdoor unit planned beside a basement lightwell, neighbour's bedroom window ~3 m |
| 25 | novel | PV | Beaver tail main roof (cover) + flat garage roof (do not cover); date of birth and meter number only in a follow-up email |
| 26 | novel | PV + HP | Homeowner's own words: "the Speicher" is a hot water tank, "solar panels" are solar thermal collectors, "the fuse box" is a sub-distribution board. Roof pitch, passage and wall penetration only in the consultant's voice note |
| 27 | hazard | PV | Aging flat roof: weathered bitumen membrane, ponding water, parapet (`Tile type: Other`); size and timeline only in a forwarded competitor quote |
| 28 | hazard | HP | 1973 cast-iron ribbed radiators on a single-pipe loop (Einrohrsystem) at ~75 °C flow, cramped boiler niche; nobody says what that means for a heat pump |
| 29 | conflict | PV + HP | Meter number read from an old bill with two digits swapped vs the sharp meter photo; conduit and water pipe across the marked inside wall penetration |
| 30 | novel | PV | Semi-detached house with a shared roof: own half to cover, neighbour's half and north slope not; fire clearance to the party wall (glass-glass modules); neighbour's chimney shades the roof |
| 31 | metering | PV | The clear meter is for EG links. Tape covers the serial for DG rechts, the flat receiving PV |
| 32 | photo quality | PV + HP | Flash erases the LCD while the serial survives. A second crop cuts off the register code |
| 33 | photo quality | HP | The cylinder label is legible, the boiler label is torn, and two different devices supply hot water |
| 34 | photo quality | PV | Snow hides the house roof. The only loose tile comes from a shed slated for demolition |
| 35 | conflict | HP | Forwarded photos show a removed oil boiler. Shelves obscure the current gas unit. Measurements arrive later |
| 36 | metering | PV | The export reading survives. The other screen shows daily inverter yield, not grid import |
| 37 | conflict | PV + HP | The bill predates a meter exchange. The change slip and installed meter establish which serial to use |
| 38 | hazard | HP | Staining and flaking plaster warrant checking the proposed indoor location despite assurances the cellar is dry |
| 39 | novel | PV + HP | Both chalk crosses mark a cancelled route. A later message moves the unit to the rear, with no new drilling marks |
| 40 | metering | PV | A shelf hides the second serial. A customer number and register 1.8.1 cannot complete the merge or the 1.8.0 slot |
| 41 | conflict | PV | An invoice describes tiles, while a close-up shows a membrane |
| 42 | conflict | HP | The owner denies any hot water collectors. Two views show evacuated tubes |
| 43 | core | PV + HP | The owners change the date together. The final agreement supersedes their first answer |
| 44 | conflict | PV | A spoken supplier portal serial differs from the meter face |
| 45 | novel | HP | Current boiler and proposed indoor equipment are in different rooms |
| 46 | conflict | HP | A local heater and a central cylinder both exist despite an exclusive claim |
| 47 | metering | PV | Tape conceals the serial. A nearby water meter cannot identify the electricity meter |
| 48 | conflict | PV | The sale listing misses an array on the opposite roof |
| 49 | photo quality | HP | A clear rating plate belongs to a different property |
| 50 | novel | PV + HP | An explicit correction and a later written siting decision |
| 51 | core | PV | Roof plane, tile profile, working strip and meter detail |
| 52 | core | HP | Boiler and plate with both sides of the entry marked |
| 53 | core | PV + HP | Slate roof, two installation areas and documented equipment |
| 54 | metering | PV | Two register close-ups on the same meter for a PV extension |
| 55 | core | HP | Solar thermal collectors, marked position and heating equipment |

### Evaluating the three new groups

Cases 41–45 are ordinary visits. Cases 46–50 have compressed images and ambiguous
evidence. Cases 51–55 have 34 high-quality photos taken from deliberate angles.
Keep that last group separate when reporting performance. All three groups have
their own reference answers, including deliberately open questions.

```sh
cd backend
docker compose --profile eval run --rm --build eval --cases=case-41,case-42,case-43,case-44,case-45 --label=regular
docker compose --profile eval run --rm eval --cases=case-46,case-47,case-48,case-49,case-50 --label=compressed
docker compose --profile eval run --rm eval --cases=case-51,case-52,case-53,case-54,case-55 --label=fieldwork
```

In the last group, cabinet overviews and close-ups must agree on the register,
reading and serial. The photo reviewer transcribes all three without seeing
the expected characters. Manufacturer plates must pass the same check for
type and year. These checks complement a visual check across the camera roll.

### Running the original ten difficult visits (31–40)

From the repository root, run the following to score only these visits. This calls the configured pipeline models.

```sh
cd backend
docker compose --profile eval run --rm --build eval \
  --cases=case-31,case-32,case-33,case-34,case-35,case-36,case-37,case-38,case-39,case-40 \
  --label=field-photos
```

These visits contain 52 photos, 887 transcript segments and two follow-up messages.
Of the photos, 25 must stay out of upload slots. They can still support an answer or explain why
a retake is necessary. For instance, case 32 provides one serial for both registration blocks
without a usable reading for either register. Case 36 has a valid export photo only.

### Coverage matrix

| Capability | Cases |
|---|---|
| Block-level `not_applicable` | 02, 03, 05, 06, 07, 10, 13–16, 18–22, 24, 25, 27, 28, 30 |
| Photo beats spoken claim (`conflict`) | 05, 06, 07, 08, 09, 29 (meter number) |
| Ambiguous everyday wording resolved by photos | 26 |
| Hazard nobody names in the conversation | 10, 11, 13, 14, 15, 24, 27, 28, 29 (wall penetration), 30 (chimney shading) |
| Value only on a photo (no transcript support) | 04 (tile), 07 (meter change), 20 (meter number, inverter type), 29 (obstructed wall penetration) |
| Value only in an extra source | 25 (email), 26 (voice note), 27 (forwarded quote) |
| `needs_human` | 04, 05, 08, 16, 18, 22, 23 |
| Genuinely `missing` answers and photos | all, most in 04, 18, 25 |
| Photo quality check | 16 (all three defects), 04 and 20 (single angle), 31–40 (compression, obstruction, lighting and framing) |
| Photos that belong in no slot | 08, 11, 13, 14, 15, 17, 18, 19, 20, 25, 26, 28, 30 |
| Several angles of the same subject | 01, 02, 03, 06, 07, 19, 21, 22, 23, 26–30 |
| Roof surfaces to cover vs not to cover | 01, 02, 10, 20, 25, 30 |
| Distractors and duplicates | 17 |
| Wrong photo for a slot | 18 (closed door), 16 (unusable shots), 31, 33–36, 39, 40 |
| Meter merging / change / second meter | 03, 07, 19, 23 |
| Existing PV, 1.8.0 vs 2.8.0 | 08, 20, 32, 36 |
| Final decision after a change of mind | 21 |
| Three speakers | 21 |
| Ownership edge cases | 04 (owner only), 22 (heirs) |
| Tile types | Frankfurt pan 01 06 08 12 16 19 20 22 26 30 · flat 02 09 17 21 23 · pantile 04 07 15 29 · beaver tail 11 18 25 · other 10 27 |
| Property types | multi-family 04 · semi-detached 06 30 · barn 10 · mid-terrace filed as single-family 12 |

## Ground-truth conventions

`expected.json` holds every fillable item (Radio, Checkbox, Freetext, Image) and no signatures.

- Radio and Checkbox values are **part ids**; Image values are `{ partId: [file names] }`.
- `filled`: answer known. `missing`: never came up, or no photo. `not_applicable`: block out of scope,
  or nothing to photograph (no solar thermal, no existing PV). `conflict`: sources disagree; the value is
  what the photo shows and the evidence lists both sides. `needs_human`: raised but undecided or unusable.
- Transcript evidence is `{ type: "transcript", segment, quote }` with a 0-based segment index and a quote
  that is a verbatim substring of that segment. Evidence from an extra source uses
  `{ type: "transcript", file: "extra/…", quote }`, since the `Evidence` type has no third kind.
- Date of birth, § 14a, control box, meter number, meter location, meter photo, power of attorney and
  photo quality exist in both registration blocks and get the same answer in each block in scope.
- In a single-scope visit the whole other block is `not_applicable`, including general questions that sit
  in the PV block (timeline, ownership, listed building). A pipeline that fills them anyway is arguably
  not wrong; score those leniently.
- Freetext values are reference wording. Score them on content, not string equality.
- "Meter cabinet number" is ambiguous in the template; it is `missing` except in cases 02 and 23.
- Duplicate shots (case 17) are not in the expected slots; `meta.json` lists them as optional.

`meta.json → key_assertions` names the items and flag keywords that decide whether a case's edge case was
caught (`items`, `flags_any_of`, `must_stay_unassigned`, `optional_duplicates`). Score those first.

## How ground truth is kept honest

1. Answers are fixed in `specs.json` before anything is generated.
2. The transcript writer gets what the conversation must establish and which topics must stay open. It
   never sees what the photos show, so it cannot leak the photo side of a conflict.
3. Each draft is checked deterministically (speakers, banned words, every evidence quote verbatim in its
   segment) and then audited by a second model call against the expected answers. Failed drafts are
   regenerated with the reasons, up to four times. Anything unresolved lands in
   `meta.json → generation.open_issues` and fails validation.
4. Each photo is checked by a vision model against what it must show (including exact meter numbers) and
   regenerated up to three times. The check also rejects photos where the image model added a heat pump
   outdoor unit or solar panels nobody asked for (it did so in about one photo in six on the first run). Blur and underexposure in case 16 are applied with Pillow after that
   check, so the defect is real and the content is known.
5. In cases 31–40 and 46–50 the image API compresses the photos before review. For photos with a `read` list,
   the reviewer must transcribe those identifiers or register readings without seeing the expected
   strings. The validator checks the saved observations and catches any excluded photo put in a slot.

## Extending

Add a case object to `specs.json` and run `generate.py`. A fact is a plain value (stated in the
conversation), `null` or absent (missing), `"n/a"`, or an object: `v` value, `s` status, `say` what is
said aloud when that differs from `v`, `ph` photo keys as evidence, `tr: false` for no transcript support,
`ex` a quote from an extra file, `note`. A photo has a key `k`, the `slots` it belongs in, a `prompt`,
a `show` assertion for the content check, and optionally `cam: "DJI"`, `aspect: "l"`, `role`, `post`
(`blur`, `dark`, `dup:<key>`) and `quality` (`medium` / `high`). A case may set `"segments": [lo, hi]` and
`"extra": { "file.txt": "text" }`. Append new photos at the end of a case's list: file names are drawn in
order, so inserting one renames every photo after it. Option texts may be abbreviated to any unique
substring. Set `jpeg` for the image API's JPEG compression setting and `read` for strings in
`show` that must be transcribed independently. Validation compares the definitions, case directories
and manifest in order.
