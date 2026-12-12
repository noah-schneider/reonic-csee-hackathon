use gpui::{Context, Div, FontWeight, div, prelude::*, px, rgb};

use crate::{INK, LINE, Landing, MUTED, TINT, api, button, heading, icon, label};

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

    pub(super) fn analysing(&self) -> bool {
        matches!(self.analysis, Analysis::Syncing | Analysis::Running { .. })
    }

    pub(super) fn has_results(&self) -> bool {
        !self.analysing()
            && (self.visit.analysis_id.is_some()
                || self.visit.items.iter().any(|i| {
                    i.entered_at.is_some()
                        || matches!(
                            i.status,
                            crate::visit::Status::Conflict
                                | crate::visit::Status::Filled
                                | crate::visit::Status::NeedsHuman
                        )
                }))
    }

    pub(super) fn first_capture(&self) -> bool {
        !self.has_results()
            && !self.analysing()
            && self.visit.photos.is_empty()
            && self.visit.segments.is_empty()
            && self.visit.documents.is_empty()
            && self.media.clips.is_empty()
    }

    pub(super) fn capture_intro(&self, cx: &mut Context<Self>) -> Div {
        let ready = self.media.mode == "idle" && self.can_save();
        let action = |id: &'static str,
                      action: &'static str,
                      title: &'static str,
                      icon_data: &'static [u8],
                      primary: bool| {
            let color = if primary { crate::WHITE } else { crate::BLUE };
            button(id, title)
                .w_full()
                .justify_center()
                .gap_2()
                .rounded_lg()
                .min_h(px(48.))
                .when(primary, |s| s.bg(rgb(INK)))
                .child(icon(icon_data, 18., color))
                .child(label(title, 15., color).font_weight(FontWeight::MEDIUM))
                .when(ready, |s| {
                    s.on_click(cx.listener(move |this, _, _, cx| this.media_action(action, "", cx)))
                })
                .when(!ready, |s| s.cursor_default().tab_stop(false).opacity(0.55))
        };
        div().flex().flex_col().gap_2().py_3()
            .child(heading("capture-heading", "Start the visit", 2, 18.))
            .child(label(if self.visit.cached_only {
                "Files are saved with the visit. Live analysis is off. You can fill in the checklist manually."
            } else {
                "Add the conversation and site photos. The checklist updates as each file is analysed."
            }, 14., MUTED).line_height(px(20.)))
            .child(action("first-record", "record", "Record conversation", include_bytes!("../assets/icons/mic.svg"), true))
            .child(action("first-photos", "photos", "Add photos", include_bytes!("../assets/icons/photos.svg"), true))
            .child(action("first-import", "document", "Import file", include_bytes!("../assets/icons/upload.svg"), false))
            .when(self.visit.template_name.is_none(), |s| {
                s.child(label("Full checklist", 15., INK).font_weight(FontWeight::SEMIBOLD).pt_2())
            })
    }

    pub(super) fn analysis_banner(&self, always: bool) -> Option<Div> {
        if self.first_capture()
            || (!always
                && !self.analysing()
                && matches!(self.analysis, Analysis::Idle)
                && self.has_results())
        {
            return None;
        }
        let count = self.visit.photos.len();
        let mut received = vec![];
        if count > 0 {
            received.push(format!(
                "{count} photo{}",
                if count == 1 { "" } else { "s" }
            ));
        }
        if !self.visit.segments.is_empty() {
            received.push("1 conversation".to_string());
        }
        let files = self.visit.documents.len();
        if files > 0 {
            received.push(format!("{files} file{}", if files == 1 { "" } else { "s" }));
        }
        let title = if received.is_empty() {
            "Visit materials".into()
        } else {
            format!("{} received", received.join(" · "))
        };
        let last = self
            .visit
            .analysed_at
            .as_ref()
            .map(|time| format!("Last analysis · {time}"));
        let detail = match &self.analysis {
            Analysis::Running { .. } | Analysis::Syncing if self.visit.cached_only => {
                "Saved. Checking for previous analysis…".into()
            }
            Analysis::Running { percent, .. } if *percent > 0 => {
                format!("Analysing · {percent}% · You can keep adding files.")
            }
            Analysis::Running { .. } | Analysis::Syncing => {
                "Updating the checklist. You can keep adding files.".into()
            }
            Analysis::Failed if self.visit.cached_only => {
                "Saved. Live analysis is off. Review the checklist manually.".into()
            }
            Analysis::Failed => {
                "Analysis failed. Files and answers are saved. Review the checklist manually."
                    .into()
            }
            Analysis::Idle => last.clone().unwrap_or_else(|| {
                if self.has_results() {
                    "Checklist ready for review.".into()
                } else {
                    "No analysis yet. You can complete fields manually.".into()
                }
            }),
        };
        let color = if !self.visit.cached_only && matches!(self.analysis, Analysis::Failed) {
            0x9b390b
        } else {
            MUTED
        };
        Some(
            div()
                .flex()
                .flex_col()
                .gap_1()
                .my_2()
                .p_3()
                .rounded_lg()
                .bg(rgb(TINT))
                .child(
                    label(title, 14., INK)
                        .line_height(px(19.))
                        .font_weight(FontWeight::SEMIBOLD),
                )
                .child(label(detail, 14., color).line_height(px(19.)))
                .when_some(
                    last.filter(|_| !matches!(self.analysis, Analysis::Idle)),
                    |s, last| s.child(label(last, 13., MUTED)),
                ),
        )
    }

    pub(super) fn update_status(&self) -> Option<String> {
        if self.connection.reconnecting {
            return Some("Reconnecting…".into());
        }
        if self.connection.transfer.is_some() {
            return None;
        }
        if self.connection.saving {
            return Some("Saving…".into());
        }
        match self.analysis {
            Analysis::Idle => None,
            Analysis::Syncing | Analysis::Running { percent: 0, .. } => Some("Updating…".into()),
            Analysis::Running { percent, .. } => Some(format!("Updating {percent}%")),
            Analysis::Failed if self.visit.cached_only => None,
            Analysis::Failed => Some("Analysis failed".into()),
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
            .filter(|n| priority(&n.level, &n.text) && self.visit.flag_targets(&n.text).is_empty())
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

    /// One target per unresolved decision. Source notes stay accessible in
    /// Visit and in the evidence dialog even after an operator confirms a value.
    pub(super) fn priority_link(&self, cx: &mut Context<Self>) -> Option<Div> {
        let flags = self.priority_flags();
        let show_flags = self.nav.pane != crate::Pane::Visit && !flags.is_empty();
        let mut list = div().flex().flex_col().gap_1().pt_2();
        let mut visible = show_flags;
        if show_flags {
            let title = if flags.iter().any(|(t, _)| mentions_asbestos(t)) {
                "Asbestos · Review notes"
            } else {
                "Review priority notes"
            };
            list = list.child(
                button("priority-notes", title)
                    .w_full()
                    .rounded_md()
                    .px_2()
                    .gap_2()
                    .bg(rgb(0xfff3e5))
                    .child(icon(
                        include_bytes!("../assets/icons/alert.svg"),
                        16.,
                        0x85420a,
                    ))
                    .child(label(title, 14., 0x85420a).flex_1().min_w_0())
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        15.,
                        0x85420a,
                    ))
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.follow_up.open = false;
                        this.nav.scroll[crate::Pane::Visit as usize].set_offset(Default::default());
                        this.set_pane(crate::Pane::Visit, cx);
                    })),
            );
        }
        let mut decisions = self.visit.decisions();
        if self.nav.pane == crate::Pane::Visit {
            decisions.extend(self.visit.priority_checks());
        }
        if decisions.len() > 1 {
            list =
                list.child(label(format!("{} checks on site", decisions.len()), 14., MUTED).py_1());
        }
        for index in decisions {
            visible = true;
            let item = &self.visit.items[index];
            let title = match &item.reminder {
                Some(r) => format!("{} · {}", item.decision_name(), r.label()),
                None => item.decision_name(),
            };
            list = list.child(
                button(("decision", index), title.clone())
                    .w_full()
                    .py_2()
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
                    .child(
                        label(title, 15., 0x85420a)
                            .line_height(px(20.))
                            .flex_1()
                            .min_w_0()
                            .font_weight(FontWeight::SEMIBOLD),
                    )
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        15.,
                        0x85420a,
                    ))
                    .on_click(
                        cx.listener(move |this, _, win, cx| this.start_review(index, win, cx)),
                    ),
            );
        }
        for (index, item) in self.visit.items.iter().enumerate() {
            if !item.checked() || !item.was_conflict() {
                continue;
            }
            visible = true;
            let title = format!(
                "{} · Checked on site",
                crate::checklist_fields::detail_title(item)
            );
            let handoff = self.visit.handoff(index);
            list = list.child(
                button(("checked", index), title.clone())
                    .w_full()
                    .px_2()
                    .py_2()
                    .rounded_md()
                    .gap_2()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(icon(
                        include_bytes!("../assets/icons/check.svg"),
                        16.,
                        0x166a30,
                    ))
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .flex_1()
                            .min_w_0()
                            .gap_1()
                            .child(
                                label(title, 14., 0x166a30)
                                    .line_height(px(19.))
                                    .font_weight(FontWeight::MEDIUM),
                            )
                            .when_some(handoff, |s, note| {
                                s.child(label(note, 14., INK).line_height(px(19.)))
                            }),
                    )
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        15.,
                        MUTED,
                    ))
                    .on_click(cx.listener(move |this, event, win, cx| {
                        this.open_source(
                            index,
                            this.visit.items[index].title.clone(),
                            event,
                            win,
                            cx,
                        );
                    })),
            );
        }
        visible.then_some(list)
    }

    pub(super) fn visit_overview(&self, cx: &mut Context<Self>) -> Div {
        let appointment = self.appointment_for(&self.visit.id);
        let wide = self.nav.wide;
        let show_progress =
            self.has_results() || (wide && self.visit.items.iter().any(|i| i.missing_required > 0));
        let detail = |symbol: &'static [u8], value: Div| {
            div()
                .flex()
                .items_center()
                .gap_3()
                .when(wide, |s| s.child(icon(symbol, 17., MUTED)))
                .child(value.flex_1().min_w_0().line_height(px(22.)))
        };
        let link = |id: &'static str, name: &'static str, value: String| {
            button(id, format!("{name}, {value}"))
                .w_full()
                .min_h(px(52.))
                .gap_2()
                .hover(|s| s.bg(rgb(TINT)))
                .child(
                    label(name, 16., INK)
                        .font_weight(FontWeight::MEDIUM)
                        .flex_1(),
                )
                .child(label(value, 15., 0x2350c8))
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
            .when(wide, |s| s.px_5())
            .when(!wide, |s| s.px_4().py_2())
            .children(self.analysis_banner(true))
            .children(self.priority_link(cx))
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
                                    label("High priority", 16., 0x9b390b)
                                        .font_weight(FontWeight::SEMIBOLD),
                                ),
                        )
                        .children(priority_flags.into_iter().enumerate().map(
                            |(i, (text, file))| {
                                div()
                                    .child(
                                        self.linked_text(("priority-note", i), &text, 15., INK, cx)
                                            .line_height(px(22.)),
                                    )
                                    .when_some(file, |s, file| {
                                        s.child(
                                            button(("risk", i), "View source photo")
                                                .rounded_md()
                                                .hover(|s| s.bg(rgb(TINT)))
                                                .child(label("View photo", 14., 0x2350c8))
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
                    .when(wide, |s| s.gap_2().min_h(px(56.)))
                    .when(!wide, |s| s.justify_between().min_h(px(44.)))
                    .child(
                        heading("appointment-title", "Appointment", 2, 17.)
                            .when(wide, |s| s.flex_1()),
                    )
                    .children(self.visit_action(cx))
                    .when(self.can_save(), |s| {
                        s.child(
                            button("edit-visit", "Edit appointment")
                                .min_w(px(44.))
                                .justify_center()
                                .rounded_md()
                                .hover(|s| s.bg(rgb(TINT)))
                                .child(label("Edit", 15., 0x2350c8))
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
                    .when(wide, |s| s.gap_3().pt_2().pb_5())
                    .when(!wide, |s| s.gap_1().pb_4())
                    .child(detail(
                        include_bytes!("../assets/icons/calendar-days.svg"),
                        label(
                            format!("{} · {}", self.visit.date, appointment.time_label()),
                            16.,
                            INK,
                        ),
                    ))
                    .child(detail(
                        include_bytes!("../assets/icons/map-pin.svg"),
                        label(
                            if appointment.address.trim().is_empty() {
                                appointment.header_address()
                            } else {
                                appointment.address
                            },
                            15.,
                            if wide { INK } else { MUTED },
                        ),
                    )),
            )
            .child(
                div().border_y_1().border_color(rgb(LINE)).child(
                    link(
                        "visit-checklist",
                        "Checklist",
                        if show_progress {
                            crate::departure::progress(&self.visit.items)
                        } else {
                            "View fields".into()
                        },
                    )
                    .on_click(cx.listener(move |this, _, win, cx| {
                        if show_progress {
                            this.show_departure(win, cx);
                        } else {
                            this.show_sections(win, cx);
                        }
                    })),
                ),
            )
            .when(
                (self.questions_ready() && self.visit.has_follow_up())
                    || self.follow_up.draft.is_some(),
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
            .when(!self.nav.wide, |s| {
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
                        let text = source
                            .text
                            .as_deref()
                            .unwrap_or_else(|| self.recording_status());
                        div()
                            .id(("visit-source", index))
                            .when(open, |s| s.anchor_scroll(self.document_anchor.clone()))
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
                                    .child(label(name, 15., INK).flex_1().min_w_0().truncate())
                                    .child(label(
                                        if open {
                                            "Close"
                                        } else if source.text.is_none() {
                                            "Details"
                                        } else if source.kind == "AUDIO_VOICE_NOTE" {
                                            "Transcript"
                                        } else {
                                            "Read"
                                        },
                                        14.,
                                        0x2350c8,
                                    ))
                                    .on_click(cx.listener(move |this, _, _, cx| {
                                        this.document_anchor = None;
                                        this.open_document = (!open).then_some(index);
                                        cx.notify();
                                    })),
                            )
                            .when(open, |s| {
                                s.child(
                                    self.linked_text(("document-text", index), text, 15., INK, cx)
                                        .line_height(px(22.))
                                        .pb_3(),
                                )
                                .when_some(
                                    source.photo_filename.clone(),
                                    |s, file| {
                                        s.child(
                                            button(("related-photo", index), "View photo")
                                                .rounded_md()
                                                .hover(|s| s.bg(rgb(TINT)))
                                                .child(label("View photo", 14., 0x2350c8))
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
                        .child(heading("visit-notes", "Visit notes", 2, 17.))
                        .children(regular.iter().enumerate().map(|(i, n)| {
                            self.linked_text(("visit-note", i), &n.text, 15., INK, cx)
                                .line_height(px(22.))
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
