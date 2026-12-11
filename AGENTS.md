# AGENTS.md

Challenge context: [README.md](README.md) and [docs/site-visit-copilot-context.md](docs/site-visit-copilot-context.md). Checklist types: [docs/reference/checklist.types.ts](docs/reference/checklist.types.ts).

UI and copy follow Reonic's look and voice: [docs/reonic-design-language.md](docs/reonic-design-language.md) (colors, type, components, status pills, tone, drop-in shadcn theme).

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
