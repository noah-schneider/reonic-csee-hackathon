//! Give a discrepancy its own reading and decision space without moving the checklist.
use gpui::{
    Context, Div, FontWeight, ScrollAnchor, ScrollHandle, Stateful, Window, div, prelude::*, px,
    rgb,
};

use crate::{
    INK, LINE, Landing, MUTED, TINT, WHITE, back_button, button,
    checklist::source_count,
    checklist_fields::detail_title,
    checklist_navigation::{section_name, trade_name},
    icon, label, page_bar,
    visit::{AnswerControl, Item, Status},
};

#[derive(Clone)]
pub(super) struct Review {
    pub index: usize,
    pub origin: crate::Pane,
    pub from_photo: Option<String>,
    pub show_dismissed: bool,
    pub editing_answer: bool,
    pub editor: Option<crate::project_details::Editor>,
    evidence_open: bool,
    reasons_open: bool,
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
            from_photo: None,
            show_dismissed: false,
            editing_answer: false,
            editor: None,
            evidence_open: false,
            reasons_open: false,
            answer: ScrollAnchor::for_handle(scroll.clone()),
            scroll,
            selected: Self::initial_choices(item),
        }
    }

    pub fn stages_choices(item: &Item) -> bool {
        // A blank single choice works exactly as it does inline. A proposal,
        // disagreement or group of checkboxes needs an explicit decision.
        item.status != Status::Filled
            && (!matches!(item.control, AnswerControl::Radio(_))
                || item.status != Status::Missing
                || !item.values.is_empty())
    }

    pub fn pins_input(item: &Item) -> bool {
        item.status != Status::Filled && item.text_rows() == Some(1)
    }

    fn short_choice(item: &Item) -> bool {
        matches!(&item.control, AnswerControl::Radio(options)
            if options.len() == 2 && options.iter().all(|v| v.chars().count() <= 6))
    }

    pub fn reset_choice(&mut self, item: &Item) {
        self.selected = Self::initial_choices(item);
        self.editing_answer = false;
        self.reasons_open = false;
        self.evidence_open = false;
    }

    fn initial_choices(item: &Item) -> Vec<String> {
        // A proposed radio value must not resolve a disagreement by default.
        if matches!(item.control, AnswerControl::Checkboxes(_)) {
            item.values.clone()
        } else {
            vec![]
        }
    }

    pub fn choose(&mut self, item: &Item, option: &str) {
        self.selected = item.select_choice(&self.selected, option);
    }

    // When the photo itself was opened for review, its edits are the task.
    // Otherwise keep the observation with the sources for the pending answer.
    fn groups_photo_details(&self, item: &Item) -> bool {
        self.from_photo.is_none() && needs_review(item)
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

#[derive(Debug, PartialEq)]
pub(super) enum FieldTarget<'a> {
    Review,
    Answer,
    Photo(&'a str),
    AddPhoto(&'a str, &'a str),
}

impl Item {
    pub(super) fn proposed_option(&self) -> Option<&str> {
        match (&self.control, self.values.as_slice()) {
            (AnswerControl::Radio(_), [value]) if self.status != Status::Filled => Some(value),
            _ => None,
        }
    }

    /// A saved value is still tappable, including when a photo detail is attached.
    pub(super) fn field_color(&self) -> u32 {
        match self.status {
            Status::Conflict => crate::ATTENTION,
            Status::NeedsHuman if self.retake_needed() => crate::ATTENTION,
            Status::Missing | Status::NeedsHuman => crate::ACTION,
            Status::Filled | Status::NotApplicable => crate::VALUE,
        }
    }

    pub fn next_photo_slot(&self) -> Option<&crate::visit::PhotoSlot> {
        let mut missing = self
            .slots
            .iter()
            .filter(|s| s.required && self.slot_files(s).is_empty());
        let slot = missing.next().or_else(|| {
            self.slots
                .first()
                .filter(|_| self.slots.len() == 1 && self.photos.is_empty())
        })?;
        // Never pick among several missing views on behalf of the operator.
        missing.next().is_none().then_some(slot)
    }
}

impl crate::Visit {
    // All shortcuts to a field use the same destination. Explicit actions on
    // individual slots are still direct, including the second view of a roof.
    pub fn field_target<'a>(&self, item: &'a Item) -> FieldTarget<'a> {
        if item.status == Status::NotApplicable {
            return FieldTarget::Answer;
        }
        if self.review_label(item).is_some() {
            return FieldTarget::Review;
        }
        if item.status == Status::Filled {
            return item
                .photos
                .iter()
                .find_map(|(_, files)| files.first())
                .map_or(FieldTarget::Answer, |file| FieldTarget::Photo(file));
        }
        if let Some(slot) = item.next_photo_slot() {
            return FieldTarget::AddPhoto(&slot.id, item.capture_title.unwrap_or(&slot.title));
        }
        FieldTarget::Review
    }

    // All item links use this same classification. Optional observations never
    // change the checklist's completion count or outrank conflicting evidence.
    pub fn review_label(&self, item: &Item) -> Option<&'static str> {
        if item.status == Status::NotApplicable {
            None
        } else if item.status == Status::Conflict {
            Some("Resolve conflict")
        } else if item.retake_needed() && !item.slots.is_empty() {
            Some("Retake photo")
        } else if item.reminder.is_some() {
            Some("Review")
        } else if item.status == Status::NeedsHuman && !item.values.is_empty() {
            Some("Review suggestion")
        } else if self.has_suggestions(item) {
            Some("Photo suggestion")
        } else if item.status == Status::NeedsHuman
            // The API can mark a partial photo set as filled and attach a note
            // naming the missing slot. It still only needs that one photo.
            && (item.next_photo_slot().is_none()
                || (item.initial_status() != Status::Filled && item.note.is_some()))
        {
            Some(match item.slots.len() {
                0 => "Check on site",
                1 => "Check photo",
                _ => "Check photos",
            })
        } else if self.has_details(item) {
            Some("Photo details")
        } else {
            None
        }
    }

    pub fn field_preview(&self, item: &Item) -> Option<String> {
        if let Some(reminder) = &item.reminder {
            return Some(reminder.label().to_owned());
        }
        let value = crate::checklist::answer(item);
        if !value.is_empty() && item.status == Status::Filled {
            return Some(value);
        }
        if item.status == Status::Conflict {
            return None;
        }
        if !item.values.is_empty() {
            return Some(value);
        }
        self.details_for(item)
            .find(|(d, _)| d.suggested())
            .map(|(d, _)| d.summary())
    }
}

pub(super) fn suggestion_icon(color: u32) -> impl IntoElement {
    icon(include_bytes!("../assets/icons/suggestion.svg"), 15., color)
}

fn drawer_button(
    id: &'static str,
    title: &'static str,
    detail: Option<String>,
    open: bool,
) -> Stateful<Div> {
    let name = detail
        .as_ref()
        .map_or_else(|| title.to_owned(), |d| format!("{title}, {d}"));
    button(id, name)
        .aria_expanded(open)
        .w_full()
        .min_h(px(48.))
        .gap_2()
        .rounded_md()
        .hover(|s| s.bg(rgb(crate::NEUTRAL)))
        .child(
            label(title, 15., INK)
                .font_weight(FontWeight::MEDIUM)
                .flex_1(),
        )
        .when_some(detail, |s, text| s.child(label(text, 14., MUTED)))
        .child(icon(
            if open {
                include_bytes!("../assets/icons/chevron-up.svg")
            } else {
                include_bytes!("../assets/icons/chevron-down.svg")
            },
            16.,
            MUTED,
        ))
}

impl Landing {
    pub(super) fn go_to_field(
        &mut self,
        index: usize,
        event: &gpui::ClickEvent,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        self.open_field(index, None, event, win, cx)
    }

    pub(super) fn open_field(
        &mut self,
        index: usize,
        from_photo: Option<String>,
        event: &gpui::ClickEvent,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let item = &self.visit.items[index];
        let restoring = self.gallery.dismissed_details
            && from_photo.as_ref().is_some_and(|id| {
                self.visit
                    .details_for(item)
                    .any(|(d, p)| d.dismissed() && p.id == *id)
            });
        let target = if restoring {
            FieldTarget::Review
        } else {
            self.visit.field_target(item)
        };
        match target {
            FieldTarget::Review => self.review_field(index, from_photo, win, cx),
            FieldTarget::Answer => self.open_source(index, item.title.clone(), event, win, cx),
            FieldTarget::Photo(file) => {
                let key = file.to_owned();
                if self.nav.find.is_some() {
                    self.stop_find(win, cx);
                }
                self.open_photo_file(&key, win, cx);
            }
            FieldTarget::AddPhoto(id, title) => {
                self.open_photo_slot(index, id.to_owned(), title.to_owned(), event, win, cx);
            }
        }
    }

    pub(super) fn review_field(
        &mut self,
        index: usize,
        from_photo: Option<String>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let item = &self.visit.items[index];
        // An evidence photo can link back to its own question. Keep the pending
        // answer and scroll position rather than starting the decision again.
        if self
            .checklist_state
            .review
            .as_ref()
            .is_some_and(|r| r.index == index)
        {
            self.nav.pane = crate::Pane::Checklist;
            self.nav.find = None;
            window.focus(&self.focus.root, cx);
            window.dismiss_virtual_keyboard();
            cx.notify();
            return;
        }
        let mut review = Review::new(index, item);
        review.origin = self.nav.pane;
        self.nav.find = None;
        review.show_dismissed = from_photo.is_some() && self.gallery.dismissed_details;
        review.from_photo = from_photo;
        self.checklist_state.help_for = None;
        self.checklist_state.review = Some(review);
        self.nav.pane = crate::Pane::Checklist;
        self.checklist_state.completed = None;
        window.focus(&self.focus.root, cx);
        window.dismiss_virtual_keyboard();
        cx.notify();
    }

    pub(super) fn finish_review(&mut self, cx: &mut Context<Self>) {
        if let Some(review) = self.checklist_state.review.take() {
            // A response arriving after the operator changed tabs must not
            // pull them back across the app.
            if self.nav.pane == crate::Pane::Checklist {
                self.nav.pane = review.origin;
                if let Some(id) = review.from_photo
                    && let Some(i) = self.visit.photos.iter().position(|p| p.id == id)
                    && i != self.gallery.selected
                {
                    self.select_photo(i, cx);
                }
            }
        }
    }

    pub(super) fn leave_review(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.finish_review(cx);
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
        let action = self.visit.review_label(item).unwrap_or("Review");
        let preview = self.visit.field_preview(item);
        let color = item.field_color();
        let saved = item.status == Status::Filled;
        button(
            ("checklist-row", index),
            format!(
                "{action} for {}. {}",
                item.title,
                preview.as_deref().unwrap_or_default()
            ),
        )
        .w_full()
        .min_h(px(52.))
        .py_2()
        .gap_2()
        .rounded_md()
        .hover(|s| s.bg(rgb(crate::NEUTRAL)))
        .child(
            div()
                .flex()
                .flex_col()
                .gap_1()
                .flex_1()
                .min_w_0()
                .child(
                    label(
                        detail_title(item).to_owned(),
                        15.,
                        if saved { MUTED } else { INK },
                    )
                    .line_height(px(21.))
                    .when(!saved, |s| s.font_weight(FontWeight::MEDIUM)),
                )
                .when_some(preview, |s, text| {
                    let proposed = !saved && item.reminder.is_none() && !item.values.is_empty();
                    s.child(
                        div()
                            .flex()
                            .items_center()
                            .gap_1()
                            .when(proposed, |s| s.child(suggestion_icon(crate::ACTION)))
                            .child(
                                label(text, 14., MUTED)
                                    .line_height(px(19.))
                                    .min_w_0()
                                    .truncate(),
                            ),
                    )
                }),
        )
        .child(
            label(action, 14., color)
                .when(!saved, |s| s.font_weight(FontWeight::MEDIUM))
                .flex_shrink_0(),
        )
        .child(icon(
            include_bytes!("../assets/icons/chevron-right.svg"),
            14.,
            MUTED,
        ))
        .on_click(cx.listener(move |this, event, win, cx| this.go_to_field(index, event, win, cx)))
    }

    pub(super) fn review_bar(&self, review: &Review, cx: &mut Context<Self>) -> Div {
        let item = &self.visit.items[review.index];
        let title = self
            .visit
            .review_label(item)
            .unwrap_or(if item.status == Status::Filled {
                "Checklist answer"
            } else {
                "Add answer"
            });
        let context = format!(
            "{} · {}",
            trade_name(&item.trade),
            section_name(&item.section)
        );
        page_bar()
            .child(
                back_button("Back").on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
            )
            .child(
                div()
                    .flex()
                    .flex_col()
                    .min_w_0()
                    .flex_1()
                    .child(
                        label(
                            title,
                            17.,
                            if item.status == Status::Conflict {
                                crate::ATTENTION
                            } else {
                                INK
                            },
                        )
                        .font_weight(FontWeight::SEMIBOLD)
                        .line_height(px(22.)),
                    )
                    .child(label(context, 13., MUTED).truncate().line_height(px(18.))),
            )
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
                        label(reminder.label(), 14., crate::ATTENTION)
                            .line_height(px(19.))
                            .flex_1()
                            .min_w_0(),
                    )
                    .child(
                        button("clear-reminder", "Remove reminder")
                            .px_2()
                            .child(label("Remove", 14., crate::VALUE))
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
                .child(label(text, 14., crate::ACTION))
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
        let reasons = || {
            div()
                .flex()
                .gap_1()
                .child(mark("customer-later", "Ask customer", "ASK_CUSTOMER"))
                .child(mark("no-access", "No access", "NO_ACCESS"))
        };
        if self.nav.source.is_none()
            && let Some(review) = &self.checklist_state.review
        {
            return div()
                .child(
                    drawer_button("review-reasons", "Keep open", None, review.reasons_open)
                        .on_click(cx.listener(|this, _, _, cx| {
                            if let Some(review) = &mut this.checklist_state.review {
                                review.reasons_open = !review.reasons_open;
                                cx.notify();
                            }
                        })),
                )
                .when(review.reasons_open, |s| s.child(reasons().pb_2()));
        }
        row.child(label("Keep open", 13., MUTED)).child(reasons())
    }

    pub(super) fn review_evidence(&self, review: &Review, cx: &mut Context<Self>) -> Option<Div> {
        let item = &self.visit.items[review.index];
        let count = source_count(item);
        let details = if review.groups_photo_details(item) {
            self.visit.details_for(item).count()
        } else {
            0
        };
        if count == 0 && details == 0 {
            return None;
        }
        let mut summary = Vec::new();
        if count > 0 {
            summary.push(crate::checklist::plural(count, "source", "sources"));
        }
        if details > 0 {
            summary.push(crate::checklist::plural(
                details,
                "photo detail",
                "photo details",
            ));
        }
        Some(
            div()
                .border_t_1()
                .border_color(rgb(LINE))
                .child(
                    drawer_button(
                        "review-evidence",
                        "Evidence",
                        Some(summary.join(" · ")),
                        review.evidence_open,
                    )
                    .on_click(cx.listener(|this, _, _, cx| {
                        if let Some(review) = &mut this.checklist_state.review {
                            review.evidence_open = !review.evidence_open;
                            cx.notify();
                        }
                    })),
                )
                .when(review.evidence_open && count > 0, |s| {
                    s.child(self.sources(review.index, item, cx))
                }),
        )
    }

    pub(super) fn render_review(
        &self,
        review: &Review,
        cx: &mut Context<Self>,
    ) -> (Div, Option<Div>) {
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
            .when_some(item.note.as_ref().filter(|_| item.capture_title.is_none() && item.status != Status::Filled), |s, note| {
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
                        .child(icon(include_bytes!("../assets/icons/camera.svg"), 18., crate::ACTION))
                        .child(label(action, 15., crate::ACTION))
                        .on_click(cx.listener(move |this, event, win, cx| {
                            this.open_source(index, "Meter number · Label close-up".into(), event, win, cx);
                            if let Some(popup) = &mut this.nav.source { popup.slot = Some(format!("evidence:{field}")); }
                        })))
            });
        let mut content = div()
            .flex()
            .flex_col()
            .child(question)
            .child(self.review_photo_context(index, cx));
        let mut decision = None;
        let editor = div()
            .id("review-answer")
            .anchor_scroll(Some(review.answer.clone()))
            .pb_3();
        if item.status == Status::Filled && !photos {
            content =
                content.child(editor.child(self.answer_content(index, review.editing_answer, cx)));
        } else if photos {
            let (fields, action) =
                self.photo_fields(index, item, item.status != Status::Filled, cx);
            content = content.child(fields);
            decision = action;
        } else if let Some(options) = item.choices() {
            let field = item.id.clone();
            let choice = review.choice(item).filter(|_| self.can_save());
            let disabled = choice.is_none();
            let inline = Review::short_choice(item);
            let controls = self.choice_controls(index, item, options, cx);
            let save = button("save-review", "Save answer")
                .justify_center()
                .when(inline, |s| s.px_5())
                .rounded_md()
                .min_h(px(if inline { 44. } else { 48. }))
                .bg(rgb(if disabled { crate::NEUTRAL } else { INK }))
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
            let staged = Review::stages_choices(item);
            // The options can wrap to several rows. Only the options scroll when
            // the list is tall, keeping Save in reach on a small screen.
            decision = Some(if inline {
                div()
                    .flex()
                    .items_center()
                    .gap_3()
                    .child(controls.flex_1().min_w_0())
                    .when(staged, |s| s.child(save))
            } else {
                div()
                    .flex()
                    .flex_col()
                    // Leave room for the review header and summary. Even in
                    // landscape, keep one full option above the save button.
                    .max_h(gpui::relative(0.46))
                    .min_h(px(if staged { 125. } else { 69. }))
                    .gap_2()
                    .child(
                        div()
                            .id(("review-options", index))
                            .min_h_0()
                            .overflow_y_scroll()
                            .restrict_scroll_to_axis()
                            .child(controls),
                    )
                    .when(staged, |s| s.child(save.flex_shrink_0()))
            });
        } else if let Some(input) = self.checklist_state.inputs.get(&item.id) {
            let proposed = item
                .values
                .first()
                .is_some_and(|v| !v.is_empty() && input.read(cx).text() == v);
            let heading = if proposed && item.photographed_number().is_some() {
                "Number from photo"
            } else if item.meter_capture() {
                "Enter the number manually"
            } else {
                "Answer"
            };
            let entry = div()
                .flex()
                .flex_col()
                .gap_1()
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap_1()
                        .when(proposed, |s| s.child(suggestion_icon(crate::ACTION)))
                        .child(label(heading, 14., MUTED)),
                )
                .child(self.entry(item, input.clone(), cx));
            if Review::pins_input(item) {
                decision = Some(entry);
            } else {
                content = content.child(editor.child(entry));
            }
        }
        if photos || item.status != Status::Filled {
            content = content.children(self.review_evidence(review, cx));
        }
        if !review.groups_photo_details(item) || review.evidence_open || review.editor.is_some() {
            content = content.children(self.field_details(review, cx));
        }
        content = content.when(
            self.can_save()
                && crate::departure::outstanding(item)
                && (!photos || item.reminder.is_some()),
            |s| {
                s.child(
                    self.reminder_actions(item, cx)
                        .border_t_1()
                        .border_color(rgb(LINE)),
                )
            },
        );
        // While correcting a photo description, its own editor owns the keyboard.
        (content, decision.filter(|_| review.editor.is_none()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{checklist::ChecklistState, visit::Visit};

    #[test]
    fn resolving_and_reopening_a_field_updates_its_emphasis() {
        let mut visit = Visit::load(1);
        let item = visit
            .items
            .iter_mut()
            .find(|i| i.status == Status::Conflict)
            .unwrap();
        assert_eq!(item.field_color(), crate::ATTENTION);
        item.status = Status::Filled;
        assert_eq!(item.field_color(), crate::VALUE);
        item.status = Status::NeedsHuman;
        item.note = None;
        assert_eq!(item.field_color(), crate::ACTION);
        item.note = Some("Underexposed. Retake needed.".into());
        assert_eq!(item.field_color(), crate::ATTENTION);
    }

    #[test]
    fn blank_radio_saves_in_one_tap_but_suggestions_require_a_choice() {
        let mut visit = Visit::load(1);
        let item = visit
            .items
            .iter_mut()
            .find(|i| matches!(i.control, AnswerControl::Radio(_)))
            .unwrap();
        item.status = Status::Missing;
        item.values.clear();
        assert!(!Review::stages_choices(item));
        item.values.push("Yes".into());
        assert!(Review::stages_choices(item));
        item.status = Status::NeedsHuman;
        assert!(Review::stages_choices(item));
        assert!(Review::new(0, item).choice(item).is_none());
    }

    #[test]
    fn pending_decisions_follow_field_ids_when_visibility_changes() {
        let before = Visit::load(1);
        let index = before
            .items
            .iter()
            .position(|i| i.status == Status::Conflict)
            .unwrap();
        let mut review = Review::new(index, &before.items[index]);
        review.selected = vec!["Yes".into()];
        let mut state = ChecklistState::default();
        state.review = Some(review);
        let mut changed = Visit::load(1).items;
        changed.rotate_left(1);
        state.reconcile(&before.items, &changed);
        let pending = state.review.as_ref().unwrap();
        assert_eq!(changed[pending.index].id, before.items[index].id);
        assert_eq!(pending.selected, ["Yes"]);
        state.reconcile(&changed, &[]);
        assert!(state.review.is_none());
    }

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
        assert_eq!(item.proposed_option(), Some(options[0].as_str()));
        assert!(!review.evidence_open && !review.reasons_open);
        assert!(review.choice(item).is_none());
        review.choose(item, &options[0]);
        review.choose(item, &options[1]);
        assert_eq!(review.choice(item).as_ref(), Some(&options[1]));
        assert_eq!(item.values, options[..1]);
        review.reset_choice(item);
        assert!(review.choice(item).is_none());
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
    fn photo_entry_and_saved_fields_keep_their_photo_actions_visible() {
        let mut visit = Visit::load(1);
        let item = &mut visit.items[0];
        item.control = AnswerControl::Radio(vec!["Yes".into(), "No".into()]);
        item.values = vec!["Yes".into()];
        item.status = Status::NeedsHuman;
        let mut review = Review::new(0, item);
        assert!(review.groups_photo_details(item));
        review.from_photo = Some("balcony".into());
        assert!(!review.groups_photo_details(item));
        review.from_photo = None;
        item.status = Status::Filled;
        assert!(!review.groups_photo_details(item));
        assert!(item.proposed_option().is_none());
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
        assert!(item.proposed_option().is_none());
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
