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

    /// `column` is the width of the bordered content column; the header shares its edges.
    pub(super) fn header(
        &self,
        phone: bool,
        width: f32,
        column: f32,
        cx: &mut Context<Self>,
    ) -> Div {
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
        let brand = if self.day.has_overview {
            button("return-day", "Day overview")
                .on_click(cx.listener(|this, _, _, cx| this.go_home(cx)))
        } else {
            div().id("brand").flex().items_center()
        };
        let time = if phone || cfg!(target_family = "wasm") || !self.day.has_overview {
            appointment.time_label()
        } else {
            format!("{} · {}", self.visit.date, appointment.time_label())
        };
        let framed = width > column;
        div()
            .w_full()
            .flex()
            .justify_center()
            .bg(rgb(if framed { crate::PAPER } else { WHITE }))
            .border_b_1()
            .border_color(rgb(LINE))
            .child(
                div()
                    .w(px(column))
                    .max_w(px(column))
                    .px(px(gutter))
                    .bg(rgb(WHITE))
                    .when(framed, |s| s.border_x_1().border_color(rgb(LINE)))
                    .min_h(px(if phone { 66. } else { 72. }))
                    .py_2()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap(px(if phone { 8. } else { 16. }))
                    .child(
                        brand
                            .justify_center()
                            .flex_col()
                            .gap_1()
                            .flex_shrink_0()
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
                                "Choose appointment. {time}, {}, {}, {location}",
                                self.visit.homeowner,
                                self.visit.scope.label()
                            ),
                        )
                        .track_focus(&self.focus.agenda)
                        .aria_expanded(self.schedule.open)
                        .when(!selectable, |s| s.tab_stop(false).cursor_default())
                        .min_w_0()
                        .min_h(px(44.))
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
                        .child(icon(
                            if self.schedule.open {
                                include_bytes!("../assets/icons/chevron-up.svg")
                            } else {
                                include_bytes!("../assets/icons/chevron-down.svg")
                            },
                            20.,
                            MUTED,
                        ))
                        .when(selectable, |s| {
                            s.hover(|s| s.bg(rgb(NEUTRAL))).on_click(cx.listener(
                                |this, _, win, cx| {
                                    this.open_agenda(win, cx);
                                },
                            ))
                        }),
                    ),
            )
    }

    pub(super) fn navigation(&self, rail: bool, cx: &mut Context<Self>) -> Stateful<Div> {
        let active = match self.nav.pane {
            Pane::Photos => self.gallery.origin,
            pane => pane,
        };
        let active = if active == Pane::Conversation {
            Pane::Visit
        } else {
            active
        };
        let control =
            |base: Stateful<Div>, name: &'static str, current: bool, mark: gpui::AnyElement| {
                base.when(!rail, |s| s.flex_1())
                    .flex_col()
                    .justify_center()
                    .gap(px(2.))
                    .min_h(px(if rail { 62. } else { 54. }))
                    .rounded_lg()
                    .when(current, |s| s.bg(rgb(TINT)))
                    .child(
                        div()
                            .h(px(27.))
                            .flex()
                            .items_center()
                            .justify_center()
                            .child(mark),
                    )
                    .child(
                        label(name, 12., if current { ACTION } else { MUTED })
                            .line_height(px(16.))
                            .font_weight(if current {
                                FontWeight::SEMIBOLD
                            } else {
                                FontWeight::MEDIUM
                            }),
                    )
            };
        let destination = |pane, id: &'static str, name: &'static str, symbol: &'static [u8]| {
            let current = pane == active;
            let base = button(id, name)
                .aria_toggled(if current {
                    gpui::Toggled::True
                } else {
                    gpui::Toggled::False
                })
                .hover(|s| s.bg(rgb(TINT)))
                .on_click(cx.listener(move |this, _, win, cx| {
                    if this.nav.pane != pane {
                        win.dismiss_virtual_keyboard();
                        win.focus(&this.focus.root, cx);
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
                }));
            control(
                base,
                name,
                current,
                icon(symbol, 21., if current { ACTION } else { MUTED }).into_any_element(),
            )
        };
        let visit = destination(
            Pane::Visit,
            "visit",
            "Visit",
            include_bytes!("../assets/icons/calendar-days.svg"),
        );
        let checklist = destination(
            Pane::Checklist,
            "checklist",
            "Checklist",
            include_bytes!("../assets/icons/clipboard-list.svg"),
        );
        let assistant = control(
            self.talk_button(cx),
            "AI assistant",
            self.talk.open,
            avatar::assistant(32., Default::default()).into_any_element(),
        );
        div()
            .id("visit-destinations")
            .role(Role::Navigation)
            .aria_label("Visit sections")
            .flex()
            .flex_shrink_0()
            .gap_1()
            .when(rail, |s| s.flex_col().w_full())
            .when(!rail, |s| s.w_full().p_1())
            .children(if self.day.has_overview {
                [visit, assistant, checklist]
            } else {
                [visit, checklist, assistant]
            })
    }

    pub(super) fn visit_rail(&self, capture: bool, cx: &mut Context<Self>) -> Stateful<Div> {
        div()
            .id("visit-rail")
            .flex()
            .flex_col()
            .flex_shrink_0()
            .w(px(90.))
            .py_3()
            .px_1()
            .border_r_1()
            .border_color(rgb(LINE))
            .overflow_y_scroll()
            .child(self.navigation(true, cx))
            .when(capture, |s| {
                s.child(div().flex_1().min_h(px(8.)))
                    .child(self.capture_bar(true, cx))
            })
    }

    pub(super) fn close_upload(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.nav.upload_open = false;
        win.focus(&self.focus.root, cx);
        cx.notify();
    }

    pub(super) fn upload_menu(
        &self,
        left: gpui::Pixels,
        bottom: gpui::Pixels,
        cx: &mut Context<Self>,
    ) -> Div {
        let choice = |action: &'static str, title: &'static str, symbol: &'static [u8]| {
            button(action, title)
                .w_full()
                .rounded_md()
                .px_3()
                .gap_3()
                .hover(|s| s.bg(rgb(TINT)))
                .child(icon(symbol, 19., MUTED))
                .child(label(title, 15., INK).font_weight(FontWeight::MEDIUM))
                .on_click(cx.listener(move |this, _, win, cx| {
                    this.close_upload(win, cx);
                    this.media_action(action, "", cx);
                }))
        };
        div()
            .absolute()
            .inset_0()
            .child(
                div()
                    .id("dismiss-upload")
                    .absolute()
                    .inset_0()
                    .occlude()
                    .on_click(cx.listener(|this, _, win, cx| this.close_upload(win, cx))),
            )
            .child(
                div()
                    .id("upload-menu")
                    .role(Role::Dialog)
                    .aria_label("Upload")
                    .track_focus(&self.focus.modal)
                    .occlude()
                    .absolute()
                    .left(left)
                    .bottom(bottom)
                    .w(px(176.))
                    .p_1()
                    .rounded_lg()
                    .shadow_md()
                    .border_1()
                    .border_color(rgb(LINE))
                    .bg(rgb(WHITE))
                    .child(choice(
                        "photo-library",
                        "Gallery",
                        include_bytes!("../assets/icons/photos.svg"),
                    ))
                    .child(choice(
                        "document",
                        "Files",
                        include_bytes!("../assets/icons/files.svg"),
                    )),
            )
    }

    pub(super) fn capture_bar(&self, rail: bool, cx: &mut Context<Self>) -> Div {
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
            let color = if rail && color == INK { MUTED } else { color };
            button(id, title)
                .min_w_0()
                .justify_center()
                .when(rail, |s| {
                    s.w_full().flex_col().h(px(62.)).gap_1().rounded_lg()
                })
                .when(!rail, |s| s.flex_1().h(px(48.)).gap(px(6.)).rounded_full())
                .child(icon(symbol, if rail { 21. } else { 19. }, color))
                .child(
                    label(name, if rail { 12. } else { 14. }, color)
                        .font_weight(FontWeight::MEDIUM)
                        .whitespace_nowrap(),
                )
                .when(enabled, |s| {
                    s.hover(|s| s.bg(rgb(TINT)))
                        .when(action == "upload", |s| {
                            s.aria_expanded(self.nav.upload_open)
                        })
                        .on_click(cx.listener(move |this, _, win, cx| {
                            if action == "upload" {
                                win.dismiss_virtual_keyboard();
                                this.nav.upload_open = true;
                                win.focus(&this.focus.modal, cx);
                                cx.notify();
                                return;
                            }
                            let context = this
                                .visit
                                .photos
                                .get(this.gallery.selected)
                                .filter(|_| {
                                    action == "record"
                                        && (this.gallery_in_sidebar()
                                            || this.nav.pane == Pane::Photos)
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
            .when(rail, |s| {
                s.flex_col()
                    .flex_shrink_0()
                    .border_t_1()
                    .border_color(rgb(LINE))
                    .pt_2()
            })
            .when(!rail, |s| s.px_1().py(px(2.)))
            .when(self.nav.pane != Pane::Checklist, |s| {
                s.child(tool(
                    "take-photo",
                    "camera",
                    "Camera",
                    "Camera".into(),
                    include_bytes!("../assets/icons/camera.svg"),
                    ready,
                    INK,
                ))
                .when(!rail, |s| s.child(rule()))
            })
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
            .when(!rail, |s| s.child(rule()))
            .child(tool(
                "upload-source",
                "upload",
                "Upload",
                "Upload".into(),
                include_bytes!("../assets/icons/upload.svg"),
                ready,
                INK,
            ))
    }
}
