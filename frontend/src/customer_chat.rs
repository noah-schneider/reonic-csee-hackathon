//! Customer WhatsApp survey: wire types for `/visits/{id}/customer-chat` and the
//! conversation view. Funding answers never reach this app; the server sends only
//! a redacted line and the estimated total.
use crate::{INK, LINE, Landing, MUTED, TINT, WHITE, api, button, heading, label};
use gpui::{Context, Div, FontWeight, Stateful, div, prelude::*, px, rgb};
use serde::Deserialize;
use serde_json::json;

type Result<T> = std::result::Result<T, String>;

#[derive(Clone, Debug, Default, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct ChatView {
    pub id: String,
    pub status: String,
    pub language: String,
    pub simulated: bool,
    pub auto_reply_note: String,
    pub draft_message: Option<String>,
    pub topics: Vec<TopicView>,
    pub follow_up_rounds: u8,
    pub max_follow_up_rounds: u8,
    pub funding: FundingView,
    pub messages: Vec<MessageView>,
    pub awaiting_reply: bool,
    pub source_filename: Option<String>,
    pub demo_path: Option<String>,
    pub approved_at: Option<String>,
}

#[derive(Clone, Debug, Default, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct TopicView {
    pub id: String,
    pub label: String,
    pub status: String,
    pub answer: Option<String>,
    pub reason: Option<String>,
    pub photos: Vec<String>,
}

#[derive(Clone, Debug, Default, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct FundingView {
    pub requested: bool,
    pub status: String,
    pub line: Option<String>,
}

#[derive(Clone, Debug, Default, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct MessageView {
    pub id: String,
    pub direction: String,
    pub text: Option<String>,
    pub redacted: bool,
    pub photos: Vec<String>,
    pub at: String,
}

impl ChatView {
    /// Running chats are polled; the assistant may answer at any time.
    pub fn running(&self) -> bool {
        matches!(self.status.as_str(), "active" | "funding")
    }

    /// A discarded draft counts as no chat.
    pub fn started(&self) -> bool {
        self.status != "draft" && self.approved_at.is_some()
    }

    pub fn answered(&self) -> usize {
        self.topics
            .iter()
            .filter(|t| t.status == "answered")
            .count()
    }
}

pub async fn latest(visit: &str) -> Result<Option<ChatView>> {
    let bytes = api::request(
        "GET",
        &format!("/{visit}/customer-chat"),
        "application/json",
        vec![],
    )
    .await?;
    if bytes.iter().all(u8::is_ascii_whitespace) {
        return Ok(None);
    }
    serde_json::from_slice(&bytes)
        .map(Some)
        .map_err(|e| format!("Invalid customer chat: {e}"))
}

pub async fn draft(
    visit: &str,
    topics: Vec<String>,
    funding: bool,
    english: bool,
) -> Result<ChatView> {
    api::json(
        "POST",
        &format!("/{visit}/customer-chat"),
        Some(json!({
            "topics": topics,
            "includeFunding": funding,
            "language": if english { "en" } else { "de" },
        })),
    )
    .await
}

pub async fn approve(visit: &str, chat: &str, message: String) -> Result<ChatView> {
    api::json(
        "POST",
        &format!("/{visit}/customer-chat/{chat}/approve"),
        Some(json!({ "message": message })),
    )
    .await
}

pub async fn close(visit: &str, chat: &str) -> Result<ChatView> {
    api::json(
        "POST",
        &format!("/{visit}/customer-chat/{chat}/close"),
        None,
    )
    .await
}

/// The demo phone page lives next to the API, outside `/api/v1`.
pub fn demo_url(path: &str) -> String {
    let visits = api::endpoint("");
    let root = visits
        .trim_end_matches("/visits")
        .trim_end_matches("/v1")
        .trim_end_matches("/api");
    format!("{root}{path}")
}

/// Pastel status pill (design language §2).
pub fn pill(text: &'static str, tone: Tone) -> Div {
    let (bg, fg) = match tone {
        Tone::Good => (0xd8f0dd, 0x166a30),
        Tone::Warn => (0xfceec8, 0x7a5a0a),
        Tone::Error => (0xfad8d2, 0xa81d12),
        Tone::Info => (0xe5ebfc, 0x2350c8),
        Tone::Neutral => (0xf4f4f5, 0x52525b),
    };
    div()
        .flex_shrink_0()
        .rounded_full()
        .px(px(9.))
        .py(px(2.))
        .bg(rgb(bg))
        .child(label(text, 12., fg).font_weight(FontWeight::SEMIBOLD))
}

#[derive(Clone, Copy)]
pub enum Tone {
    Good,
    Warn,
    Error,
    Info,
    Neutral,
}

pub fn topic_pill(status: &str) -> Div {
    match status {
        "answered" => pill("Answered", Tone::Good),
        "missing" => pill("Missing", Tone::Error),
        "needs_review" => pill("Needs review", Tone::Info),
        "asked_again" => pill("Asked again", Tone::Warn),
        _ => pill("Waiting", Tone::Neutral),
    }
}

pub fn status_line(chat: &ChatView) -> (&'static str, Tone) {
    match chat.status.as_str() {
        "active" if chat.awaiting_reply => ("Reading the reply…", Tone::Info),
        "active" => ("Waiting for the customer", Tone::Neutral),
        "funding" => ("Funding check in progress", Tone::Info),
        "completed" => ("Completed", Tone::Good),
        "closed" => ("Stopped", Tone::Neutral),
        _ => ("Draft", Tone::Neutral),
    }
}

/// HH:MM in the viewer's time zone, so it matches what the customer sees on their phone.
fn time_of(at: &str) -> String {
    match at.parse::<jiff::Timestamp>() {
        Ok(t) => {
            let offset = jiff::tz::Offset::from_seconds(local_offset_seconds(t))
                .unwrap_or(jiff::tz::Offset::UTC);
            t.to_zoned(jiff::tz::TimeZone::fixed(offset))
                .strftime("%H:%M")
                .to_string()
        }
        Err(_) => at
            .split('T')
            .nth(1)
            .map(|t| t.chars().take(5).collect())
            .unwrap_or_default(),
    }
}

#[cfg(target_family = "wasm")]
fn local_offset_seconds(t: jiff::Timestamp) -> i32 {
    let date = js_sys::Date::new(&wasm_bindgen::JsValue::from_f64(t.as_millisecond() as f64));
    // getTimezoneOffset is minutes behind UTC (CET gives -60).
    -(date.get_timezone_offset() as i32) * 60
}

#[cfg(not(target_family = "wasm"))]
fn local_offset_seconds(_: jiff::Timestamp) -> i32 {
    0
}

impl Landing {
    /// Topics, funding line and the redacted transcript of a sent survey.
    pub(super) fn customer_chat_view(&self, chat: &ChatView, cx: &mut Context<Self>) -> Div {
        let (status, tone) = status_line(chat);
        let mut page = div().flex().flex_col().w_full().min_w_0().gap_3();
        page = page.child(
            div()
                .flex()
                .items_center()
                .gap_2()
                .child(heading("chat-status", "Customer answers", 3, 16.))
                .when(!chat.topics.is_empty(), |s| {
                    s.child(label(
                        format!("{} of {}", chat.answered(), chat.topics.len()),
                        13.,
                        MUTED,
                    ))
                })
                .child(div().flex_1())
                .child(pill(status, tone)),
        );
        if chat.running() {
            page = page.child(
                label(
                    "The assistant replies on its own. It asks again only about these points, at most twice.",
                    13.,
                    MUTED,
                )
                .line_height(px(18.)),
            );
        }
        page = page.child(
            div()
                .flex()
                .flex_col()
                .rounded_xl()
                .border_1()
                .border_color(rgb(LINE))
                .bg(rgb(WHITE))
                .children(chat.topics.iter().enumerate().map(|(i, topic)| {
                    let detail = match topic.status.as_str() {
                        "answered" => topic.answer.clone(),
                        _ => topic.reason.clone(),
                    };
                    div()
                        .flex()
                        .flex_col()
                        .gap(px(2.))
                        .px_3()
                        .py_2()
                        .when(i > 0, |s| s.border_t_1().border_color(rgb(LINE)))
                        .child(
                            div()
                                .flex()
                                .items_center()
                                .gap_2()
                                .child(label(topic.label.clone(), 15., INK).flex_1().min_w_0())
                                .child(topic_pill(&topic.status)),
                        )
                        .when_some(detail, |s, d| {
                            s.child(label(d, 13., MUTED).line_height(px(18.)))
                        })
                        .when(!topic.photos.is_empty(), |s| {
                            s.child(label(
                                format!(
                                    "{} photo{} in the gallery",
                                    topic.photos.len(),
                                    if topic.photos.len() == 1 { "" } else { "s" }
                                ),
                                13.,
                                MUTED,
                            ))
                        })
                })),
        );
        if chat.funding.requested
            && let Some(line) = chat.funding.line.clone()
        {
            page = page.child(
                div()
                    .flex()
                    .w_full()
                    .items_center()
                    .gap_2()
                    .px_3()
                    .py_2()
                    .rounded_xl()
                    .bg(rgb(TINT))
                    .child(
                        label(line, 14., 0x071b71)
                            .font_weight(FontWeight::MEDIUM)
                            .flex_1()
                            .min_w_0(),
                    )
                    .child(label("Answers private", 12., MUTED).flex_none()),
            );
        }
        if let Some(source) = &chat.source_filename {
            let name = source.trim_start_matches("extra/").trim_end_matches(".txt");
            page = page.child(
                label(
                    format!("Added to the visit as “{name}”. The checklist updates automatically."),
                    13.,
                    MUTED,
                )
                .line_height(px(18.)),
            );
        }
        page = page.child(heading("chat-messages", "Chat", 3, 16.).pt_1());
        page = page.child(
            div()
                .flex()
                .flex_col()
                .w_full()
                .gap_2()
                .children(chat.messages.iter().map(|m| self.chat_bubble(m))),
        );
        let mut actions = div().flex().flex_wrap().gap_2();
        if chat.simulated
            && let Some(path) = chat.demo_path.clone()
        {
            actions = actions.child(ghost("open-demo", "Open demo phone").on_click(
                move |_, _, cx| {
                    cx.open_url(&demo_url(&path));
                },
            ));
        }
        if chat.running() {
            actions = actions.child(
                ghost("stop-chat", "Stop chat")
                    .on_click(cx.listener(|this, _, _, cx| this.close_customer_chat(cx))),
            );
        } else {
            actions = actions.child(ghost("new-survey", "Ask something else").on_click(
                cx.listener(|this, _, _, cx| {
                    this.follow_up.composing = true;
                    this.follow_up.scroll.set_offset(Default::default());
                    cx.notify();
                }),
            ));
        }
        page.child(actions)
    }

    fn chat_bubble(&self, m: &MessageView) -> Div {
        if m.redacted || m.direction == "system" {
            return div().flex().justify_center().child(
                div()
                    .rounded_full()
                    .px_3()
                    .py_1()
                    .bg(rgb(0xf4f4f5))
                    .child(label(m.text.clone().unwrap_or_default(), 12., 0x52525b)),
            );
        }
        let ours = m.direction == "outbound";
        let mut bubble = div()
            .flex()
            .flex_col()
            .gap_1()
            // Without min_w_0 a flex item never shrinks below its text width and overflows on phones.
            .min_w_0()
            .max_w(px(460.))
            .px_3()
            .py_2()
            .rounded_xl()
            .border_1()
            .border_color(rgb(if ours { 0xdbe4fb } else { LINE }))
            .bg(rgb(if ours { TINT } else { WHITE }));
        if let Some(text) = &m.text {
            bubble = bubble.child(label(text.clone(), 14., INK).line_height(px(20.)));
        }
        if !m.photos.is_empty() {
            bubble = bubble.child(label(
                format!(
                    "{} photo{}: {}",
                    m.photos.len(),
                    if m.photos.len() == 1 { "" } else { "s" },
                    m.photos.join(", ")
                ),
                13.,
                MUTED,
            ));
        }
        bubble = bubble.child(
            label(
                format!(
                    "{} · {}",
                    if ours { "Sent" } else { "Customer" },
                    time_of(&m.at)
                ),
                11.,
                MUTED,
            )
            .when(ours, |s| s.text_right()),
        );
        div()
            .flex()
            .w_full()
            .when(ours, |s| s.justify_end().pl_8())
            .when(!ours, |s| s.justify_start().pr_8())
            .child(bubble)
    }
}

pub fn ghost(id: &'static str, name: &'static str) -> Stateful<Div> {
    button(id, name)
        .px_3()
        .rounded_full()
        .justify_center()
        .hover(|s| s.bg(rgb(TINT)))
        .child(label(name, 14., 0x2350c8).font_weight(FontWeight::MEDIUM))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_the_redacted_chat_view() {
        let view: ChatView = serde_json::from_value(json!({
            "id": "c1", "status": "completed", "language": "de", "simulated": true,
            "topics": [{"id": "a", "label": "Meter number", "status": "answered", "answer": "1EMH"},
                       {"id": "b", "label": "Meter reading 1.8.0", "status": "needs_review", "reason": "Photo too dark to read", "photos": ["x.jpg"]}],
            "funding": {"requested": true, "status": "completed", "line": "Funding check completed · approx. €19,600", "totalEur": 19600},
            "messages": [{"id": "m", "direction": "system", "text": "Funding check answered · answers hidden", "redacted": true, "at": "2026-12-12T10:15:00Z"}],
            "approvedAt": "2026-12-12T10:00:00Z", "demoPath": "/demo/whatsapp/c1"
        }))
        .unwrap();
        assert!(view.started());
        assert!(!view.running());
        assert_eq!(view.answered(), 1);
        assert_eq!(time_of(&view.messages[0].at), "10:15");
        let discarded: ChatView =
            serde_json::from_value(json!({"id": "d", "status": "closed"})).unwrap();
        assert!(!discarded.started());
    }

    #[test]
    fn demo_url_sits_beside_the_api() {
        assert!(demo_url("/demo/whatsapp/c1").ends_with("/demo/whatsapp/c1"));
        assert!(!demo_url("/demo/whatsapp/c1").contains("/api/v1"));
    }
}
