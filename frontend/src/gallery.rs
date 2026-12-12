use super::*;

// Checklist items are already in template order with conditional fields removed.
fn required_shots(items: &[visit::Item]) -> Vec<(usize, &visit::PhotoSlot)> {
    items
        .iter()
        .enumerate()
        .filter(|(_, item)| {
            item.missing_required > 0
                && !matches!(
                    item.status,
                    visit::Status::NotApplicable | visit::Status::Conflict
                )
        })
        .flat_map(|(index, item)| {
            item.slots
                .iter()
                .filter(|slot| slot.required && item.slot_files(slot).is_empty())
                .map(move |slot| (index, slot))
        })
        .collect()
}

#[derive(Default)]
pub(super) struct GalleryState {
    pub selected: usize,
    pub origin: Pane,
    pub reference: Option<String>,
    pub editor: Option<crate::marks::Editor>,
    pub comparison: Option<crate::compare::Pair>,
    /// Deleting a photo from the comparison view, outside any checklist source.
    pub removal: Option<crate::photo_removal::Review>,
    /// The mark whose comment is hovered, keyed by photo id.
    pub hovered_mark: Option<(String, usize)>,
    pub enlarged: Option<Viewer>,
    pub notes: std::collections::HashMap<String, gpui::Entity<field_input::FieldInput>>,
    pub checks_open: bool,
    pub dismissed_details: bool,
    pub note_anchor: Option<gpui::ScrollAnchor>,
    pub scroll: ScrollHandle,
    pub strip: ScrollHandle,
}

#[derive(Clone)]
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
    pub(super) fn gallery_in_sidebar(&self) -> bool {
        self.nav.wide && self.nav.pane != Pane::Checklist
    }

    pub(super) fn open_gallery(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        // Keep the checklist in history when a photo opens from its evidence.
        win.focus(&self.focus.photo, cx);
        if !self.gallery_in_sidebar() {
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
        let selected =
            self.gallery_in_sidebar() && self.visit.photos[self.gallery.selected].key == key;
        let key = photo.key.clone();
        Some(
            button(
                SharedString::from(format!("photo-{slot}-{key}")),
                photo.with_check_label(format!("Open {slot}, {}", photo.file)),
            )
            .flex_shrink_0()
            .rounded_lg()
            .when(selected, |s| s.border_color(rgb(BLUE)))
            .when(!selected, |s| s.hover(|s| s.opacity(0.85)))
            .relative()
            .child(
                img(photo.image.clone())
                    .size(px(size))
                    .aspect_square()
                    .rounded_md()
                    .object_fit(ObjectFit::Cover),
            )
            .children(photo.photo_badge(size < 66.))
            .on_click(cx.listener(move |this, _, win, cx| this.open_photo_file(&key, win, cx))),
        )
    }

    pub(super) fn select_photo(&mut self, index: usize, cx: &mut Context<Self>) {
        self.gallery.selected = index;
        self.gallery.checks_open = false;
        self.gallery.dismissed_details = false;
        self.gallery.scroll.set_offset(Default::default());
        self.nav.scroll[Pane::Photos as usize].set_offset(Default::default());
        if let Some(viewer) = &mut self.gallery.enlarged {
            viewer.zoom = 1;
            viewer.scroll.set_offset(Default::default());
        }
        self.gallery
            .strip
            .scroll_to_item(self.visit.gallery_position(index));
        cx.notify();
    }

    pub(super) fn adjacent_photo(&self, step: isize) -> Option<usize> {
        let position = self
            .visit
            .gallery_position(self.gallery.selected)
            .checked_add_signed(step)?;
        self.visit.gallery_order.get(position).copied()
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
            .track_focus(&self.focus.photo)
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
            .track_scroll(&self.gallery.strip)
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
                    .gallery_order
                    .iter()
                    .enumerate()
                    .map(|(position, &index)| {
                        let item = &self.visit.photos[index];
                        div()
                            .id(("thumb", index))
                            .role(Role::Button)
                            .aria_label(item.with_check_label(format!(
                                "Photo {} of {}. {}",
                                position + 1,
                                self.visit.photos.len(),
                                item.slot.as_ref().unwrap_or(&item.file)
                            )))
                            .aria_selected(selected && index == self.gallery.selected)
                            .size(px(if compact { 68. } else { 72. }))
                            .flex_shrink_0()
                            .flex()
                            .items_center()
                            .justify_center()
                            .rounded_lg()
                            .border_2()
                            .border_color(if selected && index == self.gallery.selected {
                                rgb(BLUE).into()
                            } else {
                                gpui::transparent_black()
                            })
                            .relative()
                            .cursor_pointer()
                            .hover(|s| s.bg(rgb(TINT)))
                            .child(
                                img(item.image.clone())
                                    .size(px(if compact { 60. } else { 64. }))
                                    .aspect_square()
                                    .rounded_md()
                                    .object_fit(ObjectFit::Cover),
                            )
                            .children(item.photo_badge(compact))
                            .on_click(cx.listener(move |this, _, window, cx| {
                                window.focus(&this.focus.photo, cx);
                                this.select_photo(index, cx);
                                if !selected {
                                    this.set_pane(Pane::Photos, cx);
                                }
                            }))
                    }),
            )
    }

    fn empty_site_photos(&self, width: f32, cx: &mut Context<Self>) -> Div {
        let items = &self.visit.items;
        let shots = required_shots(items);
        let mut panel = div().w(px(width)).flex().flex_col().px_5().pb_4().child(
            div()
                .flex()
                .min_h(px(56.))
                .items_center()
                .justify_between()
                .child(heading("gallery-title", "Site photos", 2, 17.))
                .when(!shots.is_empty(), |s| {
                    s.child(label(format!("{} required", shots.len()), 14., MUTED))
                }),
        );
        if shots.is_empty() {
            return panel.child(label("No site photos yet", 15., MUTED).pt_2());
        }
        for group in shots.chunk_by(|(a, _), (b, _)| items[*a].section == items[*b].section) {
            let section = checklist_navigation::section_name(&items[group[0].0].section);
            panel = panel.child(
                label(section.to_owned(), 14., MUTED)
                    .font_weight(FontWeight::MEDIUM)
                    .pt_3()
                    .pb_1(),
            );
            for &(index, slot) in group {
                let name = items[index].capture_title.unwrap_or(&slot.title);
                panel = panel.child(
                    self.photo_action(index, slot, "Add photo", cx)
                        .w_full()
                        .min_h(px(52.))
                        .py_1()
                        .gap_3()
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(
                            div()
                                .size(px(34.))
                                .flex_shrink_0()
                                .rounded_lg()
                                .bg(rgb(TINT))
                                .flex()
                                .items_center()
                                .justify_center()
                                .child(icon(
                                    include_bytes!("../assets/icons/camera.svg"),
                                    17.,
                                    0x2350c8,
                                )),
                        )
                        .child(
                            label(name.to_owned(), 15., INK)
                                .line_height(px(21.))
                                .flex_1()
                                .min_w_0(),
                        )
                        .child(
                            label("Add", 14., 0x2350c8)
                                .font_weight(FontWeight::MEDIUM)
                                .px_2(),
                        ),
                );
            }
        }
        panel
    }

    pub(super) fn gallery(
        &self,
        width: f32,
        height: f32,
        compact: bool,
        window: &Window,
        cx: &mut Context<Self>,
    ) -> Div {
        let Some(photo) = self.visit.photos.get(self.gallery.selected) else {
            if self.nav.wide {
                return self.empty_site_photos(width, cx);
            }
            return div()
                .w_full()
                .h(px(height))
                .flex()
                .items_center()
                .justify_center()
                .child(label("No site photos yet", 15., MUTED));
        };
        // One photo can be filed under scaffolding and also resolve a PV question.
        let reviewing = self
            .checklist_state
            .review
            .as_ref()
            .filter(|_| self.nav.pane == Pane::Photos && self.gallery.origin == Pane::Checklist)
            .map(|r| &self.visit.items[r.index])
            .filter(|item| crate::checklist::photo_sources(item).contains(&photo.key.as_str()));
        let caption = reviewing.map_or_else(
            || self.visit.photo_subject(photo),
            |item| format!("Evidence · {}", crate::checklist_fields::detail_title(item)),
        );
        let inset = if compact { 16. } else { 20. };
        let main_image = photo
            .marked_image(
                width,
                height,
                "visit-photo",
                self.gallery
                    .hovered_mark
                    .as_ref()
                    .filter(|(id, _)| id == &photo.id)
                    .map(|(_, i)| *i),
            )
            .left(self.nav.swipe.offset(Surface::Photo, window, cx).x);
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
                    .when(self.nav.wide, |s| s.pl(px(inset)))
                    .when(!self.nav.wide, |s| {
                        s.pl_1().child(
                            back_button("Return from photos")
                                .on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
                        )
                    })
                    .pr_1()
                    .min_h(px(if self.nav.wide { 56. } else { 52. }))
                    .child(
                        heading("gallery-title", "Site photos", 2, 17.)
                            .flex_1()
                            .min_w_0(),
                    )
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .child(page_control(false))
                            .child(label(
                                format!(
                                    "{} / {}",
                                    self.visit.gallery_position(self.gallery.selected) + 1,
                                    self.visit.photos.len()
                                ),
                                13.,
                                MUTED,
                            ))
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
                    )
                    .children(
                        self.mark_action(
                            photo,
                            self.can_save() && self.media.mode == "idle",
                            cx,
                        )
                        .map(|pen| pen.absolute().bottom_3().left_3()),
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
                        label(caption, 16., INK)
                            .min_w_0()
                            .line_height(px(20.))
                            .when(!compact, |s| s.flex_1())
                            .font_weight(FontWeight::SEMIBOLD),
                    )
                    .child(
                        label(self.visit.photo_label(&photo.file), 13., MUTED)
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
        self.gallery.enlarged = Some(Viewer {
            zoom: 1,
            scroll: ScrollHandle::new(),
            trigger: win.focused(cx),
            focus: focus.clone(),
        });
        win.focus(&focus, cx);
        cx.notify();
    }

    pub(super) fn close_viewer(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        if let Some(viewer) = self.gallery.enlarged.take() {
            win.focus(viewer.trigger.as_ref().unwrap_or(&self.focus.root), cx);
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
        let offset = self.nav.swipe.offset(Surface::Viewer, win, cx);
        let photo = &self.visit.photos[self.gallery.selected];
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
            .track_focus(&self.focus.modal)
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
                                format!(
                                    "{} / {}",
                                    self.visit.gallery_position(self.gallery.selected) + 1,
                                    self.visit.photos.len()
                                ),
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
                                if let Some(viewer) = &mut this.gallery.enlarged {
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
                            && let Some(viewer) = &mut this.gallery.enlarged
                        {
                            let next = if viewer.zoom == 1 { 2 } else { 1 };
                            viewer.set_zoom(next, Some(ev.position()));
                            cx.notify();
                        }
                    }))
                    .child(
                        photo
                            .marked_image(
                                f32::from(width) * zoom,
                                f32::from(height) * zoom,
                                "zoom-image",
                                None,
                            )
                            .left(offset.x)
                            .top(offset.y),
                    ),
            )
    }

    pub(super) fn photo_index(&self, cx: &mut Context<Self>) -> Div {
        div()
            .flex()
            .flex_col()
            .p_4()
            .gap_1()
            .children(self.visit.gallery_order.iter().map(|&index| {
                let photo = &self.visit.photos[index];
                let active = index == self.gallery.selected;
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
                        img(photo.image.clone())
                            .size(px(44.))
                            .aspect_square()
                            .rounded_md()
                            .object_fit(ObjectFit::Cover),
                    )
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .min_w_0()
                            .child(label(self.visit.photo_subject(photo), 14., INK))
                            .child(label(
                                photo.with_check_label(self.visit.photo_label(&photo.file)),
                                12.,
                                MUTED,
                            )),
                    )
                    .on_click(cx.listener(move |this, _, _, cx| this.select_photo(index, cx)))
            }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_gallery_offers_only_required_unfilled_views_in_template_order() {
        let mut visit = Visit::load(0);
        let roof = visit.items.iter().position(|i| i.slots.len() == 2).unwrap();
        let item = &mut visit.items[roof];
        item.photos.clear();
        item.status = visit::Status::Missing;
        item.missing_required = 2;
        let offered = |items: &[visit::Item]| {
            required_shots(items)
                .into_iter()
                .filter(|(index, _)| *index == roof)
                .map(|(_, slot)| slot.title.clone())
                .collect::<Vec<_>>()
        };
        let first = item.slots[0].title.clone();
        let second = item.slots[1].title.clone();
        assert_eq!(offered(&visit.items), [first.clone(), second.clone()]);
        visit.items[roof]
            .photos
            .push((first, vec!["roof.jpg".into()]));
        assert_eq!(offered(&visit.items), [second]);
        visit.items[roof].slots[1].required = false;
        assert!(offered(&visit.items).is_empty());
        visit.items[roof].slots[1].required = true;
        for status in [visit::Status::NotApplicable, visit::Status::Conflict] {
            visit.items[roof].status = status;
            assert!(offered(&visit.items).is_empty());
        }
    }
}
