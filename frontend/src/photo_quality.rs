//! Upload checks and the later visual review belong to a particular file.
//! A successful pixel check says nothing about reflections or the camera angle.
use crate::{INK, Landing, MUTED, TINT, button, icon, label, visit::Photo};
use gpui::{Context, Div, FontWeight, div, prelude::*, px, rgb};

const CAUTION: u32 = 0x85420a;
const LINK: u32 = 0x2350c8;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum Issue {
    Failed,
    Duplicate,
    Dark,
    Blur,
    Glare,
    Reflection,
    Exposure,
    Blocked,
    Unclear,
    Detail,
    Similar,
    Review,
}

impl Issue {
    fn title(self) -> &'static str {
        match self {
            Self::Failed => "Retry",
            Self::Duplicate => "Copy",
            Self::Dark => "Dark",
            Self::Blur => "Blur",
            Self::Glare => "Glare",
            Self::Reflection => "Glare",
            Self::Exposure => "Light",
            Self::Blocked => "Blocked",
            Self::Unclear => "Retake",
            Self::Detail => "Detail",
            Self::Similar => "Similar",
            Self::Review => "Review",
        }
    }

    fn advice(self, meter: bool) -> &'static str {
        match self {
            Self::Failed => "Photo saved. The quality check failed.",
            Self::Duplicate => "Duplicate photo · Already in this visit",
            Self::Dark => "Too dark · Retake in better light.",
            Self::Blur if meter => {
                "Possible blur · Retake in focus with the meter number and reading visible."
            }
            Self::Blur => "Possible blur · Hold the camera steady and tap to focus.",
            Self::Glare => "Glare · Turn off the flash and move slightly to one side.",
            Self::Reflection => "Reflection · Change the angle until the details are visible.",
            Self::Exposure => "Uneven lighting · Adjust the exposure and retake.",
            Self::Blocked => "View blocked · Move your hand or the camera to reveal the subject.",
            Self::Unclear => "Hard to see · Retake the whole subject in focus.",
            Self::Detail => "Detail hard to read · Add a close-up.",
            Self::Similar => "Similar view · Compare the two photos.",
            Self::Review => "Review photo details",
        }
    }
}

fn affirmative_clause(clause: &str) -> bool {
    !clause.is_empty()
        && !clause.split_whitespace().any(|word| {
            matches!(
                word,
                "no" | "not" | "without" | "ohne" | "nicht" | "kein" | "keine" | "keinen"
            )
        })
}

fn mentions(clause: &str, terms: &[&str]) -> bool {
    // Match stems such as "obstruct" in "obstruction", never "unobstructed".
    terms.iter().any(|term| {
        clause
            .match_indices(term)
            .any(|(start, _)| !clause[..start].ends_with(char::is_alphanumeric))
    })
}

impl Photo {
    pub(super) fn duplicate_of(&self) -> Option<&str> {
        self.quality
            .as_ref()
            .filter(|q| q.exact_duplicate)
            .and_then(|q| q.likely_duplicate_of.as_deref())
            .or_else(|| self.observation.as_ref()?.duplicate_of.as_deref())
            .or_else(|| {
                self.observation
                    .as_ref()?
                    .pixel_stats
                    .as_ref()?
                    .likely_duplicate_of
                    .as_deref()
            })
            .or_else(|| self.quality.as_ref()?.likely_duplicate_of.as_deref())
            .filter(|file| *file != self.key)
    }

    fn defects(&self) -> &[String] {
        self.observation
            .as_ref()
            .and_then(|o| o.quality_defects.as_deref())
            .unwrap_or_default()
    }

    fn checked(&self) -> bool {
        self.quality.is_some()
            || self
                .observation
                .as_ref()
                .is_some_and(|o| o.pixel_stats.is_some())
    }

    fn issues(&self) -> Vec<Issue> {
        let mut issues = Vec::new();
        let stats = self.quality.iter().chain(
            self.observation
                .iter()
                .filter_map(|o| o.pixel_stats.as_ref()),
        );
        let notes = self.defects().join(";").to_lowercase();
        let mut clauses = notes
            .split([',', '.', ';'])
            .map(str::trim)
            .filter(|s| affirmative_clause(s));
        let defect = |key: &str, words: &[&str]| {
            self.series_check
                .as_ref()
                .is_some_and(|c| c.issues.iter().any(|i| i == key))
                || clauses.clone().any(|d| mentions(d, words))
        };
        if !self.checked() && !self.id.is_empty() {
            issues.push(Issue::Failed);
        }
        let exact = stats.clone().any(|s| s.exact_duplicate);
        if exact {
            issues.push(Issue::Duplicate);
        }
        if stats.clone().any(|s| s.likely_dark)
            || defect(
                "dark",
                &[
                    "too dark",
                    "low light",
                    "underexpos",
                    "too dim",
                    "zu dunkel",
                    "unterbelichtet",
                ],
            )
        {
            issues.push(Issue::Dark);
        } else if defect("exposure", &["overexpos", "bad exposure", "überbelichtet"]) {
            issues.push(Issue::Exposure);
        }
        if stats.clone().any(|s| s.likely_blurry)
            || defect("blur", &["blur", "out of focus", "unscharf", "verwackelt"])
        {
            issues.push(Issue::Blur);
        }
        if defect("reflection", &["reflection", "reflexion", "spiegelung"]) {
            issues.push(Issue::Reflection);
        } else if defect("glare", &["glare", "blendfleck", "blendung"]) {
            issues.push(Issue::Glare);
        }
        if defect(
            "obstruction",
            &[
                "obstruct",
                "occlud",
                "occlusion",
                "blocked",
                "finger",
                "verdeckt",
                "verdeckung",
            ],
        ) {
            issues.push(Issue::Blocked);
        }
        if issues.is_empty() {
            if self
                .observation
                .as_ref()
                .is_some_and(|o| o.usable == Some(false))
            {
                issues.push(Issue::Unclear);
            } else if self
                .observation
                .as_ref()
                .is_some_and(|o| o.usable_for_reading == Some(false))
                && !self.defects().is_empty()
            {
                issues.push(Issue::Detail);
            }
        }
        if !exact && self.duplicate_of().is_some() {
            issues.push(Issue::Similar);
        }
        // A readable image can have context notes about objects outside the subject.
        if issues.is_empty()
            && self
                .observation
                .as_ref()
                .is_some_and(|o| o.usable_for_reading.is_none())
            && clauses.any(|s| !s.contains("unobstructed") && !s.contains("unblocked"))
        {
            issues.push(Issue::Review);
        }
        issues
    }

    pub(super) fn quality_warning(&self) -> Option<&'static str> {
        self.issues().first().map(|issue| issue.advice(false))
    }

    pub(super) fn check_label(&self) -> Option<&'static str> {
        self.issues().first().map(|issue| issue.title())
    }

    pub(super) fn with_check_label(&self, mut title: String) -> String {
        if let Some(warning) = self.check_label() {
            title.push_str(" · ");
            title.push_str(warning);
        }
        title
    }

    pub(super) fn photo_badge(&self, small: bool) -> Option<Div> {
        let name = self.check_label()?;
        Some(
            div()
                .absolute()
                .bottom(px(2.))
                .left(px(2.))
                .rounded_sm()
                .bg(rgb(0xfff1d7))
                .flex()
                .items_center()
                .gap(px(2.))
                .px(px(3.))
                .py(px(2.))
                .child(icon(
                    include_bytes!("../assets/icons/alert.svg"),
                    12.,
                    CAUTION,
                ))
                .when(!small, |s| {
                    s.child(
                        label(name, 11., CAUTION)
                            .line_height(px(13.))
                            .font_weight(FontWeight::SEMIBOLD),
                    )
                }),
        )
    }
}

impl Landing {
    pub(super) fn photo_check(&self, photo: &Photo, cx: &mut Context<Self>) -> Option<Div> {
        let mut issues = photo.issues();
        let details = photo.defects();
        if issues.is_empty() && details.is_empty() && photo.checked() {
            return None;
        }
        let warning = !issues.is_empty();
        let meter = self
            .visit
            .photo_subject(photo)
            .to_lowercase()
            .contains("meter")
            || photo.caption.to_lowercase().contains("meter");
        let text = if !issues.is_empty() {
            issues.remove(0).advice(meter)
        } else if !details.is_empty() {
            "Photo details"
        } else {
            "Photo quality unchecked"
        };
        let open = self.gallery.checks_open;
        let color = if warning { CAUTION } else { MUTED };
        let summary = div()
            .flex()
            .flex_1()
            .min_w_0()
            .items_center()
            .gap_2()
            .when(warning, |s| {
                s.child(icon(
                    include_bytes!("../assets/icons/alert.svg"),
                    16.,
                    CAUTION,
                ))
            })
            .child(
                label(text, 14., color)
                    .flex_1()
                    .min_w_0()
                    .line_height(px(19.)),
            );
        let mut panel = div().flex().flex_col().gap_1();
        if details.is_empty() {
            panel = panel.child(summary.py_2());
        } else {
            panel = panel
                .child(
                    button("photo-quality", text)
                        .aria_expanded(open)
                        .w_full()
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(summary)
                        .child(icon(
                            if open {
                                include_bytes!("../assets/icons/chevron-up.svg")
                            } else {
                                include_bytes!("../assets/icons/chevron-down.svg")
                            },
                            15.,
                            MUTED,
                        ))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            this.gallery.checks_open = !open;
                            cx.notify();
                        })),
                )
                .when(open, |s| {
                    s.children(details.iter().enumerate().map(|(i, d)| {
                        self.linked_text(("quality-source", i), d, 14., INK, cx)
                            .line_height(px(20.))
                            .pb_1()
                    }))
                });
        }
        let id = photo.id.clone();
        let retry = self.can_save() && !self.failed();
        Some(
            panel
                .children(issues.into_iter().map(|issue| {
                    label(issue.advice(meter), 14., color)
                        .line_height(px(19.))
                        .pl_6()
                }))
                .when(!photo.checked() && !id.is_empty(), |s| {
                    s.child(
                        button("retry-photo-check", "Retry photo check")
                            .self_start()
                            .px_2()
                            .rounded_md()
                            .child(label(
                                if self.connection.saving {
                                    "Checking…"
                                } else {
                                    "Retry photo check"
                                },
                                14.,
                                LINK,
                            ))
                            .when(!retry, |s| s.tab_stop(false).opacity(0.5).cursor_default())
                            .when(retry, |s| {
                                s.hover(|s| s.bg(rgb(TINT))).on_click(cx.listener(
                                    move |this, _, _, cx| this.check_photo(id.clone(), cx),
                                ))
                            }),
                    )
                })
                .when_some(photo.duplicate_of(), |s, file| {
                    s.child(self.compare_link(photo, file, cx))
                }),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::visit::{Observation, Quality, SeriesCheck, Visit};
    #[test]
    fn checks_08_never_count_a_missing_result_as_clear() {
        let mut visit = Visit::load(0);
        let photo = &mut visit.photos[0];
        photo.id = "server".into();
        assert_eq!(photo.check_label(), Some("Retry"));
        photo.quality = Some(Quality::default());
        assert_eq!(photo.check_label(), None);
        photo.series_check = Some(
            serde_json::from_value(serde_json::json!({
                "issues": [], "confirmed": ["glare", "exposure", "obstruction"]
            }))
            .unwrap(),
        );
        assert_eq!(photo.check_label(), None);
        assert_eq!(photo.with_check_label("Meter".into()), "Meter");
        assert!(photo.photo_badge(false).is_none());
    }

    #[test]
    fn gallery_keeps_capture_order_within_groups_and_tracks_the_same_file_after_retry() {
        let mut visit = Visit::load(0);
        visit.photos.truncate(4);
        for (i, photo) in visit.photos.iter_mut().enumerate() {
            photo.id = i.to_string();
            photo.quality = Some(Quality::default());
        }
        let selected = 1;
        let key = visit.photos[selected].key.clone();
        visit.photos[selected].quality = None;
        visit.photos[3].quality.as_mut().unwrap().likely_blurry = true;
        visit.refresh_gallery_order();
        assert_eq!(visit.gallery_order, [1, 3, 0, 2]);
        assert_eq!(visit.lead_photo(), selected);
        assert_eq!(visit.gallery_position(selected), 0);

        visit.photos[selected].quality = Some(Quality::default());
        visit.refresh_gallery_order();
        assert_eq!(visit.gallery_order, [3, 0, 1, 2]);
        assert_eq!(visit.gallery_position(selected), 2);
        assert_eq!(visit.photos[selected].key, key);
        assert_eq!(visit.lead_photo(), 3);

        visit.photos[3].quality = Some(Quality::default());
        visit.refresh_gallery_order();
        assert_eq!(visit.gallery_order, [0, 1, 2, 3]);
    }

    #[test]
    fn readable_meter_is_not_blocked_by_a_note_about_the_breaker_row() {
        let mut visit = Visit::load(0);
        let photo = &mut visit.photos[0];
        photo.quality = Some(Quality::default());
        photo.observation = Some(Observation {
            usable: Some(true),
            usable_for_reading: Some(true),
            quality_defects: Some(vec![
                "The upper breaker row is cropped; no breaker rating is legible. The meter number and LCD are unobstructed.".into(),
                "The display is unblocked and not occluded.".into(),
                "Die Anzeige ist nicht verdeckt.".into(),
            ]),
            ..Default::default()
        });
        assert!(photo.issues().is_empty());
        assert_eq!(photo.check_label(), None);
        assert_eq!(photo.defects().len(), 3);
        for defect in [
            "Partially obstructed",
            "A finger blocks the lens",
            "LCD is occluded",
            "Anzeige verdeckt",
        ] {
            photo.observation.as_mut().unwrap().quality_defects = Some(vec![defect.into()]);
            assert_eq!(photo.issues(), [Issue::Blocked], "{defect}");
        }
    }

    #[test]
    fn warnings_06b_follow_the_photo_and_include_actionable_defects() {
        let mut visit = Visit::load(0);
        let photo = &mut visit.photos[0];
        photo.quality = Some(Quality {
            likely_blurry: true,
            ..Default::default()
        });
        photo.series_check = Some(SeriesCheck {
            issues: vec!["glare".into(), "obstruction".into()],
        });
        assert_eq!(photo.issues(), [Issue::Blur, Issue::Glare, Issue::Blocked]);
        assert!(Issue::Blur.advice(true).contains("meter number"));
        photo.observation = Some(Observation {
            quality_defects: Some(vec!["Strong reflection".into(), "Too dark".into()]),
            ..Default::default()
        });
        assert_eq!(
            photo.issues(),
            [Issue::Dark, Issue::Blur, Issue::Reflection, Issue::Blocked]
        );
        let other = &mut visit.photos[1];
        other.quality = Some(Quality::default());
        other.observation = Some(Observation {
            quality_defects: Some(vec!["No glare or blur".into(), "No fingers".into()]),
            ..Default::default()
        });
        assert!(other.issues().is_empty());
    }
}
