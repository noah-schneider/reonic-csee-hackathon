//! Drafts are visit-specific and stay editable across background updates.
//! The follow-up endpoint only drafts text. It never contacts a customer.
use crate::{
    INK, LINE, Landing, MUTED, Pane, TINT, WHITE, api, back_button, button,
    field_input::FieldInput, heading, icon, label, page_bar, page_title, visit::Visit,
};
use gpui::{
    Context, Div, Entity, FontWeight, ScrollHandle, Stateful, Task, Window, div, prelude::*, px,
    rgb,
};

const MAX_QUESTIONS: usize = 5;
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

impl Visit {
    pub fn has_follow_up(&self) -> bool {
        !self.questions.is_empty() || !self.site_checks.is_empty()
    }
}

#[derive(Default)]
pub(super) struct FollowUp {
    pub open: bool,
    pub scroll: ScrollHandle,
    pub draft: Option<Entity<FieldInput>>,
    task: Option<Task<()>>,
    selected: Vec<String>,
    english: bool,
    choosing: bool,
    expanded: bool,
    checks_expanded: bool,
    visit_time: bool,
    stale: bool,
    feedback: Feedback,
    #[cfg(target_family = "wasm")]
    pending_action: Option<Task<()>>,
    error: bool,
}

impl FollowUp {
    fn count(&self) -> usize {
        self.selected.len() + usize::from(self.visit_time)
    }

    pub fn changed(&mut self, visit: &Visit) {
        self.selected
            .retain(|id| visit.questions.iter().any(|q| &q.id == id));
        self.visit_time &= !visit.site_checks.is_empty();
        self.stale = self.task.is_some() || self.draft.is_some();
    }

    pub fn action(&self) -> &'static str {
        if self.task.is_some() {
            "Writing…"
        } else if self.draft.is_some() {
            "View draft"
        } else {
            "Create"
        }
    }
}

impl Landing {
    pub(super) fn open_follow_up(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        let state = &mut self.follow_up;
        state.open = true;
        state.choosing = state.draft.is_none();
        if state.count() == 0
            && let Some(first) = self.visit.questions.first()
        {
            state.selected.push(first.id.clone());
        }
        state.scroll.set_offset(Default::default());
        win.focus(&self.focus.root, cx);
        cx.notify();
    }

    pub(super) fn install_draft(&mut self, text: String, cx: &mut Context<Self>) {
        let body =
            cx.new(|cx| FieldInput::new("WhatsApp message", "Message", text, cx).with_rows(4));
        cx.observe(&body, |this, _, cx| {
            this.follow_up.feedback = Feedback::Idle;
            cx.notify();
        })
        .detach();
        self.follow_up.draft = Some(body);
        self.follow_up.open = true;
        self.follow_up.choosing = false;
    }

    fn generate_follow_up(&mut self, cx: &mut Context<Self>) {
        let visit = self.visit.id.clone();
        let state = &mut self.follow_up;
        let ids = state.selected.clone();
        let english = state.english;
        let visit_time = state.visit_time;
        state.error = false;
        state.feedback = Feedback::Idle;
        state.stale = false;
        state.scroll.set_offset(Default::default());
        state.task = Some(cx.spawn(async move |entity, cx| {
            let result = api::follow_up(&visit, english, ids, visit_time).await;
            let _ = entity.update(cx, |this, cx| {
                let state = &mut this.follow_up;
                state.task = None;
                if let Ok(reply) = result
                    && !reply.message.trim().is_empty()
                {
                    this.install_draft(reply.message, cx);
                } else {
                    state.error = true;
                    this.sync_visits(cx);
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
        id: Option<String>,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let state = &self.follow_up;
        let checked = id
            .as_ref()
            .map_or(state.visit_time, |id| state.selected.contains(id));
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
            .child(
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
                    }),
            )
            .when(!active, |s| s.tab_stop(false).opacity(0.5).cursor_default())
            .when(active, |s| {
                s.hover(|s| s.bg(rgb(TINT)))
                    .on_click(cx.listener(move |this, _, _, cx| {
                        let state = &mut this.follow_up;
                        match &id {
                            Some(id) if checked => state.selected.retain(|v| v != id),
                            Some(id) => state.selected.push(id.clone()),
                            None => state.visit_time = !checked,
                        }
                        cx.notify();
                    }))
            })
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
        let mut page = div().flex().flex_col().p_4().gap_3();
        let has_checks = !self.visit.site_checks.is_empty();
        if state.task.is_some() {
            return page
                .child(name)
                .child(label("Writing message…", 15., MUTED));
        }
        if let Some(field) = state.draft.clone()
            && !state.choosing
        {
            let enabled = !field.read(cx).text().trim().is_empty();
            return page
                .child(name)
                .when(state.stale, |s| {
                    s.child(label(
                        "The checklist changed. Review the questions before sharing.",
                        14.,
                        0x855307,
                    ))
                })
                .child(field)
                .child(self.draft_actions(enabled, cx))
                .when(self.visit.has_follow_up(), |s| {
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
                .when(has_checks, |s| s.child(self.site_checks(cx)));
        }
        if !self.visit.has_follow_up() {
            return page.child(name).child(label(
                "No open customer questions or site checks.",
                15.,
                MUTED,
            ));
        }
        if state.error {
            page = page.child(label(
                "Couldn’t create the draft. Check your selection and try again.",
                14.,
                0xa81d12,
            ));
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
        let enabled = (1..=MAX_QUESTIONS).contains(&state.count()) && self.can_save();
        let generate = if state.draft.is_some() {
            "Replace draft"
        } else {
            "Create message"
        };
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
                            .map(|(i, q)| self.question_row(i, &q.label, Some(q.id.clone()), cx)),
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
                    .when(has_checks, |s| {
                        s.child(self.question_row(
                            available.len(),
                            "When a specialist can visit",
                            None,
                            cx,
                        ))
                    }),
            )
            .when(!self.visit.cached_only, |s| {
                s.child(label(
                    "The model service receives the first name and selected questions.",
                    13.,
                    MUTED,
                ))
            })
            .child(
                message_button("draft-message", generate, enabled, true)
                    .w_full()
                    .child(label(generate, 15., WHITE).font_weight(FontWeight::MEDIUM))
                    .when(enabled, |s| {
                        s.on_click(cx.listener(|this, _, _, cx| this.generate_follow_up(cx)))
                    }),
            )
            .when(state.draft.is_some(), |s| {
                s.child(
                    button("keep-draft", "Keep draft")
                        .rounded_md()
                        .justify_center()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(label("Keep draft", 14., INK))
                        .on_click(cx.listener(|this, _, _, cx| {
                            this.follow_up.choosing = false;
                            cx.notify();
                        })),
                )
            });
        page.when(has_checks, |s| s.child(self.site_checks(cx)))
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
    fn resolving_questions_and_checks_updates_the_draft_choices_independently() {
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
            visit_time: true,
            ..Default::default()
        };
        assert_eq!(follow.count(), 2);
        wire["followUpQuestions"] = json!([]);
        wire["items"]["customer"] = json!({"status":"filled","value":"123"});
        visit.apply_checklist(serde_json::from_value(wire.clone()).unwrap());
        follow.changed(&visit);
        assert!(visit.has_follow_up());
        assert!(follow.selected.is_empty());
        assert!(follow.visit_time);
        wire["items"]["check"] = json!({"status":"filled","value":"30°"});
        visit.apply_checklist(serde_json::from_value(wire).unwrap());
        follow.changed(&visit);
        assert!(!visit.has_follow_up());
        assert_eq!(follow.count(), 0);
    }
}
