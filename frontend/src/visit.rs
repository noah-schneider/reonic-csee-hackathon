use std::{collections::BTreeMap, sync::Arc};

use crate::{Scope, Trade};
use gpui::Image;
use serde::Deserialize;

#[derive(Deserialize)]
struct Template {
    blocks: Vec<Block>,
}

#[derive(Deserialize)]
struct Block {
    name: String,
    segments: Vec<Section>,
}

#[derive(Deserialize)]
struct Section {
    name: String,
    items: Vec<Field>,
}

#[derive(Deserialize)]
struct Field {
    description: Option<String>,
    #[serde(default)]
    required: bool,
    #[serde(default, rename = "isSingleLine")]
    single_line: bool,
    #[serde(default)]
    rows: usize,
    #[serde(rename = "type")]
    kind: String,
    id: String,
    title: String,
    #[serde(default)]
    parts: Vec<Part>,
}

#[derive(Deserialize)]
struct Part {
    #[serde(rename = "allowedAttachmentType")]
    attachment_type: Option<String>,
    #[serde(default)]
    required: bool,
    id: String,
    title: Option<String>,
    text: Option<String>,
}

#[derive(Deserialize)]
pub(super) struct Transcript {
    pub segments: Vec<Segment>,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Segment {
    pub time_seconds: f32,
    /// The person's name and role once the visit is loaded, e.g. "Markus Brandt, homeowner".
    pub speaker: String,
    pub text: String,
}

#[derive(Deserialize)]
pub(super) struct Checklist {
    template: Option<crate::templates::Template>,
    #[serde(default, rename = "cachedAnalysisOnly")]
    cached_only: bool,
    #[serde(default, rename = "followUpQuestions")]
    questions: Vec<crate::api::FollowUpItem>,
    #[serde(default, rename = "followUpSiteChecks")]
    site_checks: Vec<crate::api::FollowUpItem>,
    checklist: Template,
    #[serde(default, rename = "lockedOverrides")]
    locks: BTreeMap<String, Lock>,
    #[serde(default, rename = "fieldReminders")]
    reminders: BTreeMap<String, Reminder>,
    #[serde(default, rename = "photoDetails")]
    pub photo_details: Vec<crate::project_details::Detail>,
    #[serde(default, rename = "retiredPhotoLinks")]
    pub retired_photo_links: BTreeMap<String, String>,
    #[serde(default, rename = "hiddenItemIds")]
    hidden: Vec<String>,
    #[serde(default)]
    pub photos: Vec<crate::api::PhotoInfo>,
    items: BTreeMap<String, Answer>,
    flags: Vec<Flag>,
}

#[derive(Deserialize)]
struct Lock {
    #[serde(rename = "updatedAt")]
    updated: String,
    original: Option<Answer>,
}

#[derive(Deserialize)]
struct Answer {
    status: Status,
    #[serde(default)]
    value: serde_json::Value,
    #[serde(default)]
    evidence: Vec<Evidence>,
    note: Option<String>,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Deserialize, serde::Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Status {
    Filled,
    Missing,
    Conflict,
    NeedsHuman,
    NotApplicable,
}

#[derive(Clone, Debug, PartialEq, Deserialize, serde::Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Evidence {
    Photo {
        file: String,
    },
    /// A quote from the conversation (`segment`) or from a document such as an email (`file`).
    Transcript {
        segment: Option<usize>,
        file: Option<String>,
        quote: String,
    },
}

#[derive(Deserialize)]
pub struct Flag {
    pub level: String,
    pub text: String,
}

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Quality {
    pub likely_blurry: bool,
    pub likely_dark: bool,
    pub likely_duplicate_of: Option<String>,
    pub exact_duplicate: bool,
}

#[derive(Deserialize)]
pub struct Reading {
    pub field: String,
    pub value: String,
    pub legible: bool,
    pub confidence: f32,
}

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Observation {
    pub summary: Option<String>,
    pub usable: Option<bool>,
    pub usable_for_reading: Option<bool>,
    pub quality_defects: Option<Vec<String>>,
    pub duplicate_of: Option<String>,
    pub hazards: Option<Vec<String>>,
    pub ocr_readings: Option<Vec<Reading>>,
    pub pixel_stats: Option<Quality>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
pub struct SeriesCheck {
    pub issues: Vec<String>,
}

pub struct Photo {
    pub annotations: crate::marks::Annotations,
    pub series_check: Option<SeriesCheck>,
    pub source_filename: Option<String>,
    pub sha256: Option<String>,
    pub id: String,
    pub quality: Option<Quality>,
    pub observation: Option<Observation>,
    pub key: String,
    pub file: String,
    pub slot: Option<String>,
    pub caption: String,
    pub image: Arc<Image>,
}

/// Presentation and valid choices from the checklist template, independent of the current answer.
#[derive(Debug)]
pub enum AnswerControl {
    Text { rows: usize },
    Radio(Vec<String>),
    Checkboxes(Vec<String>),
    Photos,
    Other,
}

pub struct PhotoSlot {
    pub id: String,
    pub title: String,
    pub required: bool,
}

/// One checklist answer in template order with its choices and cited sources.
pub struct Item {
    pub instructions: Option<String>,
    pub reminder: Option<Reminder>,
    pub trade: String,
    pub control: AnswerControl,
    /// One task per required photo slot or checkbox, one per required text/radio field.
    pub required: usize,
    pub missing_required: usize,
    original_status: Status,
    pub capture_title: Option<&'static str>,
    original_values: Vec<String>,
    /// A single, outstanding image slot that an operator can fill from the device.
    pub capture_slot: Option<String>,
    pub slots: Vec<PhotoSlot>,
    pub saved_answer: Option<serde_json::Value>,
    pub entered_at: Option<String>,
    pub id: String,
    pub section: String,
    pub group: Option<String>,
    pub title: String,
    pub status: Status,
    /// Radio and checkbox option texts, or the freetext answer.
    pub values: Vec<String>,
    /// Image answers: (slot name, original filenames).
    pub photos: Vec<(String, Vec<String>)>,
    pub evidence: Vec<Evidence>,
    pub note: Option<String>,
}

#[derive(Clone, Debug, PartialEq, serde::Serialize, Deserialize)]
pub struct Reminder {
    pub reason: String,
    pub photo: Option<String>,
}

impl Reminder {
    pub fn label(&self) -> &'static str {
        match self.reason.as_str() {
            "NO_ACCESS" => "Still open · No access on site",
            "ASK_CUSTOMER" => "Still open · Ask customer",
            _ => "Still open · Check new photo",
        }
    }
}

impl Item {
    pub(super) fn custom_task(&self) -> bool {
        self.id.starts_with("custom-")
    }

    pub(super) fn optional_prompt(&self) -> bool {
        self.custom_task() && self.required == 0 && self.status == Status::Missing
    }

    pub fn initial_status(&self) -> Status {
        self.original_status
    }

    pub fn slot_files(&self, slot: &PhotoSlot) -> &[String] {
        self.photos
            .iter()
            .find(|(name, _)| *name == slot.title)
            .map(|(_, files)| files.as_slice())
            .unwrap_or_default()
    }

    pub fn display_title(&self) -> &str {
        match self.photos.as_slice() {
            [(slot, _)] if self.title.starts_with("Photo") => slot,
            _ => &self.title,
        }
    }

    pub fn text_rows(&self) -> Option<usize> {
        match self.control {
            AnswerControl::Text { rows } if self.status != Status::NotApplicable => Some(rows),
            _ => None,
        }
    }

    /// Keep a later checklist edit separate from what was said at the appointment.
    pub fn recorded_values(&self) -> &[String] {
        if self.original_status == Status::Filled {
            &self.original_values
        } else {
            &[]
        }
    }

    pub fn choices(&self) -> Option<&[String]> {
        match &self.control {
            AnswerControl::Radio(options) | AnswerControl::Checkboxes(options) => Some(options),
            _ => None,
        }
    }

    /// Toggle a choice against the saved answer or a draft, keeping template order.
    pub fn select_choice(&self, current: &[String], option: &str) -> Vec<String> {
        match &self.control {
            AnswerControl::Checkboxes(options) => options
                .iter()
                .filter(|v| current.contains(v) != (v.as_str() == option))
                .cloned()
                .collect(),
            _ => vec![option.to_owned()],
        }
    }

    pub fn choice_entry(&self, option: &str) -> String {
        match self.control {
            AnswerControl::Checkboxes(_) => {
                serde_json::json!(self.select_choice(&self.values, option)).to_string()
            }
            _ => option.to_owned(),
        }
    }

    /// No photo answer and no cited photo or quote back this answer.
    pub fn uncited(&self) -> bool {
        self.evidence.is_empty() && self.photos.is_empty() && self.entered_at.is_none()
    }
}

/// What a visit switcher shows before a visit is loaded.
#[derive(Clone, PartialEq)]
pub struct VisitChoice {
    pub appointment: crate::schedule::Appointment,
    pub updated_at: Option<String>,
    /// Same as `Visit::id`.
    pub id: String,
    pub client: String,
    pub date: String,
    pub scope: Scope,
}

#[derive(Default)]
pub struct Visit {
    pub template_name: Option<String>,
    pub photo_details: Vec<crate::project_details::Detail>,
    pub retired_photo_links: BTreeMap<String, String>,
    pub id: String,
    pub homeowner: String,
    pub date: String,
    pub scope: Scope,
    pub photos: Vec<Photo>,
    /// Visible positions map to stable indices in the original visit photo list.
    pub gallery_order: Vec<usize>,
    pub cover: usize,
    /// The whole conversation; `Evidence::Transcript.segment` indexes into it.
    pub segments: Vec<Segment>,
    pub documents: Vec<crate::api::Source>,
    pub cached_only: bool,
    pub questions: Vec<crate::api::FollowUpItem>,
    /// Indices into the visible checklist and concise labels for the installer.
    pub site_checks: Vec<(usize, String)>,
    pub run: Option<crate::api::Run>,
    pub analysis_id: Option<String>,
    pub analysed_at: Option<String>,
    pub items: Vec<Item>,
    pub notes: Vec<Flag>,
}

pub(super) fn device_filename(file: &str) -> bool {
    file.split_once('-').is_some_and(|(stamp, rest)| {
        stamp.len() == 13 && stamp.bytes().all(|c| c.is_ascii_digit()) && rest.len() >= 32
    })
}

impl Visit {
    /// Only flatten the single section created by the task editor. A template
    /// that also contains the original workbook keeps its trade directory.
    pub(super) fn single_task_list(&self) -> bool {
        self.template_name.is_some()
            && self.items.first().is_some_and(|first| {
                self.items.iter().all(|i| {
                    i.custom_task() && i.trade == first.trade && i.section == first.section
                })
            })
    }

    pub(super) fn refresh_gallery_order(&mut self) {
        self.gallery_order = (0..self.photos.len()).collect();
        // Keep capture order within each group, including after a retry clears a warning.
        self.gallery_order
            .sort_by_cached_key(|&i| self.photos[i].check_label().is_none());
    }

    pub(super) fn gallery_position(&self, photo: usize) -> usize {
        self.gallery_order
            .iter()
            .position(|&i| i == photo)
            .unwrap_or(photo)
    }

    /// Show the first warning on arrival, otherwise lead with evidence for a conflict.
    pub fn lead_photo(&self) -> usize {
        if let Some(&first) = self.gallery_order.first()
            && self.photos[first].check_label().is_some()
        {
            return first;
        }
        self.items
            .iter()
            .filter(|item| item.status == Status::Conflict)
            .flat_map(|item| item.evidence.iter())
            .find_map(|source| match source {
                Evidence::Photo { file } => self.photos.iter().position(|p| &p.key == file),
                _ => None,
            })
            .unwrap_or(self.cover)
    }

    pub fn photo_label(&self, file: &str) -> String {
        if let Some(name) = self
            .photos
            .iter()
            .find(|p| p.file == file)
            .and_then(|p| p.source_filename.as_ref())
        {
            return name.clone();
        }
        // Device captures use a timestamp and UUID as a storage key.
        if device_filename(file)
            && let Some(n) = self.photos.iter().position(|p| p.file == file)
        {
            return format!("Photo {}", self.gallery_position(n) + 1);
        }
        file.to_owned()
    }

    pub fn photo_subject(&self, photo: &Photo) -> String {
        if let Some(slot) = &photo.slot {
            return slot.clone();
        }
        self.items
            .iter()
            .find(|item| {
                item.evidence
                    .iter()
                    .any(|e| matches!(e, Evidence::Photo {file} if file == &photo.key))
                    || item
                        .photos
                        .iter()
                        .any(|(_, files)| files.contains(&photo.key))
            })
            .map(|item| item.capture_slot.as_ref().unwrap_or(&item.title).clone())
            .unwrap_or_else(|| "Site photo".into())
    }

    pub(super) fn apply_checklist(&mut self, mut checklist: Checklist) {
        self.template_name = checklist.template.filter(|t| !t.is_default).map(|t| t.name);
        self.photo_details = checklist.photo_details;
        self.retired_photo_links = checklist.retired_photo_links;
        self.cached_only = checklist.cached_only;
        self.questions = checklist.questions;
        let template = checklist.checklist;
        self.items = map_items(
            template,
            &mut checklist.items,
            &checklist.hidden,
            &checklist.locks,
        );
        // Keep the template order, dropping empty sections along with their inapplicable fields.
        self.items.retain(|item| {
            if item.status == Status::NotApplicable {
                return false;
            }
            // Scope controls the blank workbook. Never hide an existing answer or conflict.
            item.status != Status::Missing
                || Trade::from_heading(&item.trade)
                    .or_else(|| Trade::section(&item.section).map(|(trade, _)| trade))
                    .is_none_or(|trade| self.scope.includes(trade))
        });
        // A reminder does not lock or change an extracted answer. Keep it
        // actionable if an analysis finishes before the installer returns.
        for item in &mut self.items {
            item.reminder = checklist.reminders.remove(&item.id);
            if let Some(reminder) = &item.reminder {
                if item.status != Status::Conflict {
                    item.status = Status::NeedsHuman;
                }
                if let Some(file) = &reminder.photo {
                    let source = Evidence::Photo { file: file.clone() };
                    item.evidence.retain(|e| *e != source);
                    item.evidence.insert(0, source);
                }
            }
        }
        self.site_checks = checklist
            .site_checks
            .into_iter()
            .filter_map(|check| {
                let index = self.items.iter().position(|item| {
                    item.id == check.id && crate::checklist::is_open(item.status)
                })?;
                Some((index, check.label))
            })
            .collect();
        self.notes = checklist.flags;
        self.capture_titles();
        self.refresh_gallery_order();
        // Keep unresolved citations visible so the operator can tell what is missing.
        for photo in &mut self.photos {
            photo.slot = self
                .items
                .iter()
                .flat_map(|i| &i.photos)
                .find(|(_, files)| files.contains(&photo.key))
                .map(|(slot, _)| slot.clone());
        }
    }
}

pub(super) fn operator_date(raw: &str) -> String {
    raw.parse::<jiff::Timestamp>()
        .map(|t| t.strftime("%-d %b %Y %H:%M UTC").to_string())
        .unwrap_or_else(|_| raw.into())
}

impl Answer {
    fn missing() -> Self {
        Self {
            status: Status::Missing,
            value: serde_json::Value::Null,
            evidence: vec![],
            note: None,
        }
    }
}

impl Field {
    // Same units as tasksOf in the checklist visualizer. The API's visit-wide
    // total also includes questions outside the selected installation scope.
    fn requirements(&self, answer: &Answer) -> (usize, usize) {
        if answer.status == Status::NotApplicable {
            return (0, 0);
        }
        let value = &answer.value;
        let matches = |part: &Part, v: &serde_json::Value| {
            v.as_str()
                .is_some_and(|s| part.id == s || part.text.as_deref() == Some(s))
        };
        match self.kind.as_str() {
            "Image" | "Checkbox" => {
                let mut count = 0;
                let mut missing = 0;
                for part in self.parts.iter().filter(|p| p.required) {
                    count += 1;
                    let supplied = if self.kind == "Image" {
                        value[&part.id]
                            .as_array()
                            .is_some_and(|files| !files.is_empty())
                    } else {
                        value
                            .as_array()
                            .is_some_and(|values| values.iter().any(|v| matches(part, v)))
                    };
                    missing += usize::from(!supplied);
                }
                (count, missing)
            }
            "Radio" if self.required => (
                1,
                usize::from(!self.parts.iter().any(|p| matches(p, value))),
            ),
            "Freetext" if self.required => (
                1,
                usize::from(value.as_str().unwrap_or_default().trim().is_empty()),
            ),
            _ => (0, 0),
        }
    }
}

fn map_items(
    template: Template,
    answers: &mut BTreeMap<String, Answer>,
    hidden: &[String],
    locks: &BTreeMap<String, Lock>,
) -> Vec<Item> {
    let mut items = Vec::new();
    for (block, section) in template.blocks.into_iter().flat_map(|block| {
        block
            .segments
            .into_iter()
            .map(move |s| (block.name.clone(), s))
    }) {
        let mut group = None;
        for field in section.items {
            if field.kind == "Title" {
                group = Some(field.title);
                continue;
            }
            if hidden.contains(&field.id)
                || !matches!(
                    field.kind.as_str(),
                    "Radio" | "Checkbox" | "Freetext" | "Image"
                )
            {
                continue;
            }
            let lock = locks.get(&field.id);
            let answer = answers.remove(&field.id).unwrap_or_else(Answer::missing);
            let part_text = |value: &serde_json::Value| {
                let value = value.as_str().unwrap_or_default();
                field
                    .parts
                    .iter()
                    .find(|part| part.id == value)
                    .and_then(|part| part.text.clone())
                    .unwrap_or_else(|| value.to_owned())
            };
            let original = lock.and_then(|entry| entry.original.as_ref());
            let (values, photos) = match &answer.value {
                serde_json::Value::String(_) => (vec![part_text(&answer.value)], vec![]),
                serde_json::Value::Array(values) => {
                    (values.iter().map(part_text).collect(), vec![])
                }
                serde_json::Value::Object(slots) => (
                    vec![],
                    field
                        .parts
                        .iter()
                        .filter_map(|part| {
                            let files: Vec<String> = slots
                                .get(&part.id)?
                                .as_array()?
                                .iter()
                                .filter_map(|file| Some(file.as_str()?.to_owned()))
                                .collect();
                            Some((part.title.clone()?, files))
                        })
                        .filter(|(_, files)| !files.is_empty())
                        .collect(),
                ),
                _ => (vec![], vec![]),
            };
            let capture_slot = match field.parts.as_slice() {
                [part]
                    if field.kind == "Image"
                        && (lock.is_some()
                            || (crate::checklist::is_open(answer.status) && photos.is_empty()))
                        && matches!(part.attachment_type.as_deref(), Some("Image" | "Both")) =>
                {
                    part.title.clone()
                }
                _ => None,
            };
            let options = || {
                field
                    .parts
                    .iter()
                    .filter_map(|part| part.text.clone())
                    .collect()
            };
            let control = match field.kind.as_str() {
                "Freetext" => {
                    // This template gives even meter IDs three rows. Keep short facts compact.
                    let compact = field.single_line
                        || matches!(
                            field.title.as_str(),
                            "Meter cabinet number"
                                | "Meter number"
                                | "Meter location"
                                | "Roof pitch"
                                | "Customer's date of birth"
                                | "If meters are merged: both meter numbers"
                        );
                    AnswerControl::Text {
                        rows: if compact { 1 } else { field.rows.max(2) },
                    }
                }
                "Radio" => AnswerControl::Radio(options()),
                "Checkbox" => AnswerControl::Checkboxes(options()),
                "Image" => AnswerControl::Photos,
                _ => AnswerControl::Other,
            };
            let (required, missing_required) = field.requirements(&answer);
            items.push(Item {
                instructions: field
                    .description
                    .filter(|s| field.id.starts_with("custom-") && !s.trim().is_empty()),
                trade: block.clone(),
                required,
                missing_required,
                capture_title: None,
                reminder: None,
                original_status: if lock.is_some() {
                    original.map_or(Status::Missing, |a| a.status)
                } else {
                    answer.status
                },
                original_values: match original.map(|a| &a.value) {
                    Some(value @ serde_json::Value::String(_)) => vec![part_text(value)],
                    Some(serde_json::Value::Array(values)) => {
                        values.iter().map(part_text).collect()
                    }
                    _ if lock.is_some() => vec![],
                    _ => values.clone(),
                },
                control,
                slots: field
                    .parts
                    .iter()
                    .filter(|part| {
                        matches!(
                            part.attachment_type.as_deref(),
                            Some("Image" | "Both" | "All")
                        )
                    })
                    .map(|part| PhotoSlot {
                        id: part.id.clone(),
                        title: part.title.clone().unwrap_or_else(|| field.title.clone()),
                        required: part.required,
                    })
                    .collect(),
                saved_answer: lock.map(|_| {
                    serde_json::json!({
                        "value": answer.value,
                        "status": answer.status,
                        "evidence": answer.evidence,
                        "note": answer.note,
                    })
                }),
                capture_slot,
                entered_at: lock.map(|l| operator_date(&l.updated)),
                id: field.id,
                section: section.name.clone(),
                group: group.clone(),
                title: field.title,
                // Some analyses return "filled" with a partial slot map. Never
                // mark a section complete while an applicable required task is open.
                status: if answer.status == Status::Filled && missing_required > 0 {
                    Status::NeedsHuman
                } else {
                    answer.status
                },
                values,
                photos,
                evidence: {
                    let mut sources = answer.evidence;
                    if let Some(original) = original {
                        for source in &original.evidence {
                            if !sources.contains(source) {
                                sources.push(source.clone());
                            }
                        }
                    }
                    sources
                },
                note: answer.note,
            });
        }
    }

    items
}

#[cfg(test)]
#[path = "visit_fixtures.rs"]
mod fixtures;

#[cfg(test)]
mod tests {
    use super::*;

    fn visits() -> Vec<Visit> {
        (0..Visit::choices().len()).map(Visit::load).collect()
    }

    #[test]
    fn required_tasks_match_option_ids_and_text_and_ignore_blank_answers() {
        use serde_json::json;
        let requirements = |kind: &str, value| {
            let field: Field = serde_json::from_value(json!({
                "id":"a", "type":kind, "title":"Choice", "required":true,
                "parts":[
                    {"id":"1","text":"First","required":true},
                    {"id":"2","text":"Second","required":true},
                    {"id":"3","text":"Other"}
                ]
            }))
            .unwrap();
            field.requirements(&Answer {
                value,
                ..Answer::missing()
            })
        };
        assert_eq!(requirements("Freetext", json!("  ")), (1, 1));
        assert_eq!(requirements("Radio", json!("First")), (1, 0));
        assert_eq!(requirements("Radio", json!("Unknown")), (1, 1));
        assert_eq!(requirements("Checkbox", json!(["1", "Other"])), (2, 1));
        assert_eq!(requirements("Checkbox", json!(["1", "Second"])), (2, 0));
    }

    #[test]
    fn every_cited_source_exists() {
        for visit in visits() {
            let has_photo = |file: &str| visit.photos.iter().any(|photo| photo.file == file);
            for item in &visit.items {
                for (_, files) in &item.photos {
                    assert!(
                        files.iter().all(|f| has_photo(f)),
                        "{}: {}",
                        visit.id,
                        item.title
                    );
                }
                for source in &item.evidence {
                    match source {
                        Evidence::Photo { file } => {
                            assert!(has_photo(file), "{}: {} cites {file}", visit.id, item.title)
                        }
                        Evidence::Transcript {
                            segment: Some(index),
                            quote,
                            ..
                        } => {
                            let segment = &visit.segments[*index];
                            assert!(
                                segment.text.contains(quote.as_str()),
                                "{}: {quote}",
                                visit.id
                            );
                            assert!(!segment.speaker.starts_with("Speaker"), "unnamed speaker");
                        }
                        Evidence::Transcript { file, .. } => {
                            assert!(file.is_some(), "{}: quote without a source", visit.id)
                        }
                    }
                }
            }
        }
    }

    #[test]
    fn attaching_and_unlinking_uses_the_selected_item_and_photo_identity() {
        let mut visit = Visit::load(0);
        let id = visit
            .items
            .iter()
            .find(|item| item.capture_slot.is_some())
            .unwrap()
            .id
            .clone();
        let original = &visit.photos[0];
        let local = crate::media::ImportedPhoto {
            id: "local-photo".into(),
            field: id.clone(),
            name: original.file.clone(),
            preview: String::new(),
        };
        // Identical filenames from two sources must open the correct original.
        visit.photos.push(Photo {
            annotations: Default::default(),
            series_check: None,
            source_filename: None,
            sha256: None,
            id: Default::default(),
            quality: None,
            observation: None,
            key: local.id.clone(),
            file: local.name.clone(),
            image: original.image.clone(),
            slot: None,
            caption: String::new(),
        });
        visit.apply_attachments(std::slice::from_ref(&local), &[]);
        let answer = visit.items.iter().find(|item| item.id == id).unwrap();
        assert_eq!(answer.status, Status::Filled);
        assert_eq!(answer.photos[0].1, [local.id.as_str()]);
        assert!(visit.photos.last().unwrap().slot.is_some());
        let unlinked = crate::media::ImportedPhoto {
            field: String::new(),
            ..local
        };
        visit.apply_attachments(std::slice::from_ref(&unlinked), &[]);
        let answer = visit.items.iter().find(|item| item.id == id).unwrap();
        assert_eq!(answer.status, Status::Missing);
        assert!(answer.photos.is_empty());
        assert_eq!(visit.photos.last().unwrap().key, unlinked.id);
        assert!(visit.photos.last().unwrap().slot.is_none());
    }

    #[test]
    fn reusing_a_photo_keeps_each_slot_independent() {
        let mut visit = Visit::load(0);
        let key = visit.photos[0].key.clone();
        let original_slot = visit.photos[0].slot.clone();
        let mut entries: Vec<_> = visit
            .items
            .iter()
            .filter(|item| item.capture_slot.is_some())
            .take(2)
            .map(|item| crate::media::Entry {
                field: item.id.clone(),
                value: key.clone(),
                saved: "Today".into(),
            })
            .collect();
        visit.apply_attachments(&[], &entries);
        let statuses = |v: &Visit| {
            v.items
                .iter()
                .filter(|item| item.capture_slot.is_some())
                .take(2)
                .map(|item| item.status)
                .collect::<Vec<_>>()
        };
        assert_eq!(statuses(&visit), [Status::Filled, Status::Filled]);
        entries[0].value = "absent.jpg".into();
        visit.apply_attachments(&[], &entries);
        assert_eq!(statuses(&visit), [Status::Missing, Status::Filled]);
        visit.apply_attachments(&[], &[]);
        assert_eq!(statuses(&visit), [Status::Missing, Status::Missing]);
        assert_eq!(visit.photos[0].slot, original_slot);
    }

    #[test]
    fn typed_answer_retains_its_operator_source_and_can_be_cleared() {
        let mut visit = Visit::load(0);
        let id = visit
            .items
            .iter()
            .find(|i| i.text_rows().is_some() && i.status == Status::Missing)
            .unwrap()
            .id
            .clone();
        let entry = crate::media::Entry {
            field: id.clone(),
            value: "CAB-12".into(),
            saved: "11 Dec 2026 12:45".into(),
        };
        visit.apply_entries(&[entry]);
        let item = visit.items.iter().find(|i| i.id == id).unwrap();
        assert_eq!(item.status, Status::Filled);
        assert_eq!(item.values, ["CAB-12"]);
        assert!(!item.uncited());
        assert_eq!(item.entered_at.as_deref(), Some("11 Dec 2026 12:45"));
        visit.apply_entries(&[]);
        let item = visit.items.iter().find(|i| i.id == id).unwrap();
        assert_eq!(item.status, Status::Missing);
        assert!(item.values.is_empty() && item.entered_at.is_none());
    }

    #[test]
    fn clearing_a_field_decision_restores_the_original_conflict() {
        let mut visit = Visit::load(1);
        let index = visit
            .items
            .iter()
            .position(|item| item.status == Status::Conflict)
            .unwrap();
        let item = &visit.items[index];
        let choice = item.choices().unwrap().first().unwrap().clone();
        let initial = item.values.clone();
        let sources = item.evidence.len();
        let entry = crate::media::Entry {
            field: item.id.clone(),
            value: choice.clone(),
            saved: "11 Dec 2026".into(),
        };
        visit.apply_entries(&[entry]);
        assert_eq!(visit.items[index].status, Status::Filled);
        assert_eq!(visit.items[index].values, [choice]);
        visit.apply_entries(&[]);
        assert_eq!(visit.items[index].status, Status::Conflict);
        assert_eq!(visit.items[index].values, initial);
        assert_eq!(visit.items[index].evidence.len(), sources);
        assert!(sources >= 2);
    }

    #[test]
    fn checklist_keeps_template_controls_and_all_their_options() {
        let v = Visit::load(0);
        let field = |title: &str| v.items.iter().find(|f| f.title == title).unwrap();
        assert_eq!(
            field("Desired system size in kWp").choices().unwrap().len(),
            5
        );
        assert_eq!(
            field("Competing offer received?").choices().unwrap(),
            ["Yes", "No"]
        );
        assert_eq!(field("Other customer wishes").text_rows(), Some(3));
        assert_eq!(field("Meter cabinet number").text_rows(), Some(1));
        assert!(matches!(
            field("Photo of a roof tile").control,
            AnswerControl::Photos
        ));
    }

    #[test]
    fn editing_notes_keeps_the_original_meeting_and_line_breaks() {
        let mut visit = Visit::load(0);
        let index = visit
            .items
            .iter()
            .position(|i| i.title == "Other customer wishes")
            .unwrap();
        let item = &visit.items[index];
        let original = item.values.clone();
        let entry = crate::media::Entry {
            field: item.id.clone(),
            value: "Leave space for a battery.\nKeep the entrance clear.".into(),
            saved: "11 Dec 2026".into(),
        };
        visit.apply_entries(std::slice::from_ref(&entry));
        assert_eq!(visit.items[index].values, [entry.value]);
        assert_eq!(visit.items[index].recorded_values(), original);
        assert_eq!(visit.items[index].entered_at, Some(entry.saved));
        visit.apply_entries(&[]);
        assert_eq!(visit.items[index].values, original);
    }

    #[test]
    fn multi_choice_edits_preserve_separate_values_and_can_restore_visit_evidence() {
        let mut v = Visit::load(0);
        let i = v
            .items
            .iter()
            .position(|f| matches!(f.control, AnswerControl::Checkboxes(_)))
            .unwrap();
        let original = v.items[i].values.clone();
        let options = v.items[i].choices().unwrap().to_vec();
        let id = v.items[i].id.clone();
        let edit = |values: &[String]| crate::media::Entry {
            field: id.clone(),
            saved: "Today".into(),
            value: serde_json::to_string(values).unwrap(),
        };
        v.apply_entries(&[edit(&options)]);
        assert_eq!(v.items[i].values, options);
        assert_eq!(v.items[i].status, Status::Filled);
        assert_eq!(v.items[i].entered_at.as_deref(), Some("Today"));
        v.apply_entries(&[edit(&[])]);
        assert_eq!(v.items[i].status, Status::Missing);
        assert!(v.items[i].values.is_empty());
        v.apply_entries(&[edit(&["Unknown choice".into()])]);
        assert_eq!(v.items[i].values, original);
        v.apply_entries(&[]);
        assert_eq!(v.items[i].status, Status::Filled);
        assert_eq!(v.items[i].values, original);
        assert!(v.items[i].entered_at.is_none());
    }

    #[test]
    fn answers_read_as_words() {
        for (index, visit) in visits().into_iter().enumerate() {
            let ids = visit
                .items
                .iter()
                .map(|item| item.id.clone())
                .collect::<std::collections::BTreeSet<_>>();
            assert_eq!(ids, Visit::applicable_ids(index));
            assert_eq!(ids.len(), visit.items.len());
            for item in &visit.items {
                for value in &item.values {
                    // Unresolved option ids would look like 36-char UUIDs.
                    assert!(
                        !(value.len() == 36 && value.matches('-').count() == 4),
                        "{value}"
                    );
                }
                if item.status == Status::Filled {
                    assert!(
                        !item.values.is_empty() || !item.photos.is_empty(),
                        "{}",
                        item.title
                    );
                }
            }
        }
    }

    #[test]
    fn open_conflict_leads_with_the_photo_that_supports_it() {
        let first = Visit::load(0);
        assert_eq!(first.lead_photo(), first.cover);
        let visit = Visit::load(1);
        let photo = &visit.photos[visit.lead_photo()];
        let conflict = visit
            .items
            .iter()
            .find(|i| i.status == Status::Conflict)
            .unwrap();
        assert!(conflict.evidence.contains(&Evidence::Photo {
            file: photo.key.clone()
        }));
        assert_eq!(visit.photo_subject(photo), conflict.title);
    }

    #[test]
    fn second_visit_keeps_conflicts_and_uncited_answers() {
        let visit = Visit::load(1);
        let status = |s| visit.items.iter().filter(|item| item.status == s).count();
        assert_eq!(status(Status::Conflict), 1);
        assert_eq!(
            visit
                .items
                .iter()
                .filter(|i| i.original_status == Status::NeedsHuman)
                .count(),
            1
        );
        // Case 08 flags the roof as filled with only the first required view.
        // Keep its evidence while asking for the other view in the field.
        let roof = visit
            .items
            .iter()
            .find(|i| i.title == "Photos of the roof surfaces")
            .unwrap();
        assert_eq!(roof.original_status, Status::Filled);
        assert_eq!((roof.required, roof.missing_required), (2, 1));
        assert_eq!(roof.status, Status::NeedsHuman);
        assert_eq!(status(Status::NeedsHuman), 2);
        let uncited = |item: &&Item| item.status == Status::Filled && item.uncited();
        assert_eq!(visit.items.iter().filter(uncited).count(), 2);
        assert_eq!(Visit::choices().len(), 2);
        assert_eq!(Visit::choices()[1].client, visit.homeowner);
    }
}
