//! Comparison is read-only. Similar views are suggestions, never proof of duplication.
use crate::{
    INK, Landing, MUTED, TINT, WHITE, button, label,
    visit::{Photo, Visit},
};
use gpui::{Context, Div, FontWeight, Role, Stateful, Window, div, prelude::*, px, rgb};

const DELETE: u32 = 0xb42318;

fn review_matches(review: &crate::photo_removal::Review, photo: &Photo) -> bool {
    review.photo_id() == photo.id
}

#[derive(Clone)]
pub(super) struct Pair {
    current: String,
    candidate: String,
}

impl Pair {
    fn new(visit: &Visit, current: &Photo, candidate: &str) -> Option<Self> {
        let target = visit
            .photos
            .iter()
            .find(|p| p.key == candidate && p.key != current.key)?;
        Some(Self {
            current: current.key.clone(),
            candidate: target.key.clone(),
        })
    }
    fn photos<'a>(&self, visit: &'a Visit) -> Option<[(usize, &'a Photo); 2]> {
        let get = |key: &str| visit.photos.iter().enumerate().find(|(_, p)| p.key == key);
        Some([get(&self.current)?, get(&self.candidate)?])
    }
    pub(super) fn available(&self, visit: &Visit) -> bool {
        self.photos(visit).is_some()
    }
}

fn identical(a: &Photo, b: &Photo) -> bool {
    a.sha256
        .as_ref()
        .is_some_and(|sha| !sha.is_empty() && b.sha256.as_ref() == Some(sha))
}

impl Landing {
    pub(super) fn compare_link(&self, photo: &Photo, other: &str, cx: &mut Context<Self>) -> Div {
        let Some(pair) = Pair::new(&self.visit, photo, other) else {
            return label("Comparison photo unavailable in this visit.", 14., MUTED);
        };
        let name = format!("Compare with {}", self.visit.photo_label(other));
        let open = pair.clone();
        let deletable = self.can_save() && !self.failed() && !photo.id.is_empty();
        div()
            .flex()
            .flex_wrap()
            .items_center()
            .gap_2()
            .child(
                button("compare-photos", name.clone())
                    .rounded_md()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(label(name, 14., 0x2350c8).min_w_0().line_height(px(19.)))
                    .on_click(cx.listener(move |this, _, win, cx| {
                        this.gallery.comparison = Some(open.clone());
                        this.gallery.removal = None;
                        win.focus(&this.focus.modal, cx);
                        cx.notify();
                    })),
            )
            .when(deletable, |s| {
                s.child(
                    button("delete-duplicate", "Delete this duplicate photo")
                        .rounded_md()
                        .px_1()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(label("Delete duplicate", 14., DELETE))
                        .on_click(cx.listener(move |this, _, win, cx| {
                            this.delete_duplicate(&pair, win, cx);
                        })),
                )
            })
    }

    /// Show both photos side by side and review deleting the current one,
    /// keeping its links on the other copy.
    fn delete_duplicate(&mut self, pair: &Pair, win: &mut Window, cx: &mut Context<Self>) {
        let Some([(_, current), (_, other)]) = pair.photos(&self.visit) else {
            return;
        };
        let (id, keep) = (current.id.clone(), other.id.clone());
        self.gallery.comparison = Some(pair.clone());
        win.focus(&self.focus.modal, cx);
        self.review_links(&id, true, Some(keep), cx);
        cx.notify();
    }

    pub(super) fn comparison(
        &self,
        pair: &Pair,
        win: &Window,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let safe = win.insets().safe_area;
        let width = (f32::from(win.viewport_size().width - safe.left - safe.right) - 32.)
            .clamp(160., 1120.);
        // Leave room for the deletion review below the photos.
        let review = if self.gallery.removal.is_some() { 300. } else { 0. };
        let h = (f32::from(win.viewport_size().height - safe.top - safe.bottom) - 315. - review)
            .clamp(124., (width * 0.78).max(124.));
        let w = (width - 12.) / 2.;
        let shell = div()
            .id("side-by-side")
            .absolute()
            .inset_0()
            .occlude()
            .bg(rgb(WHITE))
            .on_back_gesture(cx.listener(Self::edge_back))
            .track_focus(&self.focus.modal)
            .role(Role::Dialog)
            .aria_label("Compare photos")
            .pt(safe.top)
            .pb(safe.bottom)
            .pl(safe.left)
            .pr(safe.right)
            .flex()
            .flex_col()
            .items_center();
        let photos = pair.photos(&self.visit);
        let done = if photos.is_some() {
            "Keep both photos"
        } else {
            "Back"
        };
        let close = button("keep-photos", done)
            .w(px(width.min(450.)))
            .min_h(px(48.))
            .mb_3()
            .rounded_md()
            .justify_center()
            .bg(rgb(INK))
            .child(label(done, 15., WHITE).font_weight(FontWeight::SEMIBOLD))
            .on_click(cx.listener(|this, _, win, cx| {
                this.gallery.comparison = None;
                this.gallery.removal = None;
                win.focus(
                    if this.nav.source.is_some() {
                        &this.focus.modal
                    } else {
                        &this.focus.photo
                    },
                    cx,
                );
                cx.notify();
            }));
        let Some([a, b]) = photos else {
            return shell
                .child(label("One of the photos is no longer available.", 15., MUTED).py_4())
                .child(close);
        };
        let same = identical(a.1, b.1);
        let column = |(i, p): (usize, &Photo), id| {
            let title = self.visit.photo_label(&p.file);
            let notes = self
                .visit
                .documents
                .iter()
                .filter(|d| d.photo_filename.as_ref() == Some(&p.file))
                .count();
            let marks = p.annotations.marks.len();
            div()
                .w(px(w))
                .flex()
                .flex_col()
                .gap_1()
                .child(label(
                    format!("Photo {}", self.visit.gallery_position(i) + 1),
                    14.,
                    MUTED,
                ))
                .child(p.marked_image(w, h, id, None).bg(rgb(0xf4f4f5)).rounded_md())
                .child(
                    label(title, 15., INK)
                        .line_height(px(20.))
                        .font_weight(FontWeight::SEMIBOLD)
                        .pt_1(),
                )
                .when_some(p.check_label(), |s, issue| {
                    s.child(label(issue, 13., MUTED).line_height(px(18.)))
                })
                .when_some(p.slot.clone(), |s, title| {
                    s.child(label(title, 14., INK).line_height(px(19.)))
                })
                .when(notes + marks > 0, |s| {
                    s.child(label(format!("Notes {notes} · Marks {marks}"), 13., MUTED))
                })
        };
        shell.child(div().id("compare-scroll").flex_1().min_h_0().w_full().overflow_y_scroll()
            .child(div().mx_auto().w(px(width)).flex().flex_col().gap_3().py_4()
                .child(label("Compare photos",18.,INK).font_weight(FontWeight::SEMIBOLD))
                .child(label(if same {"The files are identical. Each keeps its own links and notes."}
                    else {"These views look similar. Check the details and angle."},15.,MUTED).line_height(px(21.)))
                .child(div().flex().gap_3().child(column(a,"compare-primary")).child(column(b,"compare-match")))
                .map(|s| match &self.gallery.removal {
                    Some(review) if review_matches(review, a.1) => s.child(
                        div().pt_2().border_t_1().border_color(rgb(crate::LINE))
                            .child(self.removal_panel(a.1, review, cx))),
                    _ if self.can_save() && !self.failed() && !a.1.id.is_empty() => {
                        let pair = pair.clone();
                        s.child(button("delete-current", format!("Delete Photo {}", self.visit.gallery_position(a.0) + 1))
                            .self_start().rounded_md().px_1().hover(|s| s.bg(rgb(TINT)))
                            .child(label(format!("Delete Photo {}", self.visit.gallery_position(a.0) + 1), 14., DELETE))
                            .on_click(cx.listener(move |this, _, win, cx| this.delete_duplicate(&pair, win, cx))))
                    }
                    _ => s,
                })))
            .when(self.gallery.removal.is_none(), |s| s.child(close))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn compare15_needs_a_distinct_target_and_only_identical_bytes_are_copies() {
        let mut v = Visit::load(0);
        let key = v.photos[0].key.clone();
        let other = v.photos[1].key.clone();
        assert!(Pair::new(&v, &v.photos[0], &key).is_none());
        assert!(Pair::new(&v, &v.photos[0], "missing.jpg").is_none());
        let pair = Pair::new(&v, &v.photos[0], &other).unwrap();
        v.photos[0].sha256 = Some("abc".into());
        v.photos[1].sha256 = Some("def".into());
        assert!(!identical(&v.photos[0], &v.photos[1]));
        v.photos[1].sha256 = Some("abc".into());
        assert!(identical(&v.photos[0], &v.photos[1]));
        v.photos.swap(0, 1);
        assert_eq!(pair.photos(&v).unwrap()[0].1.key, key);
        v.photos.remove(1);
        assert!(!pair.available(&v));
    }
}
