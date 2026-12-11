# Site-visit case suite

30 complete residential PV / heat pump site visits with known answers: a transcript, a camera roll of
generated photos, optional extra sources, and the filled checklist we expect a pipeline to produce.

```
specs.json            the 30 case definitions (hand-written, the source of truth)
generate.py           specs -> transcripts, photos, expected.json, meta.json, manifest.json
validate.py           checks every case, the realism lint and the golden-set fingerprint
manifest.json         index of all cases
cases/case-NN/
  input/              ONLY this folder goes to the pipeline
    transcript.json   { meetingName, segments[{ timeSeconds, speaker, text }] }
    photos/*.jpg      unsorted, camera-style names (IMG_4821.jpg, PXL_…, DJI_…, WhatsApp_Image_…)
    extra/*           further sources where the case has them (25: follow-up email, 26: consultant's
                      voice note, 27: forwarded competitor quote)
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
Models: `gpt-6.2-sol` (transcripts and transcript audit), `gpt-image-2.6-sunburst` (photos),
`gpt-6.2-astra` (photo content check).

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

## The 30 cases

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
| Photo quality check | 16 (all three defects), 04 and 20 (single angle) |
| Photos that belong in no slot | 08, 11, 13, 14, 15, 17, 18, 19, 20, 25, 26, 28, 30 |
| Several angles of the same subject | 01, 02, 03, 06, 07, 19, 21, 22, 23, 26–30 |
| Roof surfaces to cover vs not to cover | 01, 02, 10, 20, 25, 30 |
| Distractors and duplicates | 17 |
| Wrong photo for a slot | 18 (closed door), 16 (unusable shots) |
| Meter merging / change / second meter | 03, 07, 19, 23 |
| Existing PV, 1.8.0 vs 2.8.0 | 08, 20 |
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

## Extending

Add a case object to `specs.json` and run `generate.py`. A fact is a plain value (stated in the
conversation), `null` or absent (missing), `"n/a"`, or an object: `v` value, `s` status, `say` what is
said aloud when that differs from `v`, `ph` photo keys as evidence, `tr: false` for no transcript support,
`ex` a quote from an extra file, `note`. A photo has a key `k`, the `slots` it belongs in, a `prompt`,
a `show` assertion for the content check, and optionally `cam: "DJI"`, `aspect: "l"`, `role`, `post`
(`blur`, `dark`, `dup:<key>`) and `quality` (`medium` / `high`). A case may set `"segments": [lo, hi]` and
`"extra": { "file.txt": "text" }`. Append new photos at the end of a case's list: file names are drawn in
order, so inserting one renames every photo after it. Option texts may be abbreviated to any unique
substring. Update `N_CASES` in `validate.py`.
