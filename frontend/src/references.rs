//! References belong to one visit. A filename in prose is never a URL or a path to load.
use crate::{Landing, Pane, TINT, button, label, visit::Visit};
use gpui::{
    Context, Div, ElementId, HighlightStyle, ScrollAnchor, StyledText, UnderlineStyle, Window, div,
    prelude::*, px, rgb,
};
use regex::Regex;
use std::{ops::Range, sync::LazyLock};

const LINK: u32 = 0x2350c8;
const UNAVAILABLE: u32 = 0x865300;
const MISSING: &str = "File unavailable in this visit";
const AMBIGUOUS: &str = "Several files have this name. Choose one in the visit.";
static FILE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
    r"(?i)\b(?:extra/)?[\p{L}\d_][\p{L}\d_.-]*\.(?:jpe?g|png|heic|webp|pdf|txt|docx?|xlsx?|csv|json|md|m4a|wav|mp3|webm|ogg|aac|mp4)\b"
).unwrap()
});
static TIME: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\b(?:[0-9]{1,2}:)?[0-9]{1,3}:[0-5][0-9]\b").unwrap());

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) enum Target {
    Photo(String),
    Document(String),
    Transcript(usize),
    Clip(String, u32),
}
type Result = std::result::Result<Target, &'static str>;

fn clean(name: &str) -> &str {
    name.strip_prefix("extra/").unwrap_or(name)
}

fn parse_time(code: &str) -> Option<u32> {
    let parts = code.split(':').collect::<Vec<_>>();
    if !(2..=3).contains(&parts.len()) {
        return None;
    }
    let mut seconds = 0;
    for (i, p) in parts.iter().enumerate() {
        let n: u32 = p.parse().ok()?;
        if i > 0 && (p.len() != 2 || n >= 60) {
            return None;
        }
        seconds = u32::checked_mul(seconds, 60)?.checked_add(n)?;
    }
    Some(seconds)
}

impl Visit {
    /// Resolve prose conservatively. A generated storage key can also be the
    /// display name of a different upload. Do not select either by accident.
    pub(super) fn file_reference(&self, name: &str) -> Result {
        let matches = |s: &str| clean(s).eq_ignore_ascii_case(clean(name));
        let photos = self
            .photos
            .iter()
            .filter(|p| {
                matches(&p.key)
                    || matches(&p.file)
                    || p.source_filename.as_deref().is_some_and(matches)
                    || self.retired_photo_links.iter().any(|(old, current)| {
                        !current.is_empty() && *current == p.key && matches(old)
                    })
            })
            .map(|p| Target::Photo(p.key.clone()));
        let mut files = photos.chain(
            self.documents
                .iter()
                .filter(|d| matches(&d.filename))
                .map(|d| Target::Document(d.filename.clone())),
        );
        let first = files.next().ok_or(MISSING)?;
        if files.next().is_some() {
            return Err(AMBIGUOUS);
        }
        Ok(first)
    }

    fn passage_at(&self, seconds: u32) -> Result {
        // A transcript gives start times, not an unlimited duration for the final passage.
        let times = self
            .segments
            .iter()
            .enumerate()
            .filter(|(_, s)| s.time_seconds.is_finite() && s.time_seconds >= 0.);
        let last = times.clone().map(|(_, s)| s.time_seconds as u32).max();
        if last.is_none_or(|end| seconds > end.saturating_add(30)) {
            return Err("Time outside the available transcript");
        }
        times
            .filter(|(_, s)| s.time_seconds as u32 <= seconds)
            .max_by_key(|(_, s)| s.time_seconds as u32)
            .map(|(i, _)| Target::Transcript(i))
            .ok_or("No passage at this time")
    }

    fn file_ranges(&self, text: &str) -> Vec<Range<usize>> {
        let mut spans: Vec<_> = FILE.find_iter(text).map(|m| m.range()).collect();
        // Handle exact names that contain spaces, punctuation or a less common suffix.
        let names = self
            .photos
            .iter()
            .flat_map(|p| [Some(p.file.as_str()), p.source_filename.as_deref()])
            .flatten()
            .chain(self.retired_photo_links.keys().map(String::as_str))
            .chain(self.documents.iter().map(|d| clean(&d.filename)));
        for name in names.filter(|s| s.contains('.') && text.contains(*s)) {
            for (p, _) in text.match_indices(name) {
                let end = p + name.len();
                let adjacent = |c: char| c.is_alphanumeric() || matches!(c, '-' | '_');
                if !text[..p].ends_with(adjacent) && !text[end..].starts_with(adjacent) {
                    spans.push(p..end);
                }
            }
        }
        spans.sort_by_key(|r| (r.start, std::cmp::Reverse(r.end)));
        let mut end = 0;
        spans.retain(|r| {
            if r.start < end {
                return false;
            }
            end = r.end;
            true
        });
        spans
    }
}

impl Landing {
    pub(super) fn open_reference(
        &mut self,
        target: &Target,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        match target {
            Target::Photo(key) => {
                if self.nav.pane == Pane::Photos
                    && self
                        .visit
                        .photos
                        .get(self.gallery.selected)
                        .is_some_and(|p| p.key != *key)
                {
                    self.nav.scroll[Pane::Photos as usize] = gpui::ScrollHandle::new();
                    self.gallery.reference = Some(key.clone());
                }
                self.open_photo_file(key, win, cx);
            }
            Target::Transcript(n) if *n < self.visit.segments.len() => {
                self.show_segment(*n, win, cx)
            }
            Target::Document(name) => {
                let Some(index) = self
                    .visit
                    .documents
                    .iter()
                    .position(|d| d.filename == *name)
                else {
                    return;
                };
                self.follow_up.open = false;
                self.nav.visit_files_expanded = true;
                self.open_document = Some(index);
                win.focus(&self.focus.root, cx);
                self.set_pane(Pane::Visit, cx);
                let anchor =
                    ScrollAnchor::for_handle(self.nav.scroll[Pane::Visit as usize].clone());
                self.document_anchor = Some(anchor.clone());
                crate::find::scroll_to_anchor(anchor, win);
            }
            Target::Clip(id, seconds) => self.go_to_recording(id, *seconds, win, cx),
            _ => {}
        }
    }

    // Only a named recording or the actual conversation is an audio source.
    // Never use whichever clip happens to be newest on this device.
    fn time_reference(&self, seconds: u32, recordings: &[&str]) -> Result {
        match recordings {
            [] if !self.visit.segments.is_empty() => self.visit.passage_at(seconds),
            [] => Err("No transcript for this time"),
            [name] => {
                let file = clean(name);
                let clip = self
                    .media
                    .clips
                    .iter()
                    .find(|c| {
                        file == c.id || file.rsplit_once('.').is_some_and(|(stem, _)| stem == c.id)
                    })
                    .ok_or("Recording unavailable on this device")?;
                if seconds >= clip.duration {
                    return Err("Time outside this recording");
                }
                Ok(Target::Clip(clip.id.clone(), seconds))
            }
            _ => Err("Time matches more than one recording"),
        }
    }

    pub(super) fn linked_text(
        &self,
        id: impl Into<ElementId>,
        text: &str,
        size: f32,
        color: u32,
        cx: &Context<Self>,
    ) -> Div {
        let mut refs: Vec<_> = self
            .visit
            .file_ranges(text)
            .into_iter()
            .map(|r| {
                let target = self.visit.file_reference(&text[r.clone()]);
                (r, target)
            })
            .collect();
        let recordings = self
            .visit
            .documents
            .iter()
            .filter(|d| {
                d.kind == "AUDIO_VOICE_NOTE"
                    && refs
                        .iter()
                        .any(|(_, t)| matches!(t,Ok(Target::Document(n)) if n==&d.filename))
            })
            .map(|d| d.filename.as_str())
            .collect::<Vec<_>>();
        let mut times = vec![];
        for m in TIME.find_iter(text) {
            if refs
                .iter()
                .any(|(r, _)| r.start < m.end() && r.end > m.start())
            {
                continue;
            }
            if let Some(seconds) = parse_time(m.as_str()) {
                times.push((m.range(), self.time_reference(seconds, &recordings)));
            }
        }
        refs.extend(times);
        if refs.is_empty() {
            return label(text.to_owned(), size, color);
        }
        refs.sort_by_key(|(r, _)| r.start);
        let mut links = vec![];
        let mut missing = vec![];
        for (r, t) in refs {
            match t {
                Ok(target) => links.push((r, target)),
                Err(reason) => {
                    let warning = format!("{} · {reason}", &text[r]);
                    if !missing.contains(&warning) {
                        missing.push(warning)
                    }
                }
            }
        }
        // Use the same focusable controls for taps and keyboard. InteractiveText can
        // miss a quick touch when down and up arrive before the next paint.
        let mut body = div().flex().flex_col().min_w_0();
        if links.is_empty() {
            body = body.child(label(text.to_owned(), size, color));
        } else {
            let mut row = div()
                .id(id)
                .flex()
                .flex_wrap()
                .items_center()
                .min_w_0()
                .w_full();
            let words = |mut row: gpui::Stateful<Div>, part: &str| {
                for piece in part.split_inclusive(char::is_whitespace) {
                    let word = piece.trim_end();
                    if !word.is_empty() {
                        row = row.child(
                            label(word.to_owned(), size, color)
                                .min_w_0()
                                .max_w_full()
                                .when(word.len() < piece.len(), |s| s.mr(px(size * 0.25))),
                        );
                    }
                    if piece.ends_with('\n') {
                        row = row.child(div().w_full().h(px(0.)));
                    }
                }
                row
            };
            let mut start = 0;
            for (i, (range, target)) in links.into_iter().enumerate() {
                row = words(row, &text[start..range.start]);
                let name = text[range.clone()].to_owned();
                start = range.end;
                let visible = StyledText::new(name.clone()).with_highlights([(
                    0..name.len(),
                    HighlightStyle {
                        underline: Some(UnderlineStyle {
                            thickness: px(1.),
                            ..Default::default()
                        }),
                        ..Default::default()
                    },
                )]);
                row = row.child(
                    button(("reference", i), format!("Open {name}"))
                        .min_w(px(44.))
                        .max_w_full()
                        .justify_center()
                        .text_color(rgb(LINK))
                        .text_size(px(size))
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .when(text[start..].starts_with(char::is_whitespace), |s| {
                            s.mr(px(size * 0.18))
                        })
                        .child(div().min_w_0().child(visible))
                        .on_click(cx.listener(move |this, _, win, cx| {
                            this.open_reference(&target, win, cx)
                        })),
                );
            }
            body = body.child(words(row, &text[start..]));
        }
        body.children(
            missing
                .into_iter()
                .map(|reason| label(reason, 13., UNAVAILABLE).line_height(px(19.)).pt_1()),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn references_06a_do_not_leave_the_visit_or_guess_between_duplicate_labels() {
        for case in [0, 1] {
            let mut visit = Visit::load(case);
            visit.photos[0].source_filename = Some("Same image.jpg".to_owned());
            assert_eq!(
                visit.file_reference("Same image.jpg"),
                Ok(Target::Photo(visit.photos[0].key.clone()))
            );
            let note = "Prüfen – Same image.jpg, IMG_5430.jpg. no foo.jpg.gifx";
            let names = visit
                .file_ranges(note)
                .into_iter()
                .map(|r| &note[r])
                .collect::<Vec<_>>();
            assert_eq!(&names[..2], ["Same image.jpg", "IMG_5430.jpg"]);
            visit.photos[1].source_filename = Some("same image.jpg".into());
            assert_eq!(visit.file_reference("Same image.jpg"), Err(AMBIGUOUS));
            assert_eq!(visit.file_reference("not-found.zip"), Err(MISSING));
        }
    }
    #[test]
    fn replacement_14_routes_a_quoted_filename_to_the_correct_visit_photo() {
        let mut visit = Visit::load(0);
        let target = visit.photos[1].key.clone();
        visit
            .retired_photo_links
            .insert("Former meter.png".into(), target.clone());
        visit
            .retired_photo_links
            .insert("Gone.png".into(), String::new());
        assert_eq!(
            visit.file_reference("former meter.png"),
            Ok(Target::Photo(target))
        );
        assert_eq!(visit.file_reference("Gone.png"), Err(MISSING));
        let quote = "See Former meter.png.";
        assert_eq!(
            &quote[visit.file_ranges(quote)[0].clone()],
            "Former meter.png"
        );
        assert_eq!(
            Visit::load(1).file_reference("Former meter.png"),
            Err(MISSING)
        );
    }

    #[test]
    fn references_06a_open_timecodes_inside_the_transcript() {
        let visit = Visit::load(0);
        let t = visit.segments[3].time_seconds as u32;
        assert!(
            matches!(visit.passage_at(t),Ok(Target::Transcript(n)) if visit.segments[n].time_seconds as u32==t)
        );
        assert!(visit.passage_at(999999).is_err());
        assert_eq!(parse_time("1:03:02"), Some(3782));
        assert_eq!(parse_time("0:54"), Some(54));
        assert_eq!(parse_time("1:62"), None);
    }
}
