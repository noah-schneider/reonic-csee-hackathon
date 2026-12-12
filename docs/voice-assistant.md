# Talking between visits

On laptops and desktops, choose a customer from the appointment list on first use. The checklist opens directly for an active, recently viewed or single available appointment. Use **Visit** to start or finish the appointment. Opening a checklist leaves attendance unchanged. Use the customer name at the top right to switch appointments.

On phones and tablets, start a visit on the day screen. In **Visit**, choose **Finish visit** to return to the schedule. The next stop stays first even if it is overdue. Use **Skip** to set it aside on this device. Choose a stop first if times are missing or overlap. Appointment lookup leaves the active visit and the last debrief intact. Directions uses the saved address. The app does not track location.

On the day screen, **Talk to AI assistant** starts a live call about the next stop and offers a debrief of the previous customer. Inside a visit on any device, tap **AI assistant** in the visit navigation to start with that customer. The name above the character is the visit being edited. Before the first visit, this is the next selected customer. Say “Open the checklist” to view the fields while talking. This does not start or leave a visit. Tap the compact call bar to return to the conversation. Say “Hang up” to end the call and leave the checklist open. The assistant starts in English and can switch to German. Ask about today's schedule, request directions, answer a question, dictate a visit note or ask for a WhatsApp draft. Drafts require operator review and manual sharing. **Record** is still the separate evidence recorder.

The character takes its cue from the recognizable companion in [OpenAI's dots](https://learn.chatgpt.com/docs/dots). Its glass body and hard hat are original Reonic illustrations. Separate input and playback levels drive attention and speech, and a nod follows a confirmed change. Muting settles the face. The app honors reduced motion.

## How a call works

- The app opens `/api/v1/talk` on the visit API. Spring opens the provider connection, sends `session.start`, and waits for `session.started` before forwarding PCM16 mono audio at 24 kHz. A server relay lets all four clients share the same tools and keeps the project key off the device. OpenAI also recommends WebRTC for direct browser and mobile connections. See [GPT-Live](https://developers.openai.com/api/docs/guides/live) and the [WebSocket guide](https://developers.openai.com/api/docs/guides/voice-websockets).
- The live model handles speech and interruption. A Responses model requests scheduling and checklist operations through private server functions. The server validates the editable customer, fresh confirmation, the visible template, allowed fields, options, evidence and existing overrides. See [prompting](https://developers.openai.com/api/docs/guides/live-prompting), [delegation](https://developers.openai.com/api/docs/guides/live-delegation) and [server controls](https://developers.openai.com/api/docs/guides/voice-server-controls).
- An answer updates all clear fields together. The assistant moves on without reading back successful edits, corrections, notes or undo. It flags unresolved items and asks for clarification or permission when needed. Ask what is on the checklist to hear the current answer.
- Say “Undo that” to reverse the last checklist change for this customer during this call. Each changed row has a turn ID. Any manual edit clears the ID, even a same-value edit. A later teammate edit survives undo. A correction restores the previous value on undo. Visit notes are separate documents and use the existing analysis queue.
- The operator can end the call, say “stop” or let it expire after about a minute without speech. A disconnect stops the microphone. **Restart** checks pending fields against the server and flags only open or unverifiable items before offering to resume. It never resubmits an uncertain edit. If the link failed before field IDs arrived, check the refreshed checklist. Undo history and skipped voice questions are scoped to a call.
- Calls set `store: false`. Audio and transient captions are not archived as visit recordings. The app saves the relevant excerpt and timestamp with a checklist change, and saves an explicitly dictated note as a separate source. The device keeps route state and the last known destination. Provider data handling is subject to the project's settings. See [conversation lifecycle](https://developers.openai.com/api/docs/guides/live-conversations) and [data controls](https://developers.openai.com/api/docs/guides/your-data).

## Running the isolated day

Use a local PostgreSQL database with the project's usual credentials and a JDK supported by the backend. Set `OPENAI_API_KEY` or the existing `OPENAPI_PLATFORM_KEY` on the server only. From the repository root, start the separate process in its own terminal.

```sh
cd backend
SERVER_ADDRESS=127.0.0.1 PORT=8187 \
DB_URL='jdbc:postgresql://localhost:5432/sitevisit?currentSchema=voice_day' \
SPRING_FLYWAY_SCHEMAS=voice_day LANGFUSE_ENABLED=false \
CONTENT_STORAGE_MODE=local CONTENT_LOCAL_DIR=/private/tmp/reonic-talk-data \
mvn -Djava.version=21 -DskipTests spring-boot:run
```

In another terminal at the root, run `node backend/scripts/voice-day.mjs`. It copies appointment details from fictional cases 02, 08 and 16 and moves those three visits relative to the current time on each run. Its only target is loopback port 8187. Reserve this port for the isolated schema. It does not import photos or full conversations. Start the earliest visit and leave it with fields open to try the handoff.

On macOS with Node 24, `node backend/scripts/voice-smoke.mjs` runs a **billable** live call with synthesized speech. It refreshes the isolated appointments, resets the previous voice answer for smart energy management on the first stop, and verifies the persisted values Yes → No → Yes through save, correction and undo. Never run this script against a shared database.

## Hosted practice visits

After deploying both services, run `node backend/scripts/voice-day.mjs --hosted` for a new three-stop schedule. Use `node backend/scripts/voice-smoke.mjs --hosted` instead to include a billable speech test on that new schedule. Open the printed link on your phone. To use the same appointments on an iOS simulator, copy the UUID after `?day=` into `VISIT_PRACTICE_DAY=<uuid> ./build-ios-simulator.sh` from `frontend/`, then install that build. The same setting works for the iPhone and Mac builds. Use the hosted API for both clients. Omit the day to return to the shared schedule. Each device remembers its own started, skipped and departed stops, so the next stop can differ even when the appointments match. The normal appointments, current visit and debrief stay separate. Each link has its own schedule on the public API. Anyone with the link can edit those visits. Use fictional information only.

### Start between two visits

Run `node backend/scripts/voice-day.mjs --hosted --between` to create a fresh handoff. The first appointment uses the photos, transcript and selected reference answers from fictional case 02. These preset answers are for the interaction exercise only and do not measure extraction accuracy. Four spoken questions remain open, including scaffolding and building notes. Say “Roof access is through the gate on the left” to save a route in Building notes. Answer scaffolding feasibility separately.

Open the printed link or use the printed simulator build command. The previous visit is used only when there is no saved route for the isolated day. Starting, skipping or leaving later stops remains local to each device. The shared schedule is unchanged.

## Builds and limits

iOS builds, including the simulator, default to the hosted API. To use the isolated local server, set `VISIT_API_URL=http://127.0.0.1:8187/api/v1`. Physical devices need a reachable HTTPS API with WebSocket upgrades enabled and the Flyway migrations applied.

| Platform | Build and use |
| --- | --- |
| Mac | `./build-mac.sh` produces an ad hoc signed native app in `target/`. |
| iOS Simulator | `./build-ios-simulator.sh` builds the arm64 simulator app. |
| iPhone / iPad | `./build-ios.sh` defaults to the hosted API. Set `IOS_PROFILE` to an appropriate provisioning profile for `com.reonic.sitevisits` and `IOS_SIGNING_IDENTITY` to a matching certificate to package an IPA. Without both, the output is unsigned. |
| Android | `./build-android.sh` packages GPUI web assets and a microphone foreground service into a debug APK. Use Android SDK 36, a JDK and Gradle 8.13. Set `GRADLE` if needed. The default API is hosted. Include `https://appassets.androidplatform.net` in the API's allowed origins if using an explicit list. |
| Browser | `./build-web.sh` builds `dist/`. Use HTTPS or localhost. Foreground audio needs microphone access and AudioWorklet. If the browser blocks opening Maps by voice, tap Directions. |

Native iOS uses a voice audio session and background audio mode. Android uses a foreground service with an End action. Verify Maps prompts, Bluetooth, lock, a phone call interruption and recovery on real hardware before relying on them. iOS requests the [default navigation app](https://developer.apple.com/documentation/MapKit/preparing-your-app-to-be-the-default-navigation-app) when available and falls back to Maps.

Voice is open to everyone who can reach the API for this hackathon. There is no pairing or operator authentication. The server defaults to `VOICE_MODEL=gpt-live-1.1`, `VOICE_DELEGATE=gpt-6-luna`, `VOICE_MAX_CALLS=12` concurrent calls per instance and `VOICE_MAX_SECONDS=900` per call. Anyone with access can spend the project's voice budget and make visit edits. Limit exposure or disable voice with `VOICE_MAX_CALLS=0` when testing ends. See [latency and cost](https://developers.openai.com/api/docs/guides/voice-latency-cost).

## 10 · Scheduling by voice

The assistant can read the day, describe a stop and open its checklist. The schedule tool only lists visits. In the integration test a spoken booking request, including confirmation, leaves the schedule unchanged. Use **Appointments → New appointment** to create a visit.

For a future booking flow, collect the customer, date, work type, time window and address in a draft. Ask only for missing or ambiguous details, read the absolute local date and show any overlapping appointments. Show a short summary with **Edit**, **Cancel** and **Confirm appointment**. Editing invalidates an earlier confirmation. Cancel and call termination discard the draft. Only an explicit confirmation may create the visit. Use one server-side idempotency key per confirmed draft, scoped to the schedule, so repeated speech and retries return the same appointment.
