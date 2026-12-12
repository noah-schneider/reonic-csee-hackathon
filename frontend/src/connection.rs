//! Only replace the visible visit after a successful read. Never acknowledge
//! an edit until the API returns its updated checklist.
use crate::{
    Completed, INK, Landing, MUTED, Pane, WHITE, api, button, checklist, label, media,
    schedule::Appointment,
    visit::{Checklist, Photo, Status, Visit, VisitChoice},
};
use gpui::{Context, Div, FontWeight, ScrollHandle, div, prelude::*, rgb};
use std::time::Duration;

#[derive(Default)]
pub(super) struct Connection {
    pub loading: bool,
    pub saving: bool,
    retry: Option<Operation>,
    pub empty: bool,
}

#[derive(Clone)]
enum Operation {
    Open(String),
    Edit(String, Option<serde_json::Value>),
    Schedule(Appointment),
    Photos(Vec<media::ImportedPhoto>),
}

enum Response {
    Opened(Vec<VisitChoice>, usize, Visit),
    Edited(String, Checklist),
    Scheduled(VisitChoice),
    Empty,
    Uploaded(Vec<Photo>, Option<(String, Checklist)>),
}

impl Operation {
    fn error(&self) -> &'static str {
        match self {
            Self::Open(_) => "Couldn’t load visits.",
            Self::Edit(..) => "Answer not saved.",
            Self::Schedule(_) => "Appointment not saved.",
            Self::Photos(_) => "Photo saved on this device only.",
        }
    }
}

impl Landing {
    pub(super) fn load_visit(&mut self, preferred: String, cx: &mut Context<Self>) {
        self.connect(Operation::Open(preferred), cx);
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
            self.connect(Operation::Edit(field, payload), cx);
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
        if self.media == state {
            return;
        }
        self.media = state;
        if self.media.mode == "idle" && self.can_save() {
            // Recover an interrupted upload on the next visit load. Photos already
            // present on the server must never be linked again after Unlink.
            let new: Vec<_> = self
                .media
                .photos
                .iter()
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

    fn connect(&mut self, op: Operation, cx: &mut Context<Self>) {
        if self.connection.loading || self.connection.saving {
            return;
        }
        let id = self.visit.id.clone();
        let mut fields = std::collections::BTreeMap::new();
        if let Operation::Photos(imports) = &op {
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
        self.connection.loading = matches!(op, Operation::Open(_));
        self.connection.saving = !self.connection.loading;
        self.connection.retry = None;
        self.completed = None;
        cx.notify();

        cx.spawn(async move |entity, cx| {
            let result: Result<Response, String> = async {
                match &op {
                    Operation::Open(preferred) => {
                        let choices = api::list().await?;
                        let selected = choices
                            .iter()
                            .position(|choice| choice.id == *preferred)
                            .unwrap_or(0);
                        let Some(choice) = choices.get(selected) else {
                            return Ok(Response::Empty);
                        };
                        let visit = api::load(&choice.id).await?;
                        Ok(Response::Opened(choices, selected, visit))
                    }
                    Operation::Schedule(appointment) => Ok(Response::Scheduled(
                        api::schedule(&id, appointment.clone()).await?,
                    )),
                    Operation::Edit(field, answer) => Ok(Response::Edited(
                        field.clone(),
                        api::save(&id, field, answer.clone()).await?,
                    )),
                    Operation::Photos(imports) => {
                        let mut photos = vec![];
                        let mut linked = None;
                        for local in imports {
                            let photo =
                                api::upload(&id, &local.filename(), media::preview(&local.preview))
                                    .await?;
                            if let Some((field, answer)) = fields.remove(&local.field) {
                                let checklist = api::save(&id, &field, Some(answer)).await?;
                                linked = Some((field, checklist));
                            }
                            photos.push(photo);
                        }
                        Ok(Response::Uploaded(photos, linked))
                    }
                }
            }
            .await;
            let _ = entity.update(cx, |this, cx| {
                this.connection = Default::default();
                match result {
                    Ok(response) => this.receive(response, cx),
                    Err(error) => {
                        eprintln!("{} {error}", op.error());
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
            Response::Empty => self.connection.empty = true,
            Response::Opened(choices, index, visit) => {
                self.visit_choices = choices;
                self.selected_visit = index;
                self.visit = visit;
                self.open_document = None;
                self.resume_analysis(cx);
                self.photo = self.visit.lead_photo();
                self.checklist_state = Default::default();
                self.photo_origin = Pane::Checklist;
                self.field_inputs.clear();
                self.media = Default::default();
                self.pane_scroll = Default::default();
                self.strip_scroll = ScrollHandle::new();
                self.assistant_state = Default::default();
                self.enlarged = None;
                self.set_pane(Pane::Checklist, cx);
                self.media_action("load", "", cx);
            }
            Response::Scheduled(visit) => self.visit_choices[self.selected_visit] = visit,
            Response::Edited(field, checklist) => self.update_answers(&field, checklist, cx),
            Response::Uploaded(photos, linked) => {
                self.visit.photos.extend(photos);
                if let Some((field, checklist)) = linked {
                    self.update_answers(&field, checklist, cx);
                } else {
                    self.select_photo(self.visit.photos.len() - 1, cx);
                    self.set_pane(Pane::Photos, cx);
                }
            }
        }
    }

    fn update_answers(&mut self, field: &str, checklist: Checklist, cx: &mut Context<Self>) {
        let before = std::mem::take(&mut self.visit.items);
        self.visit.apply_checklist(checklist);
        self.checklist_state
            .forget_reopened_trades(&self.visit.items);
        self.field_inputs.remove(field);
        if !self
            .visit
            .items
            .iter()
            .map(|i| &i.id)
            .eq(before.iter().map(|i| &i.id))
        {
            // A conditional answer can change which fields exist. Do not retain
            // positional references to different questions.
            self.source_popup = None;
            self.find = None;
            self.checklist_state = Default::default();
            self.checklist_state.page = self
                .visit
                .items
                .iter()
                .position(|i| i.id == field)
                .map(crate::checklist_navigation::Page::Section)
                .unwrap_or_default();
            return;
        }
        let reviewing = self
            .checklist_state
            .review
            .as_ref()
            .is_some_and(|r| before[r.index].id == field);
        if reviewing
            && let Some(r) = &self.checklist_state.review
            && !crate::review::needs_review(&self.visit.items[r.index])
        {
            // Return only after the backend has accepted this decision.
            self.checklist_state.review = None;
        }
        if self.pane == Pane::Checklist
            && (reviewing || !self.checklist_state.is_index())
            && let Some(index) = before
                .iter()
                .position(|item| item.id == field && checklist::is_open(item.status))
            && self.visit.items[index].status == Status::Filled
            && self.visit.items[index].entered_at.is_some()
        {
            let previous = before[index].saved_answer.clone();
            let expiry = cx.spawn(async move |entity, cx| {
                cx.background_executor().timer(Duration::from_secs(6)).await;
                let _ = entity.update(cx, |this, cx| {
                    this.completed = None;
                    cx.notify();
                });
            });
            self.completed = Some(Completed {
                index,
                previous,
                _expiry: expiry,
            });
        }
    }

    pub(super) fn failed(&self) -> bool {
        self.connection.retry.is_some()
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
                .child(label(op.error(), 14., WHITE).min_w_0())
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

    pub(super) fn loading_screen(&self, cx: &mut Context<Self>) -> Div {
        div()
            .size_full()
            .flex()
            .flex_col()
            .gap_3()
            .justify_center()
            .items_center()
            .bg(rgb(crate::PAPER))
            .font_family("Geist")
            .when(self.connection.loading, |s| {
                s.child(label("Loading visits…", 16., MUTED))
            })
            .when(self.connection.empty, |s| {
                s.child(label("No visits scheduled", 16., MUTED)).child(
                    button("reload-visits", "Refresh visits")
                        .child(label("Refresh visits", 15., crate::BLUE))
                        .on_click(cx.listener(|this, _, _, cx| this.load_visit(String::new(), cx))),
                )
            })
            .children(self.retry_notice(cx))
    }
}
