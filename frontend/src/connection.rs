//! Only replace the visible visit after a successful read. Never acknowledge
//! an edit until the API returns its updated checklist.
use crate::{
    Completed, INK, Landing, MUTED, Pane, WHITE, api, button, checklist, label, media,
    schedule::Appointment,
    visit::{Checklist, Reminder, Visit, VisitChoice},
};
use gpui::{Context, Div, FontWeight, div, prelude::*, rgb};
use std::time::Duration;

#[derive(Default)]
pub(super) struct Connection {
    pub loading: bool,
    pub saving: bool,
    pub transfer: Option<String>,
    retry: Option<Operation>,
    detail: Option<String>,
    pub empty: bool,
    // A write or a visit switch drops the outstanding read, including its retry timer.
    read: Option<gpui::Task<()>>,
    pub reconnecting: bool,
    pub link_missing: bool,
}

enum Read {
    Open(String),
    Schedule,
    Current,
}

#[derive(Clone)]
enum Operation {
    Create(crate::schedule::NewVisit),
    Edit(String, Option<serde_json::Value>, Option<Reminder>),
    Remind(String, Option<Reminder>),
    Schedule(Appointment),
    FinishVisit,
    Check(String),
    Marks(String, u64, Vec<crate::marks::Mark>),
    Detail(crate::project_details::Decision),
    Remove(String, String, Option<String>),
    Photos(Vec<media::ImportedPhoto>),
    Source(std::sync::Arc<api::Upload>),
}

enum Response {
    Opened(Vec<VisitChoice>, Visit),
    Schedule(Vec<VisitChoice>),
    Edited(String, Checklist),
    Reminded(String, Checklist),
    Scheduled(VisitChoice),
    Finished(VisitChoice),
    Source(api::Source),
    Empty,
    Created(String),
    Checked(String, crate::visit::Quality),
    Marked(String, crate::marks::Annotations),
    Detail(String, Vec<crate::project_details::Detail>),
    Removed(String, Checklist),
    Uploaded(
        Option<String>,
        Option<(String, Checklist)>,
        Vec<media::ImportedPhoto>,
    ),
}

impl Operation {
    fn error(&self) -> &'static str {
        match self {
            Self::Edit(..) => "Answer not saved.",
            Self::Remind(..) => "Reminder not saved.",
            Self::Schedule(_) | Self::Create(_) => "Appointment not saved.",
            Self::FinishVisit => "Could not finish the visit.",
            Self::Source(_) => "File not saved.",
            Self::Remove(..) => "Check photo links again.",
            Self::Marks(..) => "Photo mark not saved.",
            Self::Detail(_) => "Photo detail not saved.",
            Self::Check(_) => "Photo saved. Check failed.",
            Self::Photos(_) => "Photo saved on this device only.",
        }
    }
}

impl Landing {
    pub(super) fn load_visit(&mut self, preferred: String, cx: &mut Context<Self>) {
        self.read_visits(Read::Open(preferred), 0, cx);
    }

    pub(super) fn sync_visits(&mut self, cx: &mut Context<Self>) {
        self.read_visits(Read::Current, 0, cx);
    }

    fn watch_schedule(&mut self, cx: &mut Context<Self>) {
        self.read_visits(
            Read::Schedule,
            if self.connection.empty { 10 } else { 45 },
            cx,
        );
    }

    fn read_visits(&mut self, request: Read, delay: u64, cx: &mut Context<Self>) {
        let opening = matches!(request, Read::Open(_));
        if self.connection.loading || self.connection.saving || (!opening && self.failed()) {
            return;
        }
        let preferred = match &request {
            Read::Open(id) => id.clone(),
            _ => self.visit.id.clone(),
        };
        let first_visit = self.visit.id.is_empty();
        let version = self
            .schedule
            .choices
            .iter()
            .find(|v| v.id == preferred)
            .and_then(|v| v.updated_at.clone());
        let images: std::collections::BTreeMap<_, _> = self
            .visit
            .photos
            .iter()
            .map(|p| (p.id.clone(), p.image.clone()))
            .collect();
        if opening {
            self.connection = Connection {
                loading: true,
                ..Default::default()
            };
            cx.notify();
        }
        self.connection.read = Some(cx.spawn(async move |entity, cx| {
            if delay > 0 {
                cx.background_executor()
                    .timer(Duration::from_secs(delay))
                    .await;
            }
            let mut retry = 2;
            loop {
                if !opening
                    && first_visit
                    && entity
                        .read_with(cx, |this, app| {
                            this.schedule
                                .editor
                                .as_ref()
                                .is_some_and(|editor| !editor.untouched(app))
                        })
                        .unwrap_or(false)
                {
                    cx.background_executor().timer(Duration::from_secs(2)).await;
                    continue;
                }
                let result: Result<Response, String> = async {
                    let choices = api::list().await?;
                    if choices.is_empty() && first_visit {
                        return Ok(Response::Empty);
                    }
                    let choice = entity
                        .read_with(cx, |this, _| {
                            // A background refresh must not pick a customer or discard a search.
                            if first_visit
                                && (this.connection.link_missing
                                    || (!opening && !this.schedule.choices.is_empty()))
                            {
                                return None;
                            }
                            this.day
                                .visit_to_open(&choices, &preferred, media::preferred_visit)
                        })
                        .ok()
                        .flatten();
                    let Some(choice) = choice else {
                        return Ok(Response::Schedule(choices));
                    };
                    if matches!(request, Read::Schedule)
                        && version.is_some()
                        && version == choice.updated_at
                    {
                        return Ok(Response::Schedule(choices));
                    }
                    let visit = api::load(&choice.id, images.clone()).await?;
                    Ok(Response::Opened(choices, visit))
                }
                .await;
                match result {
                    Ok(response) => {
                        // Wait locally rather than downloading a visit repeatedly while
                        // a field, conflict or photo is being edited. Writes cancel this task.
                        if !opening && let Response::Opened(_, visit) = &response {
                            while entity
                                .read_with(cx, |this, app| this.defer_sync(visit, app))
                                .unwrap_or(false)
                            {
                                cx.background_executor().timer(Duration::from_secs(1)).await;
                            }
                        }
                        let _ = entity.update(cx, |this, cx| {
                            this.connection.loading = false;
                            this.connection.reconnecting = false;
                            if opening
                                && !preferred.is_empty()
                                && !matches!(&response, Response::Opened(..))
                            {
                                this.connection.link_missing = true;
                                this.day.visible = this.day.has_overview;
                            }
                            match response {
                                Response::Opened(choices, visit) if !opening && !first_visit => {
                                    this.apply_sync(choices, visit, cx);
                                }
                                response => this.receive(response, cx),
                            }
                            this.refresh_day(cx);
                            this.watch_schedule(cx);
                            cx.notify();
                        });
                        break;
                    }
                    Err(_) => {
                        if entity
                            .update(cx, |this, cx| {
                                this.connection.reconnecting = true;
                                cx.notify();
                            })
                            .is_err()
                        {
                            break;
                        }
                        cx.background_executor()
                            .timer(Duration::from_secs(retry))
                            .await;
                        retry = (retry * 2).min(30);
                    }
                }
            }
        }));
    }

    fn defer_sync(&self, visit: &Visit, cx: &gpui::App) -> bool {
        if self
            .schedule
            .editor
            .as_ref()
            .is_some_and(|editor| !editor.untouched(cx))
        {
            return true;
        }
        if self.connection.empty {
            return false;
        }
        if self.media.mode != "idle"
            || self.nav.source.is_some()
            || self.gallery.enlarged.is_some()
            || self.nav.find.is_some()
            || self.checklist_state.review.is_some()
            || self.checklist_state.completed.is_some()
        {
            return true;
        }
        // A remote change must not replace text while the operator is entering it.
        for old in &self.visit.items {
            if let Some(editor) = self.checklist_state.inputs.get(&old.id)
                && editor.read(cx).text() != old.values.first().map_or("", String::as_str)
                && !visit.items.iter().any(|new| {
                    new.id == old.id && new.status == old.status && new.values == old.values
                })
            {
                return true;
            }
        }
        false
    }

    // Only the first successful open resets navigation. Later reads preserve scroll,
    // the selected photo and any in-progress note or customer message.
    fn apply_sync(&mut self, choices: Vec<VisitChoice>, visit: Visit, cx: &mut Context<Self>) {
        self.checklist_state.inputs.retain(|id, _| {
            let old = self.visit.items.iter().find(|item| item.id == *id);
            let new = visit.items.iter().find(|item| item.id == *id);
            old.zip(new).is_some_and(|(a, b)| a.values == b.values)
        });
        self.checklist_state
            .reconcile(&self.visit.items, &visit.items);
        let previous_position = self.visit.gallery_position(self.gallery.selected);
        self.gallery.selected = self
            .visit
            .photos
            .get(self.gallery.selected)
            .and_then(|old| visit.photos.iter().position(|photo| photo.id == old.id))
            .unwrap_or_else(|| visit.lead_photo());
        let position = visit.gallery_position(self.gallery.selected);
        if position != previous_position && (self.nav.wide || self.nav.pane == Pane::Photos) {
            self.gallery.strip.scroll_to_item(position);
        }
        self.open_document = self.open_document.and_then(|index| {
            let open = self.visit.documents.get(index)?;
            visit
                .documents
                .iter()
                .position(|doc| doc.filename == open.filename)
        });
        if self.visit.analysis_id != visit.analysis_id
            || self.visit.questions != visit.questions
            || self.visit.site_checks != visit.site_checks
        {
            self.follow_up.changed(&visit);
        }
        self.schedule.choices = choices;
        self.visit = visit;
        self.resume_analysis(cx);
    }

    pub(super) fn create_visit(
        &mut self,
        values: crate::schedule::NewVisit,
        cx: &mut Context<Self>,
    ) {
        self.connect(Operation::Create(values), cx);
    }

    pub(super) fn add_source(&mut self, upload: api::Upload, cx: &mut Context<Self>) {
        self.connect(Operation::Source(std::sync::Arc::new(upload)), cx);
    }

    pub(super) fn finish_visit(&mut self, cx: &mut Context<Self>) {
        if self.can_save() && !self.failed() {
            self.connect(Operation::FinishVisit, cx);
        }
    }

    pub(super) fn save_schedule(&mut self, appointment: Appointment, cx: &mut Context<Self>) {
        self.connect(Operation::Schedule(appointment), cx);
    }

    pub(super) fn save_text_answer(&mut self, field: &str, value: &str, cx: &mut Context<Self>) {
        if let Some(item) = self.visit.items.iter().find(|i| i.id == field)
            && let Ok(payload) = api::answer(item, value.trim())
        {
            self.save_answer(field.to_owned(), payload, cx);
        }
    }

    pub(super) fn save_answer(
        &mut self,
        field: String,
        payload: Option<serde_json::Value>,
        cx: &mut Context<Self>,
    ) {
        if self.can_save() {
            self.connect(Operation::Edit(field, payload, None), cx);
        }
    }

    pub(super) fn remind(
        &mut self,
        field: String,
        reminder: Option<Reminder>,
        cx: &mut Context<Self>,
    ) {
        if self.can_save() {
            self.connect(Operation::Remind(field, reminder), cx);
        }
    }

    pub(super) fn undo_answer(
        &mut self,
        field: String,
        previous: Option<serde_json::Value>,
        reminder: Option<Reminder>,
        cx: &mut Context<Self>,
    ) {
        if self.can_save() {
            self.connect(Operation::Edit(field, previous, reminder), cx);
        }
    }

    pub(super) fn save_photo(
        &mut self,
        index: usize,
        change: Option<(&str, &str)>,
        cx: &mut Context<Self>,
    ) {
        let item = &self.visit.items[index];
        self.save_answer(item.id.clone(), Some(api::photo_answer(item, change)), cx);
    }

    pub(super) fn can_save(&self) -> bool {
        !self.connection.saving && !self.connection.loading && self.media.can_save()
    }

    pub(super) fn sync_media(&mut self, cx: &mut Context<Self>) {
        let state = media::state();
        if self.media == state && state.attachment.is_none() {
            return;
        }
        self.media = state;
        if self.media.mode == "idle" && self.can_save() && !self.failed() {
            if let Some(attachment) = self.media.attachment.take() {
                let bytes = media::preview(&attachment.preview);
                media::action("consume", &self.visit.id, "");
                let transcript = self
                    .media
                    .clips
                    .iter()
                    .find(|c| {
                        c.id == attachment.name && c.transcription == "done" && !c.lines.is_empty()
                    })
                    .map(|c| {
                        c.lines
                            .iter()
                            .map(|line| line.text.as_str())
                            .collect::<Vec<_>>()
                            .join("\n")
                    });
                self.add_source(
                    api::Upload {
                        transcript,
                        name: attachment.name,
                        bytes,
                        photo: attachment.photo,
                    },
                    cx,
                );
                return;
            }
            // Recover an interrupted upload on the next visit load. Photos already
            // present on the server must never be linked again after Unlink.
            let new: Vec<_> = self
                .media
                .photos
                .iter()
                .filter(|local| {
                    !self
                        .visit
                        .retired_photo_links
                        .contains_key(&local.filename())
                })
                .filter(|local| {
                    !self
                        .visit
                        .photos
                        .iter()
                        .any(|photo| photo.key == local.filename())
                })
                .cloned()
                .collect();
            if !new.is_empty() {
                self.connect(Operation::Photos(new), cx);
            }
        }
        cx.notify();
    }

    pub(super) fn delete_photo(
        &mut self,
        photo: String,
        version: String,
        target: Option<String>,
        cx: &mut Context<Self>,
    ) {
        if self.can_save() && !self.failed() {
            self.connect(Operation::Remove(photo, version, target), cx);
        }
    }

    pub(super) fn save_marks(
        &mut self,
        photo: String,
        version: u64,
        marks: Vec<crate::marks::Mark>,
        cx: &mut Context<Self>,
    ) {
        if self.can_save() && !self.failed() {
            self.connect(Operation::Marks(photo, version, marks), cx);
        }
    }

    pub(super) fn review_photo_detail(
        &mut self,
        edit: crate::project_details::Decision,
        cx: &mut Context<Self>,
    ) {
        if self.can_save() && !self.failed() {
            self.connect(Operation::Detail(edit), cx);
        }
    }

    pub(super) fn check_photo(&mut self, id: String, cx: &mut Context<Self>) {
        self.connect(Operation::Check(id), cx);
    }

    fn connect(&mut self, mut op: Operation, cx: &mut Context<Self>) {
        if self.connection.loading || self.connection.saving {
            return;
        }
        let id = self.visit.id.clone();
        let mut fields = std::collections::BTreeMap::new();
        let mut linked_hashes = std::collections::HashSet::new();
        if let Operation::Photos(imports) = &mut op {
            imports.retain(|p| !self.visit.retired_photo_links.contains_key(&p.filename()));
            if imports.is_empty() {
                self.connection.retry = None;
                return;
            }
            for photo in &self.visit.photos {
                if let Some(sha) = &photo.sha256
                    && photo.slot.is_some()
                {
                    linked_hashes.insert(sha.clone());
                }
            }
            for local in imports {
                if let Some(item) = self
                    .visit
                    .items
                    .iter()
                    .find(|item| item.slots.iter().any(|slot| slot.id == local.field))
                {
                    fields.insert(
                        local.field.clone(),
                        (
                            item.id.clone(),
                            api::photo_answer(item, Some((&local.field, &local.filename()))),
                        ),
                    );
                }
            }
        }
        self.connection.read = None;
        self.connection.saving = true;
        self.connection.transfer = match &op {
            Operation::Source(file) => Some(format!("Uploading · {}", file.name)),
            Operation::Photos(_) => Some("Preparing photos…".into()),
            Operation::Check(_) => Some("Checking photo…".into()),
            Operation::Remove(..) => Some("Updating visit photos…".into()),
            _ => None,
        };
        self.connection.retry = None;
        self.checklist_state.completed = None;
        cx.notify();

        cx.spawn(async move |entity, cx| {
            let result: Result<Response, String> = async {
                match &op {
                    Operation::Source(file) => {
                        Ok(Response::Source(api::upload_source(&id, file).await?))
                    }
                    Operation::Create(new) => Ok(Response::Created(api::create(new).await?)),
                    Operation::FinishVisit => Ok(Response::Finished(api::finish_visit(&id).await?)),
                    Operation::Schedule(appointment) => Ok(Response::Scheduled(
                        api::schedule(&id, appointment.clone()).await?,
                    )),
                    Operation::Edit(field, answer, reminder) => {
                        let saved = api::save(&id, field, answer.clone()).await?;
                        let restored = if reminder.is_some() {
                            api::remind(&id, field, reminder.clone()).await?
                        } else {
                            saved
                        };
                        Ok(Response::Edited(field.clone(), restored))
                    }
                    Operation::Remind(field, reminder) => Ok(Response::Reminded(
                        field.clone(),
                        api::remind(&id, field, reminder.clone()).await?,
                    )),
                    Operation::Remove(photo, version, target) => Ok(Response::Removed(
                        photo.clone(),
                        api::remove_photo(&id, photo, version, target.as_deref()).await?,
                    )),
                    Operation::Detail(edit) => Ok(Response::Detail(
                        edit.version.clone(),
                        api::review_detail(&id, edit).await?,
                    )),
                    Operation::Marks(photo, version, marks) => Ok(Response::Marked(
                        photo.clone(),
                        api::save_marks(&id, photo, *version, marks).await?,
                    )),
                    Operation::Check(photo) => Ok(Response::Checked(
                        photo.clone(),
                        api::recheck(&id, photo).await?,
                    )),
                    Operation::Photos(imports) => {
                        let mut failed = Vec::new();
                        let mut linked = None;
                        let mut focus = None;
                        let mut first_warning = None;
                        for (index, local) in imports.iter().enumerate() {
                            let _ = entity.update(cx, |this, cx| {
                                this.connection.transfer = Some(format!(
                                    "Checking {}/{} · {}",
                                    index + 1,
                                    imports.len(),
                                    local.name
                                ));
                                cx.notify();
                            });
                            let result = api::upload(
                                &id,
                                &local.filename(),
                                &local.name,
                                media::preview(&local.preview),
                            )
                            .await;
                            let photo = match result {
                                Ok(photo) => photo,
                                Err(_) => {
                                    failed.push(local.clone());
                                    continue;
                                }
                            };
                            // Publish each result as it arrives. A later error must never hide an earlier file.
                            let key = photo.key.clone();
                            let already_linked = photo
                                .sha256
                                .as_ref()
                                .is_some_and(|sha| linked_hashes.contains(sha));
                            if photo.quality_warning().is_some() && first_warning.is_none() {
                                first_warning = Some(key.clone());
                            }
                            focus = Some(key.clone());
                            let _ = entity.update(cx, |this, cx| {
                                if !this.visit.photos.iter().any(|p| p.key == photo.key) {
                                    this.visit.photos.push(photo);
                                    this.visit.refresh_gallery_order();
                                }
                                cx.notify();
                            });
                            let assignment =
                                if let Some(field) = local.field.strip_prefix("evidence:") {
                                    Some((field.to_owned(), None))
                                } else {
                                    fields.remove(&local.field).map(|(field, answer)| {
                                        (field, (!already_linked).then_some(answer))
                                    })
                                };
                            if let Some((field, answer)) = assignment {
                                let saved = if answer.is_some() {
                                    api::save(&id, &field, answer).await
                                } else {
                                    api::remind(
                                        &id,
                                        &field,
                                        Some(Reminder {
                                            reason: "CHECK_PHOTO".into(),
                                            photo: Some(key),
                                        }),
                                    )
                                    .await
                                };
                                match saved {
                                    Ok(checklist) => linked = Some((field, checklist)),
                                    Err(_) => {
                                        failed.push(local.clone());
                                        continue;
                                    }
                                }
                            }
                        }
                        Ok(Response::Uploaded(first_warning.or(focus), linked, failed))
                    }
                }
            }
            .await;
            let _ = entity.update(cx, |this, cx| {
                this.connection = Connection {
                    empty: this.connection.empty,
                    ..Default::default()
                };
                match result {
                    Ok(response) => {
                        this.receive(response, cx);
                        // An answer may be saving when the operator stops a recording.
                        if this.media.attachment.is_some() {
                            this.sync_media(cx);
                        }
                        // A run can finish while a save has paused background reads.
                        if matches!(this.analysis, crate::visit_overview::Analysis::Syncing) {
                            this.sync_visits(cx);
                        } else {
                            this.watch_schedule(cx);
                        }
                    }
                    Err(error) if matches!(op, Operation::Detail(_)) => {
                        if error.len() <= 150 {
                            this.connection.detail = Some(error);
                        }
                        this.connection.retry = Some(op);
                    }
                    Err(error) if matches!(op, Operation::Remove(..)) => {
                        if let Operation::Remove(photo, ..) = &op {
                            this.removal_failed(photo, error);
                        }
                        this.sync_visits(cx);
                    }
                    Err(error)
                        if matches!(op, Operation::Marks(..)) && this.gallery.editor.is_some() =>
                    {
                        if let Some(editor) = this.gallery.editor.as_mut() {
                            editor.error = Some(if error.len() <= 150 {
                                error
                            } else {
                                "Mark not saved. Check the connection and try again.".into()
                            });
                        }
                        this.sync_visits(cx);
                    }
                    Err(error) => {
                        eprintln!("{} {error}", op.error());
                        if matches!(
                            op,
                            Operation::Source(_) | Operation::FinishVisit | Operation::Check(_)
                        ) && error.len() <= 110
                        {
                            this.connection.detail = Some(error);
                        }
                        this.connection.retry = Some(op);
                    }
                }
                cx.notify();
            });
        })
        .detach();
    }

    fn receive(&mut self, response: Response, cx: &mut Context<Self>) {
        match response {
            Response::Created(id) => {
                self.day.visible = false;
                self.load_visit(id, cx)
            }
            Response::Empty => self.connection.empty = true,
            Response::Schedule(choices) => {
                if self.visit.id.is_empty() && !choices.is_empty() {
                    if self.connection.empty {
                        self.schedule.editor = None;
                    }
                    self.connection.empty = false;
                    self.day.visible = self.day.has_overview;
                    if !self.day.visible && self.schedule.search.is_none() {
                        self.schedule.search = Some(Self::agenda_input(cx));
                    }
                }
                self.schedule.choices = choices;
            }
            Response::Opened(choices, visit) => {
                self.connection.empty = false;
                self.schedule.editor = None;
                self.schedule.choices = choices;
                self.visit = visit;
                self.open_document = None;
                self.document_anchor = None;
                self.restore_draft(cx);
                self.gallery = crate::gallery::GalleryState {
                    selected: self.visit.lead_photo(),
                    ..Default::default()
                };
                self.resume_analysis(cx);
                self.checklist_state = Default::default();
                self.media = Default::default();
                self.nav.scroll = Default::default();
                self.assistant_state = Default::default();
                self.set_pane(Pane::Checklist, cx);
                self.apply_voice_draft(cx);
                self.media_action("load", "", cx);
            }
            Response::Source(source) => {
                let voice = source.kind == "AUDIO_VOICE_NOTE";
                let photo = source.photo_filename.clone();
                if let Some(transcript) = source.transcript {
                    // Earlier passages may have display names substituted locally.
                    let previous = self.visit.segments.len();
                    self.visit
                        .segments
                        .extend(transcript.segments.into_iter().skip(previous));
                } else {
                    self.visit.documents.push(source);
                }
                if !voice && let Some(file) = &photo {
                    self.gallery.notes.remove(file);
                }
                self.analysis = crate::visit_overview::Analysis::Syncing;
            }
            Response::Finished(visit) => {
                self.visit_finished(&visit.id, cx);
                if let Some(selected) = self.schedule.choices.iter_mut().find(|v| v.id == visit.id)
                {
                    *selected = visit;
                }
                self.refresh_day(cx);
            }
            Response::Scheduled(visit) => {
                if self.visit.id == visit.id {
                    self.visit.date.clone_from(&visit.date);
                }
                if let Some(selected) = self.schedule.choices.iter_mut().find(|v| v.id == visit.id)
                {
                    *selected = visit;
                }
            }
            Response::Edited(field, checklist) => self.update_answers(&field, checklist, false, cx),
            Response::Reminded(field, checklist) => {
                self.update_answers(&field, checklist, true, cx)
            }
            Response::Removed(id, checklist) => self.removed_photo(&id, checklist, cx),
            Response::Detail(version, details) => {
                self.visit.photo_details = details;
                if let Some(review) = &mut self.checklist_state.review
                    && review.editor.as_ref().is_some_and(|e| e.version == version)
                {
                    review.editor = None;
                }
            }
            Response::Marked(id, annotations) => {
                if let Some(photo) = self.visit.photos.iter_mut().find(|p| p.id == id) {
                    photo.annotations = annotations;
                    if self
                        .gallery
                        .editor
                        .as_ref()
                        .is_some_and(|e| e.photo_id == id && e.from_note)
                    {
                        self.gallery.notes.remove(&photo.file);
                    }
                }
                if self
                    .gallery
                    .editor
                    .as_ref()
                    .is_some_and(|e| e.photo_id == id)
                {
                    self.gallery.editor = None;
                }
            }
            Response::Checked(id, quality) => {
                if let Some(photo) = self.visit.photos.iter_mut().find(|p| p.id == id) {
                    photo.quality = Some(quality);
                    self.visit.refresh_gallery_order();
                    self.gallery
                        .strip
                        .scroll_to_item(self.visit.gallery_position(self.gallery.selected));
                }
            }
            Response::Uploaded(focus, linked, failed) => {
                if let Some(key) = focus {
                    self.analysis = crate::visit_overview::Analysis::Syncing;
                    if let Some(index) = self.visit.photos.iter().position(|p| p.key == key) {
                        self.select_photo(index, cx);
                    }
                }
                if let Some(first) = failed.first() {
                    let additional = failed.len() - 1;
                    let more = if additional == 0 {
                        String::new()
                    } else {
                        format!(" + {additional} more")
                    };
                    let action = if self.visit.photos.iter().any(|p| p.key == first.filename()) {
                        "Photo saved. Link failed"
                    } else {
                        "Upload failed"
                    };
                    self.connection.detail = Some(format!("{action} · {}{more}", first.name));
                    // Reads resume on Retry or Dismiss. Do not leave a stalled analysis spinner.
                    if matches!(self.analysis, crate::visit_overview::Analysis::Syncing) {
                        self.analysis = crate::visit_overview::Analysis::Idle;
                    }
                    self.connection.retry = Some(Operation::Photos(failed));
                }
                if let Some((field, checklist)) = linked {
                    let reminder = self
                        .visit
                        .items
                        .iter()
                        .any(|i| i.id == field && i.meter_capture());
                    self.update_answers(&field, checklist, reminder, cx);
                }
            }
        }
    }

    fn update_answers(
        &mut self,
        field: &str,
        checklist: Checklist,
        reminder: bool,
        cx: &mut Context<Self>,
    ) {
        let before = std::mem::take(&mut self.visit.items);
        let reviewing = self
            .checklist_state
            .review
            .as_ref()
            .is_some_and(|r| before.get(r.index).is_some_and(|i| i.id == field));
        self.visit.apply_checklist(checklist);
        self.follow_up.changed(&self.visit);
        self.checklist_state.reconcile(&before, &self.visit.items);
        if !reminder {
            self.checklist_state.inputs.remove(field);
        }
        if !self
            .visit
            .items
            .iter()
            .map(|i| &i.id)
            .eq(before.iter().map(|i| &i.id))
        {
            self.nav.source = None;
            self.nav.find = None;
        }
        let Some(old) = before.iter().find(|i| i.id == field) else {
            return;
        };
        let Some((index, item)) = self
            .visit
            .items
            .iter()
            .enumerate()
            .find(|(_, i)| i.id == field)
        else {
            self.checklist_state.review = None;
            return;
        };
        // Keep multi-select edits open for the next toggle. Single-answer
        // changes return to their starting point with Undo immediately available.
        if self.nav.source.as_ref().is_some_and(|p| p.index == index)
            && !matches!(item.control, crate::visit::AnswerControl::Checkboxes(_))
        {
            self.nav.source = None;
        }
        if let Some(review) = &mut self.checklist_state.review {
            review.reconcile_editor(&self.visit);
            if reviewing && !reminder && old.status != item.status {
                review.reset_choice(item);
            }
        }
        if reviewing
            && self
                .checklist_state
                .review
                .as_ref()
                .is_some_and(|r| r.editor.is_none())
            && (reminder || !self.visit.has_suggestions(item))
            && !(old.status == crate::visit::Status::Filled
                && matches!(item.control, crate::visit::AnswerControl::Checkboxes(_)))
            && (!crate::review::needs_review(item)
                || item
                    .reminder
                    .as_ref()
                    .is_some_and(|r| r.reason != "CHECK_PHOTO"))
        {
            self.finish_review(cx);
        }
        let item = &self.visit.items[index];
        if reminder
            || (item.entered_at.is_some()
                && (checklist::is_open(old.status) || item.saved_answer != old.saved_answer))
        {
            let previous = old.saved_answer.clone();
            let expiry = cx.spawn(async move |entity, cx| {
                cx.background_executor().timer(Duration::from_secs(6)).await;
                let _ = entity.update(cx, |this, cx| {
                    this.checklist_state.completed = None;
                    cx.notify();
                });
            });
            self.checklist_state.completed = Some(Completed {
                field: field.to_owned(),
                reminder,
                previous_reminder: old.reminder.clone(),
                previous,
                _expiry: expiry,
            });
        }
    }

    pub(super) fn failed(&self) -> bool {
        self.connection.retry.is_some()
    }

    pub(super) fn transfer_notice(&self) -> Option<Div> {
        let status = self.connection.transfer.as_ref()?;
        Some(
            div()
                .flex()
                .gap_2()
                .items_center()
                .px_3()
                .py_2()
                .max_w(gpui::relative(0.95))
                .rounded_lg()
                .bg(rgb(INK))
                .shadow_sm()
                .child(crate::icon(
                    include_bytes!("../assets/icons/upload.svg"),
                    16.,
                    WHITE,
                ))
                .child(label(status.clone(), 14., WHITE).min_w_0().truncate()),
        )
    }

    pub(super) fn retry_notice(&self, cx: &mut Context<Self>) -> Option<Div> {
        let op = self.connection.retry.as_ref()?;
        Some(
            div()
                .flex()
                .gap_2()
                .items_center()
                .pl_3()
                .pr_1()
                .rounded_lg()
                .bg(rgb(INK))
                .shadow_sm()
                .occlude()
                .max_w(gpui::relative(0.95))
                .child(
                    label(
                        self.connection
                            .detail
                            .clone()
                            .unwrap_or_else(|| op.error().into()),
                        14.,
                        WHITE,
                    )
                    .min_w_0()
                    .flex_1()
                    .line_height(gpui::px(19.)),
                )
                .when(
                    matches!(
                        op,
                        Operation::Source(_)
                            | Operation::Detail(_)
                            | Operation::FinishVisit
                            | Operation::Check(_)
                            | Operation::Photos(_)
                    ),
                    |s| {
                        s.child(
                            button("cancel-file", "Dismiss")
                                .px_2()
                                .child(label("Dismiss", 14., WHITE))
                                .on_click(cx.listener(|this, _, _, cx| {
                                    if matches!(this.connection.retry, Some(Operation::Detail(_))) {
                                        this.finish_review(cx);
                                    }
                                    this.connection.retry = None;
                                    this.sync_visits(cx);
                                    cx.notify();
                                })),
                        )
                    },
                )
                .child(
                    button("retry-visit", "Try again")
                        .px_2()
                        .child(label("Retry", 14., WHITE).font_weight(FontWeight::SEMIBOLD))
                        .on_click(cx.listener(|this, _, _, cx| {
                            if let Some(op) = this.connection.retry.take() {
                                this.connect(op, cx)
                            }
                        })),
                ),
        )
    }

    pub(super) fn loading_screen(&self, height: f32, cx: &mut Context<Self>) -> Div {
        let editor = self
            .schedule
            .editor
            .as_ref()
            .filter(|_| self.connection.empty);
        let pick =
            !self.connection.empty && self.visit.id.is_empty() && !self.schedule.choices.is_empty();
        if !self.connection.loading && !self.connection.saving && (editor.is_some() || pick) {
            let panel = match editor {
                Some(e) if e.picker.open => e.picker.page.panel(),
                Some(e) if e.month.is_some() => "first-date-form",
                Some(_) => "first-visit-form",
                None => "choose-first-visit",
            };
            return div()
                .size_full()
                .flex()
                .flex_col()
                .bg(rgb(WHITE))
                .child(
                    div()
                        .w_full()
                        .flex()
                        .justify_center()
                        .border_b_1()
                        .border_color(rgb(crate::LINE))
                        .child(
                            div()
                                .w_full()
                                .max_w(gpui::px(1440.))
                                .px_5()
                                .min_h(gpui::px(66.))
                                .flex()
                                .items_center()
                                .justify_between()
                                .child(
                                    gpui::svg()
                                        .data(include_bytes!(
                                            "../../docs/brand/reonic-wordmark.svg"
                                        ))
                                        .w(gpui::px(103.))
                                        .h(gpui::px(22.))
                                        .text_color(rgb(INK)),
                                )
                                .when(self.connection.link_missing, |s| {
                                    s.child(label("Visit unavailable", 13., MUTED))
                                })
                                .when(self.connection.reconnecting, |s| {
                                    s.child(label("Reconnecting…", 14., MUTED))
                                }),
                        ),
                )
                .child(
                    div()
                        .id(panel)
                        .flex_1()
                        .min_h_0()
                        .overflow_y_scroll()
                        .when_some(
                            editor.and_then(|e| self.schedule.templates.page_scroll(&e.picker)),
                            |s, handle| s.track_scroll(handle),
                        )
                        .child(
                            div()
                                .w_full()
                                .flex()
                                .justify_center()
                                .pt(gpui::px(((height - 838.) * 0.3).clamp(4., 100.)))
                                .child(
                                    div()
                                        .w_full()
                                        .max_w(gpui::px(if pick { 620. } else { 472. }))
                                        .child(match editor {
                                            Some(e) => self.render_appointment_editor(e, false, cx),
                                            None => self.agenda(cx),
                                        }),
                                ),
                        ),
                )
                .children(self.retry_notice(cx));
        }
        div()
            .size_full()
            .flex()
            .flex_col()
            .gap_3()
            .justify_center()
            .items_center()
            .bg(rgb(crate::PAPER))
            .font_family("Geist")
            .when(
                !self.connection.loading && !self.connection.saving && !self.connection.empty,
                |s| {
                    s.child(label(
                        if self.connection.link_missing {
                            "This visit is unavailable in this schedule."
                        } else {
                            "No active appointments."
                        },
                        16.,
                        INK,
                    ))
                    .child(
                        button("choose-visit", "Choose appointment")
                            .rounded_md()
                            .px_4()
                            .bg(rgb(INK))
                            .child(label("Choose appointment", 15., WHITE))
                            .on_click(cx.listener(|this, _, win, cx| this.open_agenda(win, cx))),
                    )
                },
            )
            .when(self.connection.loading, |s| {
                s.child(label(
                    if self.connection.reconnecting {
                        "Reconnecting to visits…"
                    } else {
                        "Loading visits…"
                    },
                    16.,
                    MUTED,
                ))
            })
            .when(self.connection.saving, |s| {
                s.child(label("Saving appointment…", 16., MUTED))
            })
            .when(
                self.connection.loading
                    && self.connection.reconnecting
                    && !self.visit.id.is_empty(),
                |s| {
                    s.child(
                        button("cancel-switch", "Return to current visit")
                            .px_3()
                            .child(label("Return to current visit", 15., 0x2350c8))
                            .on_click(cx.listener(|this, _, _, cx| {
                                this.connection = Default::default();
                                this.sync_visits(cx);
                                cx.notify();
                            })),
                    )
                },
            )
            .children(self.retry_notice(cx))
    }
}
