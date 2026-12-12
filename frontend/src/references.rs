//! Photo names, transcript times and document names in notes open their source.
use std::ops::Range;

use gpui::{
    AnyElement, Context, ElementId, HighlightStyle, InteractiveText, StyledText, UnderlineStyle,
    Window, div, prelude::*, px, rgb,
};

use crate::visit::Visit;
use crate::{Landing, Pane, text_style};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Reference {
    /// Index into `Visit::photos`.
    Photo(usize),
    /// Index into `Visit::segments`.
    Segment(usize),
    /// Index into `Visit::documents`.
    Document(usize),
}

fn word_char(c: char) -> bool {
    c.is_alphanumeric() || c == '_' || c == '-'
}

/// Every case-insensitive match of `needle` that is not part of a longer word.
fn whole_matches(text: &str, needle: &str) -> Vec<Range<usize>> {
    if needle.is_empty() {
        return vec![];
    }
    let lower = text.to_lowercase();
    let needle = needle.to_lowercase();
    // Lower-casing can change byte lengths. Only search when offsets still line up.
    if lower.len() != text.len() {
        return vec![];
    }
    let mut found = vec![];
    let mut from = 0;
    while let Some(at) = lower[from..].find(&needle) {
        let start = from + at;
        let end = start + needle.len();
        let before = text[..start].chars().next_back();
        let after = text[end..].chars().next();
        let after_ok = match after {
            // "IMG_4711." ends a sentence, "IMG_4711.jpg" continues the name.
            Some('.') => !text[end + 1..].starts_with(|c: char| c.is_alphanumeric()),
            Some(c) => !word_char(c),
            None => true,
        };
        if !before.is_some_and(word_char) && after_ok {
            found.push(start..end);
        }
        from = end;
    }
    found
}

/// `m:ss`, `mm:ss` or `h:mm:ss`, optionally in brackets, as seconds.
fn timestamps(text: &str) -> Vec<(Range<usize>, u32)> {
    let bytes = text.as_bytes();
    let mut found = vec![];
    let mut i = 0;
    while i < bytes.len() {
        let joined =
            i > 0 && matches!(bytes[i - 1], b'0'..=b'9' | b'a'..=b'z' | b'A'..=b'Z' | b':' | b'.');
        if !bytes[i].is_ascii_digit() || joined {
            i += 1;
            continue;
        }
        let mut parts = vec![];
        let mut j = i;
        loop {
            let start = j;
            while j < bytes.len() && bytes[j].is_ascii_digit() {
                j += 1;
            }
            parts.push((start, j));
            if parts.len() < 3
                && bytes.get(j) == Some(&b':')
                && bytes.get(j + 1).is_some_and(u8::is_ascii_digit)
            {
                j += 1;
                continue;
            }
            break;
        }
        let digits: Vec<_> = parts.iter().map(|(s, e)| &text[*s..*e]).collect();
        let valid = digits.len() >= 2
            && digits[0].len() <= 2
            && digits[1..].iter().all(|d| d.len() == 2)
            && !(j < bytes.len() && (bytes[j].is_ascii_alphanumeric() || bytes[j] == b':'));
        if valid {
            let n: Vec<u32> = digits.iter().map(|d| d.parse().unwrap_or(0)).collect();
            if n[1..].iter().all(|&v| v < 60) {
                let seconds = n.iter().fold(0, |total, v| total * 60 + v);
                found.push((i..j, seconds));
            }
        }
        i = j.max(i + 1);
    }
    found
}

/// The passage being spoken at `seconds`.
fn segment_at(visit: &Visit, seconds: u32) -> Option<usize> {
    let last = visit.segments.last()?;
    // A time far beyond the recording is a clock time, not a citation.
    if seconds as f32 > last.time_seconds + 120. {
        return None;
    }
    // Match what the transcript shows: times are cut to whole seconds there.
    visit
        .segments
        .iter()
        .rposition(|s| s.time_seconds as u32 <= seconds)
        .or(Some(0))
}

/// Find links in reading order. The first match wins where two overlap.
pub(crate) fn find(text: &str, visit: &Visit) -> Vec<(Range<usize>, Reference)> {
    let mut found: Vec<(Range<usize>, Reference)> = vec![];
    for (index, photo) in visit.photos.iter().enumerate() {
        let mut names = vec![photo.file.as_str()];
        // Notes often drop the extension: "see IMG_4711".
        if let Some((stem, _)) = photo.file.rsplit_once('.')
            && stem.len() >= 5
        {
            names.push(stem);
        }
        for name in names {
            for range in whole_matches(text, name) {
                found.push((range, Reference::Photo(index)));
            }
        }
    }
    for (index, document) in visit.documents.iter().enumerate() {
        let name = document.filename.rsplit('/').next().unwrap_or_default();
        if name.len() >= 5 {
            for range in whole_matches(text, name) {
                found.push((range, Reference::Document(index)));
            }
        }
    }
    for (range, seconds) in timestamps(text) {
        if let Some(segment) = segment_at(visit, seconds) {
            found.push((range, Reference::Segment(segment)));
        }
    }
    // Prefer the longest match at a position, then drop overlaps.
    found.sort_by_key(|(r, _)| (r.start, std::cmp::Reverse(r.end)));
    let mut kept: Vec<(Range<usize>, Reference)> = vec![];
    for (range, reference) in found {
        if kept.last().is_none_or(|(last, _)| range.start >= last.end) {
            kept.push((range, reference));
        }
    }
    kept
}

impl Landing {
    /// Text with its references as links. `context` is the checklist item it belongs to.
    pub(crate) fn linked_text(
        &self,
        id: impl Into<ElementId>,
        text: impl Into<gpui::SharedString>,
        size: f32,
        color: u32,
        context: Option<usize>,
        cx: &mut Context<Self>,
    ) -> AnyElement {
        let text = text.into();
        let line = if size <= text_style::BODY {
            text_style::BODY_LINE
        } else {
            size * 1.42
        };
        let base = div()
            .text_size(px(size))
            .text_color(rgb(color))
            .line_height(px(line));
        let links = find(&text, &self.visit);
        if links.is_empty() {
            return base.child(text).into_any_element();
        }
        let link = HighlightStyle {
            color: Some(rgb(text_style::LINK).into()),
            underline: Some(UnderlineStyle {
                thickness: px(1.),
                color: Some(gpui::rgba(0x2350c866).into()),
                wavy: false,
            }),
            ..Default::default()
        };
        let ranges: Vec<_> = links.iter().map(|(r, _)| r.clone()).collect();
        let targets: Vec<_> = links.iter().map(|(_, t)| *t).collect();
        let styled =
            StyledText::new(text).with_highlights(ranges.iter().map(|r| (r.clone(), link)));
        let entity = cx.weak_entity();
        base.child(
            InteractiveText::new(id, styled).on_click(ranges, move |n, window, cx| {
                cx.stop_propagation();
                let target = targets[n];
                let _ = entity.update(cx, |this, cx| this.follow(target, context, window, cx));
            }),
        )
        .into_any_element()
    }

    pub(crate) fn follow(
        &mut self,
        target: Reference,
        context: Option<usize>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        match target {
            Reference::Photo(index) => {
                self.close_source(window, cx);
                self.select_photo(index, cx);
                self.enlarge_photo(window, cx);
            }
            Reference::Segment(segment) => {
                self.close_source(window, cx);
                self.show_segment(segment, window, cx);
            }
            Reference::Document(document) => {
                let filename = self.visit.documents[document].filename.clone();
                let cited = context.filter(|&i| {
                    self.visit.items.get(i).is_some_and(|item| {
                        item.evidence.iter().any(|e| {
                            matches!(e, crate::visit::Evidence::Transcript { file: Some(f), .. } if *f == filename)
                        })
                    })
                });
                if let Some(index) = cited {
                    if self.source_popup.is_none() {
                        let title = self.visit.items[index].title.clone();
                        self.open_source_at(index, title, window.mouse_position(), window, cx);
                    }
                } else {
                    self.close_source(window, cx);
                    self.follow_up.open = false;
                    self.open_document = Some(document);
                    self.set_pane(Pane::Visit, cx);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn visit() -> Visit {
        let mut visit = Visit::load(0);
        visit.documents.push(crate::api::Source {
            kind: "EXTRA_DOCUMENT".into(),
            filename: "extra/email_followup.txt".into(),
            text: Some("Meter is in the cellar".into()),
            transcript: None,
            photo_filename: None,
        });
        visit
    }

    #[test]
    fn photo_names_open_the_matching_photo_only() {
        let visit = visit();
        let file = visit.photos[2].file.clone();
        let stem = file.rsplit_once('.').unwrap().0.to_owned();
        let text = format!("Fuse box in {file}. Compare {stem}, not IMG_0000.jpg or X{file}");
        let links = find(&text, &visit);
        assert_eq!(links.len(), 2, "{links:?}");
        assert_eq!(&text[links[0].0.clone()], file);
        assert_eq!(links[0].1, Reference::Photo(2));
        assert_eq!(&text[links[1].0.clone()], stem);
    }

    #[test]
    fn transcript_times_open_the_passage_being_spoken() {
        let visit = visit();
        let third = &visit.segments[3];
        let t = third.time_seconds as u32 + 1;
        let text = format!(
            "Customer confirmed at [{}:{:02}] and at 99:00 tomorrow, 1:2.",
            t / 60,
            t % 60
        );
        let links = find(&text, &visit);
        assert_eq!(links.len(), 1, "{links:?}");
        let Reference::Segment(n) = links[0].1 else {
            panic!("not a transcript link")
        };
        assert!(visit.segments[n].time_seconds as u32 <= t);
        assert!(
            visit
                .segments
                .get(n + 1)
                .is_none_or(|next| next.time_seconds as u32 > t)
        );
    }

    #[test]
    fn a_time_opens_the_segment_shown_with_that_time() {
        let mut visit = visit();
        // The transcript shows 255.7 s as 4:15, so "4:15" must open that segment.
        visit.segments[1].time_seconds = 251.2;
        visit.segments[2].time_seconds = 255.7;
        visit.segments.truncate(3);
        assert_eq!(segment_at(&visit, 255), Some(2));
        assert_eq!(segment_at(&visit, 254), Some(1));
    }

    #[test]
    fn document_names_link_and_text_without_references_stays_plain() {
        let visit = visit();
        let text = "See email_followup.txt for the meter.";
        assert_eq!(
            find(text, &visit),
            [(4..22, Reference::Document(visit.documents.len() - 1))]
        );
        assert!(find("Meter 35 degrees, 12.30 kWh", &visit).is_empty());
        assert!(find("Größe 2,10 m", &visit).is_empty());
    }

    #[test]
    fn timestamps_accept_hours_and_reject_ratios() {
        assert_eq!(timestamps("at 1:02:03"), [(3..10, 3723)]);
        assert_eq!(timestamps("at 12:34."), [(3..8, 754)]);
        assert!(timestamps("ratio 1:2 and 12:345 and v1:20").is_empty());
    }
}
