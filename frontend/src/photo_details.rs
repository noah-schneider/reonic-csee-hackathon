use crate::{
    INK, LINE, Landing, MUTED, Pane, TINT, WHITE, api, button, checklist, checklist_fields,
    field_input::FieldInput,
    icon, label,
    visit::{AnswerControl, Evidence, Item, Photo, Status, Visit},
};
use gpui::{Context, Div, Focusable, FontWeight, ScrollAnchor, div, prelude::*, px, rgb};

impl Photo {
    pub(super) fn hazards(&self) -> &[String] {
        self.observation
            .as_ref()
            .and_then(|o| o.hazards.as_deref())
            .unwrap_or_default()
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
        content = content
            .children(self.photo_check(photo, cx))
            .child(self.photo_marks(photo, cx));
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
                    .children(self.mark_action(photo, enabled, cx))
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
                                .child(label("+ Add note", 14., crate::ACTION))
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
                    .children(self.mark_action(photo, enabled, cx))
                    .when(self.connection.saving, |s| {
                        s.child(label("Saving…", 14., MUTED))
                    }),
            );
        }

        for (i, source) in self
            .visit
            .documents
            .iter()
            .filter(|d| d.photo_filename.as_ref() == Some(&photo.file))
            .enumerate()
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
                        self.linked_text(
                            ("photo-note", i),
                            source
                                .text
                                .as_deref()
                                .unwrap_or_else(|| self.recording_status()),
                            15.,
                            INK,
                            cx,
                        )
                        .line_height(px(21.)),
                    ),
            );
        }
        let heading = |title| {
            label(title, 15., INK)
                .font_weight(FontWeight::SEMIBOLD)
                .pt_3()
                .pb_1()
        };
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
        content
            .child(self.photo_fields_for_image(photo, cx))
            .child(self.photo_risks(&[photo], cx))
    }

    pub(super) fn review_photo_context(&self, index: usize, cx: &mut Context<Self>) -> Div {
        let item = &self.visit.items[index];
        let files = checklist::photo_sources(item);
        let photos = self
            .visit
            .photos
            .iter()
            .filter(|photo| {
                files.contains(&photo.key.as_str())
                    || item
                        .photos
                        .iter()
                        .any(|(_, names)| names.contains(&photo.key))
                    || self
                        .visit
                        .photo_detail(photo, item)
                        .is_some_and(|d| !d.dismissed())
            })
            .collect::<Vec<_>>();
        self.photo_risks(&photos, cx)
    }

    // One row per field, including when a photograph is both a citation and
    // the source of a suggested detail. The checklist determines row order.
    fn photo_fields_for_image(&self, photo: &Photo, cx: &mut Context<Self>) -> Div {
        let mut content = div().flex().flex_col();
        let show = self.gallery.dismissed_details;
        let mut dismissed = 0;
        let mut first = true;
        for (index, item) in self.visit.items.iter().enumerate() {
            if item.title == "Photo quality check" {
                continue;
            }
            if self.nav.pane == Pane::Checklist
                && self
                    .checklist_state
                    .review
                    .as_ref()
                    .is_some_and(|r| r.index == index)
            {
                continue;
            }
            let detail = self.visit.photo_detail(photo, item);
            if detail.is_some_and(|d| d.dismissed()) {
                dismissed += 1;
            }
            let detail = detail.filter(|d| !d.dismissed() || show);
            if detail.is_none() && !self.visit.cited_by(photo, item) {
                continue;
            }
            if first {
                content = content.child(
                    label("Checklist", 15., INK)
                        .font_weight(FontWeight::SEMIBOLD)
                        .pt_3()
                        .pb_1(),
                );
                first = false;
            }
            let title = checklist_fields::detail_title(item).to_owned();
            let action = if crate::review::needs_review(item) {
                self.visit.review_label(item).unwrap_or("Review").to_owned()
            } else if item.status == Status::Filled {
                checklist::answer(item)
            } else if detail.is_some() {
                "Review".into()
            } else {
                "Add answer".into()
            };
            let summary = detail.map(|d| d.summary());
            let photo_id = photo.id.clone();
            content = content.child(
                button(
                    ("photo-answer", index),
                    format!(
                        "{title}, {action}. {}",
                        summary.as_deref().unwrap_or_default()
                    ),
                )
                .w_full()
                .gap_2()
                .py_2()
                .rounded_md()
                .hover(|s| s.bg(rgb(crate::NEUTRAL)))
                .child(
                    div()
                        .flex()
                        .flex_col()
                        .flex_1()
                        .min_w_0()
                        .gap_1()
                        .child(
                            label(
                                title,
                                14.,
                                if item.status == Status::Filled {
                                    MUTED
                                } else {
                                    INK
                                },
                            )
                            .line_height(px(19.)),
                        )
                        .when_some(summary, |s, text| {
                            s.child(label(text, 13., MUTED).line_height(px(18.)))
                        }),
                )
                .child(
                    label(action, 14., item.field_color())
                        .max_w(gpui::relative(0.48))
                        .min_w_0()
                        .line_height(px(19.))
                        .text_align(gpui::TextAlign::Right),
                )
                .child(icon(
                    include_bytes!("../assets/icons/chevron-right.svg"),
                    14.,
                    MUTED,
                ))
                .on_click(cx.listener(move |this, event, win, cx| {
                    this.open_field(index, Some(photo_id.clone()), event, win, cx);
                })),
            );
        }
        if dismissed > 0 {
            let action = if show {
                "Hide dismissed"
            } else {
                "Show dismissed"
            };
            content = content.child(
                button("review-dismissed", action)
                    .aria_expanded(show)
                    .child(label(format!("{action} ({dismissed})"), 14., crate::ACTION))
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.gallery.dismissed_details = !this.gallery.dismissed_details;
                        cx.notify();
                    })),
            );
        }
        content
    }

    fn photo_risks(&self, photos: &[&Photo], cx: &mut Context<Self>) -> Div {
        let mut content = div().flex().flex_col();
        let mut hazards = Vec::new();
        for photo in photos {
            for text in photo.hazards() {
                if !hazards.contains(&text) {
                    hazards.push(text)
                }
            }
        }
        if !hazards.is_empty() {
            content = content
                .child(
                    label("Site risks", 15., INK)
                        .font_weight(FontWeight::SEMIBOLD)
                        .pt_3()
                        .pb_1(),
                )
                .children(hazards.into_iter().enumerate().map(|(i, text)| {
                    self.linked_text(("photo-hazard", i), text, 14., crate::ATTENTION, cx)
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
