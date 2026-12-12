# AGENTS.md

Challenge context: [README.md](README.md) and [docs/site-visit-copilot-context.md](docs/site-visit-copilot-context.md). Checklist types: [docs/reference/checklist.types.ts](docs/reference/checklist.types.ts).

UI and copy follow Reonic's look and voice: [docs/reonic-design-language.md](docs/reonic-design-language.md) (colors, type, components, status pills, tone, drop-in shadcn theme).

## Operator frontend (`frontend/`)

Build the operator frontend in GPUI. It must be responsive and usable across phones, tablets, laptops, and desktop displays. Keep the primary action and visit evidence accessible at every width, with touch targets on small screens and keyboard navigation on computers.

Write operator-facing copy as it would appear during real fieldwork. Call visits, photos, transcripts, and checklists by their working names. Keep demo, sample, test, example, and generated-data labels out of the interface.

Use the frontend-design skill for visual changes. Make routine design decisions directly from the Reonic reference, visit material and rendered screens. Reserve Claude Opus for a requested second opinion or a substantial unresolved design question.

Lead with the photographs and details an installer would look for on site. Give them a clear typographic hierarchy in Geist and use Reonic's exact colors. A selected photo should reveal the equipment; a missing-item count should open the named fields. Cut generic taglines, em-dash filler, labels that repeat the heading, decorative grids and crosshairs, unrelated floating widgets, and ornamental cards. Keep motion subtle and tied to a user's action. Judge the crop, spacing, contrast, and controls on a rendered screen.

On phones, put the meeting time before the active client at the right of the app bar. Show the installation type, street and town below. Keep the postcode in the appointment details. Group visits by day in the selector. Use supplied appointment details or let the operator enter them on the device. Open the selected checklist first. Show an input where an answer belongs and a direct photo action where an image belongs. Use normal text for status filters, space between fields, and section names only where they disambiguate a question. Keep photo and voice capture in an equally divided floating toolbar centered on the window at every width.

Use the mobile installation workbook (Montagemappe) and meeting assistant (Terminassistent) as product references. Group the workbook by trade, label each photo slot, and link each meeting finding to the timestamp where the speaker discussed it.

Keep the three visit destinations labeled and thumb-reachable at the bottom on phones. Use a leading rail on larger screens and keep capture actions grouped separately. Display short detail titles on the left and tappable values on the right. Match checklist controls to the field type. Use single-choice segments, independent checkboxes, full-width wrapping notes and named photo slots. Use accessible trade icons for repeated PV and heat pump labels.

Every filled value should open its source photo, quoted document, timestamped speaker passage or dated operator entry. Show sources in a sheet on phones and a popover on larger screens. Show an uncited answer plainly. Preserve the operator’s place when they inspect a source and return to the checklist.

## Checklist visualizer (`visualizer/`)

Vite + React + shadcn. Shows a checklist template with everything an empty one can contain (blocks, segments, every item type, options, image slots, conditions). It also validates the template against `checklist.types.ts`, checks a filled checklist (pipeline output) for validity and completion, and colors our progress.

```sh
cd visualizer && npm install
npm run dev     # opens the example checklist; "Load checklist" / "Load filled" take other JSON files
npm test        # validation + completion logic, and checks that progress.json is valid
```

- Logic lives in `visualizer/src/lib/checklist.ts` (`validateChecklist`, `validateFill`, `validateProgress`, `hiddenElements`, `tasksOf`). Reuse it in the pipeline instead of re-implementing completion or condition rules.
- **Filled checklist format** (pipeline output), keyed by item id, following §6 of the context doc. Example: `visualizer/fixtures/filled.example.json`.
  - `value`: Radio → part id or option text. Checkbox → array of part ids or texts. Freetext → string. Image → `{ "<partId>": ["file.jpg"] }`. Never fill Signatures.
  - `status`: `filled | missing | conflict | needs_human | not_applicable`. `not_applicable` counts as done.
  - Optional: `confidence` (0..1), `evidence` (`[{ type: "photo", file } | { type: "transcript", segment, quote }]`), `note`. Top-level `flags: [{ level, text }]`.
- Completion counts required tasks of visible items only. Conditions are evaluated in display order, and hidden items count as not filled.

## Terminology (`datasets/terminology/`)

`terminology.de.json` and `terminology.en.json` list 128 site-visit concepts with synonyms, shorthand and the wrong or vague names homeowners use. The `id` is the same in both files. Use them to map transcript wording to a concept before filling an item. A word listed under several ids ("Speicher", "fuse box", "solar") is ambiguous: resolve it with a photo or flag the item. Format and sources: [datasets/terminology/README.md](datasets/terminology/README.md).

## Progress tracking (`progress.json`)

The single source of truth for how far along we are. The visualizer colors it: **red < 0.4 ≤ amber < 0.75 ≤ green**.

- `areas`: project-level capabilities (the challenge's minimum goals). `items`: one entry per fillable checklist item, keyed by item id of `datasets/checklist/checklist.example.en.json`. `label` is for humans only.
- `confidence` (0..1) = how sure we are that the copilot gets this right on real input. Base it on test results, not on whether code exists: 0 = not started, ~0.5 = works on our own test cases with known failures, ≥ 0.75 = reliably right across our generated test visits.
- **When you change what the pipeline can do, update the matching entries in the same change**, with a short `note` on why (e.g. "3/4 test visits correct; fails on dark meter cabinet photos"). Lower a confidence when a test reveals a failure.
- Run `cd visualizer && npm test` afterwards. It fails on unknown item ids or confidences outside 0..1.
