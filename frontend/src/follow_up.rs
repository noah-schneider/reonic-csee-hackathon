//! WhatsApp survey of the customer. The consultant picks open points (and the
//! funding check), reviews the first message and approves it. Only then does the
//! server send it; afterwards its assistant answers the customer on its own.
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

const MAX_QUESTIONS: usize = 5;
const CHECK_PREVIEW: usize = 2;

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
        self.scope != crate::visit::scope_name("pv")
    }
}

#[derive(Default)]
pub(super) struct FollowUp {
    pub open: bool,
    pub scroll: ScrollHandle,
    /// Editable first message of a drafted chat.
    pub draft: Option<Entity<FieldInput>>,
    pub chat: Option<ChatView>,
    pub composing: bool,
    loaded: bool,
    task: Option<Task<()>>,
    poll: Option<Task<()>>,
    selected: Vec<String>,
    english: bool,
    funding: bool,
    expanded: bool,
    checks_expanded: bool,
    stale: bool,
    copied: bool,
    copy_failed: bool,
    error: Option<String>,
}

#[derive(Debug, PartialEq)]
enum Mode {
    Choose,
    Preview,
    Conversation,
}

impl FollowUp {
    fn count(&self) -> usize {
        self.selected.len()
    }

    pub fn changed(&mut self, visit: &Visit) {
        self.selected
            .retain(|id| visit.questions.iter().any(|q| &q.id == id));
        self.stale = self.task.is_some() || self.draft.is_some();
    }

    fn mode(&self) -> Mode {
        match &self.chat {
            _ if self.composing => Mode::Choose,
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
        if state.count() == 0
            && let Some(first) = self.visit.questions.first()
        {
            state.selected.push(first.id.clone());
        }
        state.scroll.set_offset(Default::default());
        win.focus(&self.root_focus, cx);
        self.refresh_chat(cx);
        cx.notify();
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
        if let Some(view) = &chat {
            if view.status == "draft" && state.draft.is_none() {
                let text = view.draft_message.clone().unwrap_or_default();
                state.draft = Some(cx.new(|cx| {
                    FieldInput::new("WhatsApp message", "Message", text, cx).with_rows(8)
                }));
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
        state.copied = false;
        state.copy_failed = false;
        state.stale = false;
        state.scroll.set_offset(Default::default());
        state.task = Some(cx.spawn(async move |entity, cx| {
            let result = customer_chat::draft(&visit, ids, funding, english).await;
            let _ = entity.update(cx, |this, cx| {
                this.follow_up.task = None;
                match result {
                    Ok(chat) => {
                        this.follow_up.draft = None;
                        this.follow_up.composing = false;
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
        let has_checks = !self.visit.site_checks.is_empty();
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
            .when(state.copy_failed, |s| {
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
                            this.follow_up.composing = true;
                            this.follow_up.scroll.set_offset(Default::default());
                            cx.notify();
                        }),
                    ))
                    .child(
                        ghost(
                            "copy-draft",
                            if state.copied {
                                "Copied, not tracked"
                            } else {
                                "Copy text instead"
                            },
                        )
                        .on_click(
                            cx.listener(move |this, _, _, cx| this.copy_draft(field.clone(), cx)),
                        ),
                    ),
            )
    }

    fn choose_page(&self, name: Div, height: f32, has_checks: bool, cx: &mut Context<Self>) -> Div {
        let state = &self.follow_up;
        let mut page = div().flex().flex_col().gap_3();
        if state.task.is_some() {
            return page
                .child(name)
                .child(label("Writing message…", 15., MUTED));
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
        if state.composing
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
                    this.follow_up.composing = false;
                    cx.notify();
                },
            )));
        }
        page
    }

    fn copy_draft(&mut self, field: Entity<FieldInput>, cx: &mut Context<Self>) {
        let text = field.read(cx).text().to_owned();
        self.follow_up.copied = false;
        self.follow_up.copy_failed = false;
        #[cfg(not(target_family = "wasm"))]
        {
            cx.write_to_clipboard(gpui::ClipboardItem::new_string(text));
            self.follow_up.copied = true;
        }
        #[cfg(target_family = "wasm")]
        {
            use wasm_bindgen::prelude::*;
            #[wasm_bindgen(module = "/web/api.js")]
            extern "C" {
                #[wasm_bindgen(catch,js_name=copyDraft)]
                async fn copy_draft(text: &str) -> Result<(), JsValue>;
            }
            cx.spawn(async move |entity, cx| {
                let ok = copy_draft(&text).await.is_ok();
                let _ = entity.update(cx, |this, cx| {
                    if this.follow_up.draft.as_ref().is_some_and(|d| *d == field)
                        && field.read(cx).text() == text
                    {
                        if ok {
                            this.follow_up.copied = true;
                        } else {
                            this.follow_up.copy_failed = true;
                        }
                        cx.notify();
                    }
                });
            })
            .detach();
        }
        cx.notify();
    }

    pub(super) fn leave_follow_up(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.follow_up.open = false;
        self.follow_up.composing = false;
        win.dismiss_virtual_keyboard();
        win.focus(&self.root_focus, cx);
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
        follow.composing = true;
        assert_eq!(follow.mode(), Mode::Choose);
        follow.composing = false;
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
            visit.scope = crate::visit::scope_name(scope);
            assert_eq!(visit.heat_pump(), heat_pump, "{scope}");
        }
    }
}
