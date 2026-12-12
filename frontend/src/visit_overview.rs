use gpui::{Context, Div, FontWeight, div, prelude::*, px, rgb};

use crate::{INK, LINE, Landing, MUTED, TINT, api, button, heading, icon, label};

#[derive(Default)]
pub(super) enum Analysis {
    #[default]
    Idle,
    Confirm,
    Running {
        percent: u8,
        _task: gpui::Task<()>,
    },
    Ready,
    Failed,
    Disconnected,
}

impl Landing {
    pub(super) fn resume_analysis(&mut self, cx: &mut Context<Self>) {
        self.analysis = Analysis::Idle;
        if self.visit.run.as_ref().is_some_and(api::Run::active) {
            let run = self.visit.run.take();
            self.track_analysis(run, cx);
        } else if self
            .visit
            .run
            .as_ref()
            .is_some_and(|r| r.status == "FAILED")
        {
            self.analysis = Analysis::Failed;
        }
    }

    // Only the explicit confirmation starts a run. Reopening a visit attaches
    // to the existing run instead. Dropping this task stops polling on switch.
    fn track_analysis(&mut self, existing: Option<api::Run>, cx: &mut Context<Self>) {
        let id = self.visit.id.clone();
        let percent = existing.as_ref().map_or(0, |r| r.progress_percent);
        let task = cx.spawn(async move |entity, cx| {
            let mut result = match existing {
                Some(run) => Ok(run),
                None => api::analyze(&id).await,
            };
            while let Ok(run) = &result
                && run.active()
            {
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
                cx.background_executor()
                    .timer(std::time::Duration::from_secs(2))
                    .await;
                result = api::poll(&id, &run.id).await;
            }
            let _ = entity.update(cx, |this, cx| {
                this.analysis = match result {
                    Ok(run) if run.status == "COMPLETED" => Analysis::Ready,
                    Ok(_) => Analysis::Failed,
                    Err(_) => Analysis::Disconnected,
                };
                cx.notify();
            });
        });
        self.analysis = Analysis::Running {
            percent,
            _task: task,
        };
        cx.notify();
    }

    fn analysis_controls(&self, cx: &mut Context<Self>) -> Div {
        let row = div().flex().gap_3().items_center().min_h(px(48.));
        let action = |id: &'static str, text: &'static str| {
            button(id, text).child(label(text, 15., 0x2350c8))
        };
        if let Analysis::Running { percent, .. } = &self.analysis {
            return row.child(label(
                format!("Updating checklist · {percent}%"),
                15.,
                MUTED,
            ));
        }
        let enabled = self.can_save() && self.media.mode == "idle";
        if matches!(self.analysis, Analysis::Confirm) {
            let question = "Analyze the photos, transcript and documents with the configured model service? Your saved answers stay locked.";
            let cancel =
                action("cancel-analysis", "Cancel").on_click(cx.listener(|this, _, _, cx| {
                    this.analysis = Analysis::Idle;
                    cx.notify();
                }));
            let start = action("start-analysis", "Analyze visit").on_click(cx.listener(
                |this, _, _, cx| {
                    this.track_analysis(None, cx);
                },
            ));
            return div()
                .flex()
                .flex_col()
                .pt_2()
                .child(label(question, 14., INK).line_height(px(20.)))
                .child(row.child(cancel).when(enabled, |s| s.child(start)));
        }
        if matches!(self.analysis, Analysis::Ready) {
            return div();
        }
        let message = match self.analysis {
            Analysis::Failed => Some("Analysis failed. Your saved answers are unchanged."),
            Analysis::Disconnected => Some("Refresh to check the latest analysis."),
            _ => None,
        };
        let has_input = !self.visit.photos.is_empty()
            || !self.visit.segments.is_empty()
            || !self.visit.documents.is_empty();
        div()
            .flex()
            .flex_col()
            .when_some(message, |s, m| s.child(label(m, 14., MUTED).pt_2()))
            .child(row.when(enabled, |s| {
                s.child(action("refresh-visits", "Refresh visits").on_click(
                    cx.listener(|this, _, _, cx| this.load_visit(this.visit.id.clone(), cx)),
                ))
                .when(
                    has_input && !matches!(self.analysis, Analysis::Disconnected),
                    |s| {
                        s.child(
                            action("analyze-visit", "Analyze visit").on_click(cx.listener(
                                |this, _, _, cx| {
                                    this.analysis = Analysis::Confirm;
                                    cx.notify();
                                },
                            )),
                        )
                    },
                )
            }))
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
        div()
            .flex()
            .flex_col()
            .px_4()
            .py_2()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .min_h(px(44.))
                    .child(heading("visit-title", "Appointment", 2, 17.))
                    .when(self.can_save(), |s| {
                        s.child(
                            button("edit-visit", "Edit appointment")
                                .min_w(px(44.))
                                .justify_end()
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
                    .gap_1()
                    .pb_4()
                    .child(label(
                        format!("{} · {}", self.visit.date, appointment.time_label()),
                        16.,
                        INK,
                    ))
                    .child(
                        label(
                            if appointment.address.trim().is_empty() {
                                appointment.header_address()
                            } else {
                                appointment.address
                            },
                            15.,
                            MUTED,
                        )
                        .line_height(px(22.)),
                    ),
            )
            .child(
                div().border_y_1().border_color(rgb(LINE)).child(
                    link(
                        "visit-checklist",
                        "Checklist",
                        if matches!(self.analysis, Analysis::Ready) {
                            "View update".into()
                        } else if open == 0 {
                            "Complete".into()
                        } else {
                            format!("{open} open")
                        },
                    )
                    .on_click(cx.listener(|this, _, win, cx| {
                        if matches!(this.analysis, Analysis::Ready) {
                            this.set_pane(crate::Pane::Checklist, cx);
                        } else {
                            this.show_open_fields(win, cx);
                        }
                    })),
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
            .children(
                self.visit
                    .documents
                    .iter()
                    .enumerate()
                    .map(|(index, (file, text))| {
                        let open = self.open_document == Some(index);
                        let name = file
                            .strip_prefix("extra/")
                            .unwrap_or(file)
                            .replace('_', " ");
                        div()
                            .flex()
                            .flex_col()
                            .border_b_1()
                            .border_color(rgb(LINE))
                            .child(
                                button(
                                    ("document", index),
                                    format!("{} {name}", if open { "Close" } else { "Read" }),
                                )
                                .w_full()
                                .min_h(px(48.))
                                .child(label(name, 15., INK).flex_1().min_w_0().truncate())
                                .child(label(if open { "Close" } else { "Read" }, 15., 0x2350c8))
                                .on_click(cx.listener(
                                    move |this, _, _, cx| {
                                        this.open_document = (!open).then_some(index);
                                        cx.notify();
                                    },
                                )),
                            )
                            .when(open, |s| {
                                s.child(label(text.clone(), 15., INK).line_height(px(22.)).pb_3())
                            })
                    }),
            )
            .child(self.analysis_controls(cx))
            .when(!self.visit.notes.is_empty(), |s| {
                s.child(
                    div()
                        .flex()
                        .flex_col()
                        .gap_3()
                        .py_4()
                        .child(heading("visit-notes", "Visit notes", 2, 17.))
                        .children(self.visit.notes.iter().map(|note| {
                            label(note.text.clone(), 15., INK)
                                .line_height(px(22.))
                                .when(note.level == "high", |s| {
                                    s.border_l_2().border_color(rgb(0x7a5a0a)).pl_3()
                                })
                        })),
                )
            })
    }
}
