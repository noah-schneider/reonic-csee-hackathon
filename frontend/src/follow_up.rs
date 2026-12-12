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
    copied: bool,
    copy_failed: bool,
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
        win.focus(&self.root_focus, cx);
        cx.notify();
    }

    fn generate_follow_up(&mut self, cx: &mut Context<Self>) {
        let visit = self.visit.id.clone();
        let state = &mut self.follow_up;
        let ids = state.selected.clone();
        let english = state.english;
        let visit_time = state.visit_time;
        state.error = false;
        state.copied = false;
        state.copy_failed = false;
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
                    let body = cx.new(|cx| {
                        FieldInput::new("WhatsApp message", "Message", reply.message, cx)
                            .with_rows(4)
                    });
                    cx.observe(&body, |this, _, cx| {
                        this.follow_up.copied = false;
                        this.follow_up.copy_failed = false;
                        cx.notify();
                    })
                    .detach();
                    state.draft = Some(body);
                    state.choosing = false;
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
        let primary = |id, name: &'static str, enabled| {
            button(id, name)
                .rounded_md()
                .justify_center()
                .w_full()
                .min_h(px(48.))
                .bg(rgb(INK))
                .when(enabled, |s| s.hover(|s| s.bg(rgb(0x34343a))))
                .when(!enabled, |s| {
                    s.opacity(0.45).cursor_default().tab_stop(false)
                })
                .child(label(name, 15., WHITE).font_weight(FontWeight::MEDIUM))
        };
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
                .child(field.clone())
                .when(state.copy_failed, |s| {
                    s.child(label(
                        "Clipboard unavailable. Select the message to copy it.",
                        13.,
                        0x855307,
                    ))
                })
                .child(
                    primary(
                        "copy-draft",
                        if state.copied {
                            "Copied"
                        } else {
                            "Copy message"
                        },
                        enabled,
                    )
                    .when(enabled, |s| {
                        s.on_click(
                            cx.listener(move |this, _, _, cx| this.copy_draft(field.clone(), cx)),
                        )
                    }),
                )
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
                primary(
                    "draft-message",
                    if state.draft.is_some() {
                        "Replace draft"
                    } else {
                        "Create message"
                    },
                    enabled,
                )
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
        self.follow_up.choosing = false;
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
