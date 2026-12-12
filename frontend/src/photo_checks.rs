//! Calm photo checks: a red "Retake needed" only when a photo cannot do its job,
//! an amber "Possible issue" otherwise, and "Use anyway" to keep it.
use std::collections::HashSet;

use gpui::{Context, Div, FontWeight, Stateful, div, prelude::*, px, rgb};

use crate::visit::{Photo, Visit};
use crate::{Landing, WHITE, button, icon, text_style};

pub(crate) const RETAKE_TEXT: u32 = 0xa81d12;
pub(crate) const RETAKE_MARK: u32 = 0xc22417;
pub(crate) const POSSIBLE_TEXT: u32 = 0x7a5a0a;
pub(crate) const POSSIBLE_MARK: u32 = 0xd9a21b;

#[derive(Clone, Copy, PartialEq, Eq, Debug, PartialOrd, Ord)]
pub(crate) enum Level {
    /// The photo cannot show what it is for, e.g. an unreadable meter or a closed cabinet.
    Retake,
    /// Something may be off, e.g. some glare or slight blur. The photo may still do.
    Possible,
}

impl Level {
    pub(crate) fn label(self) -> &'static str {
        match self {
            Self::Retake => "Retake needed",
            Self::Possible => "Possible issue",
        }
    }

    fn colors(self) -> (u32, u32) {
        match self {
            Self::Retake => (RETAKE_TEXT, RETAKE_MARK),
            Self::Possible => (POSSIBLE_TEXT, POSSIBLE_MARK),
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub(crate) struct PhotoCheck {
    pub level: Level,
    /// The defect, e.g. "Glare hides the meter reading."
    pub problem: String,
    /// What to do, e.g. "Retake at an angle without flash."
    pub advice: &'static str,
}

impl PhotoCheck {
    pub(crate) fn sentence(&self) -> String {
        format!("{} {}", self.problem, self.advice)
    }
}

#[derive(Clone, Copy, PartialEq, Debug)]
enum Defect {
    Closed,
    Covered,
    Glare,
    Blur,
    Dark,
    Bright,
    Other,
}

fn mentions(defects: &[String], words: &[&str]) -> bool {
    defects.iter().any(|d| {
        let d = d.to_lowercase();
        // "no glare" or "without blur" is a pass, not a defect.
        let negated = ["no ", "without ", "not "]
            .iter()
            .any(|n| words.iter().any(|w| d.contains(&format!("{n}{w}"))));
        !negated && words.iter().any(|w| d.contains(w))
    })
}

/// What the photo is for, in the words of the retake advice.
fn target(subject: &str) -> &'static str {
    let subject = subject.to_lowercase();
    if subject.contains("meter") && !subject.contains("cabinet") {
        "the meter reading"
    } else if subject.contains("nameplate") {
        "the nameplate"
    } else if subject.contains("cabinet") {
        "the cabinet"
    } else {
        "the detail"
    }
}

impl Photo {
    fn defect_list(&self) -> Vec<String> {
        self.observation
            .as_ref()
            .and_then(|o| o.quality_defects.clone())
            .unwrap_or_default()
            .into_iter()
            .filter(|d| {
                let d = d.trim().to_lowercase();
                !d.is_empty() && d != "none" && !d.starts_with("no ")
            })
            .collect()
    }

    /// The check as the pipeline found it, before the operator's "Use anyway".
    pub(crate) fn raw_check(&self, subject: &str) -> Option<PhotoCheck> {
        let observation = self.observation.as_ref();
        let stats = observation
            .and_then(|o| o.pixel_stats.as_ref())
            .or(self.quality.as_ref());
        let defects = self.defect_list();
        let distractor = observation.is_some_and(|o| o.distractor);
        let unusable = observation.is_some_and(|o| o.usable == Some(false)) && !distractor;
        let unreadable =
            observation.is_some_and(|o| o.usable_for_reading == Some(false)) && !defects.is_empty();
        let dark = stats.is_some_and(|s| s.likely_dark);
        let blurry = stats.is_some_and(|s| s.likely_blurry);
        let level = if unusable || unreadable {
            Level::Retake
        } else if dark || blurry || !defects.is_empty() {
            Level::Possible
        } else {
            return None;
        };
        let defect = if mentions(&defects, &["closed", "door shut", "cover on"]) {
            Defect::Closed
        } else if mentions(
            &defects,
            &["finger", "hand", "obstruct", "block", "covered"],
        ) {
            Defect::Covered
        } else if mentions(&defects, &["glare", "reflection", "flash"]) {
            Defect::Glare
        } else if blurry || mentions(&defects, &["blur", "focus", "motion", "shake"]) {
            Defect::Blur
        } else if dark || mentions(&defects, &["dark", "underexpos", "low light", "shadow"]) {
            Defect::Dark
        } else if mentions(&defects, &["overexpos", "bright", "washed"]) {
            Defect::Bright
        } else {
            Defect::Other
        };
        let target = target(subject);
        let retake = level == Level::Retake;
        let (problem, advice) = match (defect, retake) {
            (Defect::Closed, _) => ("The cabinet is closed.".to_owned(), "Open it and retake."),
            (Defect::Covered, true) => (
                format!("A finger covers {target}."),
                "Retake with the lens clear.",
            ),
            (Defect::Covered, false) => (
                "Something covers part of the photo.".to_owned(),
                "Retake if it hides what you need.",
            ),
            (Defect::Glare, true) => (
                format!("Glare hides {target}."),
                "Retake at an angle without flash.",
            ),
            (Defect::Glare, false) => (
                "Some glare.".to_owned(),
                "Retake at an angle if it is hard to read.",
            ),
            (Defect::Blur, true) => (
                format!("Too blurred to read {target}."),
                "Hold still and tap to focus.",
            ),
            (Defect::Blur, false) => ("Slightly blurred.".to_owned(), "Retake if details matter."),
            (Defect::Dark, true) => (
                format!("Too dark to see {target}."),
                "Turn on a light and retake.",
            ),
            (Defect::Dark, false) => (
                "A bit dark.".to_owned(),
                "Retake with more light if details matter.",
            ),
            (Defect::Bright, true) => (
                format!("Too bright to see {target}."),
                "Retake out of direct light.",
            ),
            (Defect::Bright, false) => (
                "Quite bright.".to_owned(),
                "Retake out of direct light if details matter.",
            ),
            (Defect::Other, true) => (
                format!("Hard to see {target}."),
                "Retake with a clear, close view.",
            ),
            (Defect::Other, false) => {
                let mut first = defects.first().cloned().unwrap_or_default();
                if let Some(c) = first.get(..1) {
                    first = c.to_uppercase() + &first[1..];
                }
                if !first.ends_with('.') {
                    first.push('.');
                }
                (first, "Check it shows what you need.")
            }
        };
        Some(PhotoCheck {
            level,
            problem,
            advice,
        })
    }

    /// "Use anyway" silences the check for good.
    pub(crate) fn check(&self, subject: &str) -> Option<PhotoCheck> {
        self.raw_check(subject).filter(|_| !self.accepted)
    }

    /// Another visit photo this one repeats, if any.
    pub(crate) fn repeats(&self) -> Option<&str> {
        let stats = self
            .observation
            .as_ref()
            .and_then(|o| o.pixel_stats.as_ref())
            .or(self.quality.as_ref());
        self.observation
            .as_ref()
            .and_then(|o| o.duplicate_of.as_deref())
            .or_else(|| stats.and_then(|s| s.likely_duplicate_of.as_deref()))
    }
}

impl Visit {
    pub(crate) fn photo_check(&self, index: usize) -> Option<PhotoCheck> {
        let photo = self.photos.get(index)?;
        photo.check(&self.photo_subject(photo))
    }

    /// Repeats stay in the visit but leave the strip, unless they are the better shot.
    pub(crate) fn similar(&self, index: usize) -> bool {
        let Some(photo) = self.photos.get(index) else {
            return false;
        };
        let Some(other) = photo.repeats() else {
            return false;
        };
        let Some(original) = self
            .photos
            .iter()
            .position(|p| p.key == other || p.file == other)
            .filter(|&o| o != index)
        else {
            return false;
        };
        self.rank(index) >= self.rank(original)
    }

    fn rank(&self, index: usize) -> u8 {
        match self.photo_check(index).map(|c| c.level) {
            None => 0,
            Some(Level::Possible) => 1,
            Some(Level::Retake) => 2,
        }
    }

    /// The clearest photo of a slot first, keeping capture order between equals.
    pub(crate) fn best_first<'a>(&self, files: &'a [String]) -> Vec<&'a String> {
        let mut ranked: Vec<_> = files.iter().collect();
        ranked.sort_by_key(|file| {
            self.photos
                .iter()
                .position(|p| &p.key == *file)
                .map_or(3, |i| self.rank(i))
        });
        ranked
    }

    pub(crate) fn retakes(&self) -> Vec<usize> {
        (0..self.photos.len())
            .filter(|&i| {
                self.photo_check(i)
                    .is_some_and(|c| c.level == Level::Retake)
            })
            .collect()
    }
}

/// "Meter 1.8.0 (readable meter number and reading)" reads as "Meter 1.8.0" in a list.
pub(crate) fn short_subject(subject: &str) -> String {
    let short = subject.split(" (").next().unwrap_or(subject).trim();
    short
        .strip_prefix("Photo of ")
        .or_else(|| short.strip_prefix("Photos of "))
        .map(|rest| {
            let mut c = rest.chars();
            c.next()
                .map(|f| f.to_uppercase().chain(c).collect())
                .unwrap_or_default()
        })
        .unwrap_or_else(|| short.to_owned())
}

/// View state for photo grouping. Nothing here is persisted.
#[derive(Default)]
pub(crate) struct PhotoReview {
    pub show_similar: bool,
    /// `item id/slot id` of photo slots showing every photo.
    pub open_slots: HashSet<String>,
}

/// A small corner mark on a thumbnail. The photo view explains it.
pub(crate) fn badge(level: Level, size: f32) -> Div {
    let (_, mark) = level.colors();
    div()
        .absolute()
        .top(px(3.))
        .right(px(3.))
        .size(px(size))
        .rounded_full()
        .border_2()
        .border_color(rgb(WHITE))
        .bg(rgb(mark))
        .flex()
        .items_center()
        .justify_center()
        .when(level == Level::Retake, |s| {
            s.child(
                div()
                    .w(px(2.))
                    .h(px(size * 0.36))
                    .rounded_full()
                    .bg(rgb(WHITE)),
            )
        })
}

impl Landing {
    pub(crate) fn accept_photo(&mut self, index: usize, accepted: bool, cx: &mut Context<Self>) {
        let Some(photo) = self.visit.photos.get_mut(index) else {
            return;
        };
        photo.accepted = accepted;
        let (visit, id, key) = (self.visit.id.clone(), photo.id.clone(), photo.key.clone());
        cx.notify();
        if id.is_empty() {
            return;
        }
        cx.spawn(async move |entity, cx| {
            if let Err(error) = crate::api::accept_photo(&visit, &id, accepted).await {
                eprintln!("Could not save the photo decision: {error}");
                let _ = entity.update(cx, |this, cx| {
                    if let Some(photo) = this.visit.photos.iter_mut().find(|p| p.key == key) {
                        photo.accepted = !accepted;
                    }
                    cx.notify();
                });
            }
        })
        .detach();
    }

    /// One line under the photo: what is wrong and what to do, plus "Use anyway".
    pub(crate) fn photo_check_line(&self, index: usize, cx: &mut Context<Self>) -> Option<Div> {
        let photo = self.visit.photos.get(index)?;
        let subject = self.visit.photo_subject(photo);
        let enabled = self.can_save();
        if photo.accepted {
            photo.raw_check(&subject)?;
            return Some(
                div()
                    .flex()
                    .items_center()
                    .gap_2()
                    .min_h(px(44.))
                    .child(text_style::meta("Kept despite a photo check").flex_1())
                    .when(enabled, |s| {
                        s.child(
                            button("undo-use-anyway", "Show the photo check again")
                                .px_2()
                                .rounded_md()
                                .hover(|s| s.bg(rgb(crate::TINT)))
                                .child(text_style::action("Show check", text_style::LINK))
                                .on_click(cx.listener(move |this, _, _, cx| {
                                    this.accept_photo(index, false, cx)
                                })),
                        )
                    }),
            );
        }
        let check = photo.check(&subject)?;
        let (text, mark) = check.level.colors();
        let retake = check.level == Level::Retake;
        Some(
            div()
                .flex()
                .items_start()
                .gap_2()
                .py_2()
                .child(
                    div()
                        .mt(px(5.))
                        .size(px(10.))
                        .flex_shrink_0()
                        .rounded_full()
                        .bg(rgb(mark)),
                )
                .child(
                    div()
                        .flex_1()
                        .min_w_0()
                        .flex()
                        .flex_col()
                        .child(
                            text_style::meta_in(check.level.label(), text)
                                .font_weight(FontWeight::SEMIBOLD),
                        )
                        .child(text_style::body(
                            check.sentence(),
                            if retake { crate::INK } else { crate::MUTED },
                        )),
                )
                .when(enabled, |s| {
                    s.child(
                        button("use-anyway", "Use this photo anyway")
                            .flex_shrink_0()
                            .px_2()
                            .rounded_md()
                            .hover(|s| s.bg(rgb(crate::TINT)))
                            .child(text_style::action("Use anyway", text_style::LINK))
                            .on_click(cx.listener(move |this, _, _, cx| {
                                this.accept_photo(index, true, cx)
                            })),
                    )
                }),
        )
    }

    /// Before leaving: each photo that cannot do its job, linking to it.
    pub(crate) fn retake_rows(&self, cx: &mut Context<Self>) -> Option<Div> {
        let retakes = self.visit.retakes();
        if retakes.is_empty() {
            return None;
        }
        let title = if retakes.len() == 1 {
            "1 photo needs a retake".to_owned()
        } else {
            format!("{} photos need a retake", retakes.len())
        };
        Some(
            div()
                .flex()
                .flex_col()
                .border_t_1()
                .border_color(rgb(crate::LINE))
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap_3()
                        .py_3()
                        .child(icon(
                            include_bytes!("../assets/icons/camera.svg"),
                            19.,
                            RETAKE_TEXT,
                        ))
                        .child(text_style::section(title).flex_1()),
                )
                .children(retakes.into_iter().map(|index| {
                    let photo = &self.visit.photos[index];
                    let check = self.visit.photo_check(index).expect("retake");
                    let subject = short_subject(&self.visit.photo_subject(photo));
                    let key = photo.key.clone();
                    button(
                        ("retake", index),
                        format!("{subject}. {}", check.sentence()),
                    )
                    .w_full()
                    .gap_3()
                    .py_1()
                    .pl(px(31.))
                    .rounded_md()
                    .hover(|s| s.bg(rgb(crate::TINT)))
                    .child(
                        div()
                            .relative()
                            .flex_shrink_0()
                            .child(
                                gpui::img(photo.image.clone())
                                    .size(px(40.))
                                    .aspect_square()
                                    .rounded_md()
                                    .object_fit(gpui::ObjectFit::Cover),
                            )
                            .child(badge(Level::Retake, 14.).top(px(-4.)).right(px(-4.))),
                    )
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .flex_1()
                            .min_w_0()
                            .child(text_style::body(subject, crate::INK))
                            .child(text_style::meta(check.problem).truncate()),
                    )
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        16.,
                        crate::MUTED,
                    ))
                    .on_click(
                        cx.listener(move |this, _, win, cx| this.open_photo_file(&key, win, cx)),
                    )
                }))
                .pb_2(),
        )
    }

    /// "N more photos" behind the best photo of a slot.
    pub(crate) fn more_photos_toggle(
        &self,
        slot_key: String,
        hidden: usize,
        open: bool,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let text = if open {
            "Show fewer".to_owned()
        } else if hidden == 1 {
            "1 more photo".to_owned()
        } else {
            format!("{hidden} more photos")
        };
        button(
            gpui::SharedString::from(format!("more-photos-{slot_key}")),
            text.clone(),
        )
        .aria_expanded(open)
        .px_2()
        .rounded_md()
        .hover(|s| s.bg(rgb(crate::TINT)))
        .child(text_style::action(text, text_style::LINK))
        .on_click(cx.listener(move |this, _, _, cx| {
            let slots = &mut this.photo_review.open_slots;
            if !slots.remove(&slot_key) {
                slots.insert(slot_key.clone());
            }
            cx.notify();
        }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::visit::{Observation, Quality};

    fn photo(observation: Observation) -> Photo {
        let mut visit = Visit::load(0);
        let mut photo = visit.photos.remove(0);
        photo.observation = Some(observation);
        photo
    }

    fn defects(list: &[&str]) -> Option<Vec<String>> {
        Some(list.iter().map(|s| s.to_string()).collect())
    }

    #[test]
    fn unreadable_meter_glare_needs_a_retake_with_one_clear_instruction() {
        let p = photo(Observation {
            usable: Some(true),
            usable_for_reading: Some(false),
            quality_defects: defects(&["flash glare over the LCD"]),
            ..Default::default()
        });
        let check = p.check("Photo of meter 1.8.0").unwrap();
        assert_eq!(check.level, Level::Retake);
        assert_eq!(
            check.sentence(),
            "Glare hides the meter reading. Retake at an angle without flash."
        );
    }

    #[test]
    fn closed_cabinet_is_a_retake_and_slight_issues_stay_hints() {
        let closed = photo(Observation {
            usable: Some(false),
            quality_defects: defects(&["closed meter cabinet door"]),
            ..Default::default()
        });
        let check = closed.check("Meter cabinet").unwrap();
        assert_eq!(
            (check.level, check.problem.as_str()),
            (Level::Retake, "The cabinet is closed.")
        );
        let glare = photo(Observation {
            usable: Some(true),
            quality_defects: defects(&["slight glare on the left"]),
            ..Default::default()
        });
        assert_eq!(glare.check("Roof").unwrap().level, Level::Possible);
        let mut blurred = photo(Observation::default());
        blurred.quality = Some(Quality {
            likely_blurry: true,
            ..Default::default()
        });
        let check = blurred.check("Roof").unwrap();
        assert_eq!(check.level, Level::Possible);
        assert!(check.problem.contains("blurred"));
    }

    #[test]
    fn clean_photos_negations_and_distractors_raise_nothing() {
        let clean = photo(Observation {
            usable: Some(true),
            quality_defects: defects(&["none", "no glare"]),
            pixel_stats: Some(Quality::default()),
            ..Default::default()
        });
        assert_eq!(clean.check("Roof"), None);
        let pocket = photo(Observation {
            usable: Some(false),
            distractor: true,
            ..Default::default()
        });
        assert_eq!(pocket.check("Site photo"), None);
    }

    #[test]
    fn list_subjects_drop_the_explanation() {
        assert_eq!(
            short_subject("Meter 1.8.0 (readable meter number and reading)"),
            "Meter 1.8.0"
        );
        assert_eq!(
            short_subject("Photo of the service connection box"),
            "The service connection box"
        );
        assert_eq!(short_subject("Roof tile"), "Roof tile");
    }

    #[test]
    fn use_anyway_silences_the_check_but_keeps_it_known() {
        let mut p = photo(Observation {
            usable: Some(false),
            quality_defects: defects(&["finger covering the lens"]),
            ..Default::default()
        });
        assert!(p.check("Nameplate").unwrap().problem.contains("finger"));
        p.accepted = true;
        assert_eq!(p.check("Nameplate"), None);
        assert!(p.raw_check("Nameplate").is_some());
    }

    #[test]
    fn repeats_hide_behind_the_better_shot_and_retakes_are_listed() {
        let mut visit = Visit::load(0);
        let original = visit.photos[0].key.clone();
        visit.photos[1].observation = Some(Observation {
            duplicate_of: Some(original.clone()),
            ..Default::default()
        });
        assert!(visit.similar(1));
        assert!(!visit.similar(0));
        // A blurred original makes the repeat the better shot.
        visit.photos[0].observation = Some(Observation {
            usable: Some(false),
            quality_defects: defects(&["motion blur"]),
            ..Default::default()
        });
        assert!(!visit.similar(1));
        assert_eq!(visit.retakes(), [0]);
        let files = vec![original, visit.photos[1].key.clone()];
        assert_eq!(visit.best_first(&files)[0], &files[1]);
        visit.photos[0].accepted = true;
        assert!(visit.retakes().is_empty());
    }
}
