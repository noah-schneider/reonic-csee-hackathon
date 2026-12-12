//! The native and browser builds share the same /api/v1 wire format. Only
//! transport differs. Neither build has access to the pipeline's credentials.
use crate::{
    schedule::Appointment,
    visit::{AnswerControl, Checklist, Item, Photo, Transcript, Visit, VisitChoice, scope_name},
};
use gpui::{Image, ImageFormat};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use std::{collections::BTreeMap, sync::Arc};

type Result<T> = std::result::Result<T, String>;
const DEFAULT_URL: &str = "http://127.0.0.1:8080/api/v1";

fn endpoint(path: &str) -> String {
    let base = option_env!("VISIT_API_URL").unwrap_or(DEFAULT_URL);
    #[cfg(not(target_family = "wasm"))]
    let base = std::env::var("VISIT_API_URL").unwrap_or_else(|_| base.to_owned());
    format!("{}/visits{path}", base.trim_end_matches('/'))
}

#[cfg(not(target_family = "wasm"))]
async fn request(method: &'static str, path: &str, mime: &str, body: Vec<u8>) -> Result<Vec<u8>> {
    use std::{sync::LazyLock, time::Duration};
    static CLIENT: LazyLock<ureq::Agent> = LazyLock::new(|| {
        ureq::Agent::config_builder()
            .timeout_global(Some(Duration::from_secs(45)))
            .max_redirects(0)
            .build()
            .into()
    });
    let url = endpoint(path);
    let mime = mime.to_owned();
    let (tx, rx) = futures_channel::oneshot::channel();
    std::thread::spawn(move || {
        let response = match method {
            "GET" => CLIENT.get(&url).call(),
            "DELETE" => CLIENT.delete(&url).call(),
            "PATCH" => CLIENT
                .patch(&url)
                .header("Content-Type", &mime)
                .send(&body[..]),
            "POST" => CLIENT
                .post(&url)
                .header("Content-Type", &mime)
                .send(&body[..]),
            "PUT" => CLIENT
                .put(&url)
                .header("Content-Type", &mime)
                .send(&body[..]),
            _ => unreachable!(),
        }
        .and_then(|mut response| {
            response
                .body_mut()
                .with_config()
                .limit(50 * 1024 * 1024)
                .read_to_vec()
        });
        let _ = tx.send(response.map_err(|e| e.to_string()));
    });
    rx.await.map_err(|_| "Request interrupted")?
}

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
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Summary {
    id: String,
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
            client: self
                .customer_name
                .clone()
                .filter(|s| !s.trim().is_empty())
                .unwrap_or_else(|| self.title.clone()),
            scope: scope_name(details.and_then(|d| d.scope.as_deref()).unwrap_or_default()),
            date: self
                .visit_date
                .as_ref()
                .and_then(|raw| raw.parse::<jiff::civil::Date>().ok())
                .map(|d| d.strftime("%-d %b %Y").to_string())
                .unwrap_or_else(|| "Unscheduled".into()),
            appointment: Appointment {
                start: details.and_then(|d| d.start.clone()).unwrap_or_default(),
                end: details.and_then(|d| d.end.clone()).unwrap_or_default(),
                address: self.address.clone().unwrap_or_default(),
            },
        }
    }
}

#[derive(Deserialize)]
struct Source {
    #[serde(rename = "sourceType")]
    kind: String,
    filename: String,
    text: Option<String>,
    transcript: Option<Transcript>,
}
#[derive(Deserialize)]
struct Observation {
    summary: Option<String>,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PhotoInfo {
    id: String,
    filename: String,
    content_type: String,
    observation: Option<Observation>,
}
impl PhotoInfo {
    fn photo(self, bytes: Vec<u8>) -> Photo {
        let format = if self.content_type == "image/png" {
            ImageFormat::Png
        } else {
            ImageFormat::Jpeg
        };
        Photo {
            key: self.filename.clone(),
            file: self.filename.clone(),
            slot: None,
            caption: self
                .observation
                .and_then(|o| o.summary)
                .unwrap_or(self.filename),
            image: Arc::new(Image::from_bytes(format, bytes)),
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
}

impl Run {
    pub fn active(&self) -> bool {
        matches!(self.status.as_str(), "QUEUED" | "RUNNING")
    }
}

pub async fn analyze(id: &str) -> Result<Run> {
    json(
        "POST",
        &format!("/{id}/runs"),
        Some(json!({"incremental":false})),
    )
    .await
}

pub async fn poll(id: &str, run: &str) -> Result<Run> {
    json("GET", &format!("/{id}/runs/{run}"), None).await
}

pub async fn load(id: &str) -> Result<Visit> {
    let summary: Summary = json("GET", &format!("/{id}"), None).await?;
    let choice = summary.choice();
    let sources: Vec<Source> = json("GET", &format!("/{id}/sources"), None).await?;
    let mut segments = vec![];
    let mut documents = vec![];
    for source in sources {
        if let Some(transcript) = source.transcript {
            segments = transcript.segments;
        } else if source.kind == "EXTRA_DOCUMENT"
            && let Some(text) = source.text
        {
            documents.push((source.filename, text));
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
        let bytes = request(
            "GET",
            &format!("/{id}/photos/{}/content", photo.id),
            "",
            vec![],
        )
        .await?;
        photos.push(photo.photo(bytes));
    }
    let mut visit = Visit {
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

pub async fn schedule(id: &str, appointment: Appointment) -> Result<VisitChoice> {
    let path = format!("/{id}");
    let mut current: Summary = json("GET", &path, None).await?;
    let details = current.details.get_or_insert_default();
    details.start = (!appointment.start.is_empty()).then_some(appointment.start);
    details.end = (!appointment.end.is_empty()).then_some(appointment.end);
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
        _ => json!(input),
    };
    if value.as_array().is_some_and(Vec::is_empty) {
        return Ok(Some(json!({"status":"missing","value":null})));
    }
    Ok(Some(json!({"value":value,"status":"filled"})))
}

/// Keep sibling slots intact. A partially documented roof or heating system
/// stays in the work list until its other required view has been supplied.
pub fn photo_answer(item: &Item, change: Option<(&str, &str)>) -> Value {
    let mut values = BTreeMap::new();
    let mut evidence = std::collections::BTreeSet::new();
    let mut missing = false;
    for slot in &item.slots {
        let files = if let Some((id, file)) = change
            && id == slot.id
        {
            vec![file.to_owned()]
        } else {
            item.photos
                .iter()
                .find(|(name, _)| name == &slot.title)
                .map(|(_, files)| files.clone())
                .unwrap_or_default()
        };
        missing |= slot.required && files.is_empty();
        if !files.is_empty() {
            evidence.extend(files.iter().cloned());
            values.insert(slot.id.clone(), files);
        }
    }
    let evidence: Vec<_> = evidence
        .into_iter()
        .map(|file| json!({"type":"photo","file":file}))
        .collect();
    json!({"status":if missing{"needs_human"}else{"filled"},"value":values,"evidence":evidence})
}

pub async fn save(id: &str, field: &str, value: Option<Value>) -> Result<Checklist> {
    json(
        if value.is_some() { "PATCH" } else { "DELETE" },
        &format!("/{id}/items/{field}"),
        value,
    )
    .await
}

pub async fn upload(id: &str, name: &str, bytes: Vec<u8>) -> Result<Photo> {
    let boundary = "----reonic-visit-photo";
    if bytes.is_empty()
        || !name
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b".-_".contains(&c))
    {
        return Err("Missing photo data or invalid filename".into());
    }
    let mut body = format!(
        "--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{name}\"\r\n\
        Content-Type: image/jpeg\r\n\r\n"
    )
    .into_bytes();
    body.extend_from_slice(&bytes);
    body.extend_from_slice(format!("\r\n--{boundary}--\r\n").as_bytes());
    let response = request(
        "POST",
        &format!("/{id}/photos"),
        &format!("multipart/form-data; boundary={boundary}"),
        body,
    )
    .await?;
    let info: PhotoInfo = serde_json::from_slice(&response).map_err(|e| e.to_string())?;
    Ok(info.photo(bytes))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::visit::{Evidence, Status};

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
                let visit = load(&choice.id).await.unwrap();
                assert_eq!(visit.homeowner, name);
                assert!(visit.run.as_ref().is_some_and(|r| r.status == "COMPLETED"));
                if name == "Martina Winkler" {
                    assert!(visit.documents.iter().any(|(file, text)| {
                        file.ends_with("email_followup.txt") && !text.is_empty()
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
