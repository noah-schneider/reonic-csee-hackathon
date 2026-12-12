//! Checklist controls follow the configured question type.
use gpui::{Context, Div, FontWeight, Role, Stateful, Toggled, div, prelude::*, px, rgb};

use crate::checklist::{answer, source_count};
use crate::visit::{AnswerControl, Evidence, Item, Status};
use crate::{BLUE, INK, LINE, Landing, MUTED, TINT, WHITE, button, icon, label};

pub(super) fn detail_title(item: &Item) -> &str {
    if item.custom_task() {
        return &item.title;
    }
    if let Some(title) = item.capture_title {
        return title;
    }
    match item.title.as_str() {
        "Desired system size in kWp" => "System size",
        "Does the customer want smart energy management?" => "Smart energy",
        "When should the project be carried out?" => "Timing",
        "Competing offer received?" => "Competing offer",
        "Other customer wishes" => "Additional requests",
        "Is the building listed (heritage protection)?" => "Listed building",
        "Can scaffolding be put up?" => "Scaffolding possible",
        "More information about the building" => "Building notes",
        "Meter cabinet replacement" => "Replace cabinet",
        "Meter cabinet number" => "Cabinet number",
        "How is hot water supplied?" => "Hot water supply",
        "Is there a solar thermal system?" => "Solar thermal",
        "More information about the hot water" => "Hot water notes",
        title if title.starts_with("What are the dimensions of the narrowest") => {
            "Narrowest passage"
        }
        "Anything else noticeable" => "Access notes",
        "How far is the heat pump's location from neighbouring buildings?" => "Neighbour distance",
        "More information about the outdoor area" => "Outdoor notes",
        "Customer's date of birth" => "Date of birth",
        "Option for reduced grid fees (§ 14a EnWG)" => "Grid fees (§ 14a)",
        "Connection to the control box" => "Control box",
        "Existing PV system (incl. balcony solar)" => "Existing PV",
        "Details of the existing system (kWp, inverter type, year installed)" => "System details",
        "If meters are merged: both meter numbers" => "Merged meter numbers",
        "Photos of the solar thermal system" => "Solar thermal exterior",
        "Photo or file of the power of attorney" => "Power of attorney",
        "Photos of the roof surfaces" => "Roof surfaces",
        "Photos of the current heating system" => "Heating system",
        "Photo of the service connection box" => "Service connection box",
        "Photos of the meter cabinet" => "Cabinet interior",
        "Photo of a roof tile" => "Roof tile",
        "Location of the new heat pump's indoor unit" => "Indoor unit location",
        "Heat pump location outdoors" => "Outdoor unit location",
        title if title.starts_with("Photo of meter 1.8.0") => "Meter 1.8.0",
        title if title.starts_with("Photo of meter 2.8.0") => "Meter 2.8.0",
        title => title,
    }
}

pub(super) fn compact_answer(item: &Item) -> bool {
    item.status == Status::Filled
        && !matches!(item.control, AnswerControl::Photos)
        && !item.text_rows().is_some_and(|rows| rows > 1)
        && !item.values.iter().any(|v| v.contains('\n'))
        && !(matches!(item.control, AnswerControl::Checkboxes(_))
            && item.recorded_values().is_empty())
}

fn option_label(title: &str, value: &str) -> String {
    if title.ends_with("in kWp") {
        return value
            .strip_suffix(" kWp")
            .unwrap_or(if value == "As much as possible" {
                "Max"
            } else {
                value
            })
            .replace('-', "–");
    }
    if let Some(months) = value
        .strip_prefix("In ")
        .and_then(|v| v.strip_suffix(" months"))
    {
        return format!("{} mo", months.replace('-', "–"));
    }
    if value == "As soon as possible" {
        "ASAP".into()
    } else {
        value.to_owned()
    }
}

#[derive(Debug, PartialEq)]
enum Destination {
    Photo(String),
    Conversation(usize),
    Document,
    History,
    Sources,
}

impl Destination {
    fn for_item(item: &Item) -> Self {
        if item.entered_at.is_some() {
            return Self::History;
        }
        if source_count(item) == 1 {
            if let Some(file) = crate::checklist::photo_sources(item).first() {
                return Self::Photo((*file).to_owned());
            }
            if let Some(Evidence::Transcript { segment, .. }) = item
                .evidence
                .iter()
                .find(|e| matches!(e, Evidence::Transcript { .. }))
            {
                return segment.map_or(Self::Document, Self::Conversation);
            }
        }
        Self::Sources
    }
    fn label(&self) -> &'static str {
        match self {
            Self::Photo(_) => "Open photo",
            Self::Conversation(_) => "Open transcript",
            Self::Document => "View quote",
            Self::History => "Answer history",
            Self::Sources => "View sources",
        }
    }
}

impl Landing {
    fn inspect_source(
        &mut self,
        index: usize,
        title: String,
        event: &gpui::ClickEvent,
        win: &mut gpui::Window,
        cx: &mut Context<Self>,
    ) {
        match Destination::for_item(&self.visit.items[index]) {
            Destination::Photo(file) if self.visit.photos.iter().any(|p| p.key == file) => {
                self.open_photo_file(&file, win, cx)
            }
            Destination::Conversation(n) if n < self.visit.segments.len() => {
                self.show_segment(n, win, cx)
            }
            _ => self.open_source(index, title, event, win, cx),
        }
    }

    pub(super) fn typed_checklist_row(
        &self,
        index: usize,
        item: &Item,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let row = div()
            .id(("checklist-row", index))
            .w_full()
            .flex()
            .flex_col();
        if compact_answer(item) {
            return row.child(self.detail_row(index, detail_title(item), cx));
        }

        let title = detail_title(item).to_owned();
        if matches!(item.control, AnswerControl::Photos) {
            let (fields, _) = self.photo_fields(index, item, false, cx);
            return row.child(fields).children(self.field_help(item, false, cx));
        }
        let prompt = if item.title == "Desired system size in kWp" {
            "System size (kWp)".to_owned()
        } else {
            title.clone()
        };
        let heading = label(prompt, 15., INK)
            .font_weight(FontWeight::MEDIUM)
            .line_height(px(21.))
            .min_w_0()
            .flex_1();
        if let Some(options) = item.choices() {
            return row
                .gap_2()
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap_2()
                        .child(heading)
                        .when(source_count(item) > 0, |s| {
                            s.child(self.source_link(index, cx))
                        }),
                )
                .children(self.field_help(item, false, cx))
                .child(self.choice_controls(index, item, options, cx));
        }
        // Notes are one tappable answer. Keep the text full width and the
        // source details behind the same control as for short answers.
        row.child(
            button("note-value", format!("{title}. View answer and source"))
                .w_full()
                .flex_col()
                .items_start()
                .gap_1()
                .py_2()
                .rounded_md()
                .hover(|s| s.bg(rgb(crate::NEUTRAL)))
                .child(
                    div()
                        .w_full()
                        .flex()
                        .items_center()
                        .gap_2()
                        .child(heading)
                        .when(item.uncited(), |s| s.child(label("No source", 12., MUTED)))
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-right.svg"),
                            16.,
                            MUTED,
                        )),
                )
                .child(
                    label(answer(item), 15., crate::VALUE)
                        .w_full()
                        .line_height(px(22.)),
                )
                .on_click(cx.listener(move |this, ev, win, cx| {
                    this.open_source(index, title.clone(), ev, win, cx)
                })),
        )
    }

    pub(super) fn source_link(&self, index: usize, cx: &mut Context<Self>) -> Stateful<Div> {
        let title = detail_title(&self.visit.items[index]).to_owned();
        let action = Destination::for_item(&self.visit.items[index]).label();
        button("answer-sources", format!("{action} for {title}"))
            .rounded_md()
            .hover(|s| s.bg(rgb(TINT)))
            .child(label(action, 14., crate::ACTION))
            .on_click(cx.listener(move |this, event, win, cx| {
                this.inspect_source(index, title.clone(), event, win, cx)
            }))
    }

    pub(super) fn photo_fields(
        &self,
        index: usize,
        item: &Item,
        review: bool,
        cx: &mut Context<Self>,
    ) -> (Div, Option<Div>) {
        let mut row = div().flex().flex_col().gap_2();
        let mut action = None;
        let needs_view = item
            .slots
            .iter()
            .any(|slot| slot.required && item.slot_files(slot).is_empty());
        let mut complete = true;
        for (n, slot) in item.slots.iter().enumerate() {
            let files = item.slot_files(slot);
            if files.is_empty() && !slot.required && item.status == Status::Filled {
                continue;
            }
            complete &= !(slot.required && files.is_empty());
            let single = item.slots.len() == 1;
            let title = if single {
                detail_title(item)
            } else {
                &slot.title
            };
            let stacked = review || files.len() > 1;
            let heading = label(title.to_owned(), 15., INK).line_height(px(21.));
            // In the review the question already names a single slot.
            let show_label = !review || !single;
            let show_sources =
                !review && single && item.entered_at.is_none() && source_count(item) > 0;
            let mut field = div()
                .id(("answer-slot", n))
                .flex()
                .gap_2()
                .when(stacked, |s| s.flex_col())
                .when(!stacked, |s| s.items_center());
            if show_label {
                let name = if show_sources {
                    let name = slot.title.clone();
                    let action = Destination::for_item(item).label();
                    button("photo-evidence", format!("{action} for {name}"))
                        .flex_col()
                        .items_start()
                        .justify_center()
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(heading)
                        .child(label(action, 13., crate::ACTION).line_height(px(19.)))
                        .on_click(cx.listener(move |this, ev, win, cx| {
                            this.inspect_source(index, name.clone(), ev, win, cx)
                        }))
                        .into_any_element()
                } else {
                    heading
                        .when(stacked, |s| s.font_weight(FontWeight::MEDIUM))
                        .into_any_element()
                };
                field = field.child(div().min_w_0().when(!stacked, |s| s.flex_1()).child(name));
            }
            if files.is_empty() {
                let add = self.photo_target(index, slot, false, cx);
                if review && single {
                    action = Some(div().child(add));
                    continue;
                }
                field = field.child(add);
            } else if review && item.retake_needed() && single {
                action = Some(
                    div().child(
                        self.photo_action(index, slot, "Retake photo", cx)
                            .w_full()
                            .min_h(px(48.))
                            .gap_2()
                            .rounded_md()
                            .justify_center()
                            .bg(rgb(INK))
                            .child(icon(
                                include_bytes!("../assets/icons/camera.svg"),
                                18.,
                                WHITE,
                            ))
                            .child(
                                label("Retake photo", 15., WHITE).font_weight(FontWeight::SEMIBOLD),
                            ),
                    ),
                );
                field = field.child(
                    label(
                        "Choose a new photo for this field. The originals stay in the visit.",
                        13.,
                        MUTED,
                    )
                    .line_height(px(19.)),
                );
                for (i, key) in files.iter().enumerate() {
                    let Some(photo) = self.visit.photos.iter().find(|p| &p.key == key) else {
                        field = field.child(self.linked_text(
                            ("missing-retake", i),
                            key,
                            14.,
                            MUTED,
                            cx,
                        ));
                        continue;
                    };
                    let name = self.visit.photo_label(&photo.file);
                    let key = key.clone();
                    field = field.child(
                        button(
                            ("inspect-retake", i),
                            photo.with_check_label(format!("Open {name}")),
                        )
                        .w_full()
                        .py_1()
                        .px_1()
                        .gap_3()
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(
                            gpui::img(photo.image.clone())
                                .size(px(56.))
                                .flex_shrink_0()
                                .rounded_md()
                                .object_fit(gpui::ObjectFit::Cover),
                        )
                        .child(
                            div()
                                .flex()
                                .flex_1()
                                .min_w_0()
                                .flex_col()
                                .gap_1()
                                .child(label(name, 14., INK).truncate())
                                .when_some(photo.check_label(), |s, issue| {
                                    s.child(
                                        label(issue, 13., crate::ATTENTION).line_height(px(18.)),
                                    )
                                }),
                        )
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-right.svg"),
                            16.,
                            MUTED,
                        ))
                        .on_click(
                            cx.listener(move |this, _, win, cx| {
                                this.open_photo_file(&key, win, cx)
                            }),
                        ),
                    );
                }
            } else {
                let pictures = div()
                    .flex()
                    .flex_wrap()
                    .items_center()
                    .gap_2()
                    .children(files.iter().filter_map(|file| {
                        self.photo_answer_button(
                            &slot.title,
                            file,
                            if review && files.len() == 1 {
                                104.
                            } else {
                                60.
                            },
                            cx,
                        )
                    }))
                    .when(review && !needs_view, |s| {
                        s.justify_between()
                            .child(self.photo_target(index, slot, true, cx))
                    });
                field = field.child(pictures);
            }
            row = row.child(field);
        }
        if review
            && action.is_none()
            && complete
            && !item.photos.is_empty()
            && self.can_save()
            && !item.retake_needed()
        {
            action = Some(
                div().child(
                    button("confirm-photos", "Confirm assigned photos")
                        .w_full()
                        .justify_center()
                        .rounded_lg()
                        .bg(rgb(INK))
                        .min_h(px(48.))
                        .child(
                            label("Confirm photos", 15., WHITE).font_weight(FontWeight::SEMIBOLD),
                        )
                        .on_click(
                            cx.listener(move |this, _, _, cx| this.save_photo(index, None, cx)),
                        ),
                ),
            );
        }
        if let Some(date) = &item.entered_at {
            let field = item.id.clone();
            let current = item
                .capture_slot
                .as_ref()
                .and_then(|_| item.slots.first())
                .and_then(|slot| {
                    let key = item.slot_files(slot).first()?;
                    Some((slot.id.clone(), slot.title.clone(), key.clone()))
                });
            let status = if item.photos.is_empty() {
                "Unlinked"
            } else {
                "Linked"
            };
            let action = if current.is_some() {
                "Manage photo"
            } else {
                "Restore visit photos"
            };
            row = row.child(
                div()
                    .flex()
                    .items_center()
                    .gap_2()
                    .child(
                        label(format!("{status} · {date}"), 13., MUTED)
                            .flex_1()
                            .min_w_0(),
                    )
                    .when(self.can_save(), |s| {
                        s.child(
                            button("manage-photos", action)
                                .child(label(action, 14., crate::ACTION))
                                .on_click(cx.listener(move |this, event, win, cx| {
                                    if let Some((id, title, key)) = &current {
                                        this.open_source(index, title.clone(), event, win, cx);
                                        if let Some(popup) = &mut this.nav.source {
                                            popup.slot = Some(id.clone());
                                            popup.selected_photo = Some(key.clone());
                                        }
                                    } else {
                                        this.save_answer(field.clone(), None, cx)
                                    }
                                })),
                        )
                    }),
            );
        } else if !review && item.slots.len() > 1 && source_count(item) > 0 {
            row = row.child(self.source_link(index, cx).self_end());
        }
        (row, action)
    }

    pub(super) fn choice_controls(
        &self,
        index: usize,
        item: &Item,
        options: &[String],
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let multi = matches!(item.control, AnswerControl::Checkboxes(_));
        let labels: Vec<_> = options
            .iter()
            .map(|o| option_label(&item.title, o))
            .collect();
        let compact = !multi && options.len() <= 5 && labels.iter().all(|l| l.chars().count() <= 9);
        let writable = self.can_save();
        let review = self.checklist_state.review.as_ref().filter(|r| {
            r.index == index
                && self.nav.source.is_none()
                && crate::review::Review::stages_choices(item)
        });
        div()
            .id("options")
            .role(if multi { Role::Group } else { Role::RadioGroup })
            .aria_label(item.title.clone())
            .flex()
            .gap_1()
            .when(multi, |s| s.flex_col())
            .when(!multi, |s| s.flex_wrap())
            .children(
                options
                    .iter()
                    .zip(labels)
                    .enumerate()
                    .map(|(n, (option, short))| {
                        // A proposed answer is not an operator decision.
                        let selected = review.map_or_else(
                            || {
                                item.values.contains(option)
                                    && (multi || item.status == Status::Filled)
                            },
                            |r| r.selected.contains(option),
                        );
                        let suggested =
                            review.is_some() && item.proposed_option() == Some(option.as_str());
                        let highlight = suggested && review.is_some_and(|r| r.selected.is_empty());
                        let mut control = div()
                            .id(("option", n))
                            .role(if multi {
                                Role::CheckBox
                            } else {
                                Role::RadioButton
                            })
                            .aria_label(if suggested {
                                format!("{option}, suggested")
                            } else {
                                option.clone()
                            })
                            .aria_toggled(if selected {
                                Toggled::True
                            } else {
                                Toggled::False
                            })
                            .focusable()
                            .tab_stop(true)
                            .flex()
                            .items_center()
                            .gap_2()
                            .min_h(px(44.))
                            .min_w(px(44.))
                            .border_1()
                            .rounded_md()
                            .focus_visible(|s| s.border_color(rgb(BLUE)));
                        if multi {
                            control = control
                                .border_color(gpui::transparent_black())
                                .when(writable, |s| s.hover(|s| s.bg(rgb(TINT))))
                                .child(
                                    div()
                                        .size(px(19.))
                                        .flex_shrink_0()
                                        .rounded_sm()
                                        .border_1()
                                        .border_color(rgb(if selected { INK } else { MUTED }))
                                        .flex()
                                        .items_center()
                                        .justify_center()
                                        .when(selected, |s| {
                                            s.bg(rgb(INK)).child(icon(
                                                include_bytes!("../assets/icons/check.svg"),
                                                15.,
                                                WHITE,
                                            ))
                                        }),
                                )
                                .child(
                                    label(short, 15., INK)
                                        .flex_1()
                                        .min_w_0()
                                        .line_height(px(20.)),
                                );
                        } else {
                            let (edge, fill, ink) = if selected {
                                (INK, INK, WHITE)
                            } else if highlight {
                                (TINT, TINT, crate::ACTION)
                            } else {
                                (LINE, WHITE, INK)
                            };
                            control = control
                                .justify_center()
                                .gap_1()
                                .px(px(if compact { 3. } else { 10. }))
                                .py_1()
                                .when(compact, |s| s.flex_1())
                                .border_color(rgb(edge))
                                .bg(rgb(fill))
                                .when(writable && !selected, |s| {
                                    s.hover(|s| s.bg(rgb(TINT)).border_color(rgb(BLUE)))
                                })
                                // Keep the icon's footprint so choosing an answer
                                // never changes how a row of options wraps.
                                .when(suggested, |s| {
                                    if selected {
                                        s.child(icon(
                                            include_bytes!("../assets/icons/check.svg"),
                                            15.,
                                            ink,
                                        ))
                                    } else {
                                        s.child(crate::review::suggestion_icon(if highlight {
                                            ink
                                        } else {
                                            MUTED
                                        }))
                                    }
                                })
                                .child(
                                    label(short, 14., ink)
                                        .font_weight(FontWeight::MEDIUM)
                                        .text_align(gpui::TextAlign::Center),
                                );
                        }
                        let opens_source = !multi && selected && item.status == Status::Filled;
                        let option = option.clone();
                        control
                            .when(!writable && !opens_source, |s| {
                                s.tab_stop(false).cursor_default()
                            })
                            .when(writable || opens_source, |s| {
                                s.cursor_pointer().on_click(cx.listener(
                                    move |this, event, win, cx| {
                                        let item = &this.visit.items[index];
                                        if this.nav.source.is_none()
                                            && crate::review::Review::stages_choices(item)
                                            && let Some(r) = &mut this.checklist_state.review
                                            && r.index == index
                                        {
                                            r.choose(item, &option);
                                            cx.notify();
                                        } else if opens_source {
                                            if this.nav.source.is_none()
                                                && this
                                                    .checklist_state
                                                    .review
                                                    .as_ref()
                                                    .is_none_or(|r| r.index != index)
                                            {
                                                this.open_source(
                                                    index,
                                                    item.title.clone(),
                                                    event,
                                                    win,
                                                    cx,
                                                );
                                            }
                                        } else {
                                            let field = item.id.clone();
                                            let value = item.choice_entry(&option);
                                            this.save_text_answer(&field, &value, cx);
                                        }
                                    },
                                ))
                            })
                    }),
            )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn destinations_12_are_specific_and_never_implicitly_restore_a_value() {
        let mut v = crate::visit::Visit::load(0);
        let mut item = v.items.remove(0);
        item.photos.clear();
        item.evidence = vec![Evidence::Photo {
            file: "roof.jpg".into(),
        }];
        assert_eq!(
            Destination::for_item(&item),
            Destination::Photo("roof.jpg".into())
        );
        item.evidence.push(Evidence::Transcript {
            file: None,
            segment: Some(2),
            quote: "Max".into(),
        });
        assert_eq!(Destination::for_item(&item), Destination::Sources);
        item.evidence.remove(0);
        assert_eq!(Destination::for_item(&item), Destination::Conversation(2));
        item.entered_at = Some("Today".into());
        let before = item.values.clone();
        assert_eq!(Destination::for_item(&item), Destination::History);
        assert_eq!(item.values, before);
    }
}
