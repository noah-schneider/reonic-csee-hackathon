//! Position annotations on the contained original, excluding any letterbox margins.
mod lasso;
use crate::{
    BLUE, INK, LINE, Landing, MUTED, TINT, WHITE, button,
    field_input::FieldInput,
    icon, label,
    visit::{Photo, Visit},
};
use gpui::{
    ClickEvent, Context, Div, Entity, FocusHandle, FontWeight, KeyDownEvent, ObjectFit, Pixels,
    Point, Role, Stateful, Window, div, img, prelude::*, px, rgb, rgba,
};
use gpui::{MouseButton, MouseDownEvent, MouseMoveEvent, MouseUpEvent, TouchDragEvent, TouchPhase};
use lasso::{Lasso, Vertex};
use serde::{Deserialize, Serialize};
use std::{cell::Cell, rc::Rc};

#[derive(Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub(super) struct Annotations {
    width: Option<u32>,
    height: Option<u32>,
    marks_version: u64,
    pub marks: Vec<Mark>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub(super) struct Mark {
    #[serde(flatten)]
    area: Area,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    points: Vec<Vertex>,
    comment: String,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
struct Area {
    x: f64,
    y: f64,
    width: f64,
    height: f64,
}

type Corner = (f64, f64);

impl Area {
    fn centered() -> Self {
        Self {
            x: 0.3,
            y: 0.3,
            width: 0.4,
            height: 0.4,
        }
    }
    fn between(a: Corner, b: Corner) -> Option<Self> {
        let (x, y) = (a.0.min(b.0), a.1.min(b.1));
        let (width, height) = ((a.0 - b.0).abs(), (a.1 - b.1).abs());
        (width >= 0.005 && height >= 0.005).then_some(Self {
            x,
            y,
            width,
            height,
        })
    }
    fn adjust(&mut self, dx: f64, dy: f64, resize: bool) {
        if resize {
            self.width = (self.width + dx).clamp(0.005_f64.min(1. - self.x), 1. - self.x);
            self.height = (self.height + dy).clamp(0.005_f64.min(1. - self.y), 1. - self.y);
        } else {
            self.x = (self.x + dx).clamp(0., 1. - self.width);
            self.y = (self.y + dy).clamp(0., 1. - self.height);
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
struct Frame {
    left: f32,
    top: f32,
    w: f32,
    h: f32,
}
impl Frame {
    fn fit(image: (u32, u32), w: f32, h: f32) -> Option<Self> {
        if image.0 == 0 || image.1 == 0 || w <= 0. || h <= 0. {
            return None;
        }
        let scale = (w / image.0 as f32).min(h / image.1 as f32);
        let (width, height) = (scale * image.0 as f32, scale * image.1 as f32);
        Some(Self {
            left: (w - width) / 2.,
            top: (h - height) / 2.,
            w: width,
            h: height,
        })
    }
    fn point(self, x: f32, y: f32) -> Option<Corner> {
        let (x, y) = ((x - self.left) / self.w, (y - self.top) / self.h);
        ((0.0..=1.0).contains(&x) && (0.0..=1.0).contains(&y)).then_some((x as f64, y as f64))
    }
    fn project(self, area: Area) -> Self {
        Self {
            left: self.left + area.x as f32 * self.w,
            top: self.top + area.y as f32 * self.h,
            w: self.w * area.width as f32,
            h: self.h * area.height as f32,
        }
    }
    fn draw(self, area: Area, number: usize) -> Div {
        let r = self.project(area);
        div()
            .absolute()
            .left(px(r.left))
            .top(px(r.top))
            .w(px(r.w))
            .h(px(r.h))
            .border_1()
            .border_color(rgb(INK))
            .child(
                div()
                    .size_full()
                    .border_2()
                    .border_color(rgb(0xffcd38))
                    .bg(rgba(0xffd24b12)),
            )
            .when(r.w >= 22. && r.h >= 22., |s| {
                s.child(pin(number).absolute().top_0().left_0())
            })
    }
}

fn pin(number: usize) -> Div {
    label(number.to_string(), 12., INK)
        .font_weight(FontWeight::SEMIBOLD)
        .flex_shrink_0()
        .size(px(20.))
        .flex()
        .items_center()
        .justify_center()
        .rounded_sm()
        .bg(rgb(0xffcd38))
}

impl Photo {
    fn frame(&self, w: f32, h: f32) -> Option<Frame> {
        Frame::fit((self.annotations.width?, self.annotations.height?), w, h)
    }
    pub(super) fn marked_image(&self, w: f32, h: f32, id: &'static str) -> Div {
        let mut layer = div().relative().flex_shrink_0().w(px(w)).h(px(h)).child(
            img(self.image.clone())
                .w(px(w))
                .h(px(h))
                .aspect_ratio(w / h)
                .object_fit(ObjectFit::Contain)
                .id(id)
                .role(Role::Image)
                .aria_label(self.caption.clone()),
        );
        if let Some(frame) = self.frame(w, h) {
            for (i, mark) in self.annotations.marks.iter().enumerate() {
                layer = layer.child(if mark.points.is_empty() {
                    frame.draw(mark.area, i + 1)
                } else {
                    frame.outline(&mark.points, i + 1, false, false)
                });
            }
        }
        layer
    }
}

#[derive(Clone)]
pub(super) struct Editor {
    pub photo_id: String,
    pub from_note: bool,
    version: u64,
    index: Option<usize>,
    lasso: Lasso,
    down: Option<Corner>,
    corner: Option<Corner>,
    area: Option<Area>,
    input: Entity<FieldInput>,
    focus: FocusHandle,
    removing: bool,
    pub error: Option<String>,
}
impl Editor {
    pub(super) fn current(&self, visit: &Visit) -> bool {
        visit
            .photos
            .iter()
            .any(|p| p.id == self.photo_id && p.annotations.marks_version == self.version)
    }
    fn point(&mut self, down: Corner, up: Corner) {
        self.error = None;
        if let Some(area) = Area::between(down, up)
            .or_else(|| self.corner.and_then(|start| Area::between(start, up)))
        {
            self.area = Some(area);
            self.corner = None;
        } else {
            self.corner = Some(up);
        }
    }
    fn selection(&self) -> Option<Area> {
        if self.lasso.active {
            self.lasso.area()
        } else {
            self.area.filter(|_| self.corner.is_none())
        }
    }

    fn trace(&mut self, phase: TouchPhase, frame: Frame, location: Point<Pixels>) {
        let local = frame.point(location.x.into(), location.y.into());
        let clamped = || {
            let x = f32::from(location.x).clamp(frame.left, frame.left + frame.w);
            let y = f32::from(location.y).clamp(frame.top, frame.top + frame.h);
            (
                ((x - frame.left) / frame.w).clamp(0., 1.) as f64,
                ((y - frame.top) / frame.h).clamp(0., 1.) as f64,
            )
        };
        match phase {
            TouchPhase::Started => {
                self.error = None;
                self.down = local;
                self.lasso.cancel();
                if let Some(p) = local {
                    if self.lasso.active {
                        self.lasso.start(p, frame);
                    }
                } else {
                    self.error = Some("Choose a point inside the photo.".into());
                }
            }
            TouchPhase::Moved => {
                if self.lasso.active && self.down.is_some() {
                    self.lasso.track(local.unwrap_or_else(clamped), frame);
                }
            }
            TouchPhase::Ended => {
                if let Some(down) = self.down.take() {
                    let end = local.unwrap_or_else(clamped);
                    if self.lasso.active {
                        if let Err(message) = self.lasso.finish(end, frame) {
                            self.error = Some(message.to_owned());
                        }
                    } else {
                        self.point(down, end);
                    }
                }
            }
            TouchPhase::Cancelled => {
                self.down = None;
                self.lasso.cancel();
            }
        }
    }

    fn keys(&mut self, event: &KeyDownEvent) -> bool {
        if self.lasso.active
            && (event.keystroke.key == "backspace"
                || (event.keystroke.key == "z"
                    && (event.keystroke.modifiers.control || event.keystroke.modifiers.platform)))
        {
            self.lasso.undo();
            self.error = None;
            return true;
        }
        let (dx, dy) = match event.keystroke.key.as_str() {
            "left" => (-0.01, 0.),
            "right" => (0.01, 0.),
            "up" => (0., -0.01),
            "down" => (0., 0.01),
            _ => return false,
        };
        self.corner = None;
        if self.lasso.active {
            self.lasso.adjust(dx, dy, event.keystroke.modifiers.shift);
            return true;
        }
        self.area.get_or_insert_with(Area::centered).adjust(
            dx,
            dy,
            event.keystroke.modifiers.shift,
        );
        true
    }
}

impl Landing {
    fn edit_mark(
        &mut self,
        id: &str,
        index: Option<usize>,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let Some(photo) = self.visit.photos.iter().find(|p| p.id == id) else {
            return;
        };
        let mark = index.and_then(|i| photo.annotations.marks.get(i));
        let note = self
            .gallery
            .notes
            .get(&photo.file)
            .filter(|_| index.is_none());
        let comment = mark
            .map(|m| m.comment.clone())
            .or_else(|| note.map(|n| n.read(cx).text().to_owned()))
            .unwrap_or_default();
        let input = cx.new(|cx| {
            FieldInput::new("Area comment", "What needs attention here?", comment, cx).with_rows(2)
        });
        cx.observe(&input, |_, _, cx| cx.notify()).detach();
        let focus = cx.focus_handle().tab_stop(true);
        win.dismiss_virtual_keyboard();
        win.focus(&focus, cx);
        self.gallery.editor = Some(Editor {
            photo_id: photo.id.clone(),
            index,
            version: photo.annotations.marks_version,
            from_note: note.is_some(),
            area: mark.filter(|m| m.points.is_empty()).map(|m| m.area),
            lasso: Lasso::from(mark.map(|m| m.points.clone()).unwrap_or_default()),
            down: None,
            corner: None,
            focus,
            input,
            removing: false,
            error: None,
        });
        cx.notify();
    }

    fn cancel_mark(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.gallery.editor = None;
        win.dismiss_virtual_keyboard();
        win.focus(&self.focus.photo, cx);
        cx.notify();
    }

    pub(super) fn mark_action(
        &self,
        photo: &Photo,
        enabled: bool,
        cx: &mut Context<Self>,
    ) -> Option<Stateful<Div>> {
        if !enabled || self.failed() || photo.id.is_empty() || photo.frame(1., 1.).is_none() {
            return None;
        }
        let id = photo.id.clone();
        Some(
            button("mark-area", "Mark an area of this photo")
                .gap_2()
                .px_2()
                .rounded_md()
                .hover(|s| s.bg(rgb(TINT)))
                .child(icon(
                    include_bytes!("../assets/icons/mark.svg"),
                    16.,
                    0x2350c8,
                ))
                .child(label("Mark area", 14., 0x2350c8))
                .on_click(cx.listener(move |this, _, win, cx| this.edit_mark(&id, None, win, cx))),
        )
    }

    pub(super) fn photo_marks(&self, photo: &Photo, cx: &mut Context<Self>) -> Div {
        div()
            .flex()
            .flex_col()
            .children(photo.annotations.marks.iter().enumerate().map(|(i, mark)| {
                let id = photo.id.clone();
                div()
                    .flex()
                    .items_center()
                    .gap_2()
                    .py_1()
                    .border_b_1()
                    .border_color(rgb(LINE))
                    .child(pin(i + 1))
                    .child(
                        self.linked_text(("mark-comment", i), &mark.comment, 14., INK, cx)
                            .line_height(px(20.))
                            .flex_1()
                            .min_w_0(),
                    )
                    .when(self.can_save() && !self.failed(), |s| {
                        s.child(
                            button(("edit-mark", i), format!("Edit mark {}", i + 1))
                                .px_2()
                                .rounded_md()
                                .hover(|s| s.bg(rgb(TINT)))
                                .child(label("Edit", 14., 0x2350c8))
                                .on_click(cx.listener(move |this, _, win, cx| {
                                    this.edit_mark(&id, Some(i), win, cx)
                                })),
                        )
                    })
            }))
    }

    fn trace_mark(
        &mut self,
        phase: TouchPhase,
        frame: Frame,
        location: Point<Pixels>,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) -> bool {
        let Some(editor) = self.gallery.editor.as_mut() else {
            return false;
        };
        if self.connection.saving
            || editor.removing
            || (phase != TouchPhase::Started && editor.down.is_none())
        {
            return false;
        }
        if phase == TouchPhase::Started {
            win.focus(&editor.focus, cx);
        }
        editor.trace(phase, frame, location);
        if matches!(phase, TouchPhase::Ended | TouchPhase::Cancelled) {
            win.dismiss_virtual_keyboard();
        }
        cx.notify();
        true
    }

    fn mark_tools(&self, editor: &Editor, cx: &mut Context<Self>) -> Div {
        let free = editor.lasso.active;
        let mut row = div().flex().gap_1().items_center().justify_between();
        let tools =
            div()
                .flex()
                .gap_1()
                .items_center()
                .rounded_lg()
                .bg(rgb(0xf4f4f5))
                .children([(false, "Rectangle"), (true, "Lasso")].into_iter().map(
                    |(value, name)| {
                        let active = value == free;
                        button(("shape", value as usize), name)
                            .rounded_lg()
                            .px_2()
                            .when(active, |s| s.bg(rgb(TINT)).border_color(rgb(BLUE)))
                            .child(
                                label(name, 14., if active { 0x2350c8 } else { INK })
                                    .font_weight(FontWeight::MEDIUM),
                            )
                            .on_click(cx.listener(move |this, _, win, cx| {
                                if let Some(e) = &mut this.gallery.editor {
                                    e.down = None;
                                    e.corner = None;
                                    e.lasso.cancel();
                                    e.lasso.active = value;
                                    e.error = None;
                                    win.focus(&e.focus, cx);
                                    win.dismiss_virtual_keyboard();
                                    cx.notify();
                                }
                            }))
                    },
                ));
        row = row.child(tools);
        if free {
            row = row.child(
                div().flex().gap_1().items_center().children(
                    [
                        ("Undo", editor.lasso.can_undo()),
                        ("Clear", !editor.lasso.points.is_empty()),
                    ]
                    .into_iter()
                    .map(|(name, enabled)| {
                        button(name, format!("{name} outline"))
                            .justify_center()
                            .min_w(px(44.))
                            .rounded_md()
                            .child(label(name, 14., if enabled { 0x2350c8 } else { MUTED }))
                            .when(!enabled, |s| {
                                s.opacity(0.65).tab_stop(false).cursor_default()
                            })
                            .when(enabled, |s| {
                                s.on_click(cx.listener(move |this, _, win, cx| {
                                    if let Some(e) = &mut this.gallery.editor {
                                        e.error = None;
                                        e.down = None;
                                        if name == "Undo" {
                                            e.lasso.undo();
                                        } else {
                                            e.lasso.clear();
                                        }
                                        win.focus(&e.focus, cx);
                                        win.dismiss_virtual_keyboard();
                                        cx.notify();
                                    }
                                }))
                            })
                    }),
                ),
            );
        }
        row
    }

    pub(super) fn mark_editor(
        &self,
        editor: &Editor,
        win: &Window,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let safe = win.insets().safe_area;
        let width =
            (f32::from(win.viewport_size().width - safe.left - safe.right) - 32.).clamp(128., 820.);
        let available =
            f32::from(win.viewport_size().height - safe.top - crate::keyboard_inset(win));
        let height = (available - if width > 550. { 328. } else { 320. }).clamp(86., 720.);
        let modal = div()
            .id("area-editor")
            .absolute()
            .inset_0()
            .occlude()
            .on_back_gesture(cx.listener(Self::edge_back))
            .track_focus(&self.focus.modal)
            .role(Role::Dialog)
            .aria_label("Mark photo area")
            .pt(safe.top)
            .pb(crate::keyboard_inset(win))
            .pl(safe.left)
            .pr(safe.right)
            .bg(rgb(WHITE))
            .flex()
            .flex_col()
            .items_center();
        let cancel = button("cancel-mark", "Cancel")
            .rounded_md()
            .px_2()
            .hover(|s| s.bg(rgb(TINT)))
            .child(label("Cancel", 15., 0x2350c8))
            .on_click(cx.listener(|this, _, win, cx| this.cancel_mark(win, cx)));
        let Some(photo) = self.visit.photos.iter().find(|p| p.id == editor.photo_id) else {
            return modal
                .child(label("Photo unavailable", 15., MUTED))
                .child(cancel);
        };
        let height = photo.frame(width, height).map_or(height, |r| r.h.max(86.));
        let Some(frame) = photo.frame(width, height) else {
            return modal.child(cancel);
        };
        let entity = cx.weak_entity();
        let origin = Rc::new(Cell::new(Point::<Pixels>::default()));
        let painted = origin.clone();
        let title = if editor.index.is_some() {
            "Edit mark"
        } else {
            "Mark area"
        };
        let number = editor.index.unwrap_or(photo.annotations.marks.len()) + 1;
        let save = if self.connection.saving {
            "Saving…"
        } else if editor.removing {
            "Remove mark"
        } else {
            "Save mark"
        };
        let comment = editor.input.read(cx).text().trim().to_owned();
        let too_long = comment.encode_utf16().count() > 500;
        let valid = editor.current(&self.visit);
        let ready = self.can_save()
            && valid
            && (editor.removing
                || (editor.selection().is_some()
                    && editor.down.is_none()
                    && !comment.is_empty()
                    && !too_long));
        let mut stage = div()
            .relative()
            .flex_shrink_0()
            .w(px(width))
            .h(px(height))
            .bg(rgb(0xf4f4f5))
            .overflow_hidden()
            .on_children_prepainted(move |bounds, _, _| {
                if let Some(first) = bounds.first() {
                    painted.set(first.origin)
                }
            })
            .child(
                img(photo.image.clone())
                    .w(px(width))
                    .h(px(height))
                    .aspect_ratio(width / height)
                    .object_fit(ObjectFit::Contain),
            );
        if editor.lasso.active {
            stage = stage.child(frame.outline(
                editor.lasso.displayed(),
                number,
                true,
                editor.lasso.drawing(),
            ));
        } else if let Some(area) = editor.area.filter(|_| editor.corner.is_none()) {
            stage = stage.child(frame.draw(area, number));
        }
        if let Some((x, y)) = editor.corner {
            stage = stage.child(
                div()
                    .absolute()
                    .left(px(frame.left + x as f32 * frame.w - 6.))
                    .top(px(frame.top + y as f32 * frame.h - 6.))
                    .size(px(12.))
                    .rounded_full()
                    .bg(rgb(0xffcd38))
                    .border_2()
                    .border_color(rgb(INK)),
            );
        }
        let stage = stage.child(
            div()
                .id("choose-corners")
                .absolute()
                .inset_0()
                .track_focus(&editor.focus)
                .role(Role::Button)
                .aria_label(if editor.lasso.active {
                    "Trace an outline or tap its corners. Space starts a shape. Arrow keys move it. Shift and arrows resize it."
                } else {
                    "Mark rectangle. Arrow keys move it. Shift and arrows resize it."
                })
                .cursor_pointer()
                .border_2()
                .border_color(gpui::transparent_black())
                .focus_visible(|s| s.border_color(rgb(BLUE)))
                .on_key_down(cx.listener(|this, event: &KeyDownEvent, _, cx| {
                    if let Some(e) = this.gallery.editor.as_mut()
                        && !e.removing
                        && e.keys(event)
                    {
                        cx.stop_propagation();
                        cx.notify();
                    }
                }))
                .on_click(cx.listener(|this, event: &ClickEvent, win, cx| {
                    if matches!(event, ClickEvent::Keyboard(_)) && let Some(e)=this.gallery.editor.as_mut()
                        && !e.removing {
                        win.focus(&e.focus,cx);
                        if e.lasso.active { e.lasso.keyboard_start(); }
                        else { e.corner=None; e.area=Some(Area::centered()); }
                        cx.notify();
                    }
                }))
                .on_mouse_down(MouseButton::Left,cx.listener({
                    let origin=origin.clone();
                    move |this,event:&MouseDownEvent,win,cx| {
                        this.trace_mark(TouchPhase::Started,frame,event.position-origin.get(),win,cx);
                    }
                }))
                .on_mouse_move(cx.listener({
                    let origin=origin.clone();
                    move |this,event:&MouseMoveEvent,win,cx| {
                        if event.pressed_button==Some(MouseButton::Left) {
                            this.trace_mark(TouchPhase::Moved,frame,event.position-origin.get(),win,cx);
                        }
                    }
                }))
                .on_mouse_up(MouseButton::Left,cx.listener(move |this,event:&MouseUpEvent,win,cx| {
                    this.trace_mark(TouchPhase::Ended,frame,event.position-origin.get(),win,cx);
                }))
                .on_mouse_up_out(MouseButton::Left,cx.listener(|this,_,_,cx| {
                    if let Some(e)=&mut this.gallery.editor && e.down.take().is_some() {
                        e.lasso.cancel();
                        cx.notify();
                    }
                }))
                .child(gpui::canvas(|_,_,_| {},move |bounds,_,window,_|{
                    // Claim only contacts that start inside the image. A swipe
                    // outside it still scrolls the comment and action area.
                    window.on_mouse_event(move |event:&TouchDragEvent,phase,win,cx| {
                        if phase != gpui::DispatchPhase::Bubble {return;}
                        let start=event.start_position-bounds.origin;
                        let location=event.position-bounds.origin;
                        if event.phase==TouchPhase::Started &&
                            (!bounds.contains(&event.start_position)|| frame.point(start.x.into(),start.y.into()).is_none()) {return;}
                        let _=entity.update(cx, |this,cx| {
                            if this.trace_mark(event.phase,frame,location,win,cx) {
                                win.prevent_default();
                                cx.stop_propagation();
                            }
                        });
                    });
                }).absolute().inset_0()),
        );
        let notice = if !valid {
            Some("These marks changed. Cancel and reopen to review the latest version.")
        } else if too_long {
            Some("Use 500 characters or fewer.")
        } else {
            editor.error.as_deref()
        };
        let hint = if editor.removing {
            "Remove this mark and its comment? The photo stays in the visit."
        } else if editor.lasso.active {
            match editor.lasso.points.len() {
                0 => "Trace the outline or tap the corners. It closes automatically.",
                1 => "Tap two more corners to enclose an area.",
                2 => "Tap another corner away from the line.",
                _ => "Add a corner, drag a point to adjust or draw a new outline.",
            }
        } else if editor.corner.is_some() {
            "Tap the opposite corner to finish the rectangle."
        } else if editor.area.is_some() {
            "Add a comment or tap two new corners to redraw."
        } else {
            "Tap two opposite corners or drag across the area."
        };
        modal.child(
            div()
                .id("mark-scroll")
                .overflow_y_scroll()
                .min_h_0()
                .flex_1()
                .w_full()
                .child(
                    div()
                        .w(px(width))
                        .mx_auto()
                        .flex()
                        .flex_col()
                        .gap_2()
                        .pb_3()
                        .child(
                            div()
                                .flex()
                                .items_center()
                                .justify_between()
                                .min_h(px(52.))
                                .child(label(title, 18., INK).font_weight(FontWeight::SEMIBOLD))
                                .child(cancel),
                        )
                        .when(!editor.removing, |s| s.child(self.mark_tools(editor, cx)))
                        .child(stage)
                        .child(
                            label(hint, 15., if editor.removing { 0x9b2518 } else { INK })
                                .line_height(px(21.)),
                        )
                        .when(width > 550. && !editor.removing, |s| {
                            s.child(label(
                                "Arrow keys move the mark. Hold Shift to resize.",
                                13.,
                                MUTED,
                            ))
                        })
                        .when(!editor.removing, |s| s.child(editor.input.clone()))
                        .when_some(notice, |s, warning| {
                            s.child(label(warning.to_owned(), 14., 0x9b2518).line_height(px(20.)))
                        })
                        .child(
                            div()
                                .flex()
                                .items_center()
                                .justify_end()
                                .gap_2()
                                .when(editor.index.is_some(), |s| {
                                    s.child(
                                        button("remove-mark", "Remove or keep this mark")
                                            .rounded_md()
                                            .px_2()
                                            .child(label(
                                                if editor.removing {
                                                    "Keep mark"
                                                } else {
                                                    "Remove"
                                                },
                                                14.,
                                                0x9b2518,
                                            ))
                                            .on_click(cx.listener(|this, _, win, cx| {
                                                if let Some(e) = this.gallery.editor.as_mut() {
                                                    e.removing = !e.removing;
                                                    e.error = None;
                                                    win.focus(&e.focus, cx);
                                                    win.dismiss_virtual_keyboard();
                                                    cx.notify();
                                                }
                                            })),
                                    )
                                })
                                .child(
                                    button("save-area", save)
                                        .justify_center()
                                        .rounded_md()
                                        .min_h(px(48.))
                                        .flex_1()
                                        .bg(rgb(if editor.removing { 0xa32418 } else { INK }))
                                        .when(!ready, |s| {
                                            s.opacity(0.45).tab_stop(false).cursor_default()
                                        })
                                        .child(
                                            label(save, 15., WHITE)
                                                .font_weight(FontWeight::SEMIBOLD),
                                        )
                                        .when(ready, |s| {
                                            s.on_click(cx.listener(move |this, _, win, cx| {
                                                let Some(e) = this
                                                    .gallery
                                                    .editor
                                                    .as_ref()
                                                    .filter(|e| e.current(&this.visit))
                                                else {
                                                    return;
                                                };
                                                let Some(photo) = this
                                                    .visit
                                                    .photos
                                                    .iter()
                                                    .find(|p| p.id == e.photo_id)
                                                else {
                                                    return;
                                                };
                                                let mut marks = photo.annotations.marks.clone();
                                                if let Some(index) = e.index.filter(|_| e.removing)
                                                {
                                                    marks.remove(index);
                                                } else if let Some(area) = e.selection() {
                                                    let mark = Mark {
                                                        area,
                                                        points: if e.lasso.active {
                                                            e.lasso.points.clone()
                                                        } else {
                                                            vec![]
                                                        },
                                                        comment: comment.clone(),
                                                    };
                                                    if let Some(i) = e.index {
                                                        marks[i] = mark
                                                    } else {
                                                        marks.push(mark)
                                                    }
                                                } else {
                                                    return;
                                                }
                                                win.dismiss_virtual_keyboard();
                                                win.focus(&this.focus.photo, cx);
                                                this.save_marks(
                                                    e.photo_id.clone(),
                                                    e.version,
                                                    marks,
                                                    cx,
                                                );
                                            }))
                                        }),
                                ),
                        ),
                ),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn marks05_project_from_portrait_landscape_and_zoom_without_letterboxing() {
        let area = Area::between((0.75, 0.6), (0.15, 0.25)).unwrap();
        for dims in [(1024, 1536), (1536, 1024)] {
            for (w, h) in [(360., 270.), (1200., 760.), (2400., 1520.), (4800., 3040.)] {
                let frame = Frame::fit(dims, w, h).unwrap();
                let rect = frame.project(area);
                let a = frame.point(rect.left, rect.top).unwrap();
                let b = frame.point(rect.left + rect.w, rect.top + rect.h).unwrap();
                assert!((a.0 - 0.15).abs() < 1e-5 && (a.1 - 0.25).abs() < 1e-5);
                assert!((b.0 - 0.75).abs() < 1e-5 && (b.1 - 0.6).abs() < 1e-5);
            }
        }
        let portrait = Frame::fit((1024, 1536), 400., 300.).unwrap();
        assert_eq!(portrait.point(75., 20.), None);
        assert!(Area::between((0.3, 0.3), (0.3, 0.6)).is_none());
    }
    #[test]
    fn marks05_keyboard_edits_stop_at_the_image_boundary() {
        let mut a = Area::centered();
        for _ in 0..200 {
            a.adjust(0.01, -0.01, false);
            a.adjust(0.01, 0.01, true);
        }
        assert!(a.x + a.width <= 1. && a.y + a.height <= 1.);
        assert_eq!(a.y, 0.);
        let entry = Mark {
            area: a,
            points: vec![],
            comment: "Meter".into(),
        };
        let payload = serde_json::to_value(&entry).unwrap();
        assert_eq!(payload["comment"], "Meter");
        assert!(payload.get("x").is_some());
        assert!(payload.get("points").is_none());
        assert_eq!(serde_json::from_value::<Mark>(payload).unwrap(), entry);
    }
}
