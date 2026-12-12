//! Visit header, navigation and capture controls shared by every destination.
use super::*;

impl Landing {
    pub(super) fn saved_notice(&self, saved: &Completed, cx: &mut Context<Self>) -> Div {
        let Some(field) = self.visit.items.iter().find(|i| i.id == saved.field) else {
            return div();
        };
        let name = checklist_fields::detail_title(field);
        div()
            .flex()
            .gap_2()
            .items_center()
            .pl_3()
            .pr_1()
            .rounded_lg()
            .bg(rgb(INK))
            .shadow_sm()
            .max_w(px(360.))
            .occlude()
            .child(icon(
                include_bytes!("../assets/icons/check.svg"),
                16.,
                WHITE,
            ))
            .child(
                label(
                    if saved.reminder {
                        field
                            .reminder
                            .as_ref()
                            .map(|r| r.label())
                            .unwrap_or("Reminder removed")
                            .into()
                    } else {
                        format!("Saved · {name}")
                    },
                    14.,
                    WHITE,
                )
                .min_w_0()
                .truncate(),
            )
            .child(
                button("undo-complete", "Undo last change")
                    .px_2()
                    .flex_shrink_0()
                    .rounded_md()
                    .hover(|s| s.bg(rgb(0x52525b)))
                    .child(label("Undo", 14., WHITE).font_weight(FontWeight::SEMIBOLD))
                    .on_click(cx.listener(|this, _, _, cx| {
                        if let Some(saved) = this.checklist_state.completed.take() {
                            if saved.reminder {
                                this.remind(saved.field, saved.previous_reminder, cx);
                            } else {
                                this.undo_answer(
                                    saved.field,
                                    saved.previous,
                                    saved.previous_reminder,
                                    cx,
                                );
                            }
                            cx.notify();
                        }
                    })),
            )
    }

    pub(super) fn header(&self, phone: bool, width: f32, cx: &mut Context<Self>) -> Div {
        let gutter = if width < 360. {
            10.
        } else if phone {
            16.
        } else {
            28.
        };
        let logo_width = if width < 365. {
            64.
        } else if phone {
            78.
        } else {
            104.
        };
        let appointment = self.appointment_for(&self.visit.id);
        let location = appointment.header_address();
        let selectable = !self.talk.open && self.media.mode == "idle" && self.can_save();
        let time = if phone {
            appointment.time_label()
        } else {
            format!("{} · {}", self.visit.date, appointment.time_label())
        };
        div()
            .w_full()
            .flex()
            .justify_center()
            .bg(rgb(WHITE))
            .border_b_1()
            .border_color(rgb(LINE))
            .px(px(gutter))
            .child(
                div()
                    .w_full()
                    .max_w(px(1440.))
                    .min_h(px(if phone { 66. } else { 72. }))
                    .py_2()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap(px(if phone { 8. } else { 16. }))
                    .child(
                        button("return-day", "Day overview")
                            .justify_center()
                            .flex_col()
                            .gap_1()
                            .flex_shrink_0()
                            .on_click(cx.listener(|this, _, _, cx| this.go_home(cx)))
                            .child(
                                svg()
                                    .data(include_bytes!("../../docs/brand/reonic-wordmark.svg"))
                                    .id("wordmark")
                                    .role(Role::Image)
                                    .aria_label("Reonic")
                                    .w(px(logo_width))
                                    .h(px(logo_width * 106. / 511.))
                                    .text_color(rgb(INK)),
                            )
                            .when_some(self.update_status(), |s, status| {
                                let color =
                                    if matches!(self.analysis, visit_overview::Analysis::Failed) {
                                        0x9b390b
                                    } else {
                                        MUTED
                                    };
                                s.child(label(status, 12., color).whitespace_nowrap())
                            }),
                    )
                    .child(
                        button(
                            "select-visit",
                            format!(
                                "Visits. {time}, {}, {}, {location}",
                                self.visit.homeowner,
                                self.visit.scope.label()
                            ),
                        )
                        .track_focus(&self.focus.agenda)
                        .flex_1()
                        .aria_expanded(self.schedule.open)
                        .when(!selectable, |s| s.tab_stop(false).cursor_default())
                        .min_w_0()
                        .justify_end()
                        .items_center()
                        .gap_2()
                        .rounded_md()
                        .child(
                            div()
                                .min_w_0()
                                .flex()
                                .flex_col()
                                .items_end()
                                .gap(px(3.))
                                .child(
                                    div()
                                        .flex()
                                        .flex_wrap()
                                        .justify_end()
                                        .items_center()
                                        .gap_x_2()
                                        .child(
                                            label(
                                                time,
                                                if width < 360. {
                                                    12.
                                                } else if phone {
                                                    13.
                                                } else {
                                                    14.
                                                },
                                                MUTED,
                                            )
                                            .whitespace_nowrap(),
                                        )
                                        .child(heading(
                                            "visit-title",
                                            self.visit.homeowner.clone(),
                                            1,
                                            if width < 360. {
                                                15.
                                            } else if phone {
                                                16.
                                            } else {
                                                19.
                                            },
                                        )),
                                )
                                .child(
                                    div()
                                        .flex()
                                        .flex_wrap()
                                        .justify_end()
                                        .items_center()
                                        .gap_1()
                                        .when(self.visit.scope.includes(Trade::Solar), |s| {
                                            s.child(Trade::Solar.mark("visit-solar", 16., MUTED))
                                        })
                                        .when(self.visit.scope == Scope::Both, |s| {
                                            s.child(label("+", 12., MUTED))
                                        })
                                        .when(self.visit.scope.includes(Trade::HeatPump), |s| {
                                            s.child(Trade::HeatPump.mark(
                                                "visit-heat-pump",
                                                16.,
                                                MUTED,
                                            ))
                                        })
                                        .child(label("·", 12., MUTED))
                                        .child(
                                            label(
                                                location.clone(),
                                                if phone { 12. } else { 14. },
                                                MUTED,
                                            )
                                            .min_w_0()
                                            .line_height(px(16.))
                                            .text_align(gpui::TextAlign::Right),
                                        ),
                                ),
                        )
                        .when(!phone, |s| {
                            s.child(
                                div()
                                    .flex()
                                    .flex_shrink_0()
                                    .flex_col()
                                    .items_center()
                                    .gap_1()
                                    .child(icon(
                                        include_bytes!("../assets/icons/calendar-days.svg"),
                                        19.,
                                        INK,
                                    ))
                                    .child(label("Visits", 12., INK)),
                            )
                        })
                        .when(selectable, |s| {
                            s.hover(|s| s.bg(rgb(TINT))).on_click(cx.listener(
                                |this, _, win, cx| {
                                    this.open_agenda(win, cx);
                                },
                            ))
                        }),
                    )
                    .child(
                        button("new-visit-direct", "New appointment")
                            .min_w(px(44.))
                            .min_h(px(44.))
                            .justify_center()
                            .rounded_lg()
                            .bg(rgb(TINT))
                            .child(label("+", 24., BLUE))
                            .when(selectable, |s| {
                                s.on_click(cx.listener(|this, _, win, cx| {
                                    this.appointment_form(true, win, cx)
                                }))
                            })
                            .when(!selectable, |s| {
                                s.opacity(0.55).cursor_default().tab_stop(false)
                            }),
                    ),
            )
    }

    pub(super) fn navigation(&self, rail: bool, cx: &mut Context<Self>) -> Stateful<Div> {
        let active = if self.nav.pane == Pane::Photos {
            self.gallery.origin
        } else {
            self.nav.pane
        };
        div()
            .id("visit-destinations")
            .role(Role::TabList)
            .aria_label("Visit sections")
            .flex()
            .flex_shrink_0()
            .gap_1()
            .when(rail, |s| {
                s.flex_col()
                    .w(px(90.))
                    .py_3()
                    .px_1()
                    .border_r_1()
                    .border_color(rgb(LINE))
            })
            .when(!rail, |s| s.w_full().p_1())
            .children(
                Pane::DESTINATIONS
                    .into_iter()
                    .map(|(pane, id, name, symbol)| {
                        let current = pane == active;
                        let color = if current { 0x2350c8 } else { MUTED };
                        button(id, name)
                            .role(Role::Tab)
                            .aria_selected(current)
                            .when(!rail, |s| s.flex_1())
                            .flex_col()
                            .justify_center()
                            .gap(px(3.))
                            .min_h(px(if rail { 62. } else { 54. }))
                            .rounded_lg()
                            .when(current, |s| s.bg(rgb(TINT)))
                            .hover(|s| s.bg(rgb(TINT)))
                            .child(icon(symbol, 21., color))
                            .child(label(name, 12., color).font_weight(if current {
                                FontWeight::SEMIBOLD
                            } else {
                                FontWeight::MEDIUM
                            }))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                if this.nav.pane != pane {
                                    this.set_pane(pane, cx);
                                } else if this.has_detail() {
                                    this.go_back(win, cx);
                                } else {
                                    let scroll = if pane == Pane::Checklist {
                                        &this.checklist_state.index_scroll
                                    } else {
                                        &this.nav.scroll[pane as usize]
                                    };
                                    scroll.set_offset(Default::default());
                                    cx.notify();
                                }
                            }))
                    }),
            )
    }

    pub(super) fn capture_bar(&self, cx: &mut Context<Self>) -> Div {
        let mode = self.media.mode.as_str();
        let recording = mode == "recording";
        let stopping = recording || mode == "playing";
        let ready = mode == "idle" && self.can_save() && !self.failed();
        let tool = |id: &'static str,
                    action: &'static str,
                    title: &'static str,
                    name: String,
                    symbol: &'static [u8],
                    enabled: bool,
                    color| {
            button(id, title)
                .flex_1()
                .min_w_0()
                .h(px(48.))
                .gap(px(6.))
                .justify_center()
                .rounded_full()
                .child(icon(symbol, 19., color))
                .child(
                    label(name, 14., color)
                        .font_weight(FontWeight::MEDIUM)
                        .whitespace_nowrap(),
                )
                .when(enabled, |s| {
                    s.hover(|s| s.bg(rgb(TINT)))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            let context = this
                                .visit
                                .photos
                                .get(this.gallery.selected)
                                .filter(|_| {
                                    action == "record"
                                        && (this.nav.wide || this.nav.pane == Pane::Photos)
                                })
                                .map(|p| p.id.clone())
                                .unwrap_or_default();
                            this.media_action(action, &context, cx);
                        }))
                })
                .when(!enabled, |s| {
                    s.opacity(0.55).cursor_default().tab_stop(false)
                })
        };
        let rule = || div().w_px().h(px(20.)).bg(rgb(LINE));
        div()
            .flex()
            .items_center()
            .w_full()
            .gap_1()
            .px_1()
            .py(px(2.))
            .child(tool(
                "add-photos",
                "photos",
                "Add photos",
                "Photos".into(),
                include_bytes!("../assets/icons/photos.svg"),
                ready,
                INK,
            ))
            .child(rule())
            .child(tool(
                "record-audio",
                if stopping { "stop" } else { "record" },
                if recording {
                    "Stop and upload recording to this visit"
                } else if stopping {
                    "Stop playback"
                } else {
                    "Record audio"
                },
                if stopping {
                    timecode(self.media.seconds)
                } else if mode == "requesting" {
                    "Mic…".into()
                } else {
                    "Record".into()
                },
                if stopping {
                    include_bytes!("../assets/icons/stop.svg")
                } else {
                    include_bytes!("../assets/icons/mic.svg")
                },
                ready || stopping,
                if recording { 0xa81d12 } else { INK },
            ))
            .child(rule())
            .child(tool(
                "upload-source",
                "document",
                "Import a transcript, audio or document",
                "Import".into(),
                include_bytes!("../assets/icons/upload.svg"),
                ready,
                INK,
            ))
    }
}
