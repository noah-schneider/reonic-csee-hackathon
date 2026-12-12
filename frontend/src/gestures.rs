//! A pan belongs to the surface where it began. Only lifting the finger commits a page.
use gpui::{
    BackGestureEvent, BackGesturePhase, Context, Focusable, Pixels, Point, ScrollDelta,
    ScrollEvent, ScrollSource, TouchEvent, TouchId, TouchPhase, Window, point, px,
};
use web_time::Instant;

use crate::{
    Landing, Pane,
    checklist_navigation::{Page, sections},
};

#[derive(Clone, Copy, PartialEq, Debug)]
pub(super) enum Surface {
    Work,
    Photo,
    Viewer,
    Sheet,
}

#[derive(Clone, Copy, PartialEq, Debug)]
enum Move {
    Previous,
    Next,
    Back,
}

struct Drag {
    surface: Surface,
    started: Instant,
    edge: bool,
    x: f32,
    y: f32,
}

impl Drag {
    fn movement(&self, width: f32, now: Instant) -> Option<Move> {
        let flick = now.duration_since(self.started).as_millis() <= 240;
        let threshold = if flick {
            44.
        } else {
            (width * 0.22).clamp(64., 112.)
        };
        if self.y > self.x.abs() * 1.4
            && self.y >= threshold
            && matches!(self.surface, Surface::Viewer | Surface::Sheet)
        {
            return Some(Move::Back);
        }
        if self.surface == Surface::Sheet
            || self.x.abs() < threshold
            || self.x.abs() < self.y.abs() * 1.4
        {
            return None;
        }
        Some(if self.x < 0. {
            Move::Next
        } else if self.edge {
            Move::Back
        } else {
            Move::Previous
        })
    }

    fn offset(&self) -> Point<Pixels> {
        // Keep the title and controls legible throughout a drag.
        let damp = |v: f32| px(84. * (v / 150.).tanh());
        if self.y > self.x.abs() && matches!(self.surface, Surface::Viewer | Surface::Sheet) {
            point(px(0.), damp(self.y))
        } else if self.surface != Surface::Sheet && self.x.abs() > self.y.abs() {
            point(damp(self.x), px(0.))
        } else {
            Point::default()
        }
    }
}

#[derive(Default)]
pub(super) struct Swipe {
    drag: Option<Drag>,
    settling: Option<(Surface, Point<Pixels>, Instant)>,
    native_back: Option<(Surface, f32)>,
}

fn back_offset(surface: Surface, progress: f32) -> Point<Pixels> {
    let travel = px(progress * 100.);
    if surface == Surface::Sheet {
        point(px(0.), travel)
    } else {
        point(travel, px(0.))
    }
}

impl Swipe {
    pub(super) fn offset(
        &self,
        surface: Surface,
        win: &Window,
        cx: &Context<Landing>,
    ) -> Point<Pixels> {
        if cx.reduce_motion() {
            return Point::default();
        }
        if let Some((target, progress)) = self.native_back
            && target == surface
        {
            return back_offset(target, progress);
        }
        if let Some(drag) = &self.drag
            && drag.surface == surface
        {
            return drag.offset();
        }
        if let Some((target, offset, start)) = self.settling
            && target == surface
        {
            let t = start.elapsed().as_secs_f32() / 0.16;
            if t < 1. {
                win.request_animation_frame();
                return offset * (1. - t).powi(3);
            }
        }
        Point::default()
    }

    fn update(
        &mut self,
        surface: Surface,
        event: &ScrollEvent,
        edge: bool,
        width: f32,
    ) -> Option<Move> {
        let ScrollDelta::Pixels(delta) = event.delta else {
            return None;
        };
        if self.native_back.is_some() {
            return None;
        }
        let now = Instant::now();
        if event.touch_phase == TouchPhase::Started {
            self.settling = None;
            self.drag = Some(Drag {
                surface,
                started: now,
                edge,
                x: 0.,
                y: 0.,
            });
        }
        // GPUI sends momentum as additional moves and an end, without another start.
        let drag = self.drag.as_mut().filter(|drag| drag.surface == surface)?;
        drag.x += f32::from(delta.x);
        drag.y += f32::from(delta.y);
        if !matches!(event.touch_phase, TouchPhase::Ended | TouchPhase::Cancelled) {
            return None;
        }
        let drag = self.drag.take()?;
        self.settling = Some((surface, drag.offset(), now));
        if event.touch_phase == TouchPhase::Ended {
            drag.movement(width, now)
        } else {
            None
        }
    }
}

// GPUI 0.3 flings after a touch pan, even on a surface with no scrolling axis.
// The next tap would stop that invisible fling instead of hitting its button.
// A cancelled offscreen contact ends the fling without producing a click. Defer
// until the real release has finished dispatching. Leave ordinary scrolls alone.
fn stop_page_momentum(win: &Window, cx: &mut Context<Landing>) {
    win.defer(cx, |win, cx| {
        for phase in [TouchPhase::Started, TouchPhase::Cancelled] {
            win.dispatch_event(
                gpui::PlatformInput::Touch(TouchEvent {
                    id: TouchId(u64::MAX),
                    phase,
                    position: point(px(-1.), px(-1.)),
                    ..Default::default()
                }),
                cx,
            );
        }
    });
}

impl Landing {
    pub(super) fn go_back(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        if self.nav.upload_open {
            self.close_upload(win, cx);
            return;
        }
        if crate::keyboard_inset(win) > win.insets().safe_area.bottom {
            win.dismiss_virtual_keyboard();
            win.focus(&self.focus.root, cx);
            cx.notify();
            return;
        }
        if self.gallery.editor.is_some() && self.connection.saving {
            return;
        }
        if self.checklist_state.help_for.take().is_some() {
            cx.notify();
            return;
        }
        if self.previous_step(win, cx) {
            return;
        }
        if self.gallery.enlarged.is_some() {
            self.close_viewer(win, cx);
        } else if self.nav.source.is_some() {
            self.close_source(win, cx);
        } else if self.schedule.open {
            self.close_calendar(win, cx);
        } else if self.nav.find.is_some() {
            self.stop_find(win, cx);
        } else if self.nav.pane == Pane::Photos {
            win.focus(&self.focus.root, cx);
            self.set_pane(self.gallery.origin, cx);
        } else {
            self.back_to_overview(win, cx);
        }
    }

    pub(super) fn has_detail(&self) -> bool {
        self.nav.find.is_some()
            || match self.nav.pane {
                Pane::Checklist => !self.checklist_state.is_index(),
                Pane::Conversation => true,
                Pane::Photos => true,
                Pane::Visit => self.follow_up.open,
            }
    }

    pub(super) fn edge_back(
        &mut self,
        event: &BackGestureEvent,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        match event.phase {
            BackGesturePhase::Started | BackGesturePhase::Progressed => {
                self.nav.swipe.drag = None;
                self.nav.swipe.settling = None;
                let target = if self.gallery.enlarged.is_some() {
                    Surface::Viewer
                } else if self.nav.source.is_some() || self.schedule.open {
                    Surface::Sheet
                } else {
                    Surface::Work
                };
                self.nav.swipe.native_back = Some((target, event.progress));
            }
            BackGesturePhase::Cancelled | BackGesturePhase::Committed => {
                let Some((target, progress)) = self.nav.swipe.native_back.take() else {
                    return;
                };
                if event.phase == BackGesturePhase::Committed {
                    self.go_back(win, cx);
                } else {
                    self.nav.swipe.settling =
                        Some((target, back_offset(target, progress), Instant::now()));
                }
            }
        }
        cx.notify();
    }

    pub(super) fn pan(
        &mut self,
        surface: Surface,
        event: &ScrollEvent,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let ScrollDelta::Pixels(delta) = event.delta else {
            return;
        };
        let horizontal = delta.x.abs() > delta.y.abs();
        if event.touch_phase == TouchPhase::Started {
            self.nav.swipe.drag = None;
            let vertical_scroll = matches!(surface, Surface::Work | Surface::Photo)
                && !horizontal
                && delta.y != px(0.);
            let editing = surface == Surface::Work
                && self
                    .checklist_state
                    .inputs
                    .values()
                    .any(|input| input.focus_handle(cx).is_focused(win));
            if vertical_scroll || editing || event.modifiers != gpui::Modifiers::default() {
                return;
            }
        } else if self
            .nav
            .swipe
            .drag
            .as_ref()
            .is_none_or(|drag| drag.surface != surface)
        {
            // Ordinary wheel events and momentum have no matching start.
            return;
        }
        let width = f32::from(win.viewport_size().width);
        let edge = event.position.x <= win.insets().safe_area.left + px(24.)
            && (surface == Surface::Viewer || self.has_detail());
        let releasing = self.nav.swipe.drag.as_ref().is_some_and(|drag| {
            drag.surface == surface
                && (drag.x.abs() > drag.y.abs()
                    || matches!(surface, Surface::Viewer | Surface::Sheet))
        });
        if releasing
            && event.source == ScrollSource::Touch
            && event.touch_phase == TouchPhase::Ended
        {
            stop_page_momentum(win, cx);
        }
        let action = self.nav.swipe.update(surface, event, edge, width);
        if horizontal || matches!(surface, Surface::Viewer | Surface::Sheet) {
            cx.stop_propagation();
        }
        if let Some(action) = action {
            let step: isize = if action == Move::Next { 1 } else { -1 };
            let moved = match (surface, action) {
                (_, Move::Back) => {
                    self.go_back(win, cx);
                    false
                }
                (Surface::Photo | Surface::Viewer, _) => {
                    if let Some(index) = self.adjacent_photo(step) {
                        self.select_photo(index, cx);
                        true
                    } else {
                        false
                    }
                }
                (Surface::Work, _) => self.page_by(step, win, cx),
                (Surface::Sheet, _) => false,
            };
            if moved {
                self.nav.swipe.settling = Some((
                    surface,
                    point(px(42. * step as f32), px(0.)),
                    Instant::now(),
                ));
            } else if action == Move::Back {
                self.nav.swipe.settling = None;
            }
        }
        cx.notify();
    }

    fn page_by(&mut self, step: isize, win: &mut Window, cx: &mut Context<Self>) -> bool {
        if self.has_detail() {
            if self.nav.pane == Pane::Checklist
                && self.nav.find.is_none()
                && self.checklist_state.review.is_none()
                && let Page::Section(current) = self.checklist_state.page
            {
                let list = sections(&self.visit.items);
                if let Some(section) = list
                    .iter()
                    .position(|s| s.range().contains(&current))
                    .and_then(|pos| pos.checked_add_signed(step))
                    .and_then(|pos| list.get(pos))
                {
                    self.checklist_page(Page::Section(section.range().start), win, cx);
                    return true;
                }
            }
            if step < 0 {
                self.go_back(win, cx);
                return true;
            }
            return false;
        }
        if let Some(pane) = self.nav.pane.neighbor(step) {
            win.focus(&self.focus.root, cx);
            self.set_pane(pane, cx);
            return true;
        }
        false
    }
}

impl Pane {
    fn neighbor(self, step: isize) -> Option<Self> {
        // A swipe only changes pages. Voice always needs an explicit press.
        match (self, step) {
            (Self::Visit, 1) => Some(Self::Checklist),
            (Self::Checklist, -1) => Some(Self::Visit),
            _ => None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use TouchPhase::{Cancelled, Ended, Moved, Started};

    fn event(phase: TouchPhase, x: f32, y: f32) -> ScrollEvent {
        ScrollEvent {
            source: ScrollSource::Touch,
            touch_phase: phase,
            delta: ScrollDelta::Pixels(point(px(x), px(y))),
            ..Default::default()
        }
    }

    #[test]
    fn swiping_between_visit_and_checklist_skips_voice_and_detail_views() {
        assert_eq!(Pane::Visit.neighbor(-1), None);
        assert_eq!(Pane::Visit.neighbor(1), Some(Pane::Checklist));
        assert_eq!(Pane::Checklist.neighbor(-1), Some(Pane::Visit));
        assert_eq!(Pane::Checklist.neighbor(1), None);
        assert_eq!(Pane::Conversation.neighbor(-1), None);
        assert_eq!(Pane::Conversation.neighbor(1), None);
        assert_eq!(Pane::Photos.neighbor(1), None);
    }

    #[test]
    fn a_fling_pages_once_even_with_momentum() {
        let mut swipe = Swipe::default();
        let mut pan = |phase, dx| swipe.update(Surface::Work, &event(phase, dx, 0.), false, 400.);
        assert_eq!(pan(Started, -30.), None);
        assert_eq!(pan(Moved, -145.), None);
        assert_eq!(pan(Ended, 0.), Some(Move::Next));
        assert_eq!(pan(Moved, -128.), None);
        assert_eq!(pan(Ended, -105.), None);
        assert_eq!(pan(Started, 120.), None);
        assert_eq!(pan(Ended, 0.), Some(Move::Previous));
    }

    #[test]
    fn short_reversed_vertical_and_cancelled_drags_stay_put() {
        let mut swipe = Swipe::default();
        for (x, y, release, correction) in [
            (32., 0., Ended, 0.),
            (-105., 0., Ended, 92.),
            (-100., 120., Ended, 0.),
            (0., 190., Ended, 0.),
            (150., 0., Cancelled, 0.),
        ] {
            swipe.update(Surface::Work, &event(Started, x, y), false, 402.);
            assert_eq!(
                swipe.update(Surface::Work, &event(release, correction, 0.), false, 402.),
                None
            );
            assert!(swipe.drag.is_none());
        }
    }

    #[test]
    fn only_a_downward_pull_dismisses_a_sheet_and_edges_take_priority() {
        let motion = |surface, edge, x, y| {
            let mut swipe = Swipe::default();
            swipe.update(surface, &event(Started, x, y), edge, 402.);
            swipe.update(surface, &event(Ended, 0., 0.), false, 402.)
        };
        assert_eq!(motion(Surface::Sheet, false, 130., 0.), None);
        assert_eq!(motion(Surface::Sheet, false, 0., -130.), None);
        assert_eq!(motion(Surface::Sheet, false, 0., 130.), Some(Move::Back));
        assert_eq!(motion(Surface::Viewer, false, 0., 140.), Some(Move::Back));
        assert_eq!(
            motion(Surface::Viewer, false, 140., 0.),
            Some(Move::Previous)
        );
        assert_eq!(motion(Surface::Photo, false, -140., 0.), Some(Move::Next));
        assert_eq!(motion(Surface::Work, true, 140., 0.), Some(Move::Back));
        assert_eq!(motion(Surface::Viewer, true, 140., 0.), Some(Move::Back));
    }
}
