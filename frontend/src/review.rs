//! Give a discrepancy its own reading and decision space without moving the checklist.
use gpui::{
    Context, Div, FontWeight, ScrollAnchor, ScrollHandle, Stateful, Window, div, prelude::*, px,
    rgb,
};

use crate::{
    INK, LINE, Landing, MUTED, TINT, WHITE, back_button, button,
    checklist::{photo_sources, source_count},
    checklist_fields::detail_title,
    checklist_navigation::{section_name, trade_name},
    icon, label, page_bar,
    visit::{AnswerControl, Item, Status},
};

pub(super) const CONFLICT: u32 = 0x925000;

#[derive(Clone)]
pub(super) struct Review {
    pub index: usize,
    pub origin: crate::Pane,
    pub expanded: bool,
    pub scroll: ScrollHandle,
    pub selected: Vec<String>,
    answer: ScrollAnchor,
}

impl Review {
    fn new(index: usize, item: &Item) -> Self {
        let scroll = ScrollHandle::new();
        Self {
            index,
            origin: crate::Pane::Checklist,
            expanded: false,
            answer: ScrollAnchor::for_handle(scroll.clone()),
            scroll,
            // A proposed radio value must not resolve a disagreement by default.
            selected: if matches!(item.control, AnswerControl::Checkboxes(_)) {
                item.values.clone()
            } else {
                vec![]
            },
        }
    }

    pub fn choose(&mut self, item: &Item, option: &str) {
        self.selected = item.select_choice(&self.selected, option);
    }

    fn choice(&self, item: &Item) -> Option<String> {
        // Clearing every suggestion is a deliberate correction. An initially
        // empty review still needs a decision before it can be saved.
        if self.selected.is_empty() && item.values.is_empty() {
            return None;
        }
        match item.control {
            AnswerControl::Checkboxes(_) => Some(serde_json::json!(self.selected).to_string()),
            AnswerControl::Radio(_) => self.selected.first().cloned(),
            _ => None,
        }
    }

    pub fn reveal_answer(&self, window: &mut Window) {
        crate::find::scroll_to_anchor(self.answer.clone(), window);
    }
}

pub(super) fn needs_review(item: &Item) -> bool {
    matches!(item.status, Status::Conflict | Status::NeedsHuman)
}

impl Landing {
    pub(super) fn start_review(
        &mut self,
        index: usize,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let item = &self.visit.items[index];
        let first = item
            .photos
            .iter()
            .flat_map(|(_, files)| files.iter().map(String::as_str))
            .chain(photo_sources(item))
            .find_map(|file| self.visit.photos.iter().position(|photo| photo.key == file));
        self.checklist_state.help_for = None;
        let mut review = Review::new(index, item);
        review.origin = self.nav.pane;
        self.checklist_state.review = Some(review);
        self.nav.pane = crate::Pane::Checklist;
        self.follow_up.open = false;
        if let Some(photo) = first {
            self.select_photo(photo, cx);
        }
        self.nav.find = None;
        self.checklist_state.completed = None;
        window.focus(&self.focus.root, cx);
        window.dismiss_virtual_keyboard();
        cx.notify();
    }

    pub(super) fn leave_review(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        if let Some(review) = self.checklist_state.review.take() {
            self.nav.pane = review.origin;
        }
        window.dismiss_virtual_keyboard();
        window.focus(&self.focus.root, cx);
        cx.notify();
    }

    pub(super) fn review_row(
        &self,
        index: usize,
        item: &Item,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let conflict = item.status == Status::Conflict;
        let action = if conflict {
            "Resolve conflict"
        } else if item.is_pitch() {
            "Check on site"
        } else if matches!(item.control, AnswerControl::Photos) {
            if item.slots.len() == 1 {
                "Check photo"
            } else {
                "Check photos"
            }
        } else {
            "Review"
        };
        let title = detail_title(item);
        let color = if conflict { CONFLICT } else { 0x2350c8 };
        button(
            ("checklist-row", index),
            format!("{action} for {}", item.title),
        )
        .w_full()
        .min_h(px(52.))
        .gap_2()
        .rounded_md()
        .hover(|s| s.bg(rgb(TINT)))
        .child(
            label(title.to_owned(), 15., INK)
                .line_height(px(21.))
                .font_weight(FontWeight::MEDIUM)
                .flex_1()
                .min_w_0(),
        )
        .child(
            label(action, 14., color)
                .font_weight(FontWeight::MEDIUM)
                .flex_shrink_0(),
        )
        .child(icon(
            include_bytes!("../assets/icons/chevron-right.svg"),
            16.,
            color,
        ))
        .on_click(cx.listener(move |this, _, win, cx| this.start_review(index, win, cx)))
    }

    pub(super) fn review_bar(&self, review: &Review, width: f32, cx: &mut Context<Self>) -> Div {
        let item = &self.visit.items[review.index];
        let title = match item.status {
            Status::Conflict => "Resolve conflict",
            Status::Missing => "Add details",
            _ => "Check on site",
        };
        let context = format!(
            "{} · {}",
            trade_name(&item.trade),
            section_name(&item.section)
        );
        let sources = source_count(item);
        let show_jump = !matches!(item.control, AnswerControl::Photos)
            && (sources > 2 || (sources > 0 && (width < 400. || item.text_rows().is_some())));
        page_bar()
            .child(
                back_button("Back to checklist")
                    .on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
            )
            .child(
                div()
                    .flex()
                    .flex_col()
                    .min_w_0()
                    .flex_1()
                    .child(
                        label(title, 17., INK)
                            .font_weight(FontWeight::SEMIBOLD)
                            .line_height(px(22.)),
                    )
                    .child(label(context, 13., MUTED).truncate().line_height(px(18.))),
            )
            .when(show_jump, |s| {
                s.child(
                    button("jump-answer", "Go to answer")
                        .gap_1()
                        .px_1()
                        .child(label("Answer", 14., 0x2350c8))
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-down.svg"),
                            14.,
                            0x2350c8,
                        ))
                        .on_click(cx.listener(|this, _, win, _| {
                            if let Some(review) = &this.checklist_state.review {
                                review.reveal_answer(win);
                            }
                        })),
                )
            })
    }

    pub(super) fn reminder_actions(&self, item: &Item, cx: &mut Context<Self>) -> Div {
        let field = item.id.clone();
        let row = div().flex().flex_col().py_2().gap_1();
        if let Some(reminder) = item.reminder.as_ref() {
            return row.child(
                div()
                    .flex()
                    .items_center()
                    .gap_2()
                    .child(
                        label(reminder.label(), 14., CONFLICT)
                            .line_height(px(19.))
                            .flex_1()
                            .min_w_0(),
                    )
                    .child(
                        button("clear-reminder", "Remove reminder")
                            .px_2()
                            .child(label("Remove", 14., crate::BLUE))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                this.close_source(win, cx);
                                this.remind(field.clone(), None, cx)
                            })),
                    ),
            );
        }
        let mark = |id: &'static str, text: &'static str, reason: &'static str| {
            let field = item.id.clone();
            button(id, format!("Keep open · {text}"))
                .justify_center()
                .flex_1()
                .rounded_md()
                .hover(|s| s.bg(rgb(TINT)))
                .child(label(text, 14., crate::BLUE))
                .on_click(cx.listener(move |this, _, win, cx| {
                    this.close_source(win, cx);
                    this.remind(
                        field.clone(),
                        Some(crate::visit::Reminder {
                            reason: reason.into(),
                            photo: None,
                        }),
                        cx,
                    )
                }))
        };
        row.child(label("Keep open", 13., MUTED)).child(
            div()
                .flex()
                .gap_1()
                .child(mark("customer-later", "Ask customer", "ASK_CUSTOMER"))
                .child(mark("no-access", "No access", "NO_ACCESS")),
        )
    }

    pub(super) fn render_review(&self, review: &Review, cx: &mut Context<Self>) -> Div {
        let index = review.index;
        let item = &self.visit.items[index];
        let photos = matches!(item.control, AnswerControl::Photos);
        let title = match item.title.as_str() {
            "Existing PV system (incl. balcony solar)" => {
                "Is there already a PV system, including balcony solar?"
            }
            "Meter cabinet replacement" => "Does the meter cabinet need replacing?",
            "More information about the building" => "Building notes",
            _ if photos => detail_title(item),
            title => title,
        };
        let question = div()
            .flex()
            .flex_col()
            .gap_2()
            .py_4()
            .child(crate::heading("review-question", title.to_owned(), 2, 18.).line_height(px(24.)))
            .children(self.field_help(item, false, cx))
            .when(item.capture_title.is_some(), |s| s.child(label(
                "The overview is on file. Show the seam profile for the mounting check.", 15., MUTED).line_height(px(21.))))
            .when_some(item.note.as_ref().filter(|_| item.capture_title.is_none()), |s, note| {
                let explanation = note.trim_end_matches(" Ask for a new photo.").trim_end_matches(" Retake needed.");
                s.child(self.linked_text("review-note",explanation,15.,MUTED,cx).line_height(px(21.)))
            })
            .when(photos && item.title.starts_with("Photo of meter ") && item.retake_needed(), |s| {
                let code = if item.title.contains("2.8.0") { "2.8.0" } else { "1.8.0" };
                s.child(label(format!("Photograph the {code} display and meter number together, in focus and without glare."), 14., INK).line_height(px(20.)))
            })
            .when(item.meter_capture() && (crate::media::SUPPORTED || !self.visit.photos.is_empty()) && self.can_save(), |s| {
                let field = item.id.clone();
                let action = if item.reminder.as_ref().is_some_and(|r| r.photo.is_some()) { "Change label photo" } else { "Add meter label photo" };
                s.child(label("Photograph the printed meter number in focus, without glare.", 14., INK).line_height(px(20.)))
                    .child(button("meter-photo", action).justify_center().gap_2().rounded_lg().bg(rgb(TINT))
                        .child(icon(include_bytes!("../assets/icons/camera.svg"), 18., crate::BLUE))
                        .child(label(action, 15., crate::BLUE))
                        .on_click(cx.listener(move |this, event, win, cx| {
                            this.open_source(index, "Meter number · Label close-up".into(), event, win, cx);
                            if let Some(popup) = &mut this.nav.source { popup.slot = Some(format!("evidence:{field}")); }
                        })))
            });
        let mut answer = div()
            .id("review-answer")
            .anchor_scroll(Some(review.answer.clone()))
            .flex()
            .flex_col()
            .gap_2()
            .pt_3()
            .pb_2()
            .border_t_1()
            .border_color(rgb(LINE));
        if photos {
            answer = answer.child(self.photo_fields(index, item, true, cx));
        } else if let Some(options) = item.choices() {
            let field = item.id.clone();
            let choice = review.choice(item).filter(|_| self.can_save());
            let disabled = choice.is_none();
            // Keep both a short decision and the explicit save inside a phone's safe area.
            let inline = matches!(item.control, AnswerControl::Radio(_))
                && options.len() == 2
                && options.iter().all(|v| v.chars().count() <= 6);
            let controls = self
                .choice_controls(index, item, options, cx)
                .when(inline, |s| s.flex_1().min_w_0());
            let save = button("save-review", "Save answer")
                .justify_center()
                .when(inline, |s| s.px_5())
                .rounded_md()
                .min_h(px(if inline { 44. } else { 48. }))
                .bg(rgb(if disabled { 0xf4f4f5 } else { INK }))
                .child(
                    label(
                        if inline { "Save" } else { "Save answer" },
                        15.,
                        if disabled { MUTED } else { WHITE },
                    )
                    .font_weight(FontWeight::SEMIBOLD),
                )
                .when(disabled, |s| s.cursor_default().tab_stop(false))
                .when_some(choice, |s, value| {
                    s.on_click(cx.listener(move |this, _, _, cx| {
                        this.save_text_answer(&field, &value, cx);
                    }))
                });
            answer = answer
                .when(inline, |s| s.flex_row().items_center().gap_3())
                .when(!inline, |s| {
                    s.child(label("Your answer", 15., INK).font_weight(FontWeight::SEMIBOLD))
                })
                .child(controls)
                .child(save);
        } else if let Some(input) = self.checklist_state.inputs.get(&item.id) {
            let heading = if item.meter_capture() {
                "Enter the number manually"
            } else if item
                .values
                .first()
                .is_none_or(|value| input.read(cx).text() != value)
            {
                "Your answer"
            } else {
                "Proposed answer"
            };
            let proposed = item
                .photographed_number()
                .filter(|number| self.can_save() && input.read(cx).text().trim() == *number);
            answer = answer
                .when_some(proposed, |s, number| {
                    let field = item.id.clone();
                    let value = number.to_owned();
                    let title = format!("Confirm photo · {number}");
                    s.child(
                        button("confirm-number", title.clone())
                            .w_full()
                            .justify_center()
                            .rounded_lg()
                            .min_h(px(48.))
                            .bg(rgb(INK))
                            .child(label(title, 15., WHITE).font_weight(FontWeight::SEMIBOLD))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                this.save_text_answer(&field, &value, cx);
                                win.dismiss_virtual_keyboard();
                            })),
                    )
                })
                .child(
                    label(
                        if proposed.is_some() {
                            "Or correct the number"
                        } else {
                            heading
                        },
                        15.,
                        INK,
                    )
                    .font_weight(FontWeight::SEMIBOLD),
                )
                .child(self.entry(item, input.clone(), cx));
        }
        div()
            .flex()
            .flex_col()
            .child(question)
            .when(source_count(item) > 0, |s| {
                s.child(self.sources(index, item, cx))
            })
            .child(answer)
            .when(
                self.can_save() && crate::departure::outstanding(item),
                |s| s.child(self.reminder_actions(item, cx)),
            )
            .child(self.review_photo_context(index, cx))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{checklist::ChecklistState, visit::Visit};

    #[test]
    fn reviewing_a_proposed_choice_does_not_save_or_preselect_it() {
        let mut visit = Visit::load(1);
        let (index, item) = visit
            .items
            .iter_mut()
            .enumerate()
            .find(|(_, item)| {
                item.status == Status::Conflict && matches!(item.control, AnswerControl::Radio(_))
            })
            .unwrap();
        let options = item.choices().unwrap().to_vec();
        item.values = vec![options[0].clone()];
        let mut review = Review::new(index, item);
        assert!(review.choice(item).is_none());
        review.choose(item, &options[0]);
        review.choose(item, &options[1]);
        assert_eq!(review.choice(item).as_ref(), Some(&options[1]));
        assert_eq!(item.values, options[..1]);
        assert!(needs_review(item));
        // A directory shortcut must return directly to the directory on dismissal.
        let mut state = ChecklistState::default();
        state.review = Some(review);
        assert!(!state.is_index());
        state.review = None;
        assert!(state.is_index());
        assert!(Review::new(index, item).choice(item).is_none());
    }

    #[test]
    fn checkbox_review_stages_toggles_in_template_order() {
        let mut visit = Visit::load(0);
        let (index, item) = visit
            .items
            .iter_mut()
            .enumerate()
            .find(|(_, item)| matches!(&item.control, AnswerControl::Checkboxes(v) if v.len() >= 2))
            .unwrap();
        let options = item.choices().unwrap().to_vec();
        item.status = Status::NeedsHuman;
        item.values = vec![options[1].clone()];
        let mut review = Review::new(index, item);
        review.choose(item, &options[0]);
        assert_eq!(review.selected, options[..2]);
        let payload = crate::api::answer(item, &review.choice(item).unwrap())
            .unwrap()
            .unwrap();
        assert_eq!(payload["value"], serde_json::json!(&options[..2]));
        review.choose(item, &options[1]);
        review.choose(item, &options[0]);
        let cleared = crate::api::answer(item, &review.choice(item).unwrap())
            .unwrap()
            .unwrap();
        assert_eq!(
            cleared,
            serde_json::json!({"status":"missing","value":null})
        );
        assert_eq!(item.values, options[1..2]);
        item.values.clear();
        assert!(Review::new(index, item).choice(item).is_none());
    }
}
