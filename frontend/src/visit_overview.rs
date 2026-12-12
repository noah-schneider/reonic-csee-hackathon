use gpui::{Context, Div, FontWeight, div, prelude::*, px, rgb};

use crate::{INK, LINE, Landing, MUTED, TINT, api, button, heading, icon, text_style};

#[derive(Default)]
pub(super) enum Analysis {
    #[default]
    Idle,
    Running {
        percent: u8,
        _task: gpui::Task<()>,
    },
    Syncing,
    Failed,
}

impl Landing {
    // Uploads enqueue their own work on the server. Watching a visit only reads
    // status, including after a lost response or a run superseded by newer input.
    pub(super) fn resume_analysis(&mut self, cx: &mut Context<Self>) {
        let Some(mut run) = self.visit.run.take() else {
            self.analysis = Analysis::Idle;
            return;
        };
        if !run.active() {
            self.analysis = if run.status == "FAILED" {
                Analysis::Failed
            } else {
                Analysis::Idle
            };
            return;
        }
        let id = self.visit.id.clone();
        let percent = run.progress_percent;
        let task = cx.spawn(async move |entity, cx| {
            loop {
                cx.background_executor()
                    .timer(std::time::Duration::from_secs(2))
                    .await;
                let Ok(next) = api::poll(&id, &run.id).await else {
                    break;
                };
                run = next;
                if !run.active() {
                    break;
                }
                if entity
                    .update(cx, |this, cx| {
                        if let Analysis::Running { percent, .. } = &mut this.analysis {
                            *percent = run.progress_percent;
                            cx.notify();
                        }
                    })
                    .is_err()
                {
                    return;
                }
            }
            let _ = entity.update(cx, |this, cx| {
                this.analysis = Analysis::Syncing;
                this.sync_visits(cx);
                cx.notify();
            });
        });
        self.analysis = Analysis::Running {
            percent,
            _task: task,
        };
    }

    pub(super) fn update_status(&self) -> Option<String> {
        if self.connection.reconnecting {
            return Some("Reconnecting…".into());
        }
        if self.connection.saving {
            return Some("Saving…".into());
        }
        match self.analysis {
            Analysis::Idle => None,
            Analysis::Syncing | Analysis::Running { percent: 0, .. } => Some("Updating…".into()),
            Analysis::Running { percent, .. } => Some(format!("Updating {percent}%")),
            Analysis::Failed => Some("Update failed".into()),
        }
    }

    pub(super) fn recording_status(&self) -> &'static str {
        if self.visit.cached_only {
            "Recording saved. Transcription needs live analysis."
        } else if matches!(self.analysis, Analysis::Syncing | Analysis::Running { .. }) {
            "Transcribing recording…"
        } else {
            "Recording saved. No transcript available."
        }
    }

    fn priority_flags(&self) -> Vec<(String, Option<String>)> {
        let mut flags: Vec<_> = self
            .visit
            .notes
            .iter()
            .filter(|n| priority(&n.level, &n.text))
            .map(|n| (n.text.clone(), None))
            .collect();
        for photo in &self.visit.photos {
            for hazard in photo.hazards().iter().filter(|h| priority("", h)) {
                if let Some((_, file)) = flags.iter_mut().find(|(t, _)| t == hazard) {
                    *file = Some(photo.key.clone());
                } else {
                    flags.push((hazard.clone(), Some(photo.key.clone())));
                }
            }
        }
        flags
    }

    pub(super) fn priority_link(&self, cx: &mut Context<Self>) -> Option<gpui::Stateful<Div>> {
        let flags = self.priority_flags();
        if flags.is_empty() {
            return None;
        }
        let asbestos = flags.iter().any(|(t, _)| mentions_asbestos(t));
        let title = if asbestos {
            "Asbestos · Review notes".to_string()
        } else {
            format!("High priority ({})", flags.len())
        };
        Some(
            button("priority-notes", title.clone())
                .w_full()
                .mt_2()
                .rounded_md()
                .px_2()
                .gap_2()
                .bg(rgb(0xfff3e5))
                .hover(|s| s.bg(rgb(0xffe6c6)))
                .child(icon(
                    include_bytes!("../assets/icons/alert.svg"),
                    16.,
                    0x85420a,
                ))
                .child(text_style::action(title, 0x85420a).flex_1().min_w_0())
                .child(icon(
                    include_bytes!("../assets/icons/chevron-right.svg"),
                    15.,
                    0x85420a,
                ))
                .on_click(cx.listener(|this, _, _, cx| {
                    this.follow_up.open = false;
                    this.handover.open = false;
                    this.pane_scroll[crate::Pane::Visit as usize].set_offset(Default::default());
                    this.set_pane(crate::Pane::Visit, cx);
                })),
        )
    }

    pub(super) fn visit_overview(&self, cx: &mut Context<Self>) -> Div {
        let appointment = self.appointment_for(&self.visit.id);
        let open = self
            .visit
            .items
            .iter()
            .filter(|item| crate::checklist::is_open(item.status))
            .count();
        let link = |id: &'static str, name: &'static str, value: String| {
            button(id, format!("{name}, {value}"))
                .w_full()
                .min_h(px(52.))
                .gap_2()
                .hover(|s| s.bg(rgb(TINT)))
                .child(
                    text_style::body(name, INK)
                        .font_weight(FontWeight::MEDIUM)
                        .flex_1(),
                )
                .child(text_style::body(value, text_style::LINK))
                .child(icon(
                    include_bytes!("../assets/icons/chevron-right.svg"),
                    16.,
                    MUTED,
                ))
        };
        let photos = self.visit.photos.len();
        let priority_flags = self.priority_flags();
        let regular: Vec<_> = self
            .visit
            .notes
            .iter()
            .filter(|n| !priority(&n.level, &n.text))
            .collect();
        div()
            .flex()
            .flex_col()
            .px_4()
            .py_2()
            .when(!priority_flags.is_empty(), |s| {
                s.child(
                    div()
                        .flex()
                        .flex_col()
                        .gap_2()
                        .py_3()
                        .border_b_1()
                        .border_color(rgb(LINE))
                        .child(
                            div()
                                .flex()
                                .items_center()
                                .gap_2()
                                .child(icon(
                                    include_bytes!("../assets/icons/alert.svg"),
                                    17.,
                                    0x9b390b,
                                ))
                                .child(
                                    text_style::section("High priority").text_color(rgb(0x9b390b)),
                                ),
                        )
                        .children(priority_flags.into_iter().enumerate().map(
                            |(i, (text, file))| {
                                div()
                                    .child(self.linked_text(
                                        ("priority-text", i),
                                        text,
                                        text_style::BODY,
                                        INK,
                                        None,
                                        cx,
                                    ))
                                    .when_some(file, |s, file| {
                                        s.child(
                                            button(("risk", i), "View source photo")
                                                .rounded_md()
                                                .hover(|s| s.bg(rgb(TINT)))
                                                .child(text_style::action("View photo", text_style::LINK))
                                                .on_click(cx.listener(move |this, _, win, cx| {
                                                    this.open_photo_file(&file, win, cx)
                                                })),
                                        )
                                    })
                            },
                        )),
                )
            })
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .min_h(px(44.))
                    .child(heading("visit-title", "Appointment", 2, text_style::TITLE))
                    .when(self.can_save(), |s| {
                        s.child(
                            button("edit-visit", "Edit appointment")
                                .min_w(px(44.))
                                .justify_center()
                                .rounded_md()
                                .hover(|s| s.bg(rgb(TINT)))
                                .child(text_style::action("Edit", text_style::LINK))
                                .on_click(
                                    cx.listener(|this, _, win, cx| this.edit_appointment(win, cx)),
                                ),
                        )
                    }),
            )
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap_1()
                    .pb_4()
                    .child(text_style::body(
                        format!("{} · {}", self.visit.date, appointment.time_label()),
                        INK,
                    ))
                    .child(text_style::body(
                        if appointment.address.trim().is_empty() {
                            appointment.header_address()
                        } else {
                            appointment.address
                        },
                        MUTED,
                    )),
            )
            .child(
                div().border_y_1().border_color(rgb(LINE)).child(
                    link(
                        "visit-checklist",
                        "Checklist",
                        if open == 0 {
                            "Complete".into()
                        } else {
                            format!("{open} open")
                        },
                    )
                    .on_click(cx.listener(|this, _, win, cx| {
                        this.show_open_fields(win, cx);
                    })),
                ),
            )
            .when(matches!(self.analysis, Analysis::Failed), |s| {
                let reason = if self.visit.cached_only {
                    "Files saved. This server needs live analysis to update the checklist from new material."
                } else {
                    "Files saved. The checklist could not be updated. Your answers are unchanged."
                };
                s.child(text_style::body(reason, 0x9b390b).py_2())
            })
            .when(
                self.visit.has_follow_up() || self.follow_up.visible(&self.visit),
                |s| {
                    s.child(
                        div().border_b_1().border_color(rgb(LINE)).child(
                            link(
                                "follow-up",
                                "WhatsApp follow-up",
                                self.follow_up.action().into(),
                            )
                            .on_click(cx.listener(|this, _, win, cx| this.open_follow_up(win, cx))),
                        ),
                    )
                },
            )
            .child(
                div().border_b_1().border_color(rgb(LINE)).child(
                    link("handover", "Planner handover", self.handover.action().into())
                        .on_click(cx.listener(|this, _, win, cx| this.open_handover(win, cx))),
                ),
            )
            .when(!self.wide, |s| {
                s.child(
                    div()
                        .flex()
                        .flex_col()
                        .pb_2()
                        .border_b_1()
                        .border_color(rgb(LINE))
                        .child(
                            link(
                                "visit-gallery",
                                "Site photos",
                                format!("View all ({photos})"),
                            )
                            .on_click(cx.listener(|this, _, win, cx| this.open_gallery(win, cx))),
                        )
                        .child(self.photo_strip(true, 4., false, cx)),
                )
            })
            .child(self.floor_plan_section(cx))
            .children(
                self.visit
                    .documents
                    .iter()
                    .enumerate()
                    .map(|(index, source)| {
                        let file = &source.filename;
                        let name = if let Some(photo) = &source.photo_filename {
                            let photo = self.visit.photo_label(photo);
                            format!(
                                "{} · {photo}",
                                if source.kind == "AUDIO_VOICE_NOTE" {
                                    "Voice note"
                                } else {
                                    "Photo note"
                                }
                            )
                        } else if source.kind == "AUDIO_VOICE_NOTE"
                            && file
                                .strip_prefix("extra/")
                                .is_some_and(crate::visit::device_filename)
                        {
                            let number = self.visit.documents[..=index]
                                .iter()
                                .filter(|d| d.kind == "AUDIO_VOICE_NOTE")
                                .count();
                            format!("Voice note {number}")
                        } else {
                            file.strip_prefix("extra/")
                                .unwrap_or(file)
                                .replace('_', " ")
                        };
                        let open = self.open_document == Some(index);
                        let text = source.text.as_deref().unwrap_or_else(|| self.recording_status());
                        div()
                            .flex()
                            .flex_col()
                            .border_b_1()
                            .border_color(rgb(LINE))
                            .child(
                                button(("document", index), name.clone())
                                    .aria_expanded(open)
                                    .w_full()
                                    .min_h(px(48.))
                                    .gap_2()
                                    .rounded_md()
                                    .hover(|s| s.bg(rgb(TINT)))
                                    .child(text_style::body(name, INK).flex_1().min_w_0().truncate())
                                    .child(text_style::action(
                                        if open {
                                            "Close"
                                        } else if source.text.is_none() {
                                            "Details"
                                        } else {
                                            "Read"
                                        },
                                        text_style::LINK,
                                    ))
                                    .on_click(cx.listener(move |this, _, _, cx| {
                                        this.open_document = (!open).then_some(index);
                                        cx.notify();
                                    })),
                            )
                            .when(open, |s| {
                                s.child(div().pb_3().child(self.linked_text(
                                    ("document-text", index),
                                    text.to_owned(),
                                    text_style::BODY,
                                    INK,
                                    None,
                                    cx,
                                )))
                                .when_some(
                                    source.photo_filename.clone(),
                                    |s, file| {
                                        s.child(
                                            button(("related-photo", index), "View photo")
                                                .rounded_md()
                                                .hover(|s| s.bg(rgb(TINT)))
                                                .child(text_style::action("View photo", text_style::LINK))
                                                .on_click(cx.listener(move |this, _, win, cx| {
                                                    this.open_photo_file(&file, win, cx)
                                                })),
                                        )
                                    },
                                )
                            })
                    }),
            )
            .when(!regular.is_empty(), |s| {
                s.child(
                    div()
                        .flex()
                        .flex_col()
                        .gap_3()
                        .py_4()
                        .child(heading("visit-notes", "Visit notes", 2, text_style::TITLE))
                        .children(regular.iter().enumerate().map(|(i, n)| {
                            self.linked_text(
                                ("visit-note", i),
                                n.text.clone(),
                                text_style::BODY,
                                INK,
                                None,
                                cx,
                            )
                        })),
                )
            })
    }
}

fn mentions_asbestos(text: &str) -> bool {
    let t = text.to_lowercase();
    t.contains("asbest")
}

fn priority(level: &str, text: &str) -> bool {
    level.eq_ignore_ascii_case("high") || mentions_asbestos(text)
}
