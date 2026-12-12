use super::*;

pub(super) struct Viewer {
    zoom: usize,
    scroll: ScrollHandle,
    trigger: Option<FocusHandle>,
    focus: FocusHandle,
}

impl Viewer {
    fn set_zoom(&mut self, zoom: usize, target: Option<gpui::Point<gpui::Pixels>>) {
        let bounds = self.scroll.bounds();
        let center = gpui::point(bounds.size.width / 2., bounds.size.height / 2.);
        let ratio = zoom as f32 / self.zoom as f32;
        self.scroll.set_offset(
            center - (target.map_or(center, |p| p - bounds.origin) - self.scroll.offset()) * ratio,
        );
        self.zoom = zoom;
    }
}

impl Landing {
    pub(super) fn open_gallery(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        // The triggering field leaves the focus tree on narrow screens.
        win.focus(&self.photo_focus, cx);
        if !self.wide {
            self.set_pane(Pane::Photos, cx);
        }
    }

    pub(super) fn open_photo_file(&mut self, file: &str, win: &mut Window, cx: &mut Context<Self>) {
        if let Some(index) = self.visit.photos.iter().position(|p| p.key == file) {
            self.select_photo(index, cx);
            self.close_source(win, cx);
            self.open_gallery(win, cx);
        }
    }

    pub(super) fn photo_answer_button(
        &self,
        slot: &str,
        key: &str,
        size: f32,
        cx: &mut Context<Self>,
    ) -> Option<Stateful<Div>> {
        let photo = self.visit.photos.iter().find(|p| p.key == key)?;
        let selected = self.wide && self.visit.photos[self.photo].key == key;
        let key = photo.key.clone();
        Some(
            button(
                SharedString::from(format!("photo-{slot}-{key}")),
                format!("Open {slot}, {}", photo.file),
            )
            .flex_shrink_0()
            .rounded_lg()
            .when(selected, |s| s.border_color(rgb(BLUE)))
            .when(!selected, |s| s.hover(|s| s.opacity(0.85)))
            .child(
                img(photo.image.clone())
                    .size(px(size))
                    .aspect_square()
                    .rounded_md()
                    .object_fit(ObjectFit::Cover),
            )
            .on_click(cx.listener(move |this, _, win, cx| this.open_photo_file(&key, win, cx))),
        )
    }

    pub(super) fn select_photo(&mut self, index: usize, cx: &mut Context<Self>) {
        self.photo = index;
        self.photo_checks_open = false;
        self.gallery_scroll.set_offset(Default::default());
        self.pane_scroll[Pane::Photos as usize].set_offset(Default::default());
        if let Some(viewer) = &mut self.enlarged {
            viewer.zoom = 1;
            viewer.scroll.set_offset(Default::default());
        }
        self.strip_scroll.scroll_to_item(index);
        cx.notify();
    }

    pub(super) fn adjacent_photo(&self, step: isize) -> Option<usize> {
        self.photo
            .checked_add_signed(step)
            .filter(|&i| i < self.visit.photos.len())
    }

    fn step_photo(&mut self, step: isize, cx: &mut Context<Self>) {
        if let Some(index) = self.adjacent_photo(step) {
            self.select_photo(index, cx);
        }
    }

    pub(super) fn photo_strip(
        &self,
        compact: bool,
        inset: f32,
        selected: bool,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        div()
            .id("photo-strip")
            .key_context("PhotoGallery")
            .track_focus(&self.photo_focus)
            .role(Role::Group)
            .aria_label("Site photos. Use left and right arrow keys to browse.")
            .flex()
            .min_w_0()
            .gap_1()
            .px(px(inset - 4.))
            .py_2()
            .overflow_x_scroll()
            .restrict_scroll_to_axis()
            .on_scroll(|event, _, cx| {
                if matches!(event.delta, gpui::ScrollDelta::Pixels(p) if p.x.abs() >= p.y.abs()) {
                    cx.stop_propagation();
                }
            })
            .track_scroll(&self.strip_scroll)
            .focus_visible(|s| s.bg(rgb(TINT)))
            .on_action(cx.listener(move |this, _: &PreviousPhoto, _, cx| {
                this.step_photo(-1, cx);
                if !selected {
                    this.set_pane(Pane::Photos, cx);
                }
            }))
            .on_action(cx.listener(move |this, _: &NextPhoto, _, cx| {
                this.step_photo(1, cx);
                if !selected {
                    this.set_pane(Pane::Photos, cx);
                }
            }))
            .children(
                self.visit
                    .photos
                    .iter()
                    .enumerate()
                    .filter(|(index, _)| {
                        self.photo_review.show_similar
                            || *index == self.photo
                            || !self.visit.similar(*index)
                    })
                    .map(|(index, item)| {
                        let check = self.visit.photo_check(index);
                        div()
                            .id(("thumb", index))
                            .relative()
                            .role(Role::Button)
                            .aria_label(format!(
                                "Photo {} of {}. {}{}",
                                index + 1,
                                self.visit.photos.len(),
                                item.slot.as_ref().unwrap_or(&item.file),
                                check
                                    .as_ref()
                                    .map(|c| format!(". {}", c.level.label()))
                                    .unwrap_or_default()
                            ))
                            .aria_selected(selected && index == self.photo)
                            .size(px(if compact { 68. } else { 72. }))
                            .flex_shrink_0()
                            .flex()
                            .items_center()
                            .justify_center()
                            .rounded_lg()
                            .border_2()
                            .border_color(if selected && index == self.photo {
                                rgb(BLUE).into()
                            } else {
                                gpui::transparent_black()
                            })
                            .cursor_pointer()
                            .hover(|s| s.bg(rgb(TINT)))
                            .child(
                                img(item.image.clone())
                                    .size(px(if compact { 60. } else { 64. }))
                                    .aspect_square()
                                    .rounded_md()
                                    .object_fit(ObjectFit::Cover),
                            )
                            .when_some(check, |s, check| {
                                s.child(crate::photo_checks::badge(check.level, 14.))
                            })
                            .on_click(cx.listener(move |this, _, window, cx| {
                                window.focus(&this.photo_focus, cx);
                                this.select_photo(index, cx);
                                if !selected {
                                    this.set_pane(Pane::Photos, cx);
                                }
                            }))
                    }),
            )
            .children(self.similar_toggle(compact, cx))
    }

    /// Repeated shots stay in the visit behind one tile at the end of the strip.
    fn similar_toggle(&self, compact: bool, cx: &mut Context<Self>) -> Option<Stateful<Div>> {
        let similar = (0..self.visit.photos.len())
            .filter(|&i| self.visit.similar(i))
            .count();
        if similar == 0 {
            return None;
        }
        let open = self.photo_review.show_similar;
        let name = if open {
            "Hide similar photos".to_owned()
        } else if similar == 1 {
            "1 more photo".to_owned()
        } else {
            format!("{similar} more photos")
        };
        let size = if compact { 68. } else { 72. };
        Some(
            button("similar-photos", name)
                .aria_expanded(open)
                .size(px(size))
                .min_h(px(size))
                .flex_shrink_0()
                .flex_col()
                .justify_center()
                .rounded_lg()
                .bg(rgb(0xf4f4f5))
                .hover(|s| s.bg(rgb(TINT)))
                .child(crate::text_style::action(
                    if open {
                        "Less".to_owned()
                    } else {
                        format!("+{similar}")
                    },
                    INK,
                ))
                .child(crate::text_style::meta("similar"))
                .on_click(cx.listener(move |this, _, _, cx| {
                    this.photo_review.show_similar = !open;
                    cx.notify();
                })),
        )
    }

    pub(super) fn gallery(
        &self,
        width: f32,
        height: f32,
        compact: bool,
        window: &Window,
        cx: &mut Context<Self>,
    ) -> Div {
        let Some(photo) = self.visit.photos.get(self.photo) else {
            return div()
                .w_full()
                .h(px(height))
                .flex()
                .items_center()
                .justify_center()
                .child(crate::text_style::body("No site photos yet", MUTED));
        };
        // One photo can be filed under scaffolding and also resolve a PV question.
        let reviewing = self
            .checklist_state
            .review
            .as_ref()
            .filter(|_| {
                self.pane == Pane::Checklist
                    || (self.pane == Pane::Photos && self.photo_origin == Pane::Checklist)
            })
            .map(|r| &self.visit.items[r.index])
            .filter(|item| crate::checklist::photo_sources(item).contains(&photo.key.as_str()));
        let caption = reviewing.map_or_else(
            || self.visit.photo_subject(photo),
            |item| format!("Evidence · {}", crate::checklist_fields::detail_title(item)),
        );
        let inset = if compact { 16. } else { 20. };
        let main_image = img(photo.image.clone())
            .w(px(width))
            .h(px(height))
            .aspect_ratio(width / height)
            .object_fit(ObjectFit::Contain)
            .relative()
            .left(self.swipe.offset(Surface::Photo, window, cx).x)
            .id("visit-photo")
            .role(Role::Image)
            .aria_label(photo.caption.clone());
        let page_control = |next: bool| {
            let (id, name, arrow, step) = if next {
                (
                    "next-photo",
                    "Next site photo",
                    include_bytes!("../assets/icons/chevron-right.svg").as_slice(),
                    1,
                )
            } else {
                (
                    "previous-photo",
                    "Previous site photo",
                    include_bytes!("../assets/icons/chevron-left.svg").as_slice(),
                    -1,
                )
            };
            button(id, name)
                .size(px(44.))
                .rounded_md()
                .justify_center()
                .child(icon(arrow, 17., INK))
                .when(self.adjacent_photo(step).is_none(), |s| {
                    s.opacity(0.3).tab_stop(false).cursor_default()
                })
                .when(self.adjacent_photo(step).is_some(), |s| {
                    s.hover(|s| s.bg(rgb(TINT)))
                        .on_click(cx.listener(move |this, _, _, cx| this.step_photo(step, cx)))
                })
        };
        div()
            .w(px(width))
            .min_w_0()
            .flex_shrink_0()
            .flex()
            .flex_col()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap_2()
                    .when(self.wide, |s| s.pl(px(inset)))
                    .when(!self.wide, |s| {
                        s.pl_1().child(
                            back_button("Return from photos")
                                .on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
                        )
                    })
                    .pr_1()
                    .min_h(px(if self.wide { 56. } else { 52. }))
                    .child(
                        heading("gallery-title", "Site photos", 2, crate::text_style::TITLE)
                            .flex_1()
                            .min_w_0(),
                    )
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .child(page_control(false))
                            .child(crate::text_style::meta(format!(
                                "{} / {}",
                                self.photo + 1,
                                self.visit.photos.len()
                            )))
                            .child(page_control(true)),
                    ),
            )
            .child(
                div()
                    .w(px(width))
                    .h(px(height))
                    .overflow_hidden()
                    .relative()
                    .bg(rgb(0xf4f4f5))
                    .on_scroll(
                        cx.listener(|this, event, win, cx| {
                            this.pan(Surface::Photo, event, win, cx)
                        }),
                    )
                    .child(main_image)
                    .child(
                        div()
                            .id("expand-photo")
                            .absolute()
                            .inset_0()
                            .role(Role::Button)
                            .aria_label(format!("Enlarge {}", photo.file))
                            .focusable()
                            .tab_stop(true)
                            .cursor_pointer()
                            .border_2()
                            .border_color(gpui::transparent_black())
                            .focus_visible(|s| s.border_color(rgb(BLUE)))
                            .child(
                                div()
                                    .absolute()
                                    .bottom_3()
                                    .right_3()
                                    .size(px(44.))
                                    .rounded_full()
                                    .flex()
                                    .items_center()
                                    .justify_center()
                                    .bg(rgba(0xffffffef))
                                    .shadow_sm()
                                    .child(icon(
                                        include_bytes!("../assets/icons/expand.svg"),
                                        19.,
                                        INK,
                                    )),
                            )
                            .on_click(cx.listener(|this, _, win, cx| this.enlarge_photo(win, cx))),
                    ),
            )
            .child(
                div()
                    .mx(px(inset))
                    .pt_3()
                    .flex()
                    // A long slot name must not push the filmstrip away from the thumb.
                    .when(compact, |s| s.flex_col().gap(px(2.)).min_h(px(56.)))
                    .when(!compact, |s| s.items_center().gap_2())
                    .child(
                        crate::text_style::section(caption)
                            .min_w_0()
                            .when(!compact, |s| s.flex_1()),
                    )
                    .child(
                        crate::text_style::meta(self.visit.photo_label(&photo.file))
                            .min_w_0()
                            .truncate()
                            .when(!compact, |s| s.max_w(gpui::relative(0.42))),
                    ),
            )
            .child(self.photo_strip(compact, inset, true, cx))
            .child(self.photo_details(photo, cx).px(px(inset)))
    }

    pub(super) fn enlarge_photo(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        let focus = cx.focus_handle().tab_stop(true);
        self.enlarged = Some(Viewer {
            zoom: 1,
            scroll: ScrollHandle::new(),
            trigger: win.focused(cx),
            focus: focus.clone(),
        });
        win.focus(&focus, cx);
        cx.notify();
    }

    pub(super) fn close_viewer(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        if let Some(viewer) = self.enlarged.take() {
            win.focus(viewer.trigger.as_ref().unwrap_or(&self.root_focus), cx);
            cx.notify();
        }
    }

    pub(super) fn viewer(
        &self,
        viewer: &Viewer,
        win: &Window,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let safe = win.insets().safe_area;
        let size = win.viewport_size();
        let width = size.width - safe.left - safe.right;
        let height = size.height - safe.top - safe.bottom - px(56.);
        let zoom = viewer.zoom as f32;
        let offset = self.swipe.offset(Surface::Viewer, win, cx);
        let photo = &self.visit.photos[self.photo];
        let tool = |id, name: &'static str| {
            button(id, name)
                .min_w(px(44.))
                .justify_center()
                .rounded_lg()
                .hover(|s| s.bg(rgb(MUTED)))
        };
        let arrow = |next| {
            let (id, name, svg, step) = if next {
                (
                    "viewer-next",
                    "Next photo",
                    include_bytes!("../assets/icons/chevron-right.svg").as_slice(),
                    1,
                )
            } else {
                (
                    "viewer-prev",
                    "Previous photo",
                    include_bytes!("../assets/icons/chevron-left.svg").as_slice(),
                    -1,
                )
            };
            tool(id, name)
                .child(icon(svg, 20., WHITE))
                .when(self.adjacent_photo(step).is_none(), |s| {
                    s.opacity(0.3).tab_stop(false).cursor_default()
                })
                .when(self.adjacent_photo(step).is_some(), |s| {
                    s.on_click(cx.listener(move |this, _, _, cx| this.step_photo(step, cx)))
                })
        };
        div()
            .id("photo-viewer")
            .on_back_gesture(cx.listener(Self::edge_back))
            .track_focus(&self.modal_focus)
            .role(Role::Dialog)
            .aria_label(format!("Photo viewer, {}", photo.file))
            .absolute()
            .inset_0()
            .occlude()
            .bg(rgb(INK))
            .pt(safe.top)
            .pb(safe.bottom)
            .pl(safe.left)
            .pr(safe.right)
            .flex()
            .flex_col()
            .key_context("PhotoGallery")
            .on_action(cx.listener(|this, _: &PreviousPhoto, _, cx| this.step_photo(-1, cx)))
            .on_action(cx.listener(|this, _: &NextPhoto, _, cx| this.step_photo(1, cx)))
            .child(
                div()
                    .flex()
                    .px_2()
                    .h(px(56.))
                    .flex_shrink_0()
                    .items_center()
                    .justify_between()
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .child(arrow(false))
                            .child(label(
                                format!("{} / {}", self.photo + 1, self.visit.photos.len()),
                                14.,
                                WHITE,
                            ))
                            .child(arrow(true)),
                    )
                    .when(width > px(600.), |s| {
                        s.child(
                            label(self.visit.photo_label(&photo.file), 14., WHITE)
                                .min_w_0()
                                .truncate(),
                        )
                    })
                    .child(
                        tool("zoom", "Change zoom")
                            .px_2()
                            .bg(rgb(0x52525b))
                            .child(label(format!("{}×", viewer.zoom), 15., WHITE))
                            .on_click(cx.listener(|this, _, _, cx| {
                                if let Some(viewer) = &mut this.enlarged {
                                    viewer.set_zoom(
                                        if viewer.zoom == 4 { 1 } else { viewer.zoom * 2 },
                                        None,
                                    );
                                    cx.notify();
                                }
                            })),
                    )
                    .child(
                        tool("viewer-done", "Close photo viewer")
                            .track_focus(&viewer.focus)
                            .px_2()
                            .child(label("Done", 15., WHITE).font_weight(FontWeight::SEMIBOLD))
                            .on_click(cx.listener(|this, _, win, cx| this.close_viewer(win, cx))),
                    ),
            )
            .child(
                div()
                    .id("zoom-scroll")
                    .w(width)
                    .h(height)
                    .when(viewer.zoom == 1, |s| {
                        s.overflow_hidden()
                            .on_scroll(cx.listener(|this, event, win, cx| {
                                this.pan(Surface::Viewer, event, win, cx)
                            }))
                    })
                    .when(viewer.zoom > 1, |s| s.overflow_scroll())
                    .track_scroll(&viewer.scroll)
                    .on_click(cx.listener(|this, ev: &gpui::ClickEvent, _, cx| {
                        if ev.click_count() == 2
                            && let Some(viewer) = &mut this.enlarged
                        {
                            let next = if viewer.zoom == 1 { 2 } else { 1 };
                            viewer.set_zoom(next, Some(ev.position()));
                            cx.notify();
                        }
                    }))
                    .child(
                        img(photo.image.clone())
                            .relative()
                            .left(offset.x)
                            .top(offset.y)
                            .w(width * zoom)
                            .h(height * zoom)
                            .aspect_ratio(f32::from(width) / f32::from(height))
                            .object_fit(ObjectFit::Contain)
                            .id("zoom-image")
                            .role(Role::Image)
                            .aria_label(photo.caption.clone()),
                    ),
            )
    }

    pub(super) fn photo_index(&self, cx: &mut Context<Self>) -> Div {
        div()
            .flex()
            .flex_col()
            .p_4()
            .gap_1()
            .children(self.visit.photos.iter().enumerate().map(|(index, photo)| {
                let active = index == self.photo;
                div()
                    .id(("photo-file", index))
                    .role(Role::Button)
                    .aria_label(self.visit.photo_label(&photo.file))
                    .aria_selected(active)
                    .focusable()
                    .tab_stop(true)
                    .cursor_pointer()
                    .flex()
                    .items_center()
                    .gap_3()
                    .p_2()
                    .rounded_md()
                    .border_2()
                    .border_color(gpui::transparent_black())
                    .focus_visible(|s| s.border_color(rgb(BLUE)))
                    .when(active, |s| s.bg(rgb(TINT)))
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(
                        div()
                            .relative()
                            .child(
                                img(photo.image.clone())
                                    .size(px(44.))
                                    .aspect_square()
                                    .rounded_md()
                                    .object_fit(ObjectFit::Cover),
                            )
                            .when_some(self.visit.photo_check(index), |s, check| {
                                s.child(
                                    crate::photo_checks::badge(check.level, 12.)
                                        .top(px(-3.))
                                        .right(px(-3.)),
                                )
                            }),
                    )
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .min_w_0()
                            .child(crate::text_style::body(
                                self.visit.photo_subject(photo),
                                INK,
                            ))
                            .child(crate::text_style::meta(self.visit.photo_label(&photo.file))),
                    )
                    .on_click(cx.listener(move |this, _, _, cx| this.select_photo(index, cx)))
            }))
    }
}
