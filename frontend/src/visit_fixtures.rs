use super::*;
use gpui::ImageFormat;
use include_dir::{Dir, include_dir};
/// Static fixture material for unit tests only.
struct Bundle {
    meta: &'static str,
    transcript: &'static str,
    checklist: &'static str,
    photos: &'static Dir<'static>,
    cover: &'static str,
}

macro_rules! bundle {
    ($case:literal, $photos:tt, $cover:literal) => {
        Bundle {
            meta: include_str!(concat!("../../test-suite/cases/", $case, "/meta.json")),
            transcript: include_str!(concat!(
                "../../test-suite/cases/",
                $case,
                "/input/transcript.json"
            )),
            checklist: include_str!(concat!("../../test-suite/cases/", $case, "/expected.json")),
            photos: &include_dir!($photos),
            cover: $cover,
        }
    };
}

static BUNDLES: [Bundle; 2] = [
    bundle!(
        "case-01",
        "$CARGO_MANIFEST_DIR/../test-suite/cases/case-01/input/photos",
        "DJI_0609.jpg"
    ),
    bundle!(
        "case-08",
        "$CARGO_MANIFEST_DIR/../test-suite/cases/case-08/input/photos",
        "DJI_0836.jpg"
    ),
];

const TEMPLATE: &str = include_str!("../../datasets/checklist/checklist.example.en.json");

#[derive(Deserialize)]
struct Metadata {
    id: String,
    scope: String,
    visit_date: String,
    #[serde(default)]
    appointment: crate::schedule::Appointment,
    photos: BTreeMap<String, PhotoInfo>,
    speakers: Vec<Speaker>,
}

#[derive(Deserialize)]
struct Speaker {
    speaker: String,
    person: String,
}

#[derive(Deserialize)]
struct PhotoInfo {
    qa: PhotoReview,
}

#[derive(Deserialize)]
struct PhotoReview {
    observed: String,
}

fn homeowner(meta: &Metadata) -> String {
    meta.speakers
        .iter()
        .find_map(|person| person.person.strip_suffix(", homeowner"))
        .expect("visit homeowner")
        .to_owned()
}

fn visit_date(meta: &Metadata) -> String {
    let date: jiff::civil::Date = meta.visit_date.parse().expect("visit date");
    date.strftime("%-d %b %Y").to_string()
}

impl Visit {
    pub fn choices() -> Vec<VisitChoice> {
        BUNDLES
            .iter()
            .map(|bundle| {
                let meta: Metadata = serde_json::from_str(bundle.meta).expect("visit metadata");
                VisitChoice {
                    updated_at: None,
                    id: meta.id.clone(),
                    appointment: meta.appointment.clone(),
                    client: homeowner(&meta),
                    date: visit_date(&meta),
                    scope: Scope::from_code(&meta.scope),
                }
            })
            .collect()
    }

    /// Loads the visit at `index` in `Visit::choices()`.
    pub fn load(index: usize) -> Self {
        let bundle = &BUNDLES[index];
        let meta: Metadata = serde_json::from_str(bundle.meta).expect("visit metadata");
        let transcript: Transcript =
            serde_json::from_str(bundle.transcript).expect("visit conversation");
        let photos: Vec<_> = meta
            .photos
            .iter()
            .map(|(file, info)| {
                let bytes = bundle
                    .photos
                    .get_file(file)
                    .expect("photo named by the visit")
                    .contents();
                Photo {
                    annotations: Default::default(),
                    series_check: None,
                    source_filename: None,
                    sha256: None,
                    id: Default::default(),
                    accepted: false,
                    quality: None,
                    observation: None,
                    key: file.clone(),
                    slot: None,
                    file: file.clone(),
                    caption: info.qa.observed.clone(),
                    image: Arc::new(Image::from_bytes(ImageFormat::Jpeg, bytes.to_vec())),
                }
            })
            .collect();
        let cover = photos
            .iter()
            .position(|photo| photo.file == bundle.cover)
            .expect("featured roof photo");

        let mut segments = transcript.segments;
        for segment in &mut segments {
            if let Some(person) = meta.speakers.iter().find(|p| p.speaker == segment.speaker) {
                segment.speaker.clone_from(&person.person);
            }
        }
        let mut visit = Self {
            id: meta.id.clone(),
            homeowner: homeowner(&meta),
            date: visit_date(&meta),
            scope: Scope::from_code(&meta.scope),
            cover,
            photos,
            segments,
            ..Default::default()
        };
        visit.apply_entries(&[]);
        visit
    }

    pub fn apply_attachments(
        &mut self,
        photos: &[crate::media::ImportedPhoto],
        entries: &[crate::media::Entry],
    ) {
        let mut links: Vec<_> = photos
            .iter()
            .filter(|p| !p.field.is_empty())
            .map(|p| crate::media::Entry {
                field: p.field.clone(),
                value: p.id.clone(),
                saved: "Today".to_owned(),
            })
            .collect();
        links.extend_from_slice(entries);
        self.apply_entries(&links);
    }

    pub fn applicable_ids(index: usize) -> std::collections::BTreeSet<String> {
        let data: serde_json::Value = serde_json::from_str(BUNDLES[index].checklist).unwrap();
        data["items"]
            .as_object()
            .unwrap()
            .iter()
            .filter(|(_, item)| item["status"] != "not_applicable")
            .map(|(id, _)| id.clone())
            .collect()
    }

    // Simulate the API envelope so all UI tests use the real request and response mappings.
    pub fn apply_entries(&mut self, entries: &[crate::media::Entry]) {
        let index = Self::choices()
            .iter()
            .position(|v| v.id == self.id)
            .unwrap();
        let mut data: serde_json::Value = serde_json::from_str(BUNDLES[index].checklist).unwrap();
        data["checklist"] = serde_json::from_str(TEMPLATE).unwrap();
        for entry in entries {
            let item = self.items.iter().find(|i| i.id == entry.field).unwrap();
            let patch = if let Some(slot) = item.slots.first() {
                if !self.photos.iter().any(|p| p.key == entry.value) {
                    continue;
                }
                crate::api::photo_answer(item, Some((&slot.id, &entry.value)))
            } else {
                let Ok(Some(value)) = crate::api::answer(item, &entry.value) else {
                    continue;
                };
                value
            };
            data["lockedOverrides"][&entry.field] =
                serde_json::json!({"updatedAt":entry.saved,"original":data["items"][&entry.field]});
            data["items"][&entry.field] = patch;
        }
        self.apply_checklist(serde_json::from_value(data).unwrap());
    }
}
