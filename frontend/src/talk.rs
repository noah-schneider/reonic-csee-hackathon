//! Native and web audio stay off the UI thread. Only short captions and changes reach GPUI.
use super::*;
use serde::Deserialize;
use web_time::Instant;

#[cfg(target_family = "wasm")]
mod bridge {
    use wasm_bindgen::prelude::*;
    #[wasm_bindgen(module = "/web/talk.js")]
    extern "C" {
        #[wasm_bindgen(js_name=localDay)]
        pub fn day() -> String;
        #[wasm_bindgen(js_name=voiceSnapshot)]
        pub fn snapshot() -> String;
        #[wasm_bindgen(js_name=voiceAction)]
        pub fn action(cmd: &str, data: &str);
    }
}
#[cfg(target_vendor = "apple")]
mod bridge {
    use std::ffi::{CStr, CString, c_char};
    unsafe extern "C" {
        fn reonic_talk_action(cmd: *const c_char, data: *const c_char);
        fn reonic_talk_snapshot(day: bool) -> *mut c_char;
        fn reonic_media_free(ptr: *mut c_char);
    }
    fn read(day: bool) -> String {
        // The native side returns a freshly allocated JSON string.
        unsafe {
            let ptr = reonic_talk_snapshot(day);
            if ptr.is_null() {
                return String::new();
            }
            let result = CStr::from_ptr(ptr).to_string_lossy().into_owned();
            reonic_media_free(ptr);
            result
        }
    }
    pub fn day() -> String {
        read(true)
    }
    pub fn snapshot() -> String {
        read(false)
    }
    pub fn action(cmd: &str, data: &str) {
        if let (Ok(cmd), Ok(data)) = (CString::new(cmd), CString::new(data)) {
            unsafe { reonic_talk_action(cmd.as_ptr(), data.as_ptr()) }
        }
    }
}
#[cfg(not(any(target_family = "wasm", target_vendor = "apple")))]
mod bridge {
    pub fn action(_: &str, _: &str) {}
    pub fn snapshot() -> String {
        r#"{"state":"error","events":[{"type":"error","text":"Use Talk in your browser."}]}"#.into()
    }
    pub fn day() -> String {
        let date = jiff::Timestamp::now()
            .to_zoned(jiff::tz::TimeZone::UTC)
            .date();
        serde_json::json!({"date": date.to_string()}).to_string()
    }
}
pub(super) use bridge::action;
pub(super) fn local_day() -> (String, String) {
    let data: serde_json::Value = serde_json::from_str(&bridge::day()).unwrap_or_default();
    (
        data["date"].as_str().unwrap_or_default().into(),
        data["saved"].as_str().unwrap_or_default().into(),
    )
}

#[derive(Deserialize, Default)]
#[serde(default)]
struct Snapshot {
    state: String,
    level: f32,
    output: f32,
    events: Vec<serde_json::Value>,
}

#[derive(Default)]
pub(super) struct Talk {
    pub open: bool,
    pub compact: bool,
    from_visit: bool,
    status: String,
    caption: String,
    speaker: String,
    notice: String,
    level: f32,
    output: f32,
    last_playback: Option<Instant>,
    last_interruption: Option<Instant>,
    customer: String,
    editing: String,
    directions: Option<String>,
    pending: Vec<String>,
    began: Option<Instant>,
    nodded: Option<Instant>,
    watch: Option<gpui::Task<()>>,
    draft: Option<(String, String)>,
    review_draft: bool,
}

impl Talk {
    // The avatar follows syllables. The label follows a whole phrase, including
    // the quiet parts between words and gaps in the incoming audio stream.
    fn update_playback(&mut self, now: Instant, level: f32, interrupted: bool) {
        self.output = 0.62 * self.output + 0.38 * level;
        if interrupted {
            self.last_interruption = Some(now);
        }
        // Audio meters decay for a few frames after the operator cuts in.
        let yielding = self
            .last_interruption
            .is_some_and(|last| now.duration_since(last) < Duration::from_millis(220));
        if self.status != "listening" || yielding {
            self.last_playback = None;
            return;
        }
        let continuing = self
            .last_playback
            .is_some_and(|last| now.duration_since(last) < Duration::from_millis(650));
        let threshold = if continuing { 0.025 } else { 0.06 };
        if level >= threshold {
            self.last_playback = Some(now);
        } else if !continuing {
            self.last_playback = None;
        }
    }

    fn status_label(&self) -> &'static str {
        match self.status.as_str() {
            "connecting" => "Connecting…",
            "muted" => "Muted",
            "error" => "Conversation paused",
            "ended" => "Call ended",
            _ if self.last_playback.is_some() => "Speaking",
            _ => "Listening",
        }
    }
}

fn call_button(
    id: &'static str,
    title: &'static str,
    background: u32,
    symbol: Option<&'static [u8]>,
) -> Stateful<Div> {
    let color = if background == TINT { INK } else { WHITE };
    button(id, title)
        .min_h(px(54.))
        .flex_1()
        .rounded_full()
        .justify_center()
        .gap_2()
        .bg(rgb(background))
        .hover(move |s| {
            if background == TINT {
                s.bg(rgb(LINE))
            } else {
                s.opacity(0.9)
            }
        })
        .when_some(symbol, |s, data| s.child(icon(data, 20., color)))
        .child(label(title, 16., color).font_weight(FontWeight::MEDIUM))
}

impl Landing {
    pub(super) fn talk_button(&self, cx: &mut Context<Self>) -> Stateful<Div> {
        let enabled = self.media.mode == "idle" && self.can_save();
        button("talk-visit", "Talk about this visit")
            .gap_1()
            .pr_2()
            .rounded_md()
            .child(avatar::assistant(36., Default::default()))
            .child(label("Talk", 15., 0x2350c8).font_weight(FontWeight::MEDIUM))
            .when(enabled, |s| {
                s.hover(|s| s.bg(rgb(TINT)))
                    .on_click(cx.listener(|this, _, win, cx| this.start_talk(true, win, cx)))
            })
            .when(!enabled, |s| s.opacity(0.45).tab_stop(false))
    }
    pub(super) fn start_talk(&mut self, in_visit: bool, win: &mut Window, cx: &mut Context<Self>) {
        if self.talk.open && self.talk.compact {
            self.talk.compact = false;
            cx.notify();
            return;
        }
        if self.media.mode != "idle" || !self.can_save() {
            return;
        }
        self.day.update_date();
        let id = if in_visit {
            &self.visit.id
        } else if !self.day.active().is_empty() {
            self.day.active()
        } else {
            self.day.previous()
        };
        let next = self.day.next_id(&self.schedule.choices);
        let resume = self.talk.open && self.talk.status == "error";
        let editing = if id.is_empty() || (resume && self.talk.editing == next) {
            next.clone()
        } else {
            id.to_owned()
        };
        let pending = if resume && self.talk.editing == editing {
            self.talk.pending.clone()
        } else {
            vec![]
        };
        let customer = self
            .schedule
            .choices
            .iter()
            .find(|v| v.id == editing)
            .map(|v| v.client.clone())
            .unwrap_or_default();
        win.dismiss_virtual_keyboard();
        win.focus(&self.focus.root, cx);
        let data = serde_json::json!({
            "type":"start", "url":api::voice_url(), "date":self.day.date(),
            "visit":id, "next":next, "inVisit":in_visit || !self.day.active().is_empty(),
            "resume":resume, "editing":editing, "check":pending, "practiceDay":api::PRACTICE_DAY
        });
        action("start", &data.to_string());
        self.talk = Talk {
            open: true,
            from_visit: in_visit,
            status: "connecting".into(),
            began: Some(Instant::now()),
            customer,
            editing,
            pending,
            ..Default::default()
        };
        self.talk.watch = Some(cx.spawn(async move |this, cx| {
            loop {
                cx.background_executor()
                    .timer(Duration::from_millis(32))
                    .await;
                let running = this.update(cx, |this, cx| {
                    let data: Snapshot =
                        serde_json::from_str(&bridge::snapshot()).unwrap_or_default();
                    if !data.state.is_empty() {
                        this.talk.status = data.state;
                    }
                    this.talk.level = 0.56 * this.talk.level + 0.44 * data.level;
                    let mut interrupted = false;
                    for event in data.events {
                        let val = |k: &str| event[k].as_str().unwrap_or("").to_string();
                        let text = val("text");
                        match val("type").as_str() {
                            "assistant" | "user" => {
                                let speaker = val("type");
                                if !text.trim().is_empty() {
                                    interrupted = speaker == "user";
                                }
                                if this.talk.speaker != speaker
                                    || this.talk.caption.chars().count() > 135
                                {
                                    this.talk.caption.clear();
                                }
                                this.talk.caption.push_str(&text);
                                this.talk.speaker = speaker;
                            }
                            "route" => this.talk.directions = Some(val("address")),
                            "pending" => {
                                this.talk.pending = serde_json::from_value(event["fields"].clone())
                                    .unwrap_or_default();
                            }
                            "settled" => this.talk.pending.clear(),
                            "checked" => {
                                this.talk.pending.clear();
                                this.talk.notice = text;
                            }
                            "change" => {
                                this.talk.pending.clear();
                                this.talk.nodded = Some(Instant::now());
                                this.talk.notice.clear();
                                this.sync_visits(cx);
                            }
                            "notice" | "error" => this.talk.notice = text,
                            "checklist" => this.open_talk_checklist(&val("visit"), cx),
                            "customer" => {
                                this.talk.customer = val("customer");
                                this.talk.editing = val("visit");
                                this.talk.notice.clear();
                                if this.talk.compact {
                                    this.open_talk_checklist(&val("visit"), cx);
                                }
                            }
                            "draft" => this.talk.draft = Some((val("visit"), text)),
                            _ => {}
                        }
                    }
                    this.talk
                        .update_playback(Instant::now(), data.output, interrupted);
                    let stopped = matches!(this.talk.status.as_str(), "ended" | "error");
                    if stopped {
                        this.talk.compact = false;
                        if !this.talk.pending.is_empty() {
                            this.talk.status = "error".into();
                            this.talk.notice =
                                "Last change unconfirmed. Restart to check the checklist.".into();
                        }
                        this.talk.caption.clear();
                        this.talk.level = 0.;
                        this.talk.output = 0.;
                        this.sync_visits(cx);
                        if this.talk.status == "ended" && this.talk.draft.is_none() {
                            this.talk.open = false;
                        }
                    }
                    cx.notify();
                    !stopped
                });
                if !running.unwrap_or(false) {
                    break;
                }
            }
        }));
        cx.notify();
    }
    fn open_talk_checklist(&mut self, id: &str, cx: &mut Context<Self>) {
        // Looking at the checklist never starts a visit or changes the departure history.
        if id.is_empty()
            || id != self.talk.editing
            || !self.schedule.choices.iter().any(|v| v.id == id)
        {
            return;
        }
        // The transcript shortcut and the model tool can request the same checklist
        // before its photos arrive. Keep the existing read and its progress visible.
        if self.talk.compact
            && (self.connection.loading
                || (self.visit.id == id && self.nav.pane == Pane::Checklist))
        {
            return;
        }
        if self.connection.loading
            || self.connection.saving
            || self.failed()
            || self.media.mode != "idle"
        {
            self.talk.notice = "Finish the current change before opening the checklist.".into();
            return;
        }
        self.talk.compact = true;
        self.switch_visit(id, cx);
        self.set_pane(Pane::Checklist, cx);
    }

    pub(super) fn call_bar(&self, cx: &mut Context<Self>) -> Div {
        let t = &self.talk;
        let muted = t.status == "muted";
        let mic = if muted { "Unmute" } else { "Mute" };
        let moving = !muted && !cx.reduce_motion();
        div()
            .flex()
            .items_center()
            .w_full()
            .p_1()
            .gap_1()
            .child(
                button("return-voice", "Return to voice assistant")
                    .rounded_full()
                    .flex_1()
                    .min_w_0()
                    .gap_1()
                    .px_1()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(avatar::assistant(
                        40.,
                        avatar::Pose {
                            resting: muted,
                            voice: if moving { t.output } else { 0. },
                            listening: if moving { t.level } else { 0. },
                            ..Default::default()
                        },
                    ))
                    .child(label(t.status_label(), 14., INK).font_weight(FontWeight::MEDIUM))
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.talk.compact = false;
                        cx.notify();
                    })),
            )
            .child(
                button("call-mute", mic)
                    .rounded_full()
                    .min_w(px(70.))
                    .justify_center()
                    .bg(rgb(TINT))
                    .hover(|s| s.bg(rgb(LINE)))
                    .child(label(mic, 14., INK))
                    .on_click(cx.listener(|_, _, _, _| action("mute", ""))),
            )
            .child(
                button("call-end", "End voice call")
                    .rounded_full()
                    .min_w(px(66.))
                    .justify_center()
                    .bg(rgb(0xc42936))
                    .hover(|s| s.opacity(0.9))
                    .child(label("End", 14., WHITE).font_weight(FontWeight::MEDIUM))
                    .on_click(cx.listener(|this, _, _, cx| this.stop_talk(cx))),
            )
    }

    pub(super) fn stop_talk(&mut self, cx: &mut Context<Self>) {
        action("stop", "");
        self.talk.watch = None;
        self.talk.open = false;
        self.talk.compact = false;
        self.talk.caption.clear();
        self.sync_visits(cx);
        cx.notify();
    }
    pub(super) fn apply_voice_draft(&mut self, cx: &mut Context<Self>) {
        if self.talk.review_draft
            && self
                .talk
                .draft
                .as_ref()
                .is_some_and(|(id, _)| id == &self.visit.id)
            && let Some((_, text)) = self.talk.draft.take()
        {
            self.talk.review_draft = false;
            self.install_draft(text, cx);
            self.set_pane(Pane::Visit, cx);
        }
    }
    pub(super) fn voice_view(&self, width: f32, height: f32, cx: &mut Context<Self>) -> Div {
        let t = &self.talk;
        let muted = t.status == "muted";
        let ready = t.status == "listening" || muted;
        let size = (width * 0.62).min(height * 0.36).clamp(116., 274.);
        let moving = !cx.reduce_motion() && !muted && (ready || t.status == "connecting");
        let time = if moving {
            t.began.map_or(0., |start| start.elapsed().as_secs_f32())
        } else {
            0.
        };
        let pose = avatar::Pose {
            time,
            voice: if moving { t.output } else { 0. },
            listening: if moving { t.level } else { 0. },
            resting: muted || t.status == "ended" || t.status == "error",
            connecting: t.status == "connecting",
            nod: if moving {
                t.nodded.map_or(0., |start| {
                    (start.elapsed().as_secs_f32() * 7.)
                        .min(std::f32::consts::PI)
                        .sin()
                })
            } else {
                0.
            },
        };
        let mic = if muted { "Unmute" } else { "Mute" };
        let close = if ready || t.status == "connecting" {
            "End"
        } else {
            "Close"
        };
        div()
            .w_full()
            .max_w(px(560.))
            .px_5()
            .pt(px((height * 0.06).clamp(16., 62.)))
            .pb_5()
            .flex()
            .flex_col()
            .items_center()
            .gap_3()
            .child(
                label(
                    if t.customer.is_empty() {
                        "Your day".to_owned()
                    } else {
                        format!("Editing · {}", t.customer)
                    },
                    17.,
                    INK,
                )
                .font_weight(FontWeight::SEMIBOLD),
            )
            .child(
                div()
                    .py(px(((height - 530.) * 0.055).clamp(0., 32.)))
                    .child(avatar::assistant(size, pose)),
            )
            .child(heading("talk-status", t.status_label(), 1, 22.))
            .when(ready || t.status == "connecting", |s| {
                s.child(
                    div()
                        .min_h(px(if height < 530. { 44. } else { 104. }))
                        .child(
                            label(t.caption.trim().to_owned(), 17., INK)
                                .line_height(px(23.))
                                .text_center(),
                        ),
                )
            })
            .when(!t.notice.is_empty(), |s| {
                s.child(
                    label(
                        t.notice.clone(),
                        15.,
                        if t.status == "error" {
                            0x855307
                        } else {
                            0x2350c8
                        },
                    )
                    .text_center(),
                )
            })
            .child(
                div()
                    .flex()
                    .gap_3()
                    .w_full()
                    .max_w(px(362.))
                    .mt_2()
                    .when(ready, |s| {
                        s.child(
                            call_button(
                                "voice-mute",
                                mic,
                                TINT,
                                Some(include_bytes!("../assets/icons/mic.svg")),
                            )
                            .on_click(cx.listener(|_, _, _, _| action("mute", ""))),
                        )
                    })
                    .when(t.status == "error", |s| {
                        s.child(call_button("voice-retry", "Restart", TINT, None).on_click(
                            cx.listener(|this, _, win, cx| {
                                this.start_talk(this.talk.from_visit, win, cx)
                            }),
                        ))
                    })
                    .child(
                        call_button("voice-end", close, if ready { 0xc42936 } else { INK }, None)
                            .on_click(cx.listener(|this, _, _, cx| this.stop_talk(cx))),
                    ),
            )
            .when(ready && !t.editing.is_empty(), |s| {
                if self.connection.loading {
                    let text = if self.connection.reconnecting {
                        "Reconnecting to checklist…"
                    } else {
                        "Opening checklist…"
                    };
                    return s.child(label(text, 16., MUTED).py_3());
                }
                let id = t.editing.clone();
                s.child(
                    button("open-voice-checklist", "Open checklist")
                        .rounded_lg()
                        .px_4()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(
                            label("Open checklist", 16., 0x2350c8).font_weight(FontWeight::MEDIUM),
                        )
                        .on_click(
                            cx.listener(move |this, _, _, cx| this.open_talk_checklist(&id, cx)),
                        ),
                )
            })
            .when_some(t.directions.clone(), |s, address| {
                s.child(
                    div().flex().w_full().max_w(px(362.)).child(
                        call_button(
                            "directions",
                            "Directions",
                            INK,
                            Some(include_bytes!("../assets/icons/directions.svg")),
                        )
                        .on_click(cx.listener(move |_, _, _, _| action("directions", &address))),
                    ),
                )
            })
            .when_some(t.draft.as_ref(), |s, (id, _)| {
                let visit = id.clone();
                s.child(
                    button("review-draft", "Review WhatsApp draft")
                        .px_4()
                        .rounded_lg()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(label("Review WhatsApp draft", 16., 0x2350c8))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            this.stop_talk(cx);
                            this.talk.review_draft = true;
                            this.switch_visit(&visit, cx);
                            this.apply_voice_draft(cx);
                        })),
                )
            })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn speech_survives_pauses_but_quiet_audio_cannot_restart_it() {
        let mut call = Talk {
            status: "listening".into(),
            ..Default::default()
        };
        let start = Instant::now();
        for (ms, output, label) in [
            (0, 0.04, "Listening"),
            (32, 0.3, "Speaking"),
            (420, 0., "Speaking"),
            (600, 0.04, "Speaking"),
            (1150, 0., "Speaking"),
            (1300, 0.04, "Listening"),
            (1400, 0.2, "Speaking"),
        ] {
            call.update_playback(start + Duration::from_millis(ms), output, false);
            assert_eq!(call.status_label(), label, "at {ms} ms");
        }
    }

    #[test]
    fn interruptions_and_call_controls_take_priority_over_playback() {
        let mut call = Talk {
            status: "listening".into(),
            ..Default::default()
        };
        let now = Instant::now();
        call.update_playback(now, 0.5, false);
        call.update_playback(now, 0.5, true);
        assert_eq!(call.status_label(), "Listening");
        call.update_playback(now + Duration::from_millis(64), 0.2, false);
        assert_eq!(call.status_label(), "Listening");
        let now = now + Duration::from_millis(350);
        for (state, label) in [
            ("muted", "Muted"),
            ("connecting", "Connecting…"),
            ("error", "Conversation paused"),
            ("ended", "Call ended"),
        ] {
            call.update_playback(now, 0.5, false);
            assert_eq!(call.status_label(), "Speaking");
            call.status = state.into();
            call.update_playback(now, 0.5, false);
            assert_eq!(call.status_label(), label);
            call.status = "listening".into();
            call.update_playback(now, 0., false);
            assert_eq!(call.status_label(), "Listening");
        }
    }
}
