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
    pub(super) fn priority_link(&self, show_fields: bool, cx: &mut Context<Self>) -> Option<Div> {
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
                        crate::ATTENTION,
                    ))
                    .child(label(title, 14., crate::ATTENTION).flex_1().min_w_0())
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        15.,
                        crate::ATTENTION,
                    ))
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.follow_up.open = false;
                        this.nav.scroll[crate::Pane::Visit as usize].set_offset(Default::default());
                        this.set_pane(crate::Pane::Visit, cx);
                    })),
            );
        }
        if !show_fields {
            return visible.then_some(list);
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
            list = list.child(self.review_row(index, item, cx));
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
                    .hover(|s| s.bg(rgb(crate::NEUTRAL)))
                    .child(icon(
                        include_bytes!("../assets/icons/check.svg"),
                        16.,
                        MUTED,
                    ))
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .flex_1()
                            .min_w_0()
                            .gap_1()
                            .child(label(title, 14., MUTED).line_height(px(19.)))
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
                        this.go_to_field(index, event, win, cx);
                    })),
            );
        }
        visible.then_some(list)
    }

    pub(super) fn visit_overview(&self, cx: &mut Context<Self>) -> Div {
        let wide = self.nav.wide;
        let link = |id: &'static str, name: &'static str, value: String, color: u32| {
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
                .child(label(value, 15., color))
                .child(icon(
                    include_bytes!("../assets/icons/chevron-right.svg"),
                    16.,
                    MUTED,
                ))
        };
        let photos = self.visit.photos.len();
        let add_first_photo = photos == 0
            && crate::media::SUPPORTED
            && self.media.mode == "idle"
            && !self.talk.open
            && !self.failed()
            && self.can_save();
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
            .children(self.priority_link(true, cx))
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
                                                .child(label("View photo", 14., crate::ACTION))
                                                .on_click(cx.listener(move |this, _, win, cx| {
                                                    this.open_photo_file(&file, win, cx)
                                                })),
                                        )
                                    })
                            },
                        )),
                )
            })
            .when_some(self.visit_action(cx), |s, action| {
                s.child(
                    div()
                        .flex()
                        .justify_end()
                        .border_b_1()
                        .border_color(rgb(LINE))
                        .child(action),
                )
            })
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
                                crate::ACTION,
                            )
                            .on_click(cx.listener(|this, _, win, cx| this.open_follow_up(win, cx))),
                        ),
                    )
                },
            )
            .when(photos > 0 || add_first_photo, |s| {
                s.child(
                    div()
                        .flex()
                        .flex_col()
                        .border_b_1()
                        .border_color(rgb(LINE))
                        .child(
                            link(
                                "visit-gallery",
                                "Site photos",
                                if add_first_photo {
                                    "Add photos".into()
                                } else {
                                    format!("View all ({photos})")
                                },
                                crate::ACTION,
                            )
                            .on_click(cx.listener(
                                move |this, _, win, cx| {
                                    if add_first_photo {
                                        this.media_action("photos", "", cx);
                                    } else if this.nav.wide {
                                        // The full-size photo stays alongside the named list.
                                        win.focus(&this.focus.root, cx);
                                        this.set_pane(crate::Pane::Photos, cx);
                                    } else {
                                        this.open_gallery(win, cx);
                                    }
                                },
                            )),
                        )
                        .when(!wide && photos > 0, |s| {
                            s.pb_2().child(self.photo_strip(true, 4., false, cx))
                        }),
                )
            })
            .children(self.visit_files(cx))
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
    fn visit_files(&self, cx: &mut Context<Self>) -> Option<Div> {
        let has_conversation = self.media.mode == "recording"
            || !self.visit.segments.is_empty()
            || !self.media.clips.is_empty();
        if !has_conversation && self.visit.documents.is_empty() {
            return None;
        }
        let (conversation, conversation_color) = if self.media.mode == "recording" {
            ("Recording…".into(), MUTED)
        } else if !self.visit.segments.is_empty() {
            ("View summary".into(), crate::ACTION)
        } else if !self.media.clips.is_empty() {
            (
                crate::checklist::plural(self.media.clips.len(), "voice note", "voice notes"),
                crate::ACTION,
            )
        } else {
            ("No summary yet".into(), MUTED)
        };
        let expanded = self.nav.visit_files_expanded || self.open_document.is_some();
        let panel = div()
            .flex()
            .flex_col()
            .border_b_1()
            .border_color(rgb(LINE))
            .child(
                button("visit-files", "Conversation & files")
                    .aria_expanded(expanded)
                    .w_full()
                    .min_h(px(52.))
                    .gap_2()
                    .rounded_md()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(
                        label("Conversation & files", 16., INK)
                            .font_weight(FontWeight::MEDIUM)
                            .flex_1(),
                    )
                    .child(icon(
                        if expanded {
                            include_bytes!("../assets/icons/chevron-up.svg")
                        } else {
                            include_bytes!("../assets/icons/chevron-down.svg")
                        },
                        16.,
                        MUTED,
                    ))
                    .on_click(cx.listener(move |this, _, _, cx| {
                        this.nav.visit_files_expanded = !expanded;
                        if expanded {
                            this.open_document = None;
                            this.document_anchor = None;
                        }
                        cx.notify();
                    })),
            );
        if !expanded {
            return Some(panel);
        }
        let panel = panel.when(has_conversation, |s| {
            s.child(
                div().border_t_1().border_color(rgb(LINE)).child(
                    button("visit-conversation", "Open conversation summary")
                        .w_full()
                        .gap_2()
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(label("Conversation", 15., INK).flex_1().min_w_0())
                        .child(label(conversation, 14., conversation_color))
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-right.svg"),
                            16.,
                            MUTED,
                        ))
                        .on_click(cx.listener(|this, _, win, cx| this.open_conversation(win, cx))),
                ),
            )
        });
        Some(
            panel.children(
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
                            .border_t_1()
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
                                        crate::ACTION,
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
                                                .child(label("View photo", 14., crate::ACTION))
                                                .on_click(cx.listener(move |this, _, win, cx| {
                                                    this.open_photo_file(&file, win, cx)
                                                })),
                                        )
                                    },
                                )
                            })
                    }),
            ),
        )
    }
}

fn mentions_asbestos(text: &str) -> bool {
    let t = text.to_lowercase();
    t.contains("asbest")
}

fn priority(level: &str, text: &str) -> bool {
    level.eq_ignore_ascii_case("high") || mentions_asbestos(text)
}
