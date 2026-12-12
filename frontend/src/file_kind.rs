//! File type remains legible in grayscale. These labels describe the source file,
//! independent of the quality of its preview or the analysis status.
use crate::{INK, MUTED, icon, label, visit::Photo};
use gpui::{Div, FontWeight, div, prelude::*, px, rgba};

#[derive(Debug, PartialEq, Eq)]
enum Kind {
    Image,
    Audio,
    Document,
    Unknown,
}

fn kind(file: &str) -> (Kind, String) {
    let ext = file
        .rsplit_once('.')
        .map(|(_, e)| e.to_ascii_uppercase())
        .unwrap_or_default();
    match ext.as_str() {
        "JPEG" | "JPG" => (Kind::Image, "JPG".into()),
        "HEIC" | "HEIF" | "PNG" | "TIFF" | "WEBP" => (Kind::Image, ext),
        "WAV" | "M4A" | "WEBM" | "OGG" | "MP3" | "MP4" | "FLAC" | "AAC" => (Kind::Audio, ext),
        "TXT" | "MD" | "CSV" | "JSON" | "PDF" | "DOC" | "DOCX" | "XLS" | "XLSX" | "SRT" | "VTT" => {
            (Kind::Document, ext)
        }
        _ => (Kind::Unknown, "FILE".into()),
    }
}

fn badge(file: &str, color: u32, small: bool) -> Div {
    let (kind, ext) = kind(file);
    let symbol: &'static [u8] = match kind {
        Kind::Image => include_bytes!("../assets/icons/photos.svg"),
        Kind::Audio => include_bytes!("../assets/icons/mic.svg"),
        Kind::Document => include_bytes!("../assets/icons/book-open.svg"),
        Kind::Unknown => include_bytes!("../assets/icons/file.svg"),
    };
    div()
        .flex()
        .flex_shrink_0()
        .items_center()
        .gap(px(3.))
        .child(icon(symbol, if small { 11. } else { 14. }, color))
        .child(
            label(ext, if small { 10.5 } else { 12. }, color)
                .line_height(px(if small { 13. } else { 16. }))
                .font_weight(FontWeight::SEMIBOLD),
        )
}

pub(super) fn file_badge(file: &str) -> Div {
    badge(file, MUTED, false)
}

impl Photo {
    fn original(&self) -> &str {
        self.source_filename.as_deref().unwrap_or(&self.file)
    }
    pub(super) fn format_badge(&self) -> Div {
        file_badge(self.original())
    }
    pub(super) fn format_tile(&self) -> Div {
        badge(self.original(), INK, true)
            .absolute()
            .top(px(2.))
            .left(px(2.))
            .bg(rgba(0xffffffea))
            .rounded_sm()
            .px(px(3.))
            .py(px(2.))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn file_types_18_use_the_original_suffix_and_neutral_unknowns() {
        for (file, expected, suffix) in [
            ("extra/plan.PdF", Kind::Document, "PDF"),
            ("plan.scan.jpeg", Kind::Image, "JPG"),
            ("extra/clip.Wav", Kind::Audio, "WAV"),
            ("clip.webm", Kind::Audio, "WEBM"),
            ("Übersicht.png", Kind::Image, "PNG"),
            ("file.fake", Kind::Unknown, "FILE"),
            ("meter", Kind::Unknown, "FILE"),
        ] {
            assert_eq!(kind(file), (expected, suffix.into()));
        }
    }
}
