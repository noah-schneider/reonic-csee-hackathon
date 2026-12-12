use crate::{
    INK, LINE, Landing, MUTED, Pane, TINT, WHITE, api, button, checklist, checklist_fields,
    field_input::FieldInput,
    icon, text_style,
    visit::{AnswerControl, Evidence, Item, Photo, Status, Visit},
};
use gpui::{Context, Div, Focusable, ScrollAnchor, div, prelude::*, px, rgb};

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

    /// Upload feedback uses the same calm check as the gallery.
    pub(super) fn quality_warning(&self) -> Option<crate::photo_checks::PhotoCheck> {
        self.check("")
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
        let index = self.photo;
        let open = self.photo_checks_open;
        let findings = photo.defects().to_vec();
        if let Some(line) = self.photo_check_line(index, cx) {
            content = content.child(line);
            if findings.len() > 1 {
                content = content
                    .child(
                        button("photo-quality", "All photo findings")
                            .aria_expanded(open)
                            .self_start()
                            .min_h(px(32.))
                            .px_1()
                            .gap_1()
                            .rounded_md()
                            .hover(|s| s.bg(rgb(TINT)))
                            .child(text_style::meta(format!(
                                "All findings ({})",
                                findings.len()
                            )))
                            .child(icon(
                                if open {
                                    include_bytes!("../assets/icons/chevron-up.svg")
                                } else {
                                    include_bytes!("../assets/icons/chevron-down.svg")
                                },
                                13.,
                                MUTED,
                            ))
                            .on_click(cx.listener(move |this, _, _, cx| {
                                this.photo_checks_open = !open;
                                cx.notify();
                            })),
                    )
                    .when(open, |s| {
                        s.children(
                            findings
                                .into_iter()
                                .map(|d| text_style::meta(d).pl_1().pb_1()),
                        )
                    });
            }
        }
        if let Some(other) = photo.repeats()
            && let Some(position) = self
                .visit
                .photos
                .iter()
                .position(|p| p.key == other || p.file == other)
        {
            let name = self.visit.photo_label(&self.visit.photos[position].file);
            content = content.child(
                button("similar-photo", format!("Same view as {name}"))
                    .self_start()
                    .min_h(px(36.))
                    .px_1()
                    .rounded_md()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(text_style::meta(format!("Same view as {name}")))
                    .on_click(cx.listener(move |this, _, _, cx| this.select_photo(position, cx))),
            );
        }
        let file = photo.file.clone();
        let id = photo.id.clone();
        let enabled = self.can_save() && self.media.mode == "idle";
        let note = self.photo_notes.get(&photo.file);
        if let Some(input) = note {
            let text = input.read(cx).text().trim().to_owned();
            let ready = enabled && !text.is_empty();
            content = content.child(
                div()
                    .id("edit-note")
                    .anchor_scroll(self.note_anchor.clone())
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
                                    .child(text_style::action("Cancel", MUTED))
                                    .on_click(cx.listener(move |this, _, win, cx| {
                                        this.photo_notes.remove(&file);
                                        win.dismiss_virtual_keyboard();
                                        win.focus(&this.photo_focus, cx);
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
                                    .child(text_style::action("Save note", WHITE))
                                    .when(ready, |s| {
                                        s.hover(|s| s.bg(rgb(0x36363d))).on_click(cx.listener(
                                            move |this, _, win, cx| {
                                                win.dismiss_virtual_keyboard();
                                                win.focus(&this.photo_focus, cx);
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
                                .child(text_style::action("+ Add note", LINK))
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
                                    this.photo_notes.insert(file.clone(), input);
                                    let handle = if this.wide {
                                        &this.gallery_scroll
                                    } else {
                                        &this.pane_scroll[Pane::Photos as usize]
                                    };
                                    let anchor = ScrollAnchor::for_handle(handle.clone());
                                    this.note_anchor = Some(anchor.clone());
                                    crate::find::scroll_to_anchor(anchor, win);
                                    cx.notify();
                                })),
                        )
                    })
                    .when(self.connection.saving, |s| {
                        s.child(text_style::body("Saving…", MUTED))
                    }),
            );
        }
        for (n, source) in self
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
                    .child(text_style::meta(if voice {
                        "Voice note"
                    } else {
                        "Photo note"
                    }))
                    .child(
                        self.linked_text(
                            ("photo-note-text", n),
                            source
                                .text
                                .clone()
                                .unwrap_or_else(|| self.recording_status().into()),
                            text_style::BODY,
                            INK,
                            None,
                            cx,
                        ),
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
        let heading = |title| text_style::section(title).pt_3().pb_1();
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
                    .child(text_style::body(title, INK).flex_1().min_w_0())
                    .child(
                        text_style::body(value, LINK)
                            .max_w(gpui::relative(0.52))
                            .min_w_0()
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
                            text_style::body(reading.field.replace('_', " "), MUTED)
                                .flex_1()
                                .min_w_0(),
                        )
                        .child(
                            text_style::body(value, INK)
                                .max_w(gpui::relative(0.56))
                                .min_w_0()
                                .text_align(gpui::TextAlign::Right),
                        ),
                );
            }
        }
        if !photo.hazards().is_empty() {
            content = content.child(heading("Site risks")).children(
                photo
                    .hazards()
                    .iter()
                    .map(|text| text_style::body(text.clone(), CAUTION).py_1()),
            );
        }
        content
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::visit::{Observation, Quality};

    #[test]
    fn upload_checks_are_available_before_analysis() {
        let mut visit = Visit::load(0);
        let photo = &mut visit.photos[0];
        assert!(photo.quality_warning().is_none());
        photo.quality = Some(Quality {
            likely_blurry: true,
            ..Default::default()
        });
        assert!(photo.quality_warning().unwrap().problem.contains("blurred"));
        photo.observation = Some(Observation {
            usable: Some(false),
            pixel_stats: Some(Quality {
                likely_dark: true,
                ..Default::default()
            }),
            ..Default::default()
        });
        let check = photo.quality_warning().unwrap();
        assert_eq!(check.level, crate::photo_checks::Level::Retake);
        assert!(check.advice.contains("light"));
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
