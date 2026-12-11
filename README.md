# Reonic Site Visit Copilot

Challenge materials for the Reonic track of the 2026 CSEE × OpenAI Hackathon. Build a copilot that fills an installer's checklist from site visit photos and a transcript, shows the evidence for each answer, and flags gaps and conflicts.

## What to read

1. **Start here.** The one-pager covers the task and minimum deliverable. [Challenge one-pager](docs/site-visit-copilot-one-pager.pdf)
2. **Before building.** Sections 5–7 cover the checklist, expected output, and goals. Sections 9–10 cover judging, the demo, and submission. [Detailed challenge context](docs/site-visit-copilot-context.md)
3. **For the demo and schedule.** Slides 7–10 cover the challenge, demo flow, and weekend schedule. [Reonic kickoff deck](docs/reonic-kickoff-deck.pdf#page=7)

## While building

Use the supplied TypeScript definitions when working with checklist fields and conditional rules. [Checklist types](docs/reference/checklist.types.ts)

## Datasets

| Files | Contents |
| --- | --- |
| [Photos](datasets/photos/) | 48 AI-generated site visit images |
| [Transcripts](datasets/transcripts/) | 3 fictional site visit conversations |
| [Checklist template](datasets/checklist/checklist.example.en.json) | 1 example checklist in English |

The photos and transcripts are unpaired examples. The organizers supplied these datasets for use in this hackathon.
