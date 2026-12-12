//! Calm photo checks on top of `photo_quality`: a red "Retake needed" only when a
//! photo cannot do its job, an amber "Possible issue" otherwise, "Use anyway" to keep
//! it, the best shot of a slot first and repeats behind "N more photos".
use std::collections::HashSet;

use gpui::{Context, Div, Stateful, div, prelude::*, px, rgb};

use crate::visit::Visit;
use crate::{Landing, button, icon, text_style};

pub(crate) const RETAKE_TEXT: u32 = 0xa81d12;
pub(crate) const RETAKE_BG: u32 = 0xfde8e6;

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
}

/// One photo's check for lists such as "Before leaving": the level and the advice of
/// its first warning. The warnings themselves come from `photo_quality`.
#[derive(Clone, Debug, PartialEq)]
pub(crate) struct PhotoCheck {
    pub level: Level,
    /// "Too dark · Retake in better light."
    pub advice: &'static str,
}

impl PhotoCheck {
    /// The defect alone, e.g. "Too dark".
    pub(crate) fn problem(&self) -> &'static str {
        self.advice
            .split_once(" · ")
            .map_or(self.advice, |(problem, _)| problem)
    }

    /// The defect and what to do, read as one sentence.
    pub(crate) fn sentence(&self) -> String {
        match self.advice.split_once(" · ") {
            Some((problem, advice)) => format!("{problem}. {advice}"),
            None => self.advice.to_owned(),
        }
    }
}

impl Visit {
    pub(crate) fn photo_check(&self, index: usize) -> Option<PhotoCheck> {
        let photo = self.photos.get(index)?;
        let level = photo.level()?;
        let meter = self.photo_subject(photo).to_lowercase().contains("meter")
            || photo.caption.to_lowercase().contains("meter");
        Some(PhotoCheck {
            level,
            advice: photo.first_advice(meter)?,
        })
    }

    /// Repeats stay in the visit but leave the strip, unless they are the better shot.
    pub(crate) fn similar(&self, index: usize) -> bool {
        let Some(photo) = self.photos.get(index) else {
            return false;
        };
        let Some(other) = photo.duplicate_of() else {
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

    /// Quality only: being a repeat does not make a photo worse.
    fn rank(&self, index: usize) -> u8 {
        let Some(photo) = self.photos.get(index) else {
            return 3;
        };
        match photo.quality_level() {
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
            .filter(|&i| self.photos[i].level() == Some(Level::Retake))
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

impl Landing {
    /// "Use anyway" keeps a photo despite its warnings; `false` shows them again.
    pub(crate) fn accept_photo(&mut self, key: &str, accepted: bool, cx: &mut Context<Self>) {
        let Some(photo) = self.visit.photos.iter_mut().find(|p| p.key == key) else {
            return;
        };
        photo.accepted = accepted;
        let (visit, id, key) = (self.visit.id.clone(), photo.id.clone(), photo.key.clone());
        self.visit.refresh_gallery_order();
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
                    this.visit.refresh_gallery_order();
                    cx.notify();
                });
            }
        })
        .detach();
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
                            .children(photo.photo_badge(true)),
                    )
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .flex_1()
                            .min_w_0()
                            .child(text_style::body(subject, crate::INK))
                            .child(text_style::meta(check.problem()).truncate()),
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

    fn visit_with(observation: Observation) -> Visit {
        let mut visit = Visit::load(0);
        visit.photos[0].observation = Some(observation);
        visit
    }

    fn defects(list: &[&str]) -> Option<Vec<String>> {
        Some(list.iter().map(|s| s.to_string()).collect())
    }

    #[test]
    fn unreadable_meter_glare_needs_a_retake_with_one_clear_instruction() {
        let visit = visit_with(Observation {
            usable: Some(true),
            usable_for_reading: Some(false),
            quality_defects: defects(&["flash glare over the LCD"]),
            ..Default::default()
        });
        let check = visit.photo_check(0).unwrap();
        assert_eq!(check.level, Level::Retake);
        assert_eq!(check.problem(), "Glare");
        assert_eq!(
            check.sentence(),
            "Glare. Turn off the flash and move slightly to one side."
        );
    }

    #[test]
    fn unusable_photos_are_retakes_and_slight_issues_stay_hints() {
        let closed = visit_with(Observation {
            usable: Some(false),
            quality_defects: defects(&["closed meter cabinet door"]),
            ..Default::default()
        });
        assert_eq!(closed.photo_check(0).unwrap().level, Level::Retake);
        let glare = visit_with(Observation {
            usable: Some(true),
            quality_defects: defects(&["slight glare on the left"]),
            ..Default::default()
        });
        assert_eq!(glare.photo_check(0).unwrap().level, Level::Possible);
        let mut blurred = visit_with(Observation::default());
        blurred.photos[0].quality = Some(Quality {
            likely_blurry: true,
            ..Default::default()
        });
        let check = blurred.photo_check(0).unwrap();
        assert_eq!(check.level, Level::Possible);
        assert!(check.problem().contains("blur"));
    }

    #[test]
    fn clean_photos_negations_and_distractors_raise_nothing() {
        let clean = visit_with(Observation {
            usable: Some(true),
            quality_defects: defects(&["no glare"]),
            pixel_stats: Some(Quality::default()),
            ..Default::default()
        });
        assert_eq!(clean.photo_check(0), None);
        let pocket = visit_with(Observation {
            usable: Some(false),
            distractor: true,
            pixel_stats: Some(Quality::default()),
            ..Default::default()
        });
        assert_eq!(pocket.photo_check(0), None);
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
        let mut visit = visit_with(Observation {
            usable: Some(false),
            quality_defects: defects(&["finger covering the lens"]),
            ..Default::default()
        });
        let photo = &mut visit.photos[0];
        assert_eq!(photo.check_label(), Some("Blocked"));
        assert_eq!(photo.level(), Some(Level::Retake));
        photo.accepted = true;
        assert_eq!(photo.check_label(), None);
        assert!(photo.photo_badge(false).is_none());
        assert_eq!(photo.level(), None);
        assert_eq!(photo.found_level(), Some(Level::Retake));
        assert_eq!(visit.photo_check(0), None);
    }

    #[test]
    fn repeats_hide_behind_the_better_shot_and_retakes_are_listed() {
        let mut visit = Visit::load(0);
        for photo in &mut visit.photos {
            photo.quality = Some(Quality::default());
        }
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
