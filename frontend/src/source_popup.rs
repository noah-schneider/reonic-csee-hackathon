use gpui::{
    Anchor, Context, Div, FocusHandle, Focusable, FontWeight, Pixels, Point, Role, TextAlign,
    Window, anchored, div, prelude::*, px, relative, rgb, rgba,
};

use crate::checklist::{answer, source_count};
use crate::visit::Status;
use crate::{BLUE, INK, LINE, Landing, MUTED, Surface, TINT, WHITE, button, label};

#[derive(Clone)]
pub(super) struct SourcePopup {
    pub(super) index: usize,
    pub(super) editing: bool,
    pub(super) selected_photo: Option<String>,
    pub(super) removal: Option<crate::photo_removal::Review>,
    pub(super) slot: Option<String>,
    title: String,
    position: Point<Pixels>,
    trigger: Option<FocusHandle>,
    close_focus: FocusHandle,
    pub(super) scroll: gpui::ScrollHandle,
}

impl Landing {
    pub(super) fn detail_row(
        &self,
        index: usize,
        title: &str,
        cx: &mut Context<Self>,
    ) -> gpui::Stateful<Div> {
        let item = &self.visit.items[index];
        let value = answer(item);
        let stack = value.chars().count() > 38;
        let question = item.title.clone();
        let chevron = || {
            crate::icon(
                include_bytes!("../assets/icons/chevron-right.svg"),
                14.,
                MUTED,
            )
        };
        button(
            ("detail-value", index),
            format!("{question}, {value}. View answer and source"),
        )
        .w_full()
        .when(stack, |s| s.flex_col().items_start().gap_1())
        .when(!stack, |s| s.gap_2())
        .py_2()
        .rounded_md()
        .hover(|s| s.bg(rgb(crate::NEUTRAL)))
        .child(
            div()
                .flex()
                .items_center()
                .when(!stack, |s| s.w(relative(0.42)))
                .when(stack, |s| s.w_full().gap_2())
                .flex_shrink_0()
                .child(
                    label(title.to_owned(), 14., MUTED)
                        .min_w_0()
                        .flex_1()
                        .line_height(px(20.)),
                )
                .when(stack, |s| s.child(chevron())),
        )
        .child(
            div()
                .when(!stack, |s| s.flex_1().text_align(TextAlign::Right))
                .min_w_0()
                .flex()
                .flex_col()
                .child(label(value, 15., crate::VALUE).line_height(px(20.)))
                .when(item.uncited(), |s| s.child(label("No source", 12., MUTED))),
        )
        .when(!stack, |s| s.child(chevron()))
        .on_click(cx.listener(move |this, event, win, cx| {
            this.open_source(index, question.clone(), event, win, cx);
        }))
    }

    pub(super) fn open_source(
        &mut self,
        index: usize,
        title: String,
        event: &gpui::ClickEvent,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if self.visit.items[index].text_rows().is_some() {
            self.ensure_field_inputs(window, cx);
        }
        let close_focus = cx.focus_handle().tab_stop(true);
        self.checklist_state.help_for = None;
        self.nav.source = Some(SourcePopup {
            index,
            editing: false,
            selected_photo: None,
            removal: None,
            slot: None,
            title,
            position: event.position(),
            trigger: window.focused(cx),
            close_focus: close_focus.clone(),
            scroll: gpui::ScrollHandle::new(),
        });
        window.focus(&close_focus, cx);
        cx.notify();
    }

    pub(super) fn close_source(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        if let Some(popup) = self.nav.source.take() {
            self.checklist_state.help_for = None;
            window.focus(popup.trigger.as_ref().unwrap_or(&self.focus.root), cx);
            cx.notify();
        }
    }

    fn slot_picker(&self, popup: &SourcePopup, cx: &mut Context<Self>) -> Div {
        use gpui::{ObjectFit, img};
        let index = popup.index;
        let Some(field) = popup.slot.clone() else {
            return div();
        };
        if let Some(ix) = popup
            .selected_photo
            .as_deref()
            .and_then(|k| self.visit.photos.iter().position(|p| p.key == k))
        {
            let photo = &self.visit.photos[ix];
            if let Some(review) = &popup.removal {
                return self.removal_panel(photo, review, cx);
            }
            let item = &self.visit.items[index];
            let linked = item
                .slots
                .iter()
                .any(|slot| slot.id == field && item.slot_files(slot).contains(&photo.key));
            let manage = self.manage_photo(photo, index, &field, linked, cx);
            let key = photo.key.clone();
            let evidence = field.starts_with("evidence:");
            let reuse = if evidence || linked {
                None
            } else {
                self.visit.assigned_elsewhere(photo, &field)
            };
            let confirm = if linked {
                "Keep photo"
            } else if reuse.is_some() {
                "Shows both views"
            } else if evidence {
                "Link to number"
            } else {
                "Use photo"
            };
            return div()
                .flex()
                .flex_col()
                .gap_2()
                .child(
                    img(photo.image.clone())
                        .w_full()
                        .h(px(226.))
                        .object_fit(ObjectFit::Contain)
                        .rounded_lg(),
                )
                .child(label(self.visit.photo_label(&photo.file), 13., MUTED).min_w_0().truncate())
                .children(self.photo_check(photo, cx))
                .when_some(reuse, |s, slot| s.child(label(
                    format!("Already used for “{slot}”. Only use it again if both views are clearly visible."),
                    14., crate::ATTENTION).line_height(px(20.)).p_2().rounded_md().bg(rgb(0xfff3e5))))
                .child(
                    div()
                        .flex()
                        .items_center()
                        .justify_between()
                        .child(
                            button("choose-again", "Choose another photo")
                                .child(label("Choose another", 14., crate::ACTION))
                                .on_click(cx.listener(|this, _, _, cx| {
                                    if let Some(popup) = &mut this.nav.source {
                                        popup.selected_photo = None;
                                    }
                                    cx.notify();
                                })),
                        )
                        .child(
                            button("use-photo", confirm)
                                .rounded_full()
                                .px_4()
                                .bg(rgb(INK))
                                .child(
                                    label(confirm, 14., WHITE).font_weight(FontWeight::MEDIUM),
                                )
                                .on_click(cx.listener(move |this, _, win, cx| {
                                    this.close_source(win, cx);
                                    if linked { return; }
                                    if let Some(id) = field.strip_prefix("evidence:") {
                                    this.remind(id.to_owned(), Some(crate::visit::Reminder { reason: "CHECK_PHOTO".into(), photo: Some(key.clone()) }), cx);
                                    this.select_photo(ix, cx);
                                } else {
                                    this.save_photo(index, Some((&field, &key)), cx);
                                }
                                })),
                        ),
                ).child(manage);
        }
        let item = &self.visit.items[index];
        div()
            .flex()
            .flex_col()
            .gap_3()
            .when(item.capture_title.is_some(), |s| {
                let key = crate::checklist::photo_sources(item).first().copied();
                s.when_some(
                    key.and_then(|k| self.photo_answer_button("Roof overview", k, 80., cx)),
                    |s, thumb| {
                        s.child(
                            div().flex().gap_3().items_center().child(thumb).child(
                                label("Show the seam up close.", 14., MUTED)
                                    .line_height(px(19.))
                                    .flex_1()
                                    .min_w_0(),
                            ),
                        )
                    },
                )
            })
            .children(self.photo_reminder(item, cx))
            .when(!self.visit.photos.is_empty(), |s| {
                s.child(
                    label("From this visit", 15., INK)
                        .font_weight(FontWeight::SEMIBOLD)
                        .pt_2(),
                )
            })
            .children(self.visit.gallery_order.chunks(3).map(|group| {
                div()
                    .flex()
                    .gap_2()
                    .children(group.iter().map(|&ix| {
                        let photo = &self.visit.photos[ix];
                        div()
                            .id(("pick-site-photo", ix))
                            .role(Role::Button)
                            .aria_label(photo.with_check_label(format!("Preview {}", photo.file)))
                            .relative()
                            .focusable()
                            .tab_stop(true)
                            .cursor_pointer()
                            .flex_1()
                            .min_w_0()
                            .aspect_square()
                            .overflow_hidden()
                            .rounded_lg()
                            .border_2()
                            .border_color(gpui::transparent_black())
                            .focus_visible(|s| s.border_color(rgb(BLUE)))
                            .hover(|s| s.border_color(rgb(BLUE)))
                            .child(
                                img(photo.image.clone())
                                    .size_full()
                                    .aspect_square()
                                    .rounded_md()
                                    .object_fit(ObjectFit::Cover),
                            )
                            .children(photo.photo_badge(false))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                if let Some(popup) = &mut this.nav.source {
                                    popup.selected_photo =
                                        this.visit.photos.get(ix).map(|p| p.key.clone());
                                    popup.scroll.set_offset(Default::default());
                                    win.focus(&popup.close_focus, cx);
                                }
                                cx.notify();
                            }))
                    }))
                    .children((group.len()..3).map(|_| div().flex_1()))
            }))
    }

    fn slot_capture_bar(&self, field: &str, cx: &mut Context<Self>) -> Div {
        let capture_button = |action: &'static str, title, symbol, primary| {
            let field = field.to_owned();
            let color = if primary { WHITE } else { INK };
            button(action, title)
                .flex_1()
                .justify_center()
                .gap_2()
                .min_h(px(48.))
                .rounded_full()
                .bg(rgb(if primary { INK } else { crate::NEUTRAL }))
                .child(crate::icon(symbol, 18., color))
                .child(label(title, 14., color).font_weight(FontWeight::MEDIUM))
                .on_click(cx.listener(move |this, _, win, cx| {
                    this.close_source(win, cx);
                    this.media_action(action, &field, cx);
                }))
        };
        let camera = crate::media::supports_camera_capture();
        div()
            .flex()
            .flex_shrink_0()
            .gap_2()
            .px_4()
            .py_3()
            .border_t_1()
            .border_color(rgb(LINE))
            .when(camera, |s| {
                s.child(capture_button(
                    "camera",
                    "Camera",
                    include_bytes!("../assets/icons/camera.svg"),
                    true,
                ))
            })
            .child(capture_button(
                "photo-library",
                "Photo library",
                include_bytes!("../assets/icons/photos.svg"),
                !camera,
            ))
    }

    /// Reuse the same answer, evidence and edit history whether it appears
    /// in a source sheet or alongside an observation in a field review.
    pub(super) fn answer_content(
        &self,
        index: usize,
        editing: bool,
        cx: &mut Context<Self>,
    ) -> Div {
        let item = &self.visit.items[index];
        let value = answer(item);
        let has_source = source_count(item) > 0;
        let editable = item.status == Status::Filled && self.can_save();
        let choices = item
            .choices()
            .filter(|_| item.status == Status::Filled || item.entered_at.is_some());
        let content = div()
            .flex()
            .flex_col()
            .w_full()
            .when(
                choices.is_none() && !value.is_empty() && !editing && item.status == Status::Filled,
                |s| s.child(label(value, 16., INK).line_height(px(22.)).pb_2()),
            )
            .when(!editing && self.nav.source.is_some(), |s| {
                s.children(self.field_help(item, true, cx))
            })
            .when_some(choices, |s, options| {
                s.child(self.choice_controls(index, item, options, cx).mb_2())
            })
            .when(editable && item.text_rows().is_some(), |s| {
                let Some(input) = self.checklist_state.inputs.get(&item.id).cloned() else {
                    return s;
                };
                if editing {
                    s.child(self.entry(item, input, cx).pb_3())
                } else {
                    s.child(
                        button("edit-answer", "Edit answer")
                            .child(label("Edit answer", 14., crate::ACTION))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                if let Some(popup) = &mut this.nav.source {
                                    popup.editing = true;
                                } else if let Some(review) = &mut this.checklist_state.review {
                                    review.editing_answer = true;
                                }
                                win.focus(&input.focus_handle(cx), cx);
                                win.request_virtual_keyboard();
                                cx.notify();
                            })),
                    )
                }
            })
            .when(
                item.status != Status::Filled && self.checklist_state.review.is_none(),
                |s| {
                    s.when_some(item.note.clone(), |s, note| {
                        s.child(
                            self.linked_text("answer-note", &note, 14., MUTED, cx)
                                .line_height(px(20.))
                                .pb_2(),
                        )
                    })
                },
            )
            .when(!editing, |s| {
                if self.nav.source.is_none()
                    && let Some(review) = &self.checklist_state.review
                    && review.index == index
                    && has_source
                {
                    s.children(self.review_evidence(review, cx))
                } else {
                    s.child(self.sources(index, item, cx))
                }
            })
            .when(!has_source && crate::checklist::is_open(item.status), |s| {
                s.child(label("No source cited.", 14., MUTED))
            });
        let content = content.when(item.checked() && item.was_conflict(), |s| {
            s.children(
                self.visit
                    .notes
                    .iter()
                    .filter(|n| {
                        n.level.eq_ignore_ascii_case("high")
                            && self.visit.flag_targets(&n.text).contains(&index)
                    })
                    .enumerate()
                    .map(|(i, n)| {
                        self.linked_text(("answer-risk", i), &n.text, 14., INK, cx)
                            .line_height(px(20.))
                            .py_2()
                    }),
            )
        });
        content.when(
            item.entered_at.is_some() && item.capture_slot.is_none() && !editing && self.can_save(),
            |s| {
                let field = item.id.clone();
                let reopen = matches!(item.initial_status(), Status::Conflict | Status::NeedsHuman);
                let previous = item.recorded_values().join(" · ");
                let (detail, action) = match item.initial_status() {
                    Status::Missing | Status::NotApplicable => {
                        ("No previous answer".to_owned(), "Remove my answer")
                    }
                    Status::Conflict => (
                        "The original sources disagree".to_owned(),
                        "Reopen conflict",
                    ),
                    Status::NeedsHuman => (
                        "The original answer needs review".to_owned(),
                        "Reopen review",
                    ),
                    Status::Filled if previous.is_empty() => {
                        ("No options selected".into(), "Restore original selection")
                    }
                    Status::Filled => (previous, "Restore original answer"),
                };
                s.child(
                    div()
                        .flex()
                        .flex_col()
                        .items_start()
                        .pt_3()
                        .border_t_1()
                        .border_color(rgb(LINE))
                        .child(label("Before your edit", 13., MUTED))
                        .child(label(detail, 15., INK).line_height(px(21.)).pt_1())
                        .child(
                            button("restore-answer", action)
                                .rounded_md()
                                .hover(|s| s.bg(rgb(TINT)))
                                .child(label(action, 14., crate::ACTION))
                                .on_click(cx.listener(move |this, _, win, cx| {
                                    this.close_source(win, cx);
                                    if reopen {
                                        this.review_field(index, None, win, cx);
                                    }
                                    this.save_text_answer(&field, "", cx);
                                })),
                        ),
                )
            },
        )
    }

    pub(super) fn source_panel(
        &self,
        popup: &SourcePopup,
        window: &Window,
        cx: &mut Context<Self>,
    ) -> Div {
        let viewport = window.viewport_size();
        let insets = window.insets();
        let safe = insets.safe_area;
        let width = viewport.width - safe.left - safe.right;
        let keyboard = (crate::keyboard_inset(window) - safe.bottom).max(px(0.));
        let available: f32 = (viewport.height - safe.top - safe.bottom - keyboard).into();
        let sheet = width < px(600.) || keyboard > px(0.);

        let picking = popup.slot.is_some();
        let choosing_photo = crate::media::SUPPORTED
            && picking
            && !self.visit.photos.iter().any(|photo| {
                popup
                    .selected_photo
                    .as_ref()
                    .is_some_and(|key| *key == photo.key)
            });
        let content = div()
            .id("source-scroll")
            .track_scroll(&popup.scroll)
            .restrict_scroll_to_axis()
            .min_h_0()
            .overflow_y_scroll()
            .px_4()
            .pb_3()
            .child(if picking {
                self.slot_picker(popup, cx)
            } else {
                self.answer_content(popup.index, popup.editing, cx)
            });
        let draggable = sheet && !popup.editing;
        let offset = self.nav.swipe.offset(Surface::Sheet, window, cx);
        let panel = div()
            .id("source-dialog")
            .when(draggable, |s| {
                let scroll = popup.scroll.clone();
                s.on_scroll(cx.listener(move |this, event: &gpui::ScrollEvent, win, cx| {
                    // Pull from the title, or from the content once it is at the top.
                    if event.touch_phase == gpui::TouchPhase::Started
                        && event.position.y >= scroll.bounds().origin.y
                        && (scroll.offset().y < px(0.) ||
                            !matches!(event.delta, gpui::ScrollDelta::Pixels(p) if p.y > p.x.abs()))
                    {
                        return;
                    }
                    this.pan(Surface::Sheet, event, win, cx);
                }))
            })
            .when(!popup.editing, |s| {
                s.on_back_gesture(cx.listener(Self::edge_back))
            })
            .role(Role::Dialog)
            .aria_label(if popup.removal.is_some() {
                "Review photo links".to_owned()
            } else if picking {
                format!("Add photo for {}", popup.title)
            } else {
                format!("Sources for {}", popup.title)
            })
            .track_focus(&self.focus.modal)
            .occlude()
            .flex()
            .flex_col()
            .bg(rgb(WHITE))
            .border_1()
            .border_color(rgb(LINE))
            .shadow_lg()
            .max_h(px(available * if sheet { 0.80 } else { 0.72 }))
            .child(
                div()
                    .flex()
                    .flex_col()
                    .flex_shrink_0()
                    .when(draggable, |s| {
                        s.child(
                            div()
                                .mt_2()
                                .mx_auto()
                                .w(px(36.))
                                .h(px(5.))
                                .rounded_full()
                                .bg(rgb(0xc5c5ca)),
                        )
                    })
                    .child(
                        div()
                            .flex()
                            .items_start()
                            .gap_3()
                            .px_4()
                            .pt_2()
                            .flex_shrink_0()
                            .child(
                                label(
                                    if popup.removal.is_some() {
                                        "Delete from visit?".to_owned()
                                    } else {
                                        popup.title.clone()
                                    },
                                    17.,
                                    INK,
                                )
                                .font_weight(FontWeight::SEMIBOLD)
                                .flex_1()
                                .min_w_0()
                                .py_2()
                                .line_height(px(22.)),
                            )
                            .child(
                                button("close-source", "Close source")
                                    .track_focus(&popup.close_focus)
                                    .rounded_md()
                                    .justify_center()
                                    .px_2()
                                    .child(label("Close", 14., crate::ACTION))
                                    .on_click(
                                        cx.listener(|this, _, win, cx| this.close_source(win, cx)),
                                    ),
                            ),
                    ),
            )
            .child(content)
            .when(choosing_photo, |s| {
                s.children(
                    popup
                        .slot
                        .as_deref()
                        .map(|field| self.slot_capture_bar(field, cx)),
                )
            });
        let surface = if sheet {
            panel
                .absolute()
                .bottom(keyboard - offset.y)
                .left_0()
                .right_0()
                .rounded_t_xl()
                .pb(if keyboard > px(0.) {
                    px(0.)
                } else {
                    safe.bottom
                })
                .into_any_element()
        } else {
            anchored()
                .anchor(Anchor::TopRight)
                .position(popup.position)
                .snap_to_window_with_margin(px(12.))
                .child(panel.w(px(416.)).rounded_xl())
                .into_any_element()
        };
        div()
            .absolute()
            .inset_0()
            .child(
                div()
                    .id("source-backdrop")
                    .when(!popup.editing, |s| {
                        s.on_back_gesture(cx.listener(Self::edge_back))
                    })
                    .when(draggable, |s| {
                        s.on_scroll(cx.listener(|this, ev: &gpui::ScrollEvent, win, cx| {
                            // The sheet can move below the initial touch while being pulled down.
                            if ev.touch_phase != gpui::TouchPhase::Started {
                                this.pan(Surface::Sheet, ev, win, cx);
                            }
                        }))
                    })
                    .absolute()
                    .inset_0()
                    .occlude()
                    .when(sheet, |s| s.bg(rgba(0x1b1d2029)))
                    .on_click(cx.listener(|this, _, win, cx| this.close_source(win, cx))),
            )
            .child(surface)
    }
}
