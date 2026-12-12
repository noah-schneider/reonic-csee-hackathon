# Reonic Site Visit Copilot

Challenge materials for the Reonic track of the 2026 CSEE × OpenAI Hackathon. Build a copilot that fills an installer's checklist from site visit photos and a transcript, shows the evidence for each answer, and flags gaps and conflicts.

[Watch the one-minute Langfuse submission](videos/langfuse/Langfuse-Submission.mp4) · [See the traces, evaluation results and replay steps](videos/langfuse/README.md)

## Operator frontend

The browser opens the active or last viewed checklist directly. On first use it opens the next planned visit or, if none remains, the latest past visit. On laptops and desktops, the [native GPUI app](frontend/) resumes the active visit or the last available visit viewed on this device. When several appointments are available on a new device, choose one from the schedule. A single available visit opens directly. Native phone and tablet apps open the day overview. A direct visit link opens that customer's checklist on every device. The client selector groups appointments by day. Native phone and tablet apps show **Visit**, **AI assistant** and **Checklist**. Web and desktop show **Visit**, **Checklist** and **AI assistant**.

- **Appointments** start with a form when there are no visits. Otherwise open the customer selector at the top right to search by name, address or date and create an appointment.
- **Record** and **Upload** appear at the bottom of the desktop and web sidebar or in the mobile toolbar. The Visit view also offers **Camera** for a new photo. Under **Upload**, choose **Gallery** for saved photos or **Files** for text, searchable PDFs, structured JSON transcripts and audio. Stopping a recording saves and uploads it to the selected visit.
- **Visit** separates high-priority flags from routine notes and lists the saved files. New evidence automatically updates the checklist in place, preserving operator edits. The schedule and saved answers sync in the background. Interrupted reads retry automatically. Failed saves and uploads stay available for manual retry.
- **WhatsApp follow-up** separates questions the customer can answer from checks that may need a specialist on site. Open a check to review its checklist field. Choose up to five questions, including an optional request for a visit time. Review the German or English draft and copy it into WhatsApp. Installer checks stay out of the message. The app never sends a message or books a visit.
- **Checklist** keeps applicable [sections](design-references/operator/iphone-checklist.png) in template order. Completed categories fold and can be reopened by tapping their heading. Tap a section name to see every field in template order. Tap its open count to jump to a conflict, an on-site check or the first missing answer. The count inside a section steps through its open fields.
- **Review a field** from the checklist, visit overview, photo, conversation or follow-up. Read the summary and expand **Evidence** to inspect photos, quotes and timestamps. A sparkle marks a suggested choice. Choose an answer at the bottom and tap **Save**. Confirm a suggested number as shown or correct it in the same input. A single missing photo opens its named slot directly when no review is needed.
- **Photo suggestions** appear with the field they describe. **Keep detail**, **Edit** and **Dismiss** affect only the photo. **Show dismissed** lets you restore a detail. If the checklist answer also needs review, resolve it separately on the same screen. Saving the answer returns to where you started once the suggestions have been handled.
- **Before leaving** groups required work, on-site checks and office follow-up. Use Undo within six seconds of completing a field. On wide screens, the section list stays beside the current fields.
- **Search the transcript** by word or speaker from Conversation with the magnifying glass or Cmd/Ctrl+F. Tap a [completed answer](design-references/operator/iphone-checklist-filled.png) to [inspect its source or change it](design-references/operator/iphone-source.png). Edits keep the original evidence available.
- **Site photos** under Visit show quality checks as soon as the upload finishes. The gallery lists cited checklist answers, readable markings and risks for the selected image. **Add note** saves written context for the photo and starts a checklist update. Open a named slot to use a visit photo or add one with **Camera** or **Photo library**. Tap a [photo in the checklist](design-references/operator/iphone-photo-answer.png) to open it in the [gallery](design-references/operator/iphone-gallery.png). Tap the large image to inspect it at 1×, 2× or 4×. **Unlink photo** removes a photo you added from that field only. The original stays in the gallery and any other fields that use it.
- **AI assistant** starts a live voice session for the current visit. If a call is already open, tap the assistant to return to it.
- In **Visit**, expand **Conversation & files** below **Site photos** to open the meeting summary, voice notes and imported files. Open **Transcript** to search by word or speaker, or tap a timestamp to read the [passage in context](design-references/operator/iphone-transcript.png). You can save answers during a recording. Apple builds request permission for on-device transcription and keep the audio if recognition fails. The web build supports local recording and playback.

Swipe horizontally between **Visit** and **Checklist**. Swiping never starts the assistant. Inside a checklist section, swipe to the previous or next section in template order. In the gallery, swipe the picture to change photos or scroll the thumbnail strip separately. Double-tap an enlarged picture to zoom. Drag to pan while zoomed in. Pull down at 1× to close the viewer. Swipe from the left edge on iOS or press Escape on a keyboard to go back.

### Run the operator app against the local API

The app loads the schedule, checklist, transcript and photos over HTTP. Answer edits, linked photos and appointments persist on the API. Restoring an answer removes the operator override and brings back the original answer and its citations. The app needs the API to open a visit.

From the repository root, start the local API and import the five visits with Docker Compose and Node 24.

```sh
docker compose -f backend/compose.yaml -f backend/compose.api.yaml up -d --build --wait api
node backend/scripts/ingest-visits.mjs
```

The local API uses **cached model responses only** by default. A fresh Redis instance lacks the responses needed to process new visits. Once ingested, the visits remain in PostgreSQL and the media volume independently of the model cache. See [local ingestion](backend/README.md#local-operator-api) for prerequisites, verification and reruns.

Desktop and simulator builds use `http://127.0.0.1:8080/api/v1` by default. Set `VISIT_API_URL` at build time to target another API. The desktop app also reads this variable at launch. For web builds, allow the origin of the static site in the backend CORS configuration.

Apple builds keep originals in Application Support and browsers use IndexedDB. New photos sync as oriented JPEGs up to 2048 pixels on their longest edge. New recordings sync automatically when stopped. Older recordings that only exist on the device can still be added from Voice notes. The API transcribes audio when a transcript is unavailable. With live analysis enabled, the configured model service processes visit material. The server uses the spoken words to match a photo. When a note refers to “this photo”, it uses the image visible when recording started. See the [Reonic product references](design-references/reonic/index.md) and the [operator interface reference guide](design-references/operator/index.md) for the layouts and workflows behind the app.

From `frontend/`, run `cargo run --locked` to open the desktop app. Rustup selects the pinned Rust toolchain. The build embeds the Reonic wordmark and Geist fonts.

On an Apple silicon Mac with Xcode, run `rustup target add aarch64-apple-ios-sim` and `./build-ios-simulator.sh` from `frontend/`. Drag the resulting `SiteVisitCopilot.app` onto a booted iPhone or iPad simulator, then open **Site Visit Copilot** from its Home Screen.

For a browser build, run these commands from `frontend/` and open `http://localhost:8000`.

```sh
rustup target add wasm32-unknown-unknown
cargo install wasm-bindgen-cli --version 0.2.129 --locked
./build-web.sh
python3 -m http.server 8000 --directory dist --bind 127.0.0.1
```

For a physical device, serve `frontend/dist/` over HTTPS and build with the URL of an HTTPS API reachable from that device. Loopback refers to the device itself.

## Backend & evaluation

The Java 21 / Spring Boot 3.5 backend lives in [backend/](backend/). See [server setup and API endpoints](backend/README.md) and [evaluation commands and reports](backend/eval/README.md).

Docker Compose is the preferred way to run evaluations. It uses PostgreSQL, a Redis stage cache, temporary local file storage, and keys from `.env`. The held-out photos and transcripts stay outside the container.

```sh
cd backend
docker compose --profile eval run --rm --build eval \
  --cases=case-01,case-05 --label=docker-smoke
```

Omit `--cases=...` to evaluate all visits listed in [the suite manifest](test-suite/manifest.json).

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
