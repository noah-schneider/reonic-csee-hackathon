use gpui::{
    Anchor, Context, Div, FocusHandle, Focusable, FontWeight, Pixels, Point, Role, TextAlign,
    Window, anchored, div, prelude::*, px, relative, rgb, rgba,
};

use crate::checklist::{answer, source_count};
use crate::visit::Status;
use crate::{
    BLUE, INK, LINE, Landing, MUTED, Pane, Surface, TINT, WHITE, button, customer_reported,
    text_style,
};

pub(super) struct SourcePopup {
    index: usize,
    pub(super) editing: bool,
    selected_photo: Option<usize>,
    pub(super) slot: Option<String>,
    title: String,
    position: Point<Pixels>,
    trigger: Option<FocusHandle>,
    close_focus: FocusHandle,
    scroll: gpui::ScrollHandle,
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
        button(
            ("detail-value", index),
            format!("{question}, {value}. View answer and source"),
        )
        .w_full()
        .when(stack, |s| s.flex_col().items_start().gap_1())
        .when(!stack, |s| s.gap_3())
        .py_2()
        .rounded_md()
        .hover(|s| s.bg(rgb(TINT)))
        .child(
            text_style::body(title.to_owned(), MUTED)
                .when(!stack, |s| s.w(relative(0.42)))
                .min_w_0()
                .flex_shrink_0(),
        )
        .child(
            div()
                .when(!stack, |s| {
                    s.flex_1().items_end().text_align(TextAlign::Right)
                })
                .min_w_0()
                .flex()
                .flex_col()
                .gap(px(2.))
                .child(
                    div()
                        .font_weight(FontWeight::MEDIUM)
                        .child(self.linked_text(
                            ("detail-text", index),
                            value,
                            text_style::BODY,
                            text_style::LINK,
                            Some(index),
                            cx,
                        )),
                )
                .children(self.reported_pill(index))
                .when(customer_reported::checked(item), |s| {
                    s.child(text_style::meta("Checked on site"))
                })
                .when(item.uncited(), |s| s.child(text_style::meta("No source"))),
        )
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
        self.open_source_at(index, title, event.position(), window, cx);
    }

    pub(super) fn open_source_at(
        &mut self,
        index: usize,
        title: String,
        position: Point<Pixels>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let close_focus = cx.focus_handle().tab_stop(true);
        self.source_popup = Some(SourcePopup {
            index,
            editing: false,
            selected_photo: None,
            slot: None,
            title,
            position,
            trigger: window.focused(cx),
            close_focus: close_focus.clone(),
            scroll: gpui::ScrollHandle::new(),
        });
        window.focus(&close_focus, cx);
        cx.notify();
    }

    pub(super) fn close_source(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        if let Some(popup) = self.source_popup.take() {
            if popup.editing {
                self.field_inputs.remove(&self.visit.items[popup.index].id);
            }
            window.focus(popup.trigger.as_ref().unwrap_or(&self.root_focus), cx);
            cx.notify();
        }
    }

    fn slot_picker(&self, popup: &SourcePopup, cx: &mut Context<Self>) -> Div {
        use gpui::{ObjectFit, img};
        let index = popup.index;
        let Some(field) = popup.slot.clone() else {
            return div();
        };
        if let Some(ix) = popup.selected_photo {
            let photo = &self.visit.photos[ix];
            let key = photo.key.clone();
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
                .child(text_style::meta(self.visit.photo_label(&photo.file)))
                .child(
                    div()
                        .flex()
                        .items_center()
                        .justify_between()
                        .child(
                            button("choose-again", "Choose another photo")
                                .child(text_style::action("Choose another", text_style::LINK))
                                .on_click(cx.listener(|this, _, _, cx| {
                                    if let Some(popup) = &mut this.source_popup {
                                        popup.selected_photo = None;
                                    }
                                    cx.notify();
                                })),
                        )
                        .child(
                            button("use-photo", "Use photo")
                                .rounded_full()
                                .px_4()
                                .bg(rgb(INK))
                                .child(text_style::action("Use photo", WHITE))
                                .on_click(cx.listener(move |this, _, win, cx| {
                                    this.close_source(win, cx);
                                    this.save_photo(index, Some((&field, &key)), cx);
                                })),
                        ),
                );
        }
        let add = if cfg!(target_os = "ios") {
            "Camera or photo library"
        } else {
            "Add from device"
        };
        div()
            .flex()
            .flex_col()
            .gap_3()
            .when(crate::media::SUPPORTED, |s| {
                s.child(
                    button("capture-photo", add)
                        .rounded_full()
                        .justify_center()
                        .gap_2()
                        .bg(rgb(INK))
                        .child(crate::icon(
                            include_bytes!("../assets/icons/camera.svg"),
                            18.,
                            WHITE,
                        ))
                        .child(text_style::action(add, WHITE))
                        .on_click(cx.listener(move |this, _, win, cx| {
                            this.close_source(win, cx);
                            this.media_action("photos", &field, cx);
                        })),
                )
            })
            .when(!self.visit.photos.is_empty(), |s| {
                s.child(text_style::section("From this visit").pt_2())
            })
            .children(self.visit.photos.chunks(3).enumerate().map(|(row, group)| {
                div()
                    .flex()
                    .gap_2()
                    .children(group.iter().enumerate().map(|(col, photo)| {
                        let ix = row * 3 + col;
                        div()
                            .id(("pick-site-photo", ix))
                            .role(Role::Button)
                            .aria_label(format!("Preview {}", photo.file))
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
                            .on_click(cx.listener(move |this, _, win, cx| {
                                if let Some(popup) = &mut this.source_popup {
                                    popup.selected_photo = Some(ix);
                                    win.focus(&popup.close_focus, cx);
                                }
                                cx.notify();
                            }))
                    }))
                    .children((group.len()..3).map(|_| div().flex_1()))
            }))
    }

    pub(super) fn source_panel(
        &self,
        popup: &SourcePopup,
        window: &Window,
        cx: &mut Context<Self>,
    ) -> Div {
        let item = &self.visit.items[popup.index];
        let viewport = window.viewport_size();
        let insets = window.insets();
        let safe = insets.safe_area;
        let width = viewport.width - safe.left - safe.right;
        let keyboard = if insets.ime.bottom > safe.bottom {
            insets.ime.bottom
        } else {
            px(0.)
        };
        let available: f32 = (viewport.height - safe.top - safe.bottom.max(keyboard)).into();
        let sheet = width < px(600.) || keyboard > px(0.);

        let value = answer(item);
        let has_source = source_count(item) > 0;
        let editable =
            self.pane == Pane::Checklist && item.status == Status::Filled && self.can_save();
        let choices = item.choices().filter(|_| {
            self.pane == Pane::Checklist
                && self.can_save()
                && (item.status == Status::Filled || item.entered_at.is_some())
        });
        let picking = popup.slot.is_some();
        let content = div()
            .id("source-scroll")
            .track_scroll(&popup.scroll)
            .restrict_scroll_to_axis()
            .min_h_0()
            .overflow_y_scroll()
            .px_4()
            .pb_3()
            .when(!picking && !popup.editing, |s| {
                s.children(self.reported_notice(popup.index, cx))
            })
            .when(
                choices.is_none()
                    && !value.is_empty()
                    && !popup.editing
                    && item.status == Status::Filled,
                |s| {
                    s.child(div().pb_2().child(self.linked_text(
                        "popup-value",
                        value,
                        text_style::SECTION,
                        INK,
                        Some(popup.index),
                        cx,
                    )))
                },
            )
            .when_some(choices, |s, options| {
                s.child(self.choice_controls(popup.index, item, options, cx).mb_2())
            })
            .when(editable && item.text_rows().is_some(), |s| {
                let Some(input) = self.field_inputs.get(&item.id).cloned() else {
                    return s;
                };
                if popup.editing {
                    s.child(self.entry(&item.id, input, cx).pb_3())
                } else {
                    s.child(
                        button("edit-answer", "Edit answer")
                            .child(text_style::action("Edit answer", BLUE))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                if let Some(popup) = &mut this.source_popup {
                                    popup.editing = true;
                                    win.focus(&input.focus_handle(cx), cx);
                                    win.request_virtual_keyboard();
                                    cx.notify();
                                }
                            })),
                    )
                }
            })
            .when(picking, |s| s.child(self.slot_picker(popup, cx)))
            .when(
                !picking && item.status != Status::Filled && self.checklist_state.review.is_none(),
                |s| {
                    s.when_some(item.note.clone(), |s, note| {
                        s.child(div().pb_2().child(self.linked_text(
                            "popup-note",
                            note,
                            text_style::BODY,
                            MUTED,
                            Some(popup.index),
                            cx,
                        )))
                    })
                },
            )
            .when(!picking && !popup.editing, |s| {
                s.child(self.sources(popup.index, item, cx))
            })
            .when(
                !picking && !has_source && crate::checklist::is_open(item.status),
                |s| s.child(text_style::body("No source cited.", MUTED)),
            );
        let content = content.when(
            !picking
                && item.entered_at.is_some()
                && item.capture_slot.is_none()
                && !popup.editing
                && self.pane == Pane::Checklist
                && self.can_save(),
            |s| {
                let field = item.id.clone();
                let restore = if customer_reported::checked(item) {
                    "Undo check"
                } else {
                    "Restore visit answer"
                };
                s.child(
                    button("restore-answer", restore)
                        .self_start()
                        .px_2()
                        .child(text_style::action(restore, BLUE))
                        .on_click(cx.listener(move |this, _, win, cx| {
                            this.close_source(win, cx);
                            this.save_text_answer(&field, "", cx);
                        })),
                )
            },
        );
        let draggable = sheet && !popup.editing;
        let offset = self.swipe.offset(Surface::Sheet, window, cx);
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
            .aria_label(if picking {
                format!("Add photo for {}", popup.title)
            } else {
                format!("Sources for {}", popup.title)
            })
            .track_focus(&self.modal_focus)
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
                                text_style::title(popup.title.clone())
                                    .flex_1()
                                    .min_w_0()
                                    .py_2(),
                            )
                            .child(
                                button("close-source", "Close source")
                                    .track_focus(&popup.close_focus)
                                    .rounded_md()
                                    .justify_center()
                                    .px_2()
                                    .child(text_style::action("Close", BLUE))
                                    .on_click(
                                        cx.listener(|this, _, win, cx| this.close_source(win, cx)),
                                    ),
                            ),
                    ),
            )
            .child(content);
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
