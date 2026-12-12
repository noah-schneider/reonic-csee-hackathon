use crate::{
    INK, LINE, Landing, MUTED, Pane, TINT, WHITE, api, button, checklist, checklist_fields,
    field_input::FieldInput,
    icon, label,
    visit::{AnswerControl, Evidence, Item, Photo, Status, Visit},
};
use gpui::{Context, Div, Focusable, FontWeight, ScrollAnchor, div, prelude::*, px, rgb};

const LINK: u32 = 0x2350c8;
const CAUTION: u32 = 0x855307;

impl Photo {
    pub(super) fn hazards(&self) -> &[String] {
        self.observation
            .as_ref()
            .and_then(|o| o.hazards.as_deref())
            .unwrap_or_default()
    }

    fn defects(&self) -> &[String] {
        self.observation
            .as_ref()
            .and_then(|o| o.quality_defects.as_deref())
            .unwrap_or_default()
    }

    pub(super) fn quality_warning(&self) -> Option<&'static str> {
        let observation = self.observation.as_ref();
        let stats = observation
            .and_then(|o| o.pixel_stats.as_ref())
            .or(self.quality.as_ref());
        if stats.is_some_and(|s| s.exact_duplicate)
            || self.quality.as_ref().is_some_and(|s| s.exact_duplicate)
        {
            return Some("Duplicate photo · Already in this visit");
        }
        let defects = self.defects().join(" ").to_lowercase();
        let dark = stats.is_some_and(|s| s.likely_dark);
        let blurry = stats.is_some_and(|s| s.likely_blurry)
            || defects.contains("blurry")
            || defects.contains("out of focus");
        if dark && blurry {
            return Some("Dark and possibly blurred · Retake in better light");
        }
        if dark {
            return Some("Too dark · Try more light");
        }
        if blurry {
            return Some("Possible blur · Check focus or retake");
        }
        if defects.contains("glare") && !defects.contains("no glare") {
            return Some("Possible glare · Try a different angle");
        }
        if observation.is_some_and(|o| o.usable == Some(false)) {
            return Some("Hard to see · Try a clearer view");
        }
        if observation.is_some_and(|o| o.usable_for_reading == Some(false))
            && !self.defects().is_empty()
        {
            return Some("Detail hard to read · Try a close-up");
        }
        if stats.is_some_and(|s| s.likely_duplicate_of.is_some())
            || observation.is_some_and(|o| o.duplicate_of.is_some())
        {
            return Some("Similar photo in this visit");
        }
        None
    }
}

impl Visit {
    fn cited_by(&self, photo: &Photo, item: &Item) -> bool {
        item.entered_at.is_none()
            && !matches!(item.control, AnswerControl::Photos)
            && item.status != Status::NotApplicable
            && item.evidence.iter().any(|e| match e {
                Evidence::Photo { file } => file == &photo.key,
                Evidence::Transcript {
                    file: Some(file), ..
                } => self
                    .documents
                    .iter()
                    .any(|d| &d.filename == file && d.photo_filename.as_ref() == Some(&photo.file)),
                _ => false,
            })
    }
}

impl Landing {
    pub(super) fn photo_details(&self, photo: &Photo, cx: &mut Context<Self>) -> Div {
        let mut content = div().flex().flex_col().pb_4().pt_1();
        let warning = photo.quality_warning();
        let mut details = photo.defects().to_vec();
        let dupe = photo
            .observation
            .as_ref()
            .and_then(|o| o.duplicate_of.as_ref())
            .or_else(|| {
                photo
                    .quality
                    .as_ref()
                    .and_then(|q| q.likely_duplicate_of.as_ref())
            });
        if let Some(other) = dupe {
            details.push(format!("Compare with {}", self.visit.photo_label(other)));
        }
        let open = self.gallery.checks_open;
        let color = if warning.is_some() { CAUTION } else { MUTED };
        let message = warning.unwrap_or(if !details.is_empty() {
            "View photo limitations"
        } else if photo.quality.is_some()
            || photo
                .observation
                .as_ref()
                .is_some_and(|o| o.pixel_stats.is_some())
        {
            "No blur or low light detected"
        } else {
            "Photo quality unchecked"
        });
        let status = div()
            .flex()
            .items_center()
            .gap_2()
            .flex_1()
            .min_w_0()
            .when(warning.is_some(), |s| {
                s.child(icon(
                    include_bytes!("../assets/icons/alert.svg"),
                    16.,
                    color,
                ))
            })
            .child(
                label(message, 14., color)
                    .flex_1()
                    .min_w_0()
                    .line_height(px(19.)),
            );
        if details.is_empty() {
            content = content.child(status.py_2());
        } else {
            content = content
                .child(
                    button("photo-quality", message)
                        .aria_expanded(open)
                        .w_full()
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(status)
                        .child(icon(
                            if open {
                                include_bytes!("../assets/icons/chevron-up.svg")
                            } else {
                                include_bytes!("../assets/icons/chevron-down.svg")
                            },
                            15.,
                            MUTED,
                        ))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            this.gallery.checks_open = !open;
                            cx.notify();
                        })),
                )
                .when(open, |s| {
                    s.children(
                        details
                            .into_iter()
                            .map(|d| label(d, 14., INK).line_height(px(20.)).pb_2()),
                    )
                });
        }
        let file = photo.file.clone();
        let id = photo.id.clone();
        let enabled = self.can_save() && self.media.mode == "idle";
        let note = self.gallery.notes.get(&photo.file);
        if let Some(input) = note {
            let text = input.read(cx).text().trim().to_owned();
            let ready = enabled && !text.is_empty();
            content = content.child(
                div()
                    .id("edit-note")
                    .anchor_scroll(self.gallery.note_anchor.clone())
                    .flex()
                    .flex_col()
                    .gap_1()
                    .pt_1()
                    .child(input.clone())
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .justify_end()
                            .gap_2()
                            .child(
                                button("discard-photo-note", "Cancel")
                                    .rounded_md()
                                    .px_3()
                                    .hover(|s| s.bg(rgb(TINT)))
                                    .child(label("Cancel", 14., MUTED))
                                    .on_click(cx.listener(move |this, _, win, cx| {
                                        this.gallery.notes.remove(&file);
                                        win.dismiss_virtual_keyboard();
                                        win.focus(&this.focus.photo, cx);
                                        cx.notify();
                                    })),
                            )
                            .child(
                                button("save-photo-note", "Save photo note")
                                    .rounded_md()
                                    .px_3()
                                    .bg(rgb(INK))
                                    .when(!ready, |s| {
                                        s.opacity(0.45).cursor_default().tab_stop(false)
                                    })
                                    .child(label("Save note", 14., WHITE))
                                    .when(ready, |s| {
                                        s.hover(|s| s.bg(rgb(0x36363d))).on_click(cx.listener(
                                            move |this, _, win, cx| {
                                                win.dismiss_virtual_keyboard();
                                                win.focus(&this.focus.photo, cx);
                                                this.add_source(
                                                    api::Upload {
                                                        transcript: None,
                                                        name: format!(
                                                            "photo-note-{}.txt",
                                                            api::timestamp()
                                                        ),
                                                        bytes: text.as_bytes().to_vec(),
                                                        photo: id.clone(),
                                                    },
                                                    cx,
                                                );
                                            },
                                        ))
                                    }),
                            ),
                    ),
            );
        } else {
            let action = |id, name| {
                button(id, name)
                    .rounded_md()
                    .px_2()
                    .gap_2()
                    .hover(|s| s.bg(rgb(TINT)))
            };
            content = content.child(
                div()
                    .flex()
                    .items_center()
                    .gap_2()
                    .min_h(px(44.))
                    .when(enabled, |s| {
                        s.child(
                            action("add-photo-note", "Add photo note")
                                .child(label("+ Add note", 14., LINK))
                                .on_click(cx.listener(move |this, _, win, cx| {
                                    let input = cx.new(|cx| {
                                        FieldInput::new(
                                            "Photo note",
                                            "What should we know about this photo?",
                                            String::new(),
                                            cx,
                                        )
                                        .with_rows(3)
                                    });
                                    cx.observe(&input, |_, _, cx| cx.notify()).detach();
                                    win.focus(&input.focus_handle(cx), cx);
                                    this.gallery.notes.insert(file.clone(), input);
                                    let handle = if this.nav.wide {
                                        &this.gallery.scroll
                                    } else {
                                        &this.nav.scroll[Pane::Photos as usize]
                                    };
                                    let anchor = ScrollAnchor::for_handle(handle.clone());
                                    this.gallery.note_anchor = Some(anchor.clone());
                                    crate::find::scroll_to_anchor(anchor, win);
                                    cx.notify();
                                })),
                        )
                    })
                    .when(self.connection.saving, |s| {
                        s.child(label("Saving…", 14., MUTED))
                    }),
            );
        }
        for source in self
            .visit
            .documents
            .iter()
            .filter(|d| d.photo_filename.as_ref() == Some(&photo.file))
        {
            let voice = source.kind == "AUDIO_VOICE_NOTE";
            content = content.child(
                div()
                    .flex()
                    .flex_col()
                    .gap_1()
                    .py_2()
                    .child(label(
                        if voice { "Voice note" } else { "Photo note" },
                        13.,
                        MUTED,
                    ))
                    .child(
                        label(
                            source
                                .text
                                .clone()
                                .unwrap_or_else(|| self.recording_status().into()),
                            15.,
                            INK,
                        )
                        .line_height(px(21.)),
                    ),
            );
        }
        let related = self
            .visit
            .items
            .iter()
            .enumerate()
            .filter(|(_, item)| self.visit.cited_by(photo, item))
            .collect::<Vec<_>>();
        let heading = |title| {
            label(title, 15., INK)
                .font_weight(FontWeight::SEMIBOLD)
                .pt_3()
                .pb_1()
        };
        if !related.is_empty() {
            content = content.child(heading("Checklist answers"));
        }
        for (index, item) in related {
            let title = checklist_fields::detail_title(item).to_owned();
            let value = match item.status {
                Status::Filled if !item.values.is_empty() => checklist::answer(item),
                Status::Conflict => "Resolve conflict".into(),
                _ => "Check on site".into(),
            };
            content = content.child(
                button(("photo-answer", index), format!("{title}, {value}"))
                    .w_full()
                    .gap_2()
                    .py_1()
                    .rounded_md()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(
                        label(title, 14., INK)
                            .flex_1()
                            .min_w_0()
                            .line_height(px(19.)),
                    )
                    .child(
                        label(value, 14., LINK)
                            .max_w(gpui::relative(0.52))
                            .min_w_0()
                            .line_height(px(19.))
                            .text_align(gpui::TextAlign::Right),
                    )
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        14.,
                        MUTED,
                    ))
                    .on_click(
                        cx.listener(move |this, _, win, cx| this.go_to_field(index, win, cx)),
                    ),
            );
        }
        let mut first = true;
        if let Some(readings) = photo
            .observation
            .as_ref()
            .and_then(|o| o.ocr_readings.as_ref())
        {
            for reading in readings
                .iter()
                .filter(|r| r.legible && !r.value.trim().is_empty())
            {
                if first {
                    content = content.child(heading("Read from photo"));
                    first = false;
                }
                let value = if reading.confidence < 0.8 {
                    format!("{} · Verify", reading.value)
                } else {
                    reading.value.clone()
                };
                content = content.child(
                    div()
                        .flex()
                        .items_center()
                        .gap_3()
                        .py_2()
                        .border_b_1()
                        .border_color(rgb(LINE))
                        .child(
                            label(reading.field.replace('_', " "), 14., MUTED)
                                .flex_1()
                                .min_w_0(),
                        )
                        .child(
                            label(value, 15., INK)
                                .max_w(gpui::relative(0.56))
                                .min_w_0()
                                .text_align(gpui::TextAlign::Right),
                        ),
                );
            }
        }
        if !photo.hazards().is_empty() {
            content = content
                .child(heading("Site risks"))
                .children(photo.hazards().iter().map(|text| {
                    label(text.clone(), 14., CAUTION)
                        .line_height(px(20.))
                        .py_1()
                }));
        }
        content
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::visit::{Observation, Quality};

    #[test]
    fn upload_checks_are_available_before_analysis_and_duplicates_stay_visible() {
        let mut visit = Visit::load(0);
        let photo = &mut visit.photos[0];
        assert_eq!(photo.quality_warning(), None);
        photo.quality = Some(Quality {
            likely_blurry: true,
            ..Default::default()
        });
        assert!(photo.quality_warning().unwrap().contains("blur"));
        photo.quality.as_mut().unwrap().likely_dark = true;
        assert!(photo.quality_warning().unwrap().contains("light"));
        photo.quality.as_mut().unwrap().exact_duplicate = true;
        photo.observation = Some(Observation {
            pixel_stats: Some(Quality::default()),
            ..Default::default()
        });
        assert!(photo.quality_warning().unwrap().contains("Duplicate"));
    }

    #[test]
    fn a_photo_can_support_an_answer_directly_or_by_a_note_but_never_an_operator_override() {
        let mut visit = Visit::load(0);
        let mut item = visit.items.remove(0);
        let photo = &visit.photos[0];
        item.evidence = vec![Evidence::Photo {
            file: photo.key.clone(),
        }];
        assert!(visit.cited_by(photo, &item));
        assert!(!visit.cited_by(&visit.photos[1], &item));
        item.evidence = vec![Evidence::Transcript {
            file: Some("extra/note.txt".into()),
            segment: None,
            quote: "Downstairs".into(),
        }];
        assert!(!visit.cited_by(photo, &item));
        visit.documents.push(api::Source {
            filename: "extra/note.txt".into(),
            kind: "EXTRA_DOCUMENT".into(),
            text: Some("Downstairs".into()),
            transcript: None,
            photo_filename: Some(photo.file.clone()),
        });
        assert!(visit.cited_by(photo, &item));
        item.entered_at = Some("Today".into());
        assert!(!visit.cited_by(photo, &item));
    }
}
