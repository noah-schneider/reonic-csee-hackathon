# Reonic design language

How to make our site-visit copilot look and sound like part of Reonic.

Sources (captured 2026-12-11): the live CSS of [reonic.com](https://reonic.com) (Next.js + Tailwind v4 + shadcn, zinc base), the homepage copy, and the kickoff deck (`docs/reonic-kickoff-deck.pdf`). Values marked *(site)* come straight from their stylesheet. Values marked *(ours)* are our own additions, for example darker text so small labels stay readable.

The visualizer shares Reonic’s Tailwind, shadcn and Geist foundations. For the operator app, use the software shown inside Reonic’s product pages as the layout reference. The field app puts appointments in short time-led rows. Its installation report pairs a client, equipment photos and individually named checklist tasks. The solar planner gives most of the window to the roof, with compact controls beside it. [Field app](../design-references/reonic/09.png) · [Installation](../design-references/reonic/06.png) · [Solar planning](../design-references/reonic/04.png) · [Full capture index](../design-references/reonic/index.md)

Reonic’s Montagemappe groups project documents and equipment details by installation. Its mobile checklist pairs each required photo with its own named upload target. The Terminassistent presents a readable discussion summary and a separate timed transcript. In the operator app, the summary’s source links take the installer to a specific passage and back. [Mobile product screens](../design-references/reonic/09.png)

Phones keep Visit, Checklist and Assistant in a centered bottom navigation bar. Open Checklist first. Keep installation details and outstanding fields together in template order. Visit holds the appointment, photos and visit notes. Give each destination a fixed position, icon and label. Group capture controls above the destinations. In the photo viewer, label Add photos. In Assistant, keep both Add photos and Record audio visible. A running recording always displays Stop and elapsed time. Wide layouts use a leading navigation rail. [Apple tab bars](https://developer.apple.com/design/human-interface-guidelines/tab-bars) · [Android navigation patterns](https://developer.android.com/design/ui/mobile/guides/layout-and-content/layout-and-nav-patterns)

Inside a checklist section, a horizontal swipe moves to the adjacent section in template order. Reserve the leading edge for Back. A tap on a completed value shows its sources and editing controls together. In the phone checklist, a missing cabinet number gets an input and a missing photo gets an attachment control. Use spacing to distinguish fields. Keep the two capture actions in one small floating surface with a readable outline across platforms. The appointment selector borrows day grouping from Apple Calendar’s list view and the quick schedule lookup from Notion Calendar. [Apple Calendar views](https://support.apple.com/guide/iphone/change-how-you-view-events-iphfd1054569/ios) · [Notion Calendar](https://www.notion.com/product/calendar)

Two public design critiques describe the earlier screen’s specific weaknesses. Paul Bakaus calls out nested cards and repetitive labels. Shann Holmberg describes how a correct logo and palette can still leave the layout interchangeable. In this app, the equipment, the field being filled and its source determine the structure. [Paul Bakaus](https://x.com/pbakaus/status/2010480866276114616) · [Shann Holmberg](https://x.com/shannholmberg/status/2107252004443791745)

---

## 1. Brand in one line

Calm, light, confident software for tradespeople. Warm off-white backgrounds, near-black type, deep **navy** as the brand color, a **bright blue** for interaction, and small pastel status pills. No decoration for its own sake.

## 2. Color

### Core (use these 90% of the time)

| Token | Hex | Role |
|---|---|---|
| `offwhite` | `#FDFDFB` | Page background (`body`) *(site)* |
| `offblack` | `#1B1D20` | Text, primary buttons, logo wordmark *(site)* |
| `white` | `#FFFFFF` | Cards, popovers, app surfaces |
| `zinc-200` | `#E4E4E7` | Borders, dividers (`border-zinc-200`, `ring-zinc-200`) *(site)* |
| `zinc-500` | `#71717A` | Secondary text (4.75:1 on offwhite) *(site)* |
| `zinc-100` | `#F4F4F5` | Hover fill on ghost buttons (`hover:bg-zinc-100/70`) *(site)* |

### Brand

| Token | Hex | Role |
|---|---|---|
| `reonic-navy` | `#071B71` | Brand color. Dark hero panels, emphasis headings, "AI agents" card in the deck *(site: `bg-reonic-blue`)* |
| `royal` | `#374BE6` | Eyebrow labels, left accent bars, secondary brand surface *(site + deck)* |
| `action-blue` | `#1C71EF` | Focus rings, links, the active tool in the app's toolbar, selected states *(site, most-used hex)* |
| `tint-blue` | `#F1F5FD` | Light highlight cards and info panels *(site)* |
| `yellow` | `#F2D473` / `#FFC043` | Eyebrow text on navy only (10:1). Never use on light backgrounds *(site + deck)* |
| `leaf` | `#BCDA8A` | Rare accent; use with `offblack` text *(site var `--reonic-green`)* |

Gradients they use sparingly:
- Dark section: `linear-gradient(120deg, #071B71 0%, #1B1D20 100%)` with white text.
- Warm highlight (energy/heat): `linear-gradient(115deg, #E93F25 0%, #FFC043 100%)`. Use it at most once per screen.

### Status pills (matches the deck's *Filled / Conflict / Flagged / Fails* chips)

Background colors are from the site. The site's text colors fail contrast at pill size (for example green `#24A148` on `#D8F0DD` is only 2.8:1), so we use darker text.

| Meaning | Background | Text *(ours, ≥5.5:1)* | Site text (large only) |
|---|---|---|---|
| Good / done | `#D8F0DD` | `#166A30` | `#24A148` |
| Warning / check | `#FCEEC8` | `#7A5A0A` | `#A97F15` |
| Error / missing | `#FAD8D2` | `#A81D12` | `#C22417` |
| Info / AI | `#E5EBFC` | `#2350C8` | `#2E63E7` |
| Neutral | `#F4F4F5` | `#52525B` | — |

**Copilot `status` → pill** (labels EN / DE):

| `status` | Pill | EN | DE |
|---|---|---|---|
| `filled` | Good | Filled | Ausgefüllt |
| `conflict` | Warning | Conflict | Widerspruch |
| `needs_human` | Info | Check | Prüfen |
| `missing` | Error | Missing | Fehlt |
| `not_applicable` | Neutral | Not applicable | Entfällt |

Use the same three for the progress colors (red < 0.4 ≤ amber < 0.75 ≤ green).

## 3. Typography

- **Sans: Geist** (`GeistSans`, weights 100–900) for everything. The visualizer already loads `@fontsource-variable/geist`.
- **Serif: Noto Serif** (`font-serif`, they self-host it as "Reonic Noto Serif") only for quotes and testimonials, `text-base leading-relaxed`. Do not use it for UI.
- Mono: system `ui-monospace` for IDs and raw values.

| Use | Classes *(site)* |
|---|---|
| Hero H1 | `text-[34px] sm:text-[42px] md:text-[50px] leading-[0.9] tracking-tight font-semibold` |
| Section H2 | `text-2xl sm:text-3xl lg:text-4xl font-semibold tracking-tight leading-[1.1] text-balance` |
| Card title H3 | `text-lg font-semibold` |
| Body | `text-sm` / `text-base`, `text-offblack` or `text-zinc-600` |
| Nav / buttons | `text-[13px]`–`text-[15px] font-medium` |
| Eyebrow *(deck)* | `text-sm font-semibold text-[#374BE6]`, sentence case, never all caps |
| Dense app UI | `text-[11px]` / `text-[10px]` for metadata, badges, toolbar labels |

Headlines are tight (`tracking-tight`, leading 0.9–1.1), semibold rather than bold, and often end with a period.

## 4. Shape, spacing, elevation

- Radius: `--radius: 0.625rem` (same as shadcn). Buttons and pills use **`rounded-full`**. Cards use **`rounded-2xl`** (`rounded-xl` for small cards). Inputs and menu items use `rounded-lg`. Large media frames use `rounded-[28px]`.
- Borders before shadows: cards are `border border-zinc-200` or `ring-1 ring-zinc-200` plus at most `shadow-sm`. Floating things (menus, the app toolbar) use `shadow-lg` or `shadow-[0_16px_32px_-14px_rgba(0,0,0,0.2)]`.
- Spacing: Tailwind 4px scale. Gaps are mostly `gap-2` / `gap-2.5`, card padding is `p-5` / `p-6`, and marketing sections use `py-20` / `py-28`.
- Accent bar *(deck)*: a 2px `royal` left border (`border-l-2 border-[#374BE6] pl-4`) in front of a small eyebrow + title + text. Good for summary columns ("The problem / Your mission").

## 5. Components

**Primary button.** Black pill with an optional leading icon:
`inline-flex items-center gap-1.5 rounded-full bg-offblack text-offwhite px-4 py-1.5 text-sm font-medium transition-colors`.
On dark panels, flip it: `bg-offwhite text-offblack hover:bg-offwhite/80`.

**Ghost button:** `rounded-full px-3 py-1.5 text-sm font-medium text-offblack hover:bg-zinc-100/70`.

**Status pill:** `inline-flex items-center rounded-full px-2.5 py-0.5 text-[11px] font-semibold` + the colors from §2.

**Card:** `rounded-2xl border border-zinc-200 bg-white p-5`. Feature card from the deck: an image on top, then a `tint-blue` body with an eyebrow ("Step 2", royal), a title (navy, semibold) and one line of text.

**Inputs:** white, `border-zinc-200 rounded-lg`. On focus, `border-[#1C71EF]` plus `box-shadow: 0 0 0 2px rgb(28 113 239 / 15%)` *(site)*.

**App chrome** (from the "Plan solar" screenshots): a white top bar with a bold small title on the left and grey icon buttons on the right. Content takes the full width. Tools sit in a **floating white pill toolbar** at the bottom center (`rounded-full shadow-lg`), and the active tool is an `action-blue` filled square.

## 6. Icons, imagery, motion

- Icons: Reonic uses Font Awesome 7 **regular** (outlined, medium weight). We keep **lucide** (already installed) at `size-4`, stroke 2, which looks almost the same. Don't add Font Awesome.
- Imagery: real photos of houses, roofs and basements, with drone shots for hero images. Crop them into `rounded-2xl` frames. No stock illustrations and no 3D blobs.
- Logo: `docs/brand/reonic-mark.svg` (`#17171C` rounded square with cream `#FFFDF7` chevrons) and `docs/brand/reonic-wordmark.svg` (`#1B1D20`). Only use them where the copilot is shown as part of Reonic, and never recolor them.
- Motion: 150ms, `cubic-bezier(.4,0,.2,1)`, mostly color and opacity. Hover lift is a scale of **1.01–1.025** at most *(site `--scale-size-*`)*. Nothing bounces.
- Dark mode: their app tokens include one (zinc-950 background), but everything public is light. **Build light-first.**

## 7. Voice and tone

Reonic writes like a confident peer of installers: short, concrete and practical, never hypey.

- **Short declaratives, often with a period:** "Build a copilot." "Flag, don't invent." "KI von Grund auf integriert."
- **Sentence case** everywhere, including buttons ("Jetzt Demo buchen", "Lerne unser Angebot kennen").
- **German uses "du"**, never "Sie": "Maßgeschneidert für dich", "deine ganze Customer Journey". Product language is English for company-wide terms and German for the trade (Zählerschrank, Hausanschluss).
- **Speak the installer's job**, not AI jargon: "visit", "photo", "meter cabinet", "missing", "check this". Say "copilot" or "assistant", not "LLM" or "model".
- **Evidence over confidence words:** show *why* ("Seen in photo IMG_1209", "Homeowner: 'small heater under the sink'") rather than "AI is 87% sure".
- **Flag, don't guess:** when unsure, say what's missing and what to do: "Main fuse hidden behind cover. Take a photo with the cover open."
- Separate lists with a middle dot: "CRM · Quotes · 3D planning".

Microcopy examples:

| Situation | EN | DE |
|---|---|---|
| Empty state | No visit yet. Add photos and a transcript to start. | Noch kein Termin. Füge Fotos und ein Transkript hinzu. |
| Conflict | Photo and conversation disagree. Pick one. | Foto und Gespräch widersprechen sich. Wähle eins. |
| Missing | Not mentioned and not in any photo. | Weder erwähnt noch auf einem Foto. |
| Done | Checklist complete. Ready for planning. | Checkliste vollständig. Bereit für die Planung. |

## 8. Drop-in theme for `visualizer/src/index.css`

Replace the matching lines in `:root` and add the brand colors to `@theme inline`. Everything else (radius, Geist) already matches.

```css
:root {
  --background: #fdfdfb;            /* offwhite */
  --foreground: #1b1d20;            /* offblack */
  --card: #ffffff;
  --card-foreground: #1b1d20;
  --popover: #ffffff;
  --popover-foreground: #1b1d20;
  --primary: #1b1d20;               /* black pill CTA */
  --primary-foreground: #fdfdfb;
  --secondary: #f4f4f5;
  --secondary-foreground: #1b1d20;
  --muted: #f4f4f5;
  --muted-foreground: #71717a;
  --accent: #f1f5fd;                /* tint-blue */
  --accent-foreground: #071b71;
  --destructive: #c22417;
  --border: #e4e4e7;
  --input: #e4e4e7;
  --ring: #1c71ef;                  /* action-blue focus */
  --chart-1: #071b71;
  --chart-2: #374be6;
  --chart-3: #1c71ef;
  --chart-4: #f2d473;
  --chart-5: #bcda8a;
}

@theme inline {
  --color-offwhite: #fdfdfb;
  --color-offblack: #1b1d20;
  --color-reonic-navy: #071b71;
  --color-reonic-royal: #374be6;
  --color-reonic-action: #1c71ef;
  --color-reonic-tint: #f1f5fd;
  --color-ok-bg: #d8f0dd;    --color-ok-fg: #166a30;
  --color-warn-bg: #fceec8;  --color-warn-fg: #7a5a0a;
  --color-err-bg: #fad8d2;   --color-err-fg: #a81d12;
  --color-info-bg: #e5ebfc;  --color-info-fg: #2350c8;
}
```

Then change `rounded-lg` to `rounded-full` in `components/ui/button.tsx` (the `Badge` is already a pill), and use `bg-ok-bg text-ok-fg` and the matching classes for status pills.

## 9. Do / don't

| Do | Don't |
|---|---|
| Off-white page, white cards, thin zinc borders | Pure grey UIs, heavy drop shadows, glassmorphism |
| One black pill CTA per view | Several colored primary buttons |
| Navy for brand moments, action-blue for interaction | Purple/teal "AI" gradients, sparkle icons everywhere |
| Pastel pills for status | Saturated red/green fills behind text |
| Show the evidence (photo thumbnail, transcript quote) | Bare confidence percentages |
| Real site photos | Stock illustrations, emoji |
