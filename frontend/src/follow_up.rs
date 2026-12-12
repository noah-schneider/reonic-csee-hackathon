//! WhatsApp survey of the customer. The consultant picks open points (and the
//! funding check), reviews the first message and approves it. Only then does the
//! server send it; afterwards its assistant answers the customer on its own.
//! A message drafted by voice stays a local draft to copy or share by hand.
use crate::{
    INK, LINE, Landing, MUTED, Pane, TINT, WHITE, api, back_button, button,
    customer_chat::{self, ChatView, ghost},
    field_input::FieldInput,
    heading, icon, label, page_bar, page_title,
    visit::Visit,
};
use gpui::{
    Context, Div, Entity, FontWeight, ScrollHandle, Stateful, Task, Window, div, prelude::*, px,
    rgb,
};
use std::time::Duration;

use crate::drafts::{Basis, Saved, Selection};

pub(super) const MAX_QUESTIONS: usize = 5;
const CHECK_PREVIEW: usize = 2;
#[cfg(target_family = "wasm")]
mod web {
    use wasm_bindgen::prelude::*;

    #[wasm_bindgen(module = "/web/api.js")]
    extern "C" {
        #[wasm_bindgen(js_name = canShareDraft)]
        pub fn can_share() -> bool;
        #[wasm_bindgen(js_name = shareDraft)]
        pub fn share(text: &str) -> js_sys::Promise;
        #[wasm_bindgen(js_name = copyDraft)]
        pub fn copy(text: &str) -> js_sys::Promise;
    }
}

fn can_share() -> bool {
    #[cfg(target_family = "wasm")]
    return web::can_share();
    #[cfg(not(target_family = "wasm"))]
    cfg!(any(target_os = "ios", target_os = "macos"))
}

#[cfg(any(target_os = "ios", target_os = "macos"))]
fn share_native(text: &str, anchor: gpui::Point<gpui::Pixels>) -> bool {
    unsafe extern "C" {
        fn reonic_share_draft(bytes: *const u8, length: usize, x: f64, y: f64) -> bool;
    }
    // The Apple bridge copies the UTF-8 bytes before returning.
    unsafe {
        reonic_share_draft(
            text.as_ptr(),
            text.len(),
            f32::from(anchor.x).into(),
            f32::from(anchor.y).into(),
        )
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum DraftAction {
    Copy,
    Share,
}

#[derive(Default, PartialEq, Eq)]
enum Feedback {
    #[default]
    Idle,
    Copied,
    Failed(DraftAction),
}

fn message_button(
    id: &'static str,
    name: &'static str,
    enabled: bool,
    primary: bool,
) -> Stateful<Div> {
    button(id, name)
        .rounded_md()
        .justify_center()
        .gap_2()
        .min_h(px(48.))
        .bg(rgb(if primary { INK } else { 0xf4f4f5 }))
        .when(enabled, |s| {
            s.hover(|s| s.bg(rgb(if primary { 0x34343a } else { LINE })))
        })
        .when(!enabled, |s| {
            s.opacity(0.45).cursor_default().tab_stop(false)
        })
}

fn show_more(id: &'static str, noun: &str, hidden: usize, expanded: bool) -> Stateful<Div> {
    let text = if expanded {
        format!("Show fewer {noun}")
    } else {
        format!("Show {hidden} more {noun}")
    };
    button(id, text.clone())
        .aria_expanded(expanded)
        .px_1()
        .rounded_md()
        .hover(|s| s.bg(rgb(TINT)))
        .child(label(text, 14., 0x2350c8))
}

fn checkbox(checked: bool) -> Div {
    div()
        .size(px(20.))
        .flex()
        .flex_shrink_0()
        .items_center()
        .justify_center()
        .border_1()
        .rounded_sm()
        .border_color(rgb(if checked { INK } else { MUTED }))
        .when(checked, |s| {
            s.bg(rgb(INK)).child(icon(
                include_bytes!("../assets/icons/check.svg"),
                15.,
                WHITE,
            ))
        })
}

impl Visit {
    pub fn has_follow_up(&self) -> bool {
        !self.questions.is_empty() || !self.site_checks.is_empty()
    }

    /// KfW 458 applies to heat pumps; a PV-only visit gets the "no federal grant" note.
    /// Same rule as the API: every scope except solar only includes a heat pump.
    fn heat_pump(&self) -> bool {
        self.scope != crate::Scope::Only(crate::Trade::Solar)
    }
}

#[derive(Default)]
pub(super) struct FollowUp {
    pub open: bool,
    pub scroll: ScrollHandle,
    /// Editable first message of a drafted chat.
    pub draft: Option<Entity<FieldInput>>,
    /// The draft came from voice or this device, not from a server chat.
    local: bool,
    pub chat: Option<ChatView>,
    pub(super) choosing: bool,
    loaded: bool,
    task: Option<Task<()>>,
    poll: Option<Task<()>>,
    selected: Vec<String>,
    english: bool,
    funding: bool,
    expanded: bool,
    checks_expanded: bool,
    stale: bool,
    feedback: Feedback,
    #[cfg(target_family = "wasm")]
    pending_action: Option<Task<()>>,
    basis: Basis,
    original: Selection,
    stored: Option<Saved>,
    storage_error: bool,
    error: Option<String>,
}

#[derive(Debug, PartialEq)]
enum Mode {
    Choose,
    /// A message drafted by voice or restored from this device. Copy or share it by hand.
    Local,
    Preview,
    Conversation,
}

impl FollowUp {
    fn selection(&self) -> Selection {
        Selection {
            selected: self.selected.clone(),
            english: self.english,
            visit_time: false,
        }
    }

    fn set_selection(&mut self, selection: &Selection) {
        self.selected.clone_from(&selection.selected);
        self.english = selection.english;
    }

    fn count(&self) -> usize {
        self.selected.len()
    }

    pub fn changed(&mut self, visit: &Visit) {
        self.selected
            .retain(|id| visit.questions.iter().any(|q| &q.id == id));
        self.stale = (self.task.is_some() || self.draft.is_some())
            && self.basis.changed(visit, &self.original);
    }

    fn mode(&self) -> Mode {
        match &self.chat {
            _ if self.choosing => Mode::Choose,
            _ if self.local && self.draft.is_some() => Mode::Local,
            Some(chat) if chat.status == "draft" && self.draft.is_some() => Mode::Preview,
            Some(chat) if chat.started() => Mode::Conversation,
            _ => Mode::Choose,
        }
    }

    /// Shown in the visit overview, even after every question has been answered.
    pub fn visible(&self, visit: &Visit) -> bool {
        self.draft.is_some()
            || self.chat.as_ref().is_some_and(ChatView::started)
            || visit.heat_pump()
    }

    pub fn action(&self) -> &'static str {
        if self.task.is_some() {
            return "Working…";
        }
        if self.local && self.draft.is_some() {
            return "View draft";
        }
        match self.chat.as_ref().map(|c| c.status.as_str()) {
            Some("draft") if self.draft.is_some() => "Review message",
            Some("active") | Some("funding") => "Waiting for answers",
            Some("completed") => "Answers received",
            _ => "Ask customer",
        }
    }
}

impl Landing {
    pub(super) fn open_follow_up(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        let state = &mut self.follow_up;
        state.open = true;
        state.choosing = false;
        if state.mode() == Mode::Choose && state.task.is_none() {
            state.selected.clear();
        }
        state.scroll.set_offset(Default::default());
        win.focus(&self.focus.root, cx);
        self.refresh_chat(cx);
        cx.notify();
    }

    pub(super) fn questions_ready(&self) -> bool {
        self.visit.analysis_id.is_some()
            && matches!(self.analysis, crate::visit_overview::Analysis::Idle)
    }

    fn draft_input(message: String, cx: &mut Context<Self>) -> Entity<FieldInput> {
        let field =
            cx.new(|cx| FieldInput::new("WhatsApp message", "Message", message, cx).with_rows(4));
        cx.observe(&field, |this, _, cx| {
            this.follow_up.feedback = Feedback::Idle;
            cx.notify();
        })
        .detach();
        field
    }

    pub(super) fn restore_draft(&mut self, cx: &mut Context<Self>) {
        self.follow_up = Default::default();
        if let Some(saved) = Saved::read(&self.visit.id) {
            let state = &mut self.follow_up;
            state.draft = Some(Self::draft_input(saved.message.clone(), cx));
            state.local = true;
            state.set_selection(&saved.selection);
            state.original = saved.selection.clone();
            state.basis = saved.basis.clone();
            state.stored = Some(saved);
            state.changed(&self.visit);
        }
    }

    fn persist_draft(&mut self, cx: &mut Context<Self>) {
        let state = &mut self.follow_up;
        let Some(field) = &state.draft else {
            return;
        };
        let saved = Saved {
            visit: self.visit.id.clone(),
            message: field.read(cx).text().to_owned(),
            selection: state.original.clone(),
            basis: state.basis.clone(),
        };
        state.storage_error = !saved.write();
        if !state.storage_error {
            state.stored = Some(saved);
        }
        cx.notify();
    }

    fn storage_actions(&self, cx: &mut Context<Self>) -> Div {
        let state = &self.follow_up;
        let body = state
            .draft
            .as_ref()
            .map(|f| f.read(cx).text())
            .unwrap_or_default();
        let same = state
            .stored
            .as_ref()
            .is_some_and(|s| s.message == body && s.basis == state.basis);
        let hint = if state.storage_error {
            "Storage unavailable. Copy your message before leaving."
        } else if same {
            "Saved for this visit in this browser until removed or site data is cleared."
        } else if state.stored.is_some() {
            "Unsaved edits. Your previous version is still saved in this browser."
        } else {
            "Temporary. Switching visits or reloading discards this message."
        };
        let can_store = !body.trim().is_empty() && !same;
        div()
            .flex()
            .flex_col()
            .gap_1()
            .child(
                label(
                    hint,
                    13.,
                    if state.storage_error { 0x855307 } else { MUTED },
                )
                .line_height(px(18.)),
            )
            .when(cfg!(target_family = "wasm"), |s| {
                s.child(
                    div()
                        .flex()
                        .flex_wrap()
                        .items_center()
                        .justify_between()
                        .child(
                            button("save-local-draft", "Save draft on this device")
                                .px_1()
                                .child(label(
                                    if same {
                                        "Saved on this device"
                                    } else {
                                        "Save draft on this device"
                                    },
                                    14.,
                                    if can_store { 0x2350c8 } else { MUTED },
                                ))
                                .when(!can_store, |s| s.cursor_default().tab_stop(false))
                                .when(can_store, |s| {
                                    s.on_click(cx.listener(|this, _, _, cx| this.persist_draft(cx)))
                                }),
                        )
                        .when(state.stored.is_some(), |s| {
                            s.child(
                                button("remove-local-draft", "Remove saved copy")
                                    .child(label("Remove saved copy", 14., 0x2350c8))
                                    .on_click(cx.listener(|this, _, _, cx| {
                                        this.follow_up.storage_error =
                                            !Saved::remove(&this.visit.id);
                                        if !this.follow_up.storage_error {
                                            this.follow_up.stored = None;
                                        }
                                        cx.notify();
                                    })),
                            )
                        }),
                )
            })
    }

    pub(super) fn install_draft(&mut self, text: String, cx: &mut Context<Self>) {
        self.follow_up.draft = Some(Self::draft_input(text, cx));
        self.follow_up.local = true;
        self.follow_up.basis = Basis::from_visit(&self.visit);
        self.follow_up.original = self.follow_up.selection();
        self.follow_up.stale = false;
        self.follow_up.open = true;
        self.follow_up.choosing = false;
    }

    /// Loads the visit's latest customer chat, so the overview row shows the survey state.
    pub(super) fn refresh_chat(&mut self, cx: &mut Context<Self>) {
        let visit = self.visit.id.clone();
        cx.spawn(async move |entity, cx| {
            let result = customer_chat::latest(&visit).await;
            let _ = entity.update(cx, |this, cx| {
                if this.visit.id != visit {
                    return;
                }
                if let Ok(chat) = result {
                    this.show_chat(chat, cx);
                }
                this.follow_up.loaded = true;
                cx.notify();
            });
        })
        .detach();
    }

    fn show_chat(&mut self, chat: Option<ChatView>, cx: &mut Context<Self>) {
        let state = &mut self.follow_up;
        if let Some(view) = &chat
            && !state.local
        {
            if view.status == "draft" && state.draft.is_none() {
                let text = view.draft_message.clone().unwrap_or_default();
                state.draft = Some(cx.new(|cx| {
                    FieldInput::new("WhatsApp message", "Message", text, cx).with_rows(8)
                }));
                state.basis = Basis::from_visit(&self.visit);
                state.original = state.selection();
            }
            if view.status != "draft" {
                state.draft = None;
            }
        }
        state.chat = chat;
        self.watch_chat(cx);
    }

    /// Polls a running chat so new replies and the funding status appear without a reload.
    fn watch_chat(&mut self, cx: &mut Context<Self>) {
        let running = self.follow_up.chat.as_ref().is_some_and(ChatView::running);
        if !running || self.follow_up.poll.is_some() {
            return;
        }
        let visit = self.visit.id.clone();
        self.follow_up.poll = Some(cx.spawn(async move |entity, cx| {
            loop {
                cx.background_executor().timer(Duration::from_secs(3)).await;
                let result = customer_chat::latest(&visit).await;
                let keep = entity
                    .update(cx, |this, cx| {
                        if this.visit.id != visit {
                            return false;
                        }
                        if let Ok(Some(chat)) = result
                            && this.follow_up.chat.as_ref() != Some(&chat)
                        {
                            this.follow_up.chat = Some(chat);
                            cx.notify();
                        }
                        let running = this.follow_up.chat.as_ref().is_some_and(ChatView::running);
                        if !running {
                            this.follow_up.poll = None;
                            // The answers were added as a source: pick up the checklist update.
                            this.sync_visits(cx);
                        }
                        running
                    })
                    .unwrap_or(false);
                if !keep {
                    break;
                }
            }
        }));
    }

    fn preview_chat(&mut self, cx: &mut Context<Self>) {
        let visit = self.visit.id.clone();
        let state = &mut self.follow_up;
        let ids = state.selected.clone();
        let english = state.english;
        let funding = state.funding;
        state.error = None;
        state.feedback = Feedback::Idle;
        state.stale = false;
        state.scroll.set_offset(Default::default());
        state.task = Some(cx.spawn(async move |entity, cx| {
            let result = customer_chat::draft(&visit, ids, funding, english).await;
            let _ = entity.update(cx, |this, cx| {
                this.follow_up.task = None;
                match result {
                    Ok(chat) => {
                        this.follow_up.draft = None;
                        this.follow_up.local = false;
                        this.follow_up.choosing = false;
                        this.show_chat(Some(chat), cx);
                    }
                    Err(e) => {
                        this.follow_up.error = Some(e);
                        this.sync_visits(cx);
                    }
                }
                cx.notify();
            });
        }));
        cx.notify();
    }

    fn approve_chat(&mut self, cx: &mut Context<Self>) {
        let (Some(chat), Some(field)) = (self.follow_up.chat.clone(), self.follow_up.draft.clone())
        else {
            return;
        };
        let visit = self.visit.id.clone();
        let message = field.read(cx).text().trim().to_owned();
        self.follow_up.error = None;
        self.follow_up.task = Some(cx.spawn(async move |entity, cx| {
            let result = customer_chat::approve(&visit, &chat.id, message).await;
            let _ = entity.update(cx, |this, cx| {
                this.follow_up.task = None;
                match result {
                    Ok(chat) => {
                        this.follow_up.scroll.set_offset(Default::default());
                        this.show_chat(Some(chat), cx);
                    }
                    Err(e) => this.follow_up.error = Some(e),
                }
                cx.notify();
            });
        }));
        cx.notify();
    }

    pub(super) fn close_customer_chat(&mut self, cx: &mut Context<Self>) {
        let Some(chat) = self.follow_up.chat.clone() else {
            return;
        };
        let visit = self.visit.id.clone();
        self.follow_up.task = Some(cx.spawn(async move |entity, cx| {
            let result = customer_chat::close(&visit, &chat.id).await;
            let _ = entity.update(cx, |this, cx| {
                this.follow_up.task = None;
                match result {
                    Ok(chat) => {
                        this.follow_up.poll = None;
                        this.show_chat(Some(chat), cx);
                        this.sync_visits(cx);
                    }
                    Err(e) => this.follow_up.error = Some(e),
                }
                cx.notify();
            });
        }));
        cx.notify();
    }

    pub(super) fn follow_up_bar(&self, cx: &mut Context<Self>) -> Div {
        page_bar()
            .child(
                back_button("Back to visit")
                    .on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
            )
            .child(page_title("WhatsApp follow-up"))
    }

    fn question_row(
        &self,
        index: usize,
        title: &str,
        id: String,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let state = &self.follow_up;
        let checked = state.selected.contains(&id);
        let active = checked || state.count() < MAX_QUESTIONS;
        button(("ask", index), title.to_owned())
            .role(gpui::Role::CheckBox)
            .aria_toggled(if checked {
                gpui::Toggled::True
            } else {
                gpui::Toggled::False
            })
            .w_full()
            .gap_2()
            .rounded_md()
            .px_1()
            .child(
                label(title.to_owned(), 15., INK)
                    .flex_1()
                    .min_w_0()
                    .line_height(px(20.)),
            )
            .child(checkbox(checked))
            .when(!active, |s| s.tab_stop(false).opacity(0.5).cursor_default())
            .when(active, |s| {
                s.hover(|s| s.bg(rgb(TINT)))
                    .on_click(cx.listener(move |this, _, _, cx| {
                        let state = &mut this.follow_up;
                        if checked {
                            state.selected.retain(|v| v != &id);
                        } else {
                            state.selected.push(id.clone());
                        }
                        cx.notify();
                    }))
            })
    }

    fn funding_row(&self, cx: &mut Context<Self>) -> Stateful<Div> {
        let checked = self.follow_up.funding;
        let detail = if self.visit.heat_pump() {
            "KfW 458 for the heat pump, asked last. Answers stay private. You only see the estimated total."
        } else {
            "PV only: tells the customer there is no federal grant."
        };
        button("include-funding", "Include funding check")
            .role(gpui::Role::CheckBox)
            .aria_toggled(if checked {
                gpui::Toggled::True
            } else {
                gpui::Toggled::False
            })
            .w_full()
            .gap_2()
            .rounded_md()
            .px_1()
            .py_1()
            .hover(|s| s.bg(rgb(TINT)))
            .child(
                div()
                    .flex()
                    .flex_col()
                    .flex_1()
                    .min_w_0()
                    .child(label("Include funding check", 15., INK).line_height(px(20.)))
                    .child(label(detail, 13., MUTED).line_height(px(18.))),
            )
            .child(checkbox(checked))
            .on_click(cx.listener(move |this, _, _, cx| {
                this.follow_up.funding = !checked;
                cx.notify();
            }))
    }

    fn site_checks(&self, cx: &mut Context<Self>) -> Div {
        let checks = &self.visit.site_checks;
        let expanded = self.follow_up.checks_expanded;
        let more = checks.len() > CHECK_PREVIEW + 1;
        let limit = if expanded || !more {
            checks.len()
        } else {
            CHECK_PREVIEW
        };
        div()
            .flex()
            .flex_col()
            .border_t_1()
            .border_color(rgb(LINE))
            .pt_3()
            .child(heading("site-checks", "May need a specialist visit", 3, 16.).pb_1())
            .child(label("For the installer only", 13., MUTED).pb_1())
            .children(checks.iter().take(limit).map(|(index, title)| {
                let index = *index;
                button(("site-check", index), format!("Open {title} in checklist"))
                    .w_full()
                    .px_1()
                    .gap_2()
                    .rounded_md()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(
                        label(title.clone(), 15., INK)
                            .flex_1()
                            .min_w_0()
                            .line_height(px(20.)),
                    )
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        16.,
                        MUTED,
                    ))
                    .on_click(cx.listener(move |this, _, win, cx| this.go_to_field(index, win, cx)))
            }))
            .when(more, |s| {
                s.child(
                    show_more(
                        "more-checks",
                        "checks",
                        checks.len() - CHECK_PREVIEW,
                        expanded,
                    )
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.follow_up.checks_expanded = !this.follow_up.checks_expanded;
                        cx.notify();
                    })),
                )
            })
    }

    pub(super) fn follow_up_page(&self, height: f32, cx: &mut Context<Self>) -> Div {
        let state = &self.follow_up;
        let name = label(self.visit.homeowner.clone(), 17., INK)
            .font_weight(FontWeight::SEMIBOLD)
            .min_w_0()
            .flex_1()
            .line_height(px(22.));
        let page = div().flex().flex_col().w_full().min_w_0().p_4().gap_3();
        let has_checks = self.questions_ready() && !self.visit.site_checks.is_empty();
        if !state.loaded {
            return page.child(name).child(label("Loading…", 15., MUTED));
        }
        let error = state.error.clone().map(|e| {
            label(format!("Couldn’t reach the server. {e}"), 14., 0xa81d12).line_height(px(20.))
        });
        let page = match state.mode() {
            Mode::Conversation => {
                let chat = state.chat.clone().unwrap_or_default();
                page.child(name)
                    .children(error)
                    .child(self.customer_chat_view(&chat, cx))
            }
            Mode::Preview => page
                .child(name)
                .children(error)
                .child(self.preview_page(cx)),
            Mode::Local => page.child(name).child(self.local_draft_page(cx)),
            Mode::Choose => page
                .children(error)
                .child(self.choose_page(name, height, has_checks, cx)),
        };
        page.when(has_checks, |s| s.child(self.site_checks(cx)))
    }

    fn primary(id: &'static str, name: &'static str, enabled: bool) -> Stateful<Div> {
        button(id, name)
            .rounded_full()
            .justify_center()
            .w_full()
            .min_h(px(48.))
            .bg(rgb(INK))
            .when(enabled, |s| s.hover(|s| s.bg(rgb(0x34343a))))
            .when(!enabled, |s| {
                s.opacity(0.45).cursor_default().tab_stop(false)
            })
            .child(label(name, 15., WHITE).font_weight(FontWeight::MEDIUM))
    }

    fn preview_page(&self, cx: &mut Context<Self>) -> Div {
        let state = &self.follow_up;
        let Some(field) = state.draft.clone() else {
            return div();
        };
        let busy = state.task.is_some();
        let enabled = !busy && !field.read(cx).text().trim().is_empty();
        let funding = state.chat.as_ref().is_some_and(|c| c.funding.requested);
        div()
            .flex()
            .flex_col()
            .gap_3()
            .child(heading("first-message", "First message", 3, 16.))
            .when(state.stale, |s| {
                s.child(label(
                    "The checklist changed. Review the questions before sending.",
                    14.,
                    0x855307,
                ))
            })
            .child(field.clone())
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap_1()
                    .px_3()
                    .py_2()
                    .rounded_xl()
                    .bg(rgb(TINT))
                    .child(
                        label("After you approve", 13., 0x071b71).font_weight(FontWeight::SEMIBOLD),
                    )
                    .child(
                        label(
                            "The assistant answers the customer on its own. It asks again only about the selected points, at most twice, then thanks them. No prices, no advice.",
                            13.,
                            INK,
                        )
                        .line_height(px(18.)),
                    )
                    .when(funding, |s| {
                        s.child(
                            label(
                                "Funding answers stay private. You see only the estimated total.",
                                13.,
                                INK,
                            )
                            .line_height(px(18.)),
                        )
                    }),
            )
            .when(state.feedback == Feedback::Failed(DraftAction::Copy), |s| {
                s.child(label(
                    "Clipboard unavailable. Select the message to copy it.",
                    13.,
                    0x855307,
                ))
            })
            .child(
                Self::primary(
                    "approve-send",
                    if busy { "Sending…" } else { "Approve and send" },
                    enabled,
                )
                .when(enabled, |s| {
                    s.on_click(cx.listener(|this, _, win, cx| {
                        win.dismiss_virtual_keyboard();
                        this.approve_chat(cx);
                    }))
                }),
            )
            .child(
                div()
                    .flex()
                    .flex_wrap()
                    .justify_center()
                    .gap_2()
                    .child(ghost("change-questions", "Change selection").on_click(
                        cx.listener(|this, _, win, cx| {
                            win.dismiss_virtual_keyboard();
                            this.follow_up.choosing = true;
                            this.follow_up.scroll.set_offset(Default::default());
                            cx.notify();
                        }),
                    ))
                    .child(
                        ghost(
                            "copy-draft",
                            if state.feedback == Feedback::Copied {
                                "Copied, not tracked"
                            } else {
                                "Copy text instead"
                            },
                        )
                        .on_click(cx.listener(|this, event, win, cx| {
                            this.use_draft(DraftAction::Copy, event, win, cx)
                        })),
                    ),
            )
    }

    /// Main's local draft: review, keep on this device, copy or share by hand.
    fn local_draft_page(&self, cx: &mut Context<Self>) -> Div {
        let state = &self.follow_up;
        let Some(field) = state.draft.clone() else {
            return div();
        };
        let ready = self.questions_ready();
        let enabled = ready && !state.stale && !field.read(cx).text().trim().is_empty();
        let removed = state.basis.removed(&self.visit, &state.original);
        let change = if removed.is_empty() {
            "The visit changed. Review your selection and the message before copying.".to_owned()
        } else {
            format!(
                "Review changed or answered questions · {}",
                removed.join(", ")
            )
        };
        div()
            .flex()
            .flex_col()
            .gap_3()
            .when(!ready, |s| {
                s.child(label(
                    "Wait for a completed analysis before copying.",
                    14.,
                    0x855307,
                ))
            })
            .when(state.stale, |s| s.child(label(change, 14., 0x855307)))
            .child(field)
            .when(state.stale && ready, |s| {
                s.child(
                    button("review-draft", "I reviewed the updated message")
                        .justify_center()
                        .rounded_md()
                        .bg(rgb(TINT))
                        .child(label("I reviewed the updated message", 14., 0x2350c8))
                        .on_click(cx.listener(|this, _, _, cx| {
                            this.follow_up.basis = Basis::from_visit(&this.visit);
                            this.follow_up.original = this.follow_up.selection();
                            this.follow_up.stale = false;
                            cx.notify();
                        })),
                )
            })
            .child(self.storage_actions(cx))
            .child(self.draft_actions(enabled, cx))
            .when(ready && self.visit.has_follow_up(), |s| {
                s.child(
                    button("change-questions", "Change questions or language")
                        .rounded_md()
                        .justify_center()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(label("Change questions or language", 14., 0x2350c8))
                        .on_click(cx.listener(|this, _, win, cx| {
                            win.dismiss_virtual_keyboard();
                            this.follow_up.choosing = true;
                            this.follow_up.scroll.set_offset(Default::default());
                            cx.notify();
                        })),
                )
            })
    }

    fn choose_page(&self, name: Div, height: f32, has_checks: bool, cx: &mut Context<Self>) -> Div {
        let state = &self.follow_up;
        let mut page = div().flex().flex_col().gap_3();
        if state.task.is_some() {
            return page
                .child(name)
                .child(label("Writing message…", 15., MUTED));
        }
        if !self.questions_ready() {
            return page
                .child(name)
                .child(label(
                    "Customer questions will appear after analysis.",
                    15.,
                    MUTED,
                ))
                .children(self.analysis_banner(false));
        }
        let available = &self.visit.questions;
        // Leave room for the first installer checks above the capture toolbar.
        let preview = if height < 750. && has_checks { 1 } else { 3 };
        let visible =
            |i: usize, q: &api::FollowUpItem| i < preview || state.selected.contains(&q.id);
        let hidden = available
            .iter()
            .enumerate()
            .filter(|(i, q)| !visible(*i, q))
            .count();
        let enabled = (state.count() <= MAX_QUESTIONS)
            && (state.count() > 0 || state.funding)
            && self.can_save();
        let running = state.chat.as_ref().is_some_and(ChatView::running);
        page = page
            .child(
                div().flex().items_center().gap_1().child(name).children(
                    [(false, "Deutsch"), (true, "English")]
                        .into_iter()
                        .map(|(en, name)| {
                            let selected = en == state.english;
                            button(name, name)
                                .aria_selected(selected)
                                .px_2()
                                .flex_shrink_0()
                                .rounded_md()
                                .justify_center()
                                .when(selected, |s| s.bg(rgb(TINT)))
                                .hover(|s| s.bg(rgb(TINT)))
                                .child(label(name, 15., if selected { 0x2350c8 } else { INK }))
                                .on_click(cx.listener(move |this, _, _, cx| {
                                    this.follow_up.english = en;
                                    cx.notify();
                                }))
                        }),
                ),
            )
            .child(
                div()
                    .flex()
                    .justify_between()
                    .items_center()
                    .gap_2()
                    .child(heading("customer-questions", "Ask the customer", 3, 16.))
                    .child(label(
                        format!("{} of {MAX_QUESTIONS} selected", state.count()),
                        13.,
                        MUTED,
                    )),
            )
            .child(
                div()
                    .flex()
                    .flex_col()
                    .when(available.is_empty(), |s| {
                        s.child(label("No missing details to ask about.", 14., MUTED).pb_1())
                    })
                    .children(
                        available
                            .iter()
                            .enumerate()
                            .filter(|(i, q)| hidden <= 1 || state.expanded || visible(*i, q))
                            .map(|(i, q)| self.question_row(i, &q.label, q.id.clone(), cx)),
                    )
                    .when(hidden > 1, |s| {
                        s.child(
                            show_more("more-questions", "questions", hidden, state.expanded)
                                .on_click(cx.listener(|this, _, _, cx| {
                                    this.follow_up.expanded = !this.follow_up.expanded;
                                    cx.notify();
                                })),
                        )
                    })
                    .child(div().border_t_1().border_color(rgb(LINE)).mt_1().pt_1().child(self.funding_row(cx))),
            )
            .when(!self.visit.cached_only, |s| {
                s.child(label(
                    "The assistant reads the customer’s replies with the model service. Funding replies are never sent to it.",
                    13.,
                    MUTED,
                ).line_height(px(18.)))
            })
            .when(running, |s| {
                s.child(label(
                    "A chat with this customer is still running. Stop it before starting another.",
                    14.,
                    0x855307,
                ))
            })
            .child(
                Self::primary("draft-message", "Preview message", enabled && !running).when(
                    enabled && !running,
                    |s| s.on_click(cx.listener(|this, _, _, cx| this.preview_chat(cx))),
                ),
            );
        if state.choosing && state.local && state.draft.is_some() {
            page = page.child(ghost("keep-draft", "Keep draft").on_click(cx.listener(
                |this, _, _, cx| {
                    let selection = this.follow_up.original.clone();
                    this.follow_up.set_selection(&selection);
                    this.follow_up.changed(&this.visit);
                    this.follow_up.choosing = false;
                    cx.notify();
                },
            )));
        } else if state.choosing
            && state
                .chat
                .as_ref()
                .is_some_and(|c| c.started() || c.status == "draft")
        {
            let back = if self.follow_up.chat.as_ref().is_some_and(|c| c.running()) {
                "Back to the running chat"
            } else {
                "Back to the last chat"
            };
            page = page.child(ghost("back-to-chat", back).on_click(cx.listener(
                |this, _, _, cx| {
                    this.follow_up.choosing = false;
                    cx.notify();
                },
            )));
        }
        page
    }

    fn draft_actions(&self, enabled: bool, cx: &mut Context<Self>) -> Div {
        let share = can_share();
        let copied = self.follow_up.feedback == Feedback::Copied;
        let copy_name = if copied { "Copied" } else { "Copy message" };
        let copy_label = if share && !copied { "Copy" } else { copy_name };
        let ink = if share { INK } else { WHITE };
        let copy = message_button("copy-draft", copy_name, enabled, !share)
            .flex_1()
            .when(share, |s| {
                s.child(icon(
                    if copied {
                        include_bytes!("../assets/icons/check.svg")
                    } else {
                        include_bytes!("../assets/icons/copy.svg")
                    },
                    17.,
                    ink,
                ))
            })
            .child(label(copy_label, 15., ink).font_weight(FontWeight::MEDIUM))
            .when(enabled, |s| {
                s.on_click(cx.listener(|this, event, win, cx| {
                    this.use_draft(DraftAction::Copy, event, win, cx)
                }))
            });
        let buttons = div().flex().gap_2().child(copy).when(share, |s| {
            s.child(
                message_button("share-draft", "Share WhatsApp message", enabled, true)
                    .flex_1()
                    .child(icon(
                        include_bytes!("../assets/icons/share.svg"),
                        18.,
                        WHITE,
                    ))
                    .child(label("Share", 15., WHITE).font_weight(FontWeight::MEDIUM))
                    .when(enabled, |s| {
                        s.on_click(cx.listener(|this, event, win, cx| {
                            this.use_draft(DraftAction::Share, event, win, cx)
                        }))
                    }),
            )
        });
        let mut row = div().flex().flex_col().gap_2().child(buttons);
        if let Feedback::Failed(action) = self.follow_up.feedback {
            let message = match action {
                DraftAction::Copy => "Clipboard unavailable. Select the message to copy it.",
                DraftAction::Share => "Couldn’t open sharing. Copy the message instead.",
            };
            row = row.child(label(message, 14., 0x855307));
        }
        row
    }

    fn use_draft(
        &mut self,
        action: DraftAction,
        _event: &gpui::ClickEvent,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if !self.questions_ready() || self.follow_up.stale {
            return;
        }
        let Some(field) = self.follow_up.draft.clone() else {
            return;
        };
        let text = field.read(cx).text().to_owned();
        if text.trim().is_empty() {
            return;
        }
        if action == DraftAction::Share {
            win.dismiss_virtual_keyboard();
        }
        #[cfg(not(target_family = "wasm"))]
        {
            self.follow_up.feedback = match action {
                DraftAction::Copy => {
                    cx.write_to_clipboard(gpui::ClipboardItem::new_string(text));
                    Feedback::Copied
                }
                #[cfg(any(target_os = "ios", target_os = "macos"))]
                DraftAction::Share if share_native(&text, _event.position()) => Feedback::Idle,
                DraftAction::Share => Feedback::Failed(action),
            };
        }
        #[cfg(target_family = "wasm")]
        {
            if self.follow_up.pending_action.is_some() {
                return;
            }
            // Start the platform action in the click handler while user activation is live.
            let promise = match action {
                DraftAction::Copy => web::copy(&text),
                DraftAction::Share => web::share(&text),
            };
            self.follow_up.feedback = Feedback::Idle;
            self.follow_up.pending_action = Some(cx.spawn(async move |entity, cx| {
                let result = wasm_bindgen_futures::JsFuture::from(promise).await;
                let _ = entity.update(cx, |this, cx| {
                    this.follow_up.pending_action = None;
                    if this.follow_up.draft.as_ref().is_some_and(|d| *d == field)
                        && field.read(cx).text() == text
                    {
                        this.follow_up.feedback = match (result, action) {
                            (Err(_), _) => Feedback::Failed(action),
                            (Ok(_), DraftAction::Copy) => Feedback::Copied,
                            (Ok(_), DraftAction::Share) => Feedback::Idle,
                        };
                        cx.notify();
                    }
                });
            }));
        }
        cx.notify();
    }

    pub(super) fn leave_follow_up(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.follow_up.open = false;
        if self.follow_up.choosing && self.follow_up.draft.is_some() {
            let selection = self.follow_up.original.clone();
            self.follow_up.set_selection(&selection);
            self.follow_up.changed(&self.visit);
        }
        self.follow_up.choosing = false;
        win.dismiss_virtual_keyboard();
        win.focus(&self.focus.root, cx);
        self.set_pane(Pane::Visit, cx);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn resolving_questions_updates_the_choices() {
        let mut wire = json!({
            "checklist": {"blocks":[{"name":"PV","segments":[{"name":"Roof","items":[
                {"id":"hidden","type":"Freetext","title":"Hidden"},
                {"id":"customer","type":"Freetext","title":"Meter number"},
                {"id":"check","type":"Freetext","title":"Roof pitch"}
            ]}]}]},
            "flags":[], "items":{}, "hiddenItemIds":["hidden"],
            "followUpQuestions":[{"id":"customer","label":"Meter number"}],
            "followUpSiteChecks":[{"id":"hidden","label":"Hidden"},{"id":"check","label":"Roof pitch"}]
        });
        let mut visit = Visit::default();
        visit.apply_checklist(serde_json::from_value(wire.clone()).unwrap());
        assert_eq!(visit.site_checks, vec![(1, "Roof pitch".into())]);
        let mut follow = FollowUp {
            selected: vec!["customer".into()],
            ..Default::default()
        };
        assert_eq!(follow.count(), 1);
        wire["followUpQuestions"] = json!([]);
        wire["items"]["customer"] = json!({"status":"filled","value":"123"});
        visit.apply_checklist(serde_json::from_value(wire.clone()).unwrap());
        follow.changed(&visit);
        assert!(visit.has_follow_up());
        assert!(follow.selected.is_empty());
        wire["items"]["check"] = json!({"status":"filled","value":"30°"});
        visit.apply_checklist(serde_json::from_value(wire).unwrap());
        follow.changed(&visit);
        assert!(!visit.has_follow_up());
        assert_eq!(follow.count(), 0);
    }

    #[test]
    fn a_sent_chat_shows_the_conversation_until_a_new_survey_is_started() {
        let mut follow = FollowUp::default();
        assert_eq!(follow.mode(), Mode::Choose);
        assert_eq!(follow.action(), "Ask customer");
        follow.chat = Some(ChatView {
            status: "active".into(),
            approved_at: Some("2026-12-12T10:00:00Z".into()),
            ..Default::default()
        });
        assert_eq!(follow.mode(), Mode::Conversation);
        assert_eq!(follow.action(), "Waiting for answers");
        follow.chat.as_mut().unwrap().status = "funding".into();
        assert_eq!(follow.action(), "Waiting for answers");
        follow.chat.as_mut().unwrap().status = "completed".into();
        assert_eq!(follow.action(), "Answers received");
        follow.chat.as_mut().unwrap().status = "active".into();
        follow.choosing = true;
        assert_eq!(follow.mode(), Mode::Choose);
        follow.choosing = false;
        follow.chat = Some(ChatView {
            status: "closed".into(),
            ..Default::default()
        });
        assert_eq!(follow.mode(), Mode::Choose);
    }

    #[test]
    fn only_a_solar_visit_gets_the_pv_note() {
        let mut visit = Visit::default();
        for (scope, heat_pump) in [("pv", false), ("hp", true), ("both", true), ("", true)] {
            visit.scope = crate::Scope::from_code(scope);
            assert_eq!(visit.heat_pump(), heat_pump, "{scope}");
        }
    }
}
