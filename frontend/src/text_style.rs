//! Four text roles keep every screen calm and consistent, also at phone width.
//!
//! Sizes follow docs/reonic-design-language.md: card title `text-lg font-semibold`,
//! body `text-sm`, dense app metadata 11–12px. Everything else is colour, not size.
use gpui::{Div, FontWeight, SharedString, prelude::*, px};

use crate::{INK, MUTED, label};

/// Page and dialog titles: "Before leaving", "Site photos", a section name.
pub(crate) const TITLE: f32 = 18.;
/// Group headings inside a page and emphasised row titles.
pub(crate) const SECTION: f32 = 15.;
/// Answers, notes, list rows and actions.
pub(crate) const BODY: f32 = 14.;
/// Context under a title, counts, file names and pills.
pub(crate) const META: f32 = 12.;

/// Links and text actions (`info` pill text from the design doc).
pub(crate) const LINK: u32 = 0x2350c8;

pub(crate) const TITLE_LINE: f32 = 24.;
pub(crate) const SECTION_LINE: f32 = 20.;
pub(crate) const BODY_LINE: f32 = 20.;
pub(crate) const META_LINE: f32 = 16.;

pub(crate) fn title(text: impl Into<SharedString>) -> Div {
    label(text, TITLE, INK)
        .font_weight(FontWeight::SEMIBOLD)
        .line_height(px(TITLE_LINE))
}

pub(crate) fn section(text: impl Into<SharedString>) -> Div {
    label(text, SECTION, INK)
        .font_weight(FontWeight::SEMIBOLD)
        .line_height(px(SECTION_LINE))
}

pub(crate) fn body(text: impl Into<SharedString>, color: u32) -> Div {
    label(text, BODY, color).line_height(px(BODY_LINE))
}

/// A tappable text action in the body size.
pub(crate) fn action(text: impl Into<SharedString>, color: u32) -> Div {
    body(text, color).font_weight(FontWeight::MEDIUM)
}

pub(crate) fn meta(text: impl Into<SharedString>) -> Div {
    meta_in(text, MUTED)
}

pub(crate) fn meta_in(text: impl Into<SharedString>, color: u32) -> Div {
    label(text, META, color).line_height(px(META_LINE))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roles_step_down_and_stay_readable() {
        let sizes = [TITLE, SECTION, BODY, META];
        assert!(sizes.windows(2).all(|w| w[0] > w[1]));
        const { assert!(META >= 12., "phone metadata stays legible") };
        for (size, line) in [
            (TITLE, TITLE_LINE),
            (SECTION, SECTION_LINE),
            (BODY, BODY_LINE),
            (META, META_LINE),
        ] {
            assert!(line >= size * 1.25 && line <= size * 1.45);
        }
    }
}
