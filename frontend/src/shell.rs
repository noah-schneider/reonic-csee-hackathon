//! Window layout and input routing. Keep focus handles alive across visit switches.
use super::*;

pub(super) struct Focus {
    pub root: FocusHandle,
    pub modal: FocusHandle,
    pub agenda: FocusHandle,
    pub photo: FocusHandle,
}

impl Focus {
    pub(super) fn new(window: &mut Window, cx: &mut Context<Landing>) -> Self {
        let root = cx.focus_handle();
        window.focus(&root, cx);
        Self {
            root,
            modal: cx.focus_handle(),
            agenda: cx.focus_handle().tab_stop(true),
            photo: cx.focus_handle().tab_stop(true),
        }
    }
}

#[derive(Default)]
pub(super) struct Navigation {
    pub pane: Pane,
    pub swipe: gestures::Swipe,
    pub wide: bool,
    pub source: Option<source_popup::SourcePopup>,
    pub find: Option<find::Find>,
    pub visit_files_expanded: bool,
    pub upload_open: bool,
    pub scroll: [ScrollHandle; 4],
}

impl Landing {
    fn move_focus(&self, forward: bool, window: &mut Window, cx: &mut Context<Self>) {
        // GPUI's tab order wraps. Skip controls behind the dialog in either direction.
        let mut first_outside = None;
        loop {
            if forward {
                window.focus_next(cx);
            } else {
                window.focus_prev(cx);
            }
            if !(self.nav.upload_open
                || self.schedule.open
                || self.nav.source.is_some()
                || self.gallery.enlarged.is_some()
                || self.gallery.comparison.is_some()
                || self.gallery.editor.is_some())
                || self.focus.modal.contains_focused(window, cx)
            {
                return;
            }
            let focused = window.focused(cx);
            if focused.is_none() || focused == first_outside {
                window.focus(&self.focus.modal, cx);
                return;
            }
            if first_outside.is_none() {
                first_outside = focused;
            }
        }
    }
}

impl Render for Landing {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let safe = window.insets().safe_area;
        let width: f32 = (window.viewport_size().width - safe.left - safe.right).into();
        let height: f32 = (window.viewport_size().height - safe.top - safe.bottom).into();
        if (self.talk.open && (!self.talk.compact || self.connection.loading || self.day.visible))
            || (self.day.visible
                && !self.connection.empty
                && (!self.schedule.choices.is_empty()
                    || !self.visit.id.is_empty()
                    || (self.connection.reconnecting && self.day.cached())))
        {
            if !self.talk.open {
                self.remember_step(false);
            }
            let content = if self.talk.open {
                div()
                    .id("voice-page")
                    .size_full()
                    .overflow_y_scroll()
                    .child(
                        div()
                            .w_full()
                            .flex()
                            .justify_center()
                            .child(self.voice_view(width, height, cx)),
                    )
                    .into_any_element()
            } else {
                self.day_view(width, cx).into_any_element()
            };
            let available = height - f32::from(keyboard_inset(window) - safe.bottom);
            return div()
                .id("daily-shell")
                .size_full()
                .relative()
                .pt(safe.top)
                .pb(keyboard_inset(window))
                .pl(safe.left)
                .pr(safe.right)
                .font_family("Geist")
                .bg(rgb(WHITE))
                .track_focus(&self.focus.root)
                .key_context("SiteVisits")
                .on_action(cx.listener(|this, _: &Dismiss, win, cx| {
                    if this.talk.open {
                        this.stop_talk(cx);
                    } else if this.schedule.open {
                        this.go_back(win, cx);
                    }
                }))
                .on_action(
                    cx.listener(|this, _: &FocusNext, win, cx| this.move_focus(true, win, cx)),
                )
                .on_action(
                    cx.listener(|this, _: &FocusPrevious, win, cx| this.move_focus(false, win, cx)),
                )
                .child(content)
                .when(self.schedule.open, |s| {
                    s.child(self.calendar_popover(width, available, safe.top, cx))
                })
                .into_any_element();
        }
        if self.connection.loading || self.connection.empty || self.visit.id.is_empty() {
            let available = height - f32::from(keyboard_inset(window) - safe.bottom);
            if self.connection.empty && !self.connection.loading && self.schedule.editor.is_none() {
                self.appointment_form(true, window, cx);
            }
            if !self.connection.loading
                && (self.connection.empty || !self.schedule.choices.is_empty())
            {
                self.remember_step(false);
            }
            return div()
                .id("first-visit-page")
                .size_full()
                .pt(safe.top)
                .pb(keyboard_inset(window))
                .pl(safe.left)
                .pr(safe.right)
                .font_family("Geist")
                .bg(rgb(WHITE))
                .track_focus(&self.focus.root)
                .key_context("SiteVisits")
                .on_action(cx.listener(|this, _: &Dismiss, win, cx| this.go_back(win, cx)))
                .on_action(
                    cx.listener(|this, _: &FocusNext, win, cx| this.move_focus(true, win, cx)),
                )
                .on_action(
                    cx.listener(|this, _: &FocusPrevious, win, cx| this.move_focus(false, win, cx)),
                )
                .child(self.loading_screen(available, cx))
                .when(self.schedule.open, |s| {
                    s.child(self.calendar_popover(width, available, safe.top, cx))
                })
                .into_any_element();
        }
        let wide = width >= 900.;
        self.nav.wide = wide;
        let phone = width < 600.;
        let rail = width >= 768. || (width >= 600. && height < 540.);
        self.reveal_editor(window, cx);
        let keyboard_open = keyboard_inset(window) > safe.bottom
            || (phone && height < 580. && self.checklist_state.editing.is_some());
        let content_width = width.clamp(1., if rail { 1496. } else { 768. });
        let work_width = content_width - if rail { 90. } else { 0. };
        let split = self.nav.pane == Pane::Checklist
            && width >= 1200.
            && self.media.mode != "loading"
            && (self.has_results() || !self.checklist_state.is_index());
        let directory_width = if split {
            (work_width * 0.225).clamp(288., 320.)
        } else {
            0.
        };
        if split && self.checklist_state.is_index() && self.has_results() {
            self.checklist_state.page =
                checklist_navigation::Page::initial_detail(&self.visit.items);
        }
        self.remember_step(split);
        let sidebar = self.gallery_in_sidebar();
        let gallery_width = if sidebar {
            (work_width * 0.58).min(work_width - 396.)
        } else {
            work_width
        };
        // Leave space wherever the floating toolbar would cover the work column.
        let show_controls = self.talk.open
            || media::SUPPORTED
                && (matches!(
                    self.media.mode.as_str(),
                    "recording" | "playing" | "requesting"
                ) || (self.nav.find.is_none()
                    && !self.follow_up.open
                    && !(self.nav.pane == Pane::Checklist
                        && self.checklist_state.review.is_some())));
        let rail_capture = rail && !self.day.has_overview && !self.talk.open && show_controls;
        let capture_visible = show_controls && !rail_capture;
        let dock_space = if self.talk.open && keyboard_open {
            keyboard_inset(window) - safe.bottom + px(60.)
        } else if keyboard_open {
            keyboard_inset(window) - safe.bottom
                + if self.media.mode == "recording" && !rail_capture {
                    px(62.)
                } else {
                    px(0.)
                }
        } else if wide && capture_visible {
            px(80.)
        } else if !rail && capture_visible {
            px(132.)
        } else if !rail || capture_visible {
            px(66.)
        } else {
            px(0.)
        };
        let gallery_height = if wide {
            (height - 495.).clamp(gallery_width * 0.40, gallery_width * 0.81)
        } else {
            // Reserve the header, photo controls, two caption lines, filename and thumbnails.
            (height - f32::from(dock_space) - 392.)
                .min(width * 0.94)
                .clamp(152., 600.)
        };
        let pane = self.nav.pane;
        let toolbar = if let Some(find) = &self.nav.find {
            Some(self.find_bar(find, cx))
        } else {
            match pane {
                Pane::Checklist => self.checklist_bar(split, width, cx),
                Pane::Conversation => Some(self.conversation_bar(cx)),
                Pane::Visit if self.follow_up.open => Some(self.follow_up_bar(cx)),
                Pane::Visit | Pane::Photos => None,
            }
        };
        let page_offset = self.nav.swipe.offset(Surface::Work, window, cx);
        let browsing = self.gallery.comparison.is_none()
            && self.gallery.editor.is_none()
            && self.gallery.enlarged.is_none()
            && !self.schedule.open
            && self.nav.source.is_none();
        let mut decision = None;
        let body = div()
            .id(("work-scroll", pane as usize))
            .min_h_0()
            .flex_1()
            .overflow_y_scroll()
            .restrict_scroll_to_axis()
            .track_scroll(if let Some(find) = &self.nav.find {
                &find.scroll
            } else if pane == Pane::Visit && self.follow_up.open {
                &self.follow_up.scroll
            } else if pane == Pane::Checklist
                && let Some(review) = &self.checklist_state.review
            {
                &review.scroll
            } else if pane == Pane::Checklist && self.checklist_state.is_index() {
                &self.checklist_state.index_scroll
            } else {
                &self.nav.scroll[pane as usize]
            })
            .child(if let Some(find) = &self.nav.find {
                self.find_results(find, cx)
            } else {
                match pane {
                    Pane::Visit if self.follow_up.open => self.follow_up_page(height, cx),
                    Pane::Visit => self.visit_overview(cx),
                    Pane::Photos => div()
                        .flex()
                        .flex_col()
                        .when(wide, |s| {
                            s.child(
                                back_button("Return from photos").on_click(
                                    cx.listener(|this, _, win, cx| this.go_back(win, cx)),
                                ),
                            )
                            .child(self.photo_index(cx))
                        })
                        .when(!wide, |s| {
                            s.child(self.gallery(gallery_width, gallery_height, phone, window, cx))
                        }),
                    Pane::Conversation => div().p_4().child(self.conversation_page(cx)),
                    Pane::Checklist => {
                        let gutter = px(if phone { 16. } else { 24. });
                        let (content, actions) = self.render_checklist(phone, window, cx);
                        decision = actions.map(|bar| {
                            bar.flex_shrink_0()
                                .px(gutter)
                                .py_3()
                                .border_t_1()
                                .border_color(rgb(LINE))
                                .bg(rgb(WHITE))
                        });
                        div()
                            .px(gutter)
                            .when(!self.checklist_state.is_index(), |s| s.pb_5())
                            .child(content)
                    }
                }
            })
            // The six-second Undo action floats above the dock. Give the
            // last field room to scroll clear of it without resizing the
            // viewport and moving the tap target when the notice expires.
            .when(
                !keyboard_open
                    && self.nav.find.is_none()
                    && decision.is_none()
                    && matches!(pane, Pane::Checklist | Pane::Visit),
                |s| s.child(div().h(px(52.)).flex_shrink_0()),
            );
        let fade = decision.is_none() && dock_space > px(0.) && !keyboard_open;
        // A review's decision sits outside the scrolling evidence, above the keyboard,
        // navigation and any transient notices. Nothing floats over a save target.
        let mut bottom = dock_space;
        if decision.is_some() && !keyboard_open {
            if self.failed() || self.checklist_state.completed.is_some() {
                bottom += px(64.);
            }
            if self.connection.transfer.is_some() || !self.media.message.is_empty() {
                bottom += px(48.);
            }
        }
        div()
            .id("site-visits")
            .relative()
            .pt(safe.top)
            .pb(safe.bottom)
            .pl(safe.left)
            .pr(safe.right)
            .track_focus(&self.focus.root)
            .key_context("SiteVisits")
            .on_action(cx.listener(|this, _: &FindInVisit, window, cx| {
                if !this.nav.upload_open && this.gallery.editor.is_none() {
                    this.start_find(window, cx)
                }
            }))
            .on_action(cx.listener(|this, _: &Dismiss, win, cx| this.go_back(win, cx)))
            .when(browsing && self.has_detail() && !split, |s| {
                s.on_back_gesture(cx.listener(Self::edge_back))
            })
            .on_action(
                cx.listener(|this, _: &FocusNext, window, cx| this.move_focus(true, window, cx)),
            )
            .on_action(
                cx.listener(|this, _: &FocusPrevious, window, cx| {
                    this.move_focus(false, window, cx)
                }),
            )
            .size_full()
            .flex()
            .flex_col()
            .items_center()
            .bg(rgb(WHITE))
            .font_family("Geist")
            .text_color(rgb(INK))
            .child(self.header(phone, width, content_width, cx).flex_shrink_0())
            .child(
                div()
                    .w_full()
                    .min_h_0()
                    .flex_1()
                    .flex()
                    .justify_center()
                    .bg(rgb(PAPER))
                    .child(
                        div()
                            .w(px(content_width))
                            .size_full()
                            .max_w(px(content_width))
                            .flex()
                            .min_h_0()
                            .bg(rgb(WHITE))
                            .when(width > content_width, |s| {
                                s.border_x_1().border_color(rgb(LINE))
                            })
                            .when(rail, |s| s.child(self.visit_rail(rail_capture, cx)))
                            .when(split, |s| {
                                s.child(
                                    self.directory_panel(directory_width, cx)
                                        .id("checklist-directory"),
                                )
                            })
                            .child(
                                div()
                                    .min_w_0()
                                    .min_h_0()
                                    .flex_1()
                                    .flex()
                                    .flex_col()
                                    .overflow_hidden()
                                    .when(
                                        browsing
                                            && !keyboard_open
                                            && self.nav.find.is_none()
                                            && pane != Pane::Photos,
                                        |s| {
                                            s.on_scroll(cx.listener(|this, event, win, cx| {
                                                this.pan(Surface::Work, event, win, cx)
                                            }))
                                        },
                                    )
                                    .child(
                                        div()
                                            .relative()
                                            .left(page_offset.x)
                                            .flex_1()
                                            .min_h_0()
                                            .flex()
                                            .flex_col()
                                            .when_some(toolbar, |s, bar| {
                                                s.child(
                                                    bar.flex_shrink_0()
                                                        .border_b_1()
                                                        .border_color(rgb(LINE)),
                                                )
                                            })
                                            .mb(bottom)
                                            .child(body)
                                            .children(decision),
                                    )
                                    .when(fade, |s| {
                                        s.child(
                                            div()
                                                .absolute()
                                                .bottom(dock_space)
                                                .w_full()
                                                .h(px(16.))
                                                .bg(gpui::linear_gradient(
                                                    180.,
                                                    gpui::linear_color_stop(rgba(0xffffff00), 0.),
                                                    gpui::linear_color_stop(rgb(WHITE), 1.),
                                                )),
                                        )
                                    }),
                            )
                            .when(sidebar, |s| {
                                s.child(
                                    div()
                                        .id("gallery-scroll")
                                        // Size the pane from the layout, even before a photo loads.
                                        .w(px(gallery_width + 1.))
                                        .min_w_0()
                                        .track_scroll(&self.gallery.scroll)
                                        .border_l_1()
                                        .border_color(rgb(LINE))
                                        .overflow_y_scroll()
                                        .restrict_scroll_to_axis()
                                        .mb(dock_space)
                                        .flex_shrink_0()
                                        // Marking happens in place, inside the photo column.
                                        .child(match &self.gallery.editor {
                                            Some(editor) => self.mark_panel(
                                                editor,
                                                gallery_width,
                                                gallery_height,
                                                20.,
                                                cx,
                                            ),
                                            None => self.gallery(
                                                gallery_width,
                                                gallery_height,
                                                false,
                                                window,
                                                cx,
                                            ),
                                        }),
                                )
                            }),
                    ),
            )
            .when(
                (!rail
                    || capture_visible
                    || self.failed()
                    || self.connection.transfer.is_some()
                    || !self.media.message.is_empty()
                    || self.checklist_state.completed.is_some())
                    && (!keyboard_open || self.media.mode == "recording" || self.talk.open),
                |s| {
                    s.child(
                        div()
                            .absolute()
                            .bottom(keyboard_inset(window) + px(if rail { 14. } else { 0. }))
                            .left(safe.left)
                            .w(px(width))
                            .flex()
                            .flex_col()
                            .items_center()
                            .gap_1()
                            .when_some(
                                self.checklist_state.completed.as_ref().filter(|_| {
                                    self.can_save()
                                        && self.media.message.is_empty()
                                        && self.nav.source.is_none()
                                }),
                                |s, saved| {
                                    s.child(
                                        self.saved_notice(saved, cx)
                                            .max_w(px((width - 24.).min(360.))),
                                    )
                                },
                            )
                            .children(self.transfer_notice())
                            .children(self.retry_notice(cx))
                            .when(!self.media.message.is_empty(), |s| {
                                s.child(
                                    label(self.media.message.clone(), 13., INK)
                                        .rounded_md()
                                        .px_3()
                                        .py_2()
                                        .bg(rgb(WHITE))
                                        .shadow_sm(),
                                )
                            })
                            .when(capture_visible, |s| {
                                s.child(
                                    div()
                                        .w(px(396f32.min(width - 16.)))
                                        .rounded_full()
                                        .border_1()
                                        .border_color(rgb(0xd4d4d8))
                                        .bg(rgb(WHITE))
                                        .shadow_md()
                                        .occlude()
                                        .child(if self.talk.open {
                                            self.call_bar(cx)
                                        } else {
                                            self.capture_bar(false, cx)
                                        }),
                                )
                            })
                            .when(!rail && !keyboard_open, |s| {
                                s.child(
                                    div()
                                        .flex()
                                        .justify_center()
                                        .w_full()
                                        .mt_1()
                                        .bg(rgb(WHITE))
                                        .border_t_1()
                                        .border_color(rgb(LINE))
                                        .occlude()
                                        .child(self.navigation(false, cx).max_w(px(460.))),
                                )
                            }),
                    )
                },
            )
            .when(self.nav.upload_open, |s| {
                let left = if rail_capture {
                    (width - content_width) / 2. + 94.
                } else {
                    (width + (width - 16.).min(396.)) / 2. - 176.
                };
                let offset = if rail_capture {
                    12.
                } else if rail {
                    76.
                } else {
                    124.
                };
                s.child(self.upload_menu(
                    safe.left + px(left.max(4.)),
                    safe.bottom + px(offset),
                    cx,
                ))
            })
            .when(self.schedule.open, |s| {
                let available = height - f32::from(keyboard_inset(window) - safe.bottom);
                s.child(self.calendar_popover(width, available, safe.top, cx))
            })
            .when_some(self.gallery.comparison.as_ref(), |s, pair| {
                s.child(self.comparison(pair, window, cx))
            })
            .when_some(
                self.nav
                    .source
                    .as_ref()
                    .filter(|_| self.gallery.comparison.is_none()),
                |s, popup| s.child(self.source_panel(popup, window, cx)),
            )
            .when_some(self.gallery.enlarged.as_ref(), |s, viewer| {
                s.child(self.viewer(viewer, window, cx))
            })
            .when_some(self.gallery.editor.as_ref().filter(|_| !sidebar), |s, editor| {
                s.child(self.mark_editor(editor, window, cx))
            })
            .into_any_element()
    }
}
