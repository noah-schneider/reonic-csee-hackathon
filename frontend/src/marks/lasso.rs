//! A freehand stroke and a sequence of deliberate taps share one polygon.
//! Keep samples in image space, using display pixels only for hit testing.
use super::{Area, Corner, Frame, INK, fill, pin};
use gpui::{Div, PathBuilder, canvas, div, point, prelude::*, px, rgb};
use serde::{Deserialize, Serialize};

const MAX_POINTS: usize = 256;

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
pub(super) struct Vertex {
    x: f64,
    y: f64,
}

impl From<Corner> for Vertex {
    fn from((x, y): Corner) -> Self {
        Self { x, y }
    }
}

impl Frame {
    fn distance(self, a: Vertex, b: Vertex) -> f64 {
        ((b.x - a.x) * self.w as f64).hypot((b.y - a.y) * self.h as f64)
    }
    fn position(self, v: Vertex) -> (f32, f32) {
        (
            self.left + v.x as f32 * self.w,
            self.top + v.y as f32 * self.h,
        )
    }
    pub(super) fn outline(
        self,
        vertices: &[Vertex],
        number: usize,
        editing: bool,
        drawing: bool,
        color: u32,
        highlighted: bool,
    ) -> Div {
        let coords: Vec<_> = vertices.iter().map(|&v| self.position(v)).collect();
        let mut layer = div().absolute().inset_0();
        let Some(&(x, y)) = coords.first() else {
            return layer;
        };
        if !editing {
            let left = x.clamp(self.left, (self.left + self.w - 20.).max(self.left));
            let top = y.clamp(self.top, (self.top + self.h - 20.).max(self.top));
            layer = layer.child(pin(number, color).absolute().top(px(top)).left(px(left)));
        } else if !drawing {
            // Precise corner handles without hundreds of dots on a curved stroke.
            for &(x, y) in coords
                .iter()
                .take(if coords.len() <= 16 { coords.len() } else { 1 })
            {
                layer = layer.child(
                    div()
                        .absolute()
                        .left(px(x - 5.))
                        .top(px(y - 5.))
                        .size(px(10.))
                        .rounded_full()
                        .border_2()
                        .border_color(rgb(INK))
                        .bg(rgb(color)),
                );
            }
        }
        let closed = !drawing && coords.len() >= 3;
        let path = canvas(
            |_, _, _| {},
            move |bounds, _, win, _| {
                if coords.len() < 2 {
                    return;
                }
                let origin = bounds.origin;
                let build = |mut builder: PathBuilder| {
                    builder.move_to(origin + point(px(x), px(y)));
                    for &(x, y) in &coords[1..] {
                        builder.line_to(origin + point(px(x), px(y)));
                    }
                    if closed {
                        builder.close();
                    }
                    builder.build()
                };
                if closed && let Ok(area) = build(PathBuilder::fill()) {
                    win.paint_path(area, fill(color, highlighted));
                }
                for (thickness, stroke) in [(4., INK), (2., color)] {
                    if let Ok(line) = build(PathBuilder::stroke(px(thickness))) {
                        win.paint_path(line, rgb(stroke));
                    }
                }
            },
        )
        .absolute()
        .inset_0();
        div().absolute().inset_0().child(path).child(layer)
    }
}

fn bounds(points: &[Vertex]) -> Option<Area> {
    if points.len() < 3 || points.len() > MAX_POINTS {
        return None;
    }
    let mut before = points.last()?;
    let (mut x, mut y, mut right, mut bottom, mut twice) = (1_f64, 1_f64, 0_f64, 0_f64, 0_f64);
    for v in points {
        if !(0.0..=1.0).contains(&v.x) || !(0.0..=1.0).contains(&v.y) {
            return None;
        }
        x = x.min(v.x);
        y = y.min(v.y);
        right = right.max(v.x);
        bottom = bottom.max(v.y);
        twice += before.x * v.y - v.x * before.y;
        before = v;
    }
    (twice.abs() > 1e-6).then_some(Area {
        x,
        y,
        width: right - x,
        height: bottom - y,
    })
}

fn distance_to_edge_squared((u, v): (f32, f32), (x, y): (f32, f32), (mx, my): (f32, f32)) -> f32 {
    let (dx, dy) = (mx - x, my - y);
    let t = (((u - x) * dx + (v - y) * dy) / (dx * dx + dy * dy).max(0.0001)).clamp(0., 1.);
    (u - x - t * dx).powi(2) + (v - y - t * dy).powi(2)
}

// Ramer–Douglas–Peucker in display pixels. The tolerance only increases for a
// path that would exceed the server limit. Never truncate the end of a stroke.
fn simplify(points: &[Vertex], frame: Frame, limit: usize) -> Vec<Vertex> {
    if points.len() <= 2 {
        return points.to_owned();
    }
    let mut tolerance = 0.9;
    loop {
        let mut keep = vec![false; points.len()];
        let end = points.len() - 1;
        keep[0] = true;
        keep[end] = true;
        let mut pending = vec![(0, end)];
        while let Some((a, b)) = pending.pop() {
            let start = frame.position(points[a]);
            let end = frame.position(points[b]);
            let mut max = tolerance * tolerance;
            let mut pivot = None;
            for (i, &p) in points.iter().enumerate().take(b).skip(a + 1) {
                let d = distance_to_edge_squared(frame.position(p), start, end);
                if d > max {
                    max = d;
                    pivot = Some(i);
                }
            }
            if let Some(i) = pivot {
                keep[i] = true;
                pending.extend([(a, i), (i, b)]);
            }
        }
        let result = points
            .iter()
            .zip(keep)
            .filter_map(|(&p, keep)| keep.then_some(p))
            .collect::<Vec<_>>();
        if result.len() <= limit {
            return result;
        }
        tolerance *= 1.6;
    }
}

#[derive(Clone, Default)]
pub(super) struct Lasso {
    pub active: bool,
    pub points: Vec<Vertex>,
    undo: Vec<Vec<Vertex>>,
    gesture: Option<Stroke>,
}

#[derive(Clone)]
struct Stroke {
    start: Vertex,
    moving: Option<usize>,
    trail: Vec<Vertex>,
}

impl Lasso {
    pub fn from(points: Vec<Vertex>) -> Self {
        Self {
            active: !points.is_empty(),
            points,
            ..Default::default()
        }
    }

    pub fn area(&self) -> Option<Area> {
        if self.gesture.is_some() {
            return None;
        }
        bounds(&self.points)
    }

    pub fn drawing(&self) -> bool {
        self.gesture
            .as_ref()
            .is_some_and(|s| s.moving.is_none() && s.trail.len() > 1)
    }
    pub fn displayed(&self) -> &[Vertex] {
        self.gesture
            .as_ref()
            .filter(|s| s.trail.len() > 1)
            .map(|s| s.trail.as_slice())
            .unwrap_or(&self.points)
    }
    pub fn can_undo(&self) -> bool {
        !self.undo.is_empty()
    }
    pub fn undo(&mut self) {
        self.cancel();
        if let Some(before) = self.undo.pop() {
            self.points = before;
        }
    }
    pub fn cancel(&mut self) {
        self.gesture = None;
    }
    pub fn clear(&mut self) {
        self.cancel();
        self.commit(vec![]);
    }
    fn commit(&mut self, next: Vec<Vertex>) {
        if next == self.points {
            return;
        }
        if self.undo.len() == 64 {
            self.undo.remove(0);
        }
        self.undo.push(std::mem::replace(&mut self.points, next));
    }
    pub fn start(&mut self, point: Corner, frame: Frame) {
        let start = Vertex::from(point);
        let moving = self
            .points
            .iter()
            .enumerate()
            .map(|(i, &v)| (i, frame.distance(start, v)))
            .filter(|&(_, d)| d <= 11.)
            .min_by(|a, b| a.1.total_cmp(&b.1))
            .map(|(i, _)| i);
        self.gesture = Some(Stroke {
            start,
            moving,
            trail: vec![start],
        });
    }
    pub fn track(&mut self, point: Corner, frame: Frame) {
        let Some(s) = self.gesture.as_mut() else {
            return;
        };
        let p = Vertex::from(point);
        if s.trail.len() == 1 && frame.distance(s.start, p) < 4. {
            return;
        }
        if let Some(i) = s.moving {
            if s.trail.len() == 1 {
                s.trail.clone_from(&self.points);
            }
            s.trail[i] = p;
        } else if s
            .trail
            .last()
            .is_none_or(|&prev| frame.distance(prev, p) >= 1.25)
        {
            s.trail.push(p);
            if s.trail.len() >= 1024 {
                s.trail = simplify(&s.trail, frame, 512);
            }
        }
    }
    pub fn finish(&mut self, point: Corner, frame: Frame) -> Result<(), &'static str> {
        self.track(point, frame);
        let Some(s) = self.gesture.take() else {
            return Ok(());
        };
        let result = if s.moving.is_some() {
            if s.trail.len() == 1 && s.trail[0] == s.start {
                return Ok(());
            }
            s.trail
        } else if s.trail.len() > 1 {
            let mut path = simplify(&s.trail, frame, MAX_POINTS);
            if path.len() > 3 && frame.distance(path[0], *path.last().unwrap()) < 5. {
                path.pop();
            }
            // A straight swipe is the first side of a new outline. Appending
            // it to the old polygon would create unintended crossing edges.
            path
        } else {
            let mut points = self.points.clone();
            // Tapping an existing edge splits that edge in place. Otherwise
            // continue the perimeter in the order the operator taps it.
            let n = points.len();
            let mut insert = n;
            if n >= 3 {
                let mut best = 10.0_f32.powi(2);
                for i in 0..n {
                    let d = distance_to_edge_squared(
                        frame.position(s.start),
                        frame.position(points[i]),
                        frame.position(points[(i + 1) % n]),
                    );
                    if d < best {
                        best = d;
                        insert = i + 1;
                    }
                }
            }
            points.insert(insert, s.start);
            points
        };
        if result.len() > MAX_POINTS {
            return Err("Use Undo or start a new outline.");
        }
        if result.len() >= 3 && bounds(&result).is_none() {
            return Err("Trace an area or add a corner away from the line.");
        }
        self.commit(result);
        Ok(())
    }

    pub fn keyboard_start(&mut self) {
        if self.points.is_empty() {
            self.commit(
                [(0.25, 0.3), (0.65, 0.25), (0.75, 0.65), (0.3, 0.75)]
                    .map(Vertex::from)
                    .to_vec(),
            );
        }
    }

    pub fn adjust(&mut self, dx: f64, dy: f64, resize: bool) {
        self.keyboard_start();
        let Some(before) = self.area() else {
            return;
        };
        let mut after = before;
        after.adjust(dx, dy, resize);
        let points = self
            .points
            .iter()
            .map(|p| Vertex {
                x: (after.x + (p.x - before.x) / before.width * after.width).clamp(0., 1.),
                y: (after.y + (p.y - before.y) / before.height * after.height).clamp(0., 1.),
            })
            .collect::<Vec<_>>();
        if bounds(&points).is_some() {
            self.commit(points);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn frame() -> Frame {
        Frame::fit((827, 555), 360., 430.).unwrap()
    }
    fn stroke(d: &mut Lasso, trail: &[Corner]) {
        d.start(trail[0], frame());
        for &p in trail {
            d.track(p, frame());
        }
        d.finish(*trail.last().unwrap(), frame()).unwrap();
    }
    const ROOF: [Corner; 4] = [(0.123, 0.28), (0.50, 0.246), (0.97, 0.42), (0.377, 0.53)];
    #[test]
    fn tap_roof_corners_move_one_and_restore_it() {
        let mut d = Lasso::default();
        for p in ROOF {
            stroke(&mut d, &[p]);
        }
        let corners = d.points.clone();
        let area = d.area().unwrap();
        assert_eq!(area.x, ROOF[0].0);
        assert_eq!(area.y, ROOF[1].1);
        assert_eq!(corners.len(), 4);
        stroke(&mut d, &[ROOF[2], (0.94, 0.46)]);
        assert_ne!(d.points[2], corners[2]);
        assert_eq!(d.points[0], corners[0]);
        d.undo();
        assert_eq!(d.points, corners);
        d.clear();
        assert!(d.area().is_none());
        d.undo();
        assert_eq!(d.points, corners);
        d.start((0.1, 0.1), frame());
        d.track((0.8, 0.1), frame());
        d.cancel();
        assert_eq!(d.points, corners);
    }
    #[test]
    fn a_straight_swipe_starts_a_new_outline_and_undo_restores_the_old_one() {
        let mut d = Lasso::from(ROOF.map(Vertex::from).to_vec());
        let line = [(0.45, 0.56), (0.83, 0.66)];
        stroke(&mut d, &line);
        assert_eq!(d.points, line.map(Vertex::from));
        assert!(d.area().is_none());
        stroke(&mut d, &[(0.53, 0.95)]);
        assert!(d.area().is_some());
        d.undo();
        d.undo();
        assert_eq!(d.points, ROOF.map(Vertex::from));
    }
    #[test]
    fn tapping_an_existing_edge_inserts_a_corner_between_its_endpoints() {
        let mut d = Lasso::from(ROOF.map(Vertex::from).to_vec());
        let p = (0.31, 0.265);
        stroke(&mut d, &[p]);
        assert_eq!(
            d.points,
            [ROOF[0], p, ROOF[1], ROOF[2], ROOF[3]].map(Vertex::from)
        );
        stroke(&mut d, &[p, (0.31, 0.16)]);
        assert_eq!(d.points[1], Vertex::from((0.31, 0.16)));
        d.undo();
        d.undo();
        assert_eq!(d.points, ROOF.map(Vertex::from));
    }
    #[test]
    fn drawing_a_closed_contour_keeps_diagonals_after_zoom_and_roundtrip() {
        let mut d = Lasso::default();
        let mut trace = ROOF.to_vec();
        trace.push(ROOF[0]);
        stroke(&mut d, &trace);
        assert_eq!(d.points, ROOF.map(Vertex::from));
        let mark = super::super::Mark {
            area: d.area().unwrap(),
            points: d.points.clone(),
            comment: "Garage".into(),
            color: Some("#2563eb".into()),
        };
        let raw = serde_json::to_string(&mark).unwrap();
        assert_eq!(
            serde_json::from_str::<super::super::Mark>(&raw).unwrap(),
            mark
        );
        for f in [frame(), Frame::fit((827, 555), 1820., 1620.).unwrap()] {
            for p in &d.points {
                let (x, y) = f.position(*p);
                let (u, v) = f.point(x, y).unwrap();
                assert!((u - p.x).abs() < 0.00001 && (v - p.y).abs() < 0.00001);
            }
        }
        d.adjust(0.5, -0.5, false);
        d.adjust(0.3, 0.5, true);
        assert!(d.area().is_some());
    }
    #[test]
    fn sample_dense_freehand_path_without_cutting_off_the_last_edge() {
        let points = (0..1800)
            .map(|i| {
                let angle = i as f64 / 1800. * std::f64::consts::TAU;
                (0.5 + 0.4 * angle.cos(), 0.5 + 0.4 * angle.sin())
            })
            .collect::<Vec<_>>();
        let mut d = Lasso::default();
        stroke(&mut d, &points);
        assert!((8..=MAX_POINTS).contains(&d.points.len()));
        let b = d.area().unwrap();
        assert!((b.width - 0.8).abs() < 0.01 && (b.height - 0.8).abs() < 0.01);
        d.undo();
        assert!(d.points.is_empty());
    }
    #[test]
    fn no_point_line_or_off_image_can_be_saved() {
        let mut d = Lasso::default();
        stroke(&mut d, &[(0.2, 0.2), (0.8, 0.8)]);
        assert!(d.area().is_none());
        d.start((0.4, 0.4), frame());
        assert!(d.finish((0.4, 0.4), frame()).is_err());
        assert!(bounds(&[(0., 0.), (1., 0.), (0.4, 1.1)].map(Vertex::from)).is_none());
    }
}
