# Site-visit terminology

Two glossaries of how installers and homeowners talk about a home, one per language. Use them to map transcript wording onto the concept a checklist item asks about.

- [terminology.de.json](terminology.de.json): German terms. Includes the English and Denglisch words German speakers use on site (Wallbox, Smart Meter, Inverter, Backup, Charger) and the English term for every entry.
- [terminology.en.json](terminology.en.json): English terms with UK, US and Australian variants, plus the literal translations that show up in transcripts translated from German ("house connection box", "roof window", "core hole", "stock exchange tariff").

Both files hold the same 128 concepts in the same order. The `id` joins them.

## Entry format

Each file is a JSON array with one entry per line.

| Field | Meaning |
| --- | --- |
| `id` | Concept key, identical in both files |
| `category` | `roof`, `pv`, `electrical`, `grid`, `heating`, `building`, `units` or `customer` |
| `term` | The correct trade term in this language |
| `en` / `de` | The same concept's term in the other language |
| `definition` | One or two sentences, including why it matters on a site visit |
| `synonyms` | Other correct or regional names, product names used generically, related sub-types |
| `shorthand` | Abbreviations and installer slang (`HAK`, `WR`, `kWp`, `14a`), including spoken forms |
| `layperson` | What a homeowner might say instead, including wrong names and vague descriptions |
| `note` | Optional. How to tell this concept apart from the ones it gets confused with |

## How to read it

- A word listed under several ids is ambiguous. "Speicher" is a battery, a hot water tank, a buffer tank or the attic. "Fuse box" is the meter cabinet, the distribution board or the service connection box. Don't resolve these from the transcript alone. Use the photo, the unit (kWh or litres), or flag the item.
- `layperson` entries are often wrong by trade standards. That is the point: "Kollektor" is listed under PV module because homeowners say it, although collectors belong to solar thermal.
- Matching is up to the pipeline. The lists hold surface forms, not regular expressions, and German inflection and compounds are not expanded.

## Where the content comes from

- Trade terms come from the reference corpus in [../solar-reference](../solar-reference/README.md). About half of the German concepts and two thirds of the English ones have their term or a synonym in those sidecars.
- Homeowner wording that carries a "transcript" reference in a `note` is taken from [../transcripts](../transcripts). 104 of the 128 English concepts have at least one surface form in the three example transcripts.
- The remaining homeowner wording, regional variants and shorthand are written from general domain knowledge. No installer has reviewed them.
