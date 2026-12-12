//! The native and browser builds share the same /api/v1 wire format. Only
//! transport differs. Neither build has access to the pipeline's credentials.
use crate::{
    schedule::Appointment,
    visit::{AnswerControl, Checklist, Item, Photo, Transcript, Visit, VisitChoice},
};
use gpui::{Image, ImageFormat};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use std::{collections::BTreeMap, sync::Arc};

type Result<T> = std::result::Result<T, String>;
const DEFAULT_URL: &str = "http://127.0.0.1:8080/api/v1";

fn base_url() -> String {
    let base = option_env!("VISIT_API_URL").unwrap_or(DEFAULT_URL);
    #[cfg(not(target_family = "wasm"))]
    let base = std::env::var("VISIT_API_URL").unwrap_or_else(|_| base.to_owned());
    base.trim_end_matches('/').to_owned()
}

// The web bridge reads ?day from the current URL. Apple builds can pin that
// same isolated schedule without changing the API base used for individual visits.
pub(super) const PRACTICE_DAY: &str = match option_env!("REONIC_PRACTICE_DAY") {
    Some(day) => day,
    None => "",
};

fn visit_path(path: &str, day: &str) -> String {
    if matches!(path, "/checklists/draft" | "/checklists/transcribe") {
        return path.to_owned();
    }
    if path == "/checklists" || path.starts_with("/checklists/") {
        return if day.is_empty() {
            path.to_owned()
        } else {
            path.replacen("/checklists", &format!("/checklists/days/{day}"), 1)
        };
    }
    if path.is_empty() && !day.is_empty() {
        format!("/visits/days/{day}")
    } else {
        format!("/visits{path}")
    }
}

fn endpoint(path: &str) -> String {
    format!("{}{}", base_url(), visit_path(path, PRACTICE_DAY))
}

#[cfg(target_family = "wasm")]
pub fn requested_visit() -> String {
    use wasm_bindgen::prelude::*;
    #[wasm_bindgen(module = "/web/api.js")]
    extern "C" {
        #[wasm_bindgen(js_name = requestedVisit)]
        fn linked() -> String;
    }
    linked()
}

#[cfg(not(target_family = "wasm"))]
pub fn requested_visit() -> String {
    String::new()
}

pub fn voice_url() -> String {
    format!("{}/talk", base_url().replacen("http", "ws", 1))
}

pub async fn voice_count(id: &str) -> Result<usize> {
    json("GET", &format!("/{id}/voice-count"), None).await
}

#[cfg(not(target_family = "wasm"))]
mod native;
#[cfg(not(target_family = "wasm"))]
use native::request;

#[cfg(target_family = "wasm")]
async fn request(method: &'static str, path: &str, mime: &str, body: Vec<u8>) -> Result<Vec<u8>> {
    use wasm_bindgen::prelude::*;
    #[wasm_bindgen(module = "/web/api.js")]
    extern "C" {
        #[wasm_bindgen(catch, js_name=visitRequest)]
        async fn fetch(
            url: String,
            method: &str,
            mime: &str,
            bytes: Vec<u8>,
        ) -> std::result::Result<JsValue, JsValue>;
    }
    fetch(endpoint(path), method, mime, body)
        .await
        .map(|buffer| js_sys::Uint8Array::new(&buffer).to_vec())
        .map_err(|error| {
            error
                .as_string()
                .unwrap_or_else(|| "Network unavailable".into())
        })
}

async fn json<T: DeserializeOwned>(
    method: &'static str,
    path: &str,
    data: Option<Value>,
) -> Result<T> {
    let body = data
        .map(|data| data.to_string().into_bytes())
        .unwrap_or_default();
    let bytes = request(method, path, "application/json", body).await?;
    serde_json::from_slice(&bytes).map_err(|e| format!("Invalid response for {path}: {e}"))
}

#[derive(Default, Deserialize, Serialize)]
struct Details {
    scope: Option<String>,
    start: Option<String>,
    end: Option<String>,
    speakers: Option<BTreeMap<String, String>>,
    #[serde(rename = "siteAddress")]
    site_address: Option<crate::address::Address>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Summary {
    id: String,
    #[serde(default, skip_serializing)]
    attendance: crate::attendance::Attendance,
    #[serde(skip_serializing)]
    updated_at: Option<String>,
    title: String,
    customer_name: Option<String>,
    visit_date: Option<String>,
    address: Option<String>,
    details: Option<Details>,
    notes: Option<String>,
}

impl Summary {
    fn choice(&self) -> VisitChoice {
        let details = self.details.as_ref();
        VisitChoice {
            id: self.id.clone(),
            updated_at: self.updated_at.clone(),
            client: self
                .customer_name
                .clone()
                .filter(|s| !s.trim().is_empty())
                .unwrap_or_else(|| self.title.clone()),
            scope: crate::Scope::from_code(
                details.and_then(|d| d.scope.as_deref()).unwrap_or_default(),
            ),
            date: self
                .visit_date
                .as_ref()
                .and_then(|raw| raw.parse::<jiff::civil::Date>().ok())
                .map(|d| d.strftime("%-d %b %Y").to_string())
                .unwrap_or_else(|| "Unscheduled".into()),
            appointment: Appointment {
                date: self.visit_date.clone(),
                attendance: self.attendance,
                site_address: details.and_then(|d| d.site_address.clone()),
                start: details.and_then(|d| d.start.clone()).unwrap_or_default(),
                end: details.and_then(|d| d.end.clone()).unwrap_or_default(),
                address: self.address.clone().unwrap_or_default(),
            },
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Source {
    #[serde(rename = "sourceType")]
    pub kind: String,
    pub filename: String,
    pub text: Option<String>,
    pub transcript: Option<Transcript>,
    pub photo_filename: Option<String>,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PhotoInfo {
    #[serde(flatten)]
    annotations: crate::marks::Annotations,
    #[serde(default)]
    sha256: Option<String>,
    pub(super) id: String,
    filename: String,
    content_type: String,
    observation: Option<crate::visit::Observation>,
    quality: Option<crate::visit::Quality>,
    series_check: Option<crate::visit::SeriesCheck>,
    source_filename: Option<String>,
}
impl PhotoInfo {
    fn image(&self, bytes: Vec<u8>) -> Arc<Image> {
        let format = if self.content_type == "image/png" {
            ImageFormat::Png
        } else {
            ImageFormat::Jpeg
        };
        Arc::new(Image::from_bytes(format, bytes))
    }

    pub(super) fn photo(self, image: Arc<Image>) -> Photo {
        Photo {
            annotations: self.annotations,
            sha256: self.sha256,
            key: self.filename.clone(),
            file: self.filename.clone(),
            slot: None,
            caption: self
                .observation
                .as_ref()
                .and_then(|o| o.summary.clone())
                .unwrap_or(self.filename),
            id: self.id,
            quality: self.quality,
            series_check: self.series_check,
            source_filename: self.source_filename,
            observation: self.observation,
            image,
        }
    }
}

pub async fn list() -> Result<Vec<VisitChoice>> {
    let mut visits: Vec<Summary> = json("GET", "", None).await?;
    visits.sort_by(|a, b| {
        b.visit_date
            .cmp(&a.visit_date)
            .then_with(|| a.title.cmp(&b.title))
    });
    Ok(visits.iter().map(Summary::choice).collect())
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Run {
    pub id: String,
    pub status: String,
    pub progress_percent: u8,
    #[serde(default)]
    pub completed_at: Option<String>,
}

impl Run {
    pub fn active(&self) -> bool {
        matches!(self.status.as_str(), "QUEUED" | "RUNNING")
    }
}

#[derive(Deserialize)]
pub struct FollowUpDraft {
    pub message: String,
}

#[derive(Deserialize, PartialEq)]
pub struct FollowUpItem {
    pub id: String,
    pub label: String,
}

pub async fn follow_up(
    id: &str,
    english: bool,
    selected: Vec<String>,
    visit_time: bool,
) -> Result<FollowUpDraft> {
    json(
        "POST",
        &format!("/{id}/follow-up"),
        Some(json!({
            "language": if english { "en" } else { "de" },
            "channel": "whatsapp",
            "itemIds": selected,
            "requestVisitTime": visit_time
        })),
    )
    .await
}

pub async fn poll(id: &str, run: &str) -> Result<Run> {
    json("GET", &format!("/{id}/runs/{run}"), None).await
}

pub async fn load(id: &str, mut images: BTreeMap<String, Arc<Image>>) -> Result<Visit> {
    let summary: Summary = json("GET", &format!("/{id}"), None).await?;
    let choice = summary.choice();
    let sources: Vec<Source> = json("GET", &format!("/{id}/sources"), None).await?;
    let mut segments = vec![];
    let mut documents = vec![];
    for source in sources {
        if let Some(transcript) = source.transcript {
            segments = transcript.segments;
        } else {
            documents.push(source);
        }
    }
    let runs: Vec<Run> = json("GET", &format!("/{id}/runs"), None).await?;

    if let Some(speakers) = summary.details.and_then(|d| d.speakers) {
        for segment in &mut segments {
            if let Some(person) = speakers.get(&segment.speaker) {
                segment.speaker.clone_from(person);
            }
        }
    }
    let mut checklist: Checklist = json("GET", &format!("/{id}/checklist"), None).await?;
    let mut photos = Vec::new();
    for photo in std::mem::take(&mut checklist.photos) {
        // Content IDs are immutable. Analysis can change the observations on an existing image.
        let image = match images.remove(&photo.id) {
            Some(image) => image,
            None => photo.image(
                request(
                    "GET",
                    &format!("/{id}/photos/{}/content", photo.id),
                    "",
                    vec![],
                )
                .await?,
            ),
        };
        photos.push(photo.photo(image));
    }
    let completed = runs.iter().find(|r| r.status == "COMPLETED");
    let mut visit = Visit {
        analysis_id: completed.map(|r| r.id.clone()),
        analysed_at: completed
            .and_then(|r| r.completed_at.as_deref())
            .map(crate::visit::operator_date),
        id: choice.id,
        homeowner: choice.client,
        date: choice.date,
        scope: choice.scope,
        photos,
        segments,
        documents,
        run: runs.into_iter().next(),
        ..Default::default()
    };
    visit.apply_checklist(checklist);
    Ok(visit)
}

pub async fn templates() -> Result<Vec<crate::templates::Template>> {
    json("GET", "/checklists", None).await
}

pub(super) async fn save_template(
    draft: crate::templates::tasks::Draft,
    original_id: Option<String>,
) -> Result<crate::templates::Template> {
    #[derive(Deserialize)]
    struct Response {
        summary: crate::templates::Template,
        checklist: Value,
    }
    let original = if let Some(id) = original_id {
        if id.len() != 36 || !id.bytes().all(|c| c == b'-' || c.is_ascii_hexdigit()) {
            return Err("Invalid original checklist.".into());
        }
        let base: Response = json("GET", &format!("/checklists/{id}"), None).await?;
        if base.summary.id != id
            || !base.summary.is_default
            || base
                .checklist
                .get("blocks")
                .and_then(Value::as_array)
                .is_none_or(|b| b.is_empty())
        {
            return Err("Couldn’t load the original checklist.".into());
        }
        Some(base.checklist)
    } else {
        None
    };
    let body = draft.payload(original, timestamp())?;
    let created: Response = json("POST", "/checklists", Some(body)).await?;
    if created.summary.is_default || created.summary.id.is_empty() {
        return Err("Couldn’t verify the new checklist. Check the list of templates.".into());
    }
    Ok(created.summary)
}

pub(super) async fn draft_tasks(prompt: String) -> Result<crate::templates::tasks::Draft> {
    let draft: crate::templates::tasks::Draft =
        json("POST", "/checklists/draft", Some(json!({"prompt":prompt}))).await?;
    draft.validate()?;
    Ok(draft)
}

#[cfg(target_family = "wasm")]
pub(super) async fn draft_transcript(bytes: &[u8]) -> Result<String> {
    #[derive(Deserialize)]
    struct Transcript {
        text: String,
    }
    let data = multipart(
        "/checklists/transcribe",
        "request.audio",
        "application/octet-stream",
        bytes,
        None,
    )
    .await?;
    serde_json::from_slice::<Transcript>(&data)
        .map(|t| t.text)
        .map_err(|_| "Could not read the transcript. Try again.".to_string())
}

fn appointment_payload(new: &crate::schedule::NewVisit) -> Value {
    let a = &new.appointment;
    json!({
        "checklistTemplateId": new.template_id,
        "title": new.client,
        "customerName": new.client,
        "visitDate": new.date,
        "address": a.address,
        "details": {
            "scope": new.scope.code(),
            "siteAddress": a.site_address,
            "start": (!a.start.is_empty()).then_some(&a.start),
            "end": (!a.end.is_empty()).then_some(&a.end)
        }
    })
}

pub async fn create(new: &crate::schedule::NewVisit) -> Result<String> {
    let summary: Summary = json("POST", "", Some(appointment_payload(new))).await?;
    Ok(summary.id)
}

pub async fn finish_visit(id: &str) -> Result<VisitChoice> {
    use crate::attendance::Attendance;
    let body = json!({"previous": Attendance::Planned, "attendance": Attendance::Attended});
    let summary: Summary = json("PUT", &format!("/{id}/attendance"), Some(body)).await?;
    Ok(summary.choice())
}

pub async fn schedule(id: &str, appointment: Appointment) -> Result<VisitChoice> {
    let path = format!("/{id}");
    let mut current: Summary = json("GET", &path, None).await?;
    let details = current.details.get_or_insert_default();
    details.start = (!appointment.start.is_empty()).then_some(appointment.start);
    details.end = (!appointment.end.is_empty()).then_some(appointment.end);
    details.site_address = appointment.site_address;
    current.visit_date = appointment.date;
    current.address = Some(appointment.address);
    let updated: Summary = json("PUT", &path, Some(json!(current))).await?;
    Ok(updated.choice())
}

// An empty input restores the original answer. [] is an explicit decision to
// clear checkboxes, and stays locked until the operator restores the field.
pub fn answer(item: &Item, input: &str) -> Result<Option<Value>> {
    if input.is_empty() {
        return Ok(None);
    }
    let value = match &item.control {
        AnswerControl::Checkboxes(options) => {
            let selected: Vec<String> = serde_json::from_str(input).map_err(|e| e.to_string())?;
            if !selected.iter().all(|v| options.contains(v)) {
                return Err("Unknown checklist choice".into());
            }
            json!(selected)
        }
        AnswerControl::Radio(options) if !options.iter().any(|o| o == input) => {
            return Err("Unknown checklist choice".into());
        }
        AnswerControl::Photos => return Err("Specify a photo slot".into()),
        AnswerControl::Text { .. } if item.degree_suffix(input)? => {
            json!(format!("{}°", input.trim()))
        }
        _ => json!(input),
    };
    if value.as_array().is_some_and(Vec::is_empty) {
        return Ok(Some(json!({"status":"missing","value":null})));
    }
    let mut payload = json!({"value":value,"status":"filled"});
    if let Some(photo) = item.reminder.as_ref().and_then(|r| r.photo.as_ref()) {
        payload["evidence"] = json!([{"type":"photo","file":photo}]);
    }
    Ok(Some(payload))
}

/// Keep sibling slots intact. A partially documented roof or heating system
/// stays in the work list until its other required view has been supplied.
pub fn photo_answer(item: &Item, change: Option<(&str, &str)>) -> Value {
    revised_photos(item, change, None)
}

pub(super) fn unlink_photo(item: &Item, field: &str, file: &str) -> Value {
    revised_photos(item, None, Some((field, file)))
}

fn revised_photos(
    item: &Item,
    change: Option<(&str, &str)>,
    unlink: Option<(&str, &str)>,
) -> Value {
    let mut values = BTreeMap::new();
    let mut evidence = std::collections::BTreeSet::new();
    let mut missing = false;
    for slot in &item.slots {
        let files = if let Some((id, file)) = change
            && id == slot.id
        {
            vec![file.to_owned()]
        } else {
            item.slot_files(slot)
                .iter()
                .filter(|file| unlink != Some((slot.id.as_str(), file.as_str())))
                .cloned()
                .collect()
        };
        missing |= slot.required && files.is_empty();
        if !files.is_empty() {
            evidence.extend(files.iter().cloned());
            values.insert(slot.id.clone(), files);
        }
    }
    if values.is_empty() && unlink.is_some() {
        return json!({"status":"missing","value":null,"evidence":[]});
    }
    let evidence: Vec<_> = evidence
        .into_iter()
        .map(|file| json!({"type":"photo","file":file}))
        .collect();
    json!({"status":if missing{"needs_human"}else{"filled"},"value":values,"evidence":evidence})
}

pub async fn remind(
    id: &str,
    field: &str,
    reminder: Option<crate::visit::Reminder>,
) -> Result<Checklist> {
    json(
        if reminder.is_none() { "DELETE" } else { "PUT" },
        &format!("/{id}/items/{field}/reminder"),
        reminder.map(|r| json!(r)),
    )
    .await
}

pub async fn save(id: &str, field: &str, value: Option<Value>) -> Result<Checklist> {
    json(
        if value.is_some() { "PATCH" } else { "DELETE" },
        &format!("/{id}/items/{field}"),
        value,
    )
    .await
}

pub(super) async fn review_detail(
    id: &str,
    edit: &crate::project_details::Decision,
) -> Result<Vec<crate::project_details::Detail>> {
    let saved: Checklist = json("PUT", &edit.path(id), Some(edit.payload())).await?;
    Ok(saved.photo_details)
}

pub async fn save_marks(
    id: &str,
    photo: &str,
    version: u64,
    marks: &[crate::marks::Mark],
) -> Result<crate::marks::Annotations> {
    let saved: PhotoInfo = json(
        "PUT",
        &format!("/{id}/photos/{photo}/marks"),
        Some(json!({"expectedVersion":version,"marks":marks})),
    )
    .await?;
    if saved.id != photo {
        return Err("Photo changed. Refresh the visit.".into());
    }
    Ok(saved.annotations)
}

pub(super) async fn photo_usage(id: &str, photo: &str) -> Result<crate::photo_removal::Usage> {
    json("GET", &format!("/{id}/photos/{photo}/usage"), None).await
}

pub(super) async fn remove_photo(
    id: &str,
    photo: &str,
    version: &str,
    target: Option<&str>,
) -> Result<Checklist> {
    let extra = target
        .map(|p| format!("&replacementId={p}"))
        .unwrap_or_default();
    json(
        "DELETE",
        &format!("/{id}/photos/{photo}?version={version}{extra}"),
        None,
    )
    .await
}

pub async fn recheck(id: &str, photo: &str) -> Result<crate::visit::Quality> {
    let checked: PhotoInfo = json("POST", &format!("/{id}/photos/{photo}/quality"), None).await?;
    if checked.id != photo {
        return Err("Photo changed. Refresh the visit.".into());
    }
    checked
        .quality
        .ok_or_else(|| "Photo saved. Check failed.".into())
}

pub async fn upload(id: &str, name: &str, label: &str, bytes: Vec<u8>) -> Result<Photo> {
    let source = label.trim();
    let include_name = !source.is_empty()
        && !source.starts_with('.')
        && source.len() <= 240
        && !source.contains(['\\', '/'])
        && !source.chars().any(char::is_control);
    let response = multipart(
        &format!("/{id}/photos?updateChecklist=true"),
        name,
        "image/jpeg",
        &bytes,
        include_name.then_some(("sourceFilename", source)),
    )
    .await?;
    let info: PhotoInfo = serde_json::from_slice(&response).map_err(|e| e.to_string())?;
    let image = info.image(bytes);
    Ok(info.photo(image))
}

pub fn timestamp() -> u128 {
    web_time::SystemTime::now()
        .duration_since(web_time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_nanos()
}

async fn multipart(
    path: &str,
    name: &str,
    mime: &str,
    bytes: &[u8],
    text_part: Option<(&str, &str)>,
) -> Result<Vec<u8>> {
    if bytes.is_empty() {
        return Err("The file is empty.".into());
    }
    if name.is_empty() || name.contains(['"', '\\', '/']) || name.chars().any(char::is_control) {
        return Err("Choose a simpler filename.".into());
    }
    let boundary = format!("----reonic-{}", timestamp());
    let mut body = format!(
        "--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{name}\"\r\n\
        Content-Type: {mime}\r\n\r\n"
    )
    .into_bytes();
    body.extend_from_slice(bytes);
    if let Some((field, text)) = text_part {
        body.extend_from_slice(format!("\r\n--{boundary}\r\nContent-Disposition: form-data; name=\"{field}\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n{text}").as_bytes());
    }
    body.extend_from_slice(format!("\r\n--{boundary}--\r\n").as_bytes());
    request(
        "POST",
        path,
        &format!("multipart/form-data; boundary={boundary}"),
        body,
    )
    .await
}

pub struct Upload {
    pub name: String,
    pub bytes: Vec<u8>,
    pub photo: String,
    pub transcript: Option<String>,
}
pub async fn upload_source(id: &str, upload: &Upload) -> Result<Source> {
    let ext = upload
        .name
        .rsplit('.')
        .next()
        .unwrap_or("")
        .to_ascii_lowercase();
    let mime = match ext.as_str() {
        "json" => {
            let mut value: Value = serde_json::from_slice(&upload.bytes)
                .map_err(|_| "Choose a JSON transcript with speaker, text and timeSeconds.")?;
            if value.is_array() {
                value = json!({"segments":value});
            }
            if !value["segments"].as_array().is_some_and(|s| {
                !s.is_empty()
                    && s.iter().all(|v| {
                        v["timeSeconds"].is_number()
                            && v["speaker"].is_string()
                            && v["text"].is_string()
                    })
            }) {
                return Err("Transcript segments need speaker, text and timeSeconds.".into());
            }
            return json(
                "POST",
                &format!("/{id}/transcript?updateChecklist=true"),
                Some(value),
            )
            .await;
        }
        "txt" | "md" | "srt" | "vtt" => "text/plain",
        "pdf" => "application/pdf",
        "wav" => "audio/wav",
        "mp3" => "audio/mpeg",
        "m4a" | "mp4" => "audio/mp4",
        "webm" => "audio/webm",
        "ogg" => "audio/ogg",
        "flac" => "audio/flac",
        "aac" => "audio/aac",
        _ => return Err("Choose text, a PDF, a JSON transcript or an audio file.".into()),
    };
    let endpoint = if mime.starts_with("audio/") {
        "audio"
    } else {
        "documents"
    };
    let mut path = format!("/{id}/{endpoint}?updateChecklist=true");
    if !upload.photo.is_empty() {
        let key = if endpoint == "audio" {
            "contextPhotoId"
        } else {
            "photoId"
        };
        path.push_str(&format!("&{key}={}", upload.photo));
    }
    let bytes = multipart(
        &path,
        &upload.name,
        mime,
        &upload.bytes,
        upload
            .transcript
            .as_deref()
            .map(|text| ("transcript", text)),
    )
    .await?;
    serde_json::from_slice(&bytes).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::visit::{Evidence, Status};

    #[test]
    fn new_visit_sends_the_selected_template_with_trade_and_time() {
        let mut new = crate::schedule::NewVisit {
            client: "Müller".into(),
            date: "2026-12-17".into(),
            scope: crate::Scope::Only(crate::Trade::Solar),
            template_id: None,
            appointment: Appointment::from_fields("9:00", "10:00", "").unwrap(),
        };
        assert!(appointment_payload(&new)["checklistTemplateId"].is_null());
        new.template_id = Some("selected".into());
        let body = appointment_payload(&new);
        assert_eq!(body["checklistTemplateId"], "selected");
        assert_eq!(body["details"]["scope"], "pv");
        assert_eq!(body["details"]["start"], "09:00");
    }

    #[test]
    fn only_list_and_create_use_the_day_collection() {
        assert_eq!(visit_path("/checklists", ""), "/checklists");
        assert_eq!(visit_path("/checklists", "d"), "/checklists/days/d");
        assert_eq!(visit_path("/checklists/id", "d"), "/checklists/days/d/id");
        assert_eq!(visit_path("/checklists/draft", "d"), "/checklists/draft");
        assert_eq!(
            visit_path("/checklists/transcribe", "d"),
            "/checklists/transcribe"
        );
        assert_eq!(visit_path("", ""), "/visits");
        assert_eq!(visit_path("", "day-id"), "/visits/days/day-id");
        assert_eq!(
            visit_path("/id/checklist", "day-id"),
            "/visits/id/checklist"
        );
    }

    #[test]
    fn multi_slot_answers_keep_both_views_and_mark_incomplete_work() {
        let v = Visit::load(0);
        let mut item = v.items.into_iter().find(|i| i.slots.len() == 2).unwrap();
        item.photos.clear();
        let first = &item.slots[0];
        let second = &item.slots[1];
        let pending = photo_answer(&item, Some((&first.id, "roof.jpg")));
        assert_eq!(pending["status"], "needs_human");
        item.photos
            .push((first.title.clone(), vec!["roof.jpg".into()]));
        let complete = photo_answer(&item, Some((&second.id, "eaves.jpg")));
        assert_eq!(complete["status"], "filled");
        assert_eq!(complete["value"][&first.id][0], "roof.jpg");
        assert_eq!(complete["value"][&second.id][0], "eaves.jpg");
        assert_eq!(complete["evidence"].as_array().unwrap().len(), 2);
        let empty = unlink_photo(&item, &first.id, "roof.jpg");
        assert_eq!(empty["status"], "missing");
        assert!(empty["value"].is_null());
        item.photos.push((
            second.title.clone(),
            vec!["eaves.jpg".into(), "roof.jpg".into()],
        ));
        let rest = unlink_photo(&item, &first.id, "roof.jpg");
        assert_eq!(rest["status"], "needs_human");
        assert_eq!(rest["value"][&second.id], json!(["eaves.jpg", "roof.jpg"]));
        assert!(rest["value"].get(&first.id).is_none());
        assert_eq!(rest["evidence"].as_array().unwrap().len(), 2);
    }

    #[test]
    fn sparse_visit_omits_hidden_fields_and_keeps_unanswered_inputs() {
        let wire = json!({
            "checklist":{"blocks":[{"name":"PV","segments":[{"name":"Roof","items":[
                {"id":"a","type":"Title","title":"Roof"},
                {"id":"b","type":"Freetext","title":"Visible"},
                {"id":"c","type":"Freetext","title":"Hidden"},
                {"id":"d","type":"Signature","title":"Sign"}
            ]}]}]},
            "items":{},"flags":[],"hiddenItemIds":["c"]
        });
        let mut visit = Visit::default();
        visit.apply_checklist(serde_json::from_value(wire).unwrap());
        assert_eq!(visit.items.len(), 1);
        assert_eq!(visit.items[0].status, Status::Missing);
        assert_eq!(visit.items[0].id, "b");
        assert!(visit.items[0].text_rows().is_some());
    }

    #[test]
    #[ignore = "requires the local API populated by backend/scripts/ingest-visits.mjs"]
    fn read_five_ingested_visits() {
        futures_executor::block_on(async {
            let choices = list().await.unwrap();
            for (name, photos, segments) in [
                ("Jörg Lindner", 9, 115),
                ("Piotr Nowak", 7, 110),
                ("Birgit Engel", 7, 87),
                ("Martina Winkler", 5, 110),
                ("Pia Lang", 5, 96),
            ] {
                let choice = choices
                    .iter()
                    .find(|v| v.client == name)
                    .expect("ingested visit");
                let visit = load(&choice.id, BTreeMap::new()).await.unwrap();
                assert_eq!(visit.homeowner, name);
                let data: Value = json("GET", &format!("/{}/checklist", choice.id), None)
                    .await
                    .unwrap();
                let stats = &data["completion"];
                let missing = stats["totalRequiredTasks"].as_u64().unwrap()
                    - stats["doneRequiredTasks"].as_u64().unwrap();
                assert_eq!(
                    visit
                        .items
                        .iter()
                        .map(|i| i.missing_required)
                        .sum::<usize>(),
                    missing as usize,
                    "{name}"
                );
                assert!(visit.run.as_ref().is_some_and(|r| r.status == "COMPLETED"));
                if name == "Martina Winkler" {
                    assert!(visit.documents.iter().any(|document| {
                        document.filename.ends_with("email_followup.txt")
                            && document.text.as_ref().is_some_and(|s| !s.is_empty())
                    }));
                }
                assert!(visit.photos.len() >= photos);
                assert_eq!(visit.segments.len(), segments);
                assert!(visit.items.iter().any(|i| i.status == Status::Filled));
                for item in &visit.items {
                    for (_, files) in &item.photos {
                        assert!(
                            files
                                .iter()
                                .all(|f| visit.photos.iter().any(|p| &p.key == f))
                        );
                    }
                    for source in &item.evidence {
                        match source {
                            Evidence::Photo { file } => {
                                assert!(visit.photos.iter().any(|p| &p.key == file))
                            }
                            Evidence::Transcript {
                                segment: Some(i),
                                quote,
                                ..
                            } => assert!(visit.segments[*i].text.contains(quote)),
                            Evidence::Transcript { file, quote, .. } => {
                                assert!(file.is_some() && !quote.is_empty())
                            }
                        }
                    }
                }
            }
        });
    }
}
