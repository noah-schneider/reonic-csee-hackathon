//! Deleting a visit photo is separate from changing a checklist slot. The
//! server checks all references again under the visit lock after confirmation.
use crate::visit::{Checklist, Photo, Visit};
use crate::{BLUE, INK, LINE, Landing, MUTED, TINT, WHITE, api, button, label};
use gpui::{Context, Div, FontWeight, ObjectFit, div, img, prelude::*, px, rgb};
use serde::Deserialize;
use std::{collections::BTreeMap, sync::Arc};

const DELETE: u32 = 0xb42318;

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Usage {
    version: String,
    references: Vec<Reference>,
    identical_only: bool,
    blocked: Option<String>,
}

#[derive(Clone, Deserialize)]
struct Reference {
    kind: String,
    label: String,
}

#[derive(Clone)]
pub(super) struct Review {
    request: Arc<()>,
    id: String,
    result: Option<Result<Usage, String>>,
    replacement: Option<String>,
}

impl Review {
    pub(super) fn photo_id(&self) -> &str {
        &self.id
    }
}

impl Usage {
    fn accepts(&self, photo: &Photo, other: &Photo) -> bool {
        !other.id.is_empty()
            && other.id != photo.id
            && (!self.identical_only || (photo.sha256.is_some() && photo.sha256 == other.sha256))
    }
}

impl Visit {
    fn redirect(&self, key: &str) -> Option<String> {
        let next = self
            .retired_photo_links
            .get(key)
            .map_or(key, String::as_str);
        self.photos
            .iter()
            .find(|p| p.key == next)
            .map(|p| p.key.clone())
    }

    fn after_removal(&mut self, mut checklist: Checklist) {
        // Reuse the immutable bytes. The preview also covers the photo list,
        // so another upload invalidates the request instead of being lost.
        let mut images: BTreeMap<_, _> = std::mem::take(&mut self.photos)
            .into_iter()
            .map(|p| (p.id, p.image))
            .collect();
        self.photos = std::mem::take(&mut checklist.photos)
            .into_iter()
            .filter_map(|p| images.remove(&p.id).map(|image| p.photo(image)))
            .collect();
        for document in &mut self.documents {
            if let Some(key) = &document.photo_filename
                && let Some(next) = checklist.retired_photo_links.get(key)
            {
                document.photo_filename = (!next.is_empty()).then(|| next.clone());
            }
        }
        self.cover = self.cover.min(self.photos.len().saturating_sub(1));
        self.apply_checklist(checklist);
    }
}

impl Landing {
    pub(super) fn removed_photo(&mut self, id: &str, checklist: Checklist, cx: &mut Context<Self>) {
        let selected = self
            .visit
            .photos
            .get(self.gallery.selected)
            .map(|p| p.key.clone());
        if let Some(photo) = self.visit.photos.iter().find(|p| p.id == id) {
            self.gallery.notes.remove(&photo.file);
        }
        let before = std::mem::take(&mut self.visit.items);
        self.visit.after_removal(checklist);
        self.checklist_state.reconcile(&before, &self.visit.items);
        self.checklist_state.completed = None;
        self.follow_up.changed(&self.visit);
        self.nav.source = None;
        self.gallery.reference = self
            .gallery
            .reference
            .as_deref()
            .and_then(|k| self.visit.redirect(k));
        self.gallery.enlarged = None;
        self.gallery.comparison = None;
        self.gallery.removal = None;
        self.gallery.hovered_mark = None;
        let ix = selected
            .and_then(|k| self.visit.redirect(&k))
            .and_then(|k| self.visit.photos.iter().position(|p| p.key == k))
            .unwrap_or_else(|| self.visit.lead_photo());
        if self.visit.photos.is_empty() {
            self.gallery.selected = 0;
        } else {
            self.select_photo(ix, cx);
        }
        cx.notify();
    }

    /// The deletion under review: in the comparison view or in a source popup.
    fn removal_mut(&mut self) -> Option<&mut Review> {
        if self.gallery.removal.is_some() {
            self.gallery.removal.as_mut()
        } else {
            self.nav.source.as_mut().and_then(|p| p.removal.as_mut())
        }
    }

    pub(super) fn removal_failed(&mut self, photo: &str, error: String) {
        if let Some(popup) = &mut self.nav.source {
            popup.scroll.set_offset(Default::default());
        }
        if let Some(review) = self.removal_mut()
            && review.id == photo
        {
            review.result = Some(Err(error));
            review.replacement = None;
        }
    }

    /// Start reviewing a deletion. `replacement` preselects the photo that keeps the links,
    /// e.g. the original of a duplicate.
    pub(super) fn review_links(
        &mut self,
        id: &str,
        in_gallery: bool,
        replacement: Option<String>,
        cx: &mut Context<Self>,
    ) {
        if !self.can_save() || self.failed() {
            return;
        }
        let request = Arc::new(());
        let review = Review {
            request: request.clone(),
            id: id.into(),
            result: None,
            replacement,
        };
        if in_gallery {
            self.gallery.removal = Some(review);
        } else if let Some(popup) = &mut self.nav.source {
            popup.scroll.set_offset(Default::default());
            popup.removal = Some(review);
        } else {
            return;
        }
        let photo = id.to_owned();
        let visit = self.visit.id.clone();
        cx.notify();
        cx.spawn(async move |entity, cx| {
            let result = api::photo_usage(&visit, &photo).await;
            let _ = entity.update(cx, |this, cx| {
                if this.visit.id == visit
                    && let Some(review) = this.removal_mut()
                    && Arc::ptr_eq(&request, &review.request)
                {
                    review.result = Some(result);
                    cx.notify();
                }
            });
        })
        .detach();
    }

    pub(super) fn manage_photo(
        &self,
        photo: &Photo,
        index: usize,
        field: &str,
        linked: bool,
        cx: &mut Context<Self>,
    ) -> Div {
        if photo.id.is_empty() || !self.can_save() || self.failed() || self.media.mode != "idle" {
            return div();
        }
        let item = &self.visit.items[index];
        let id = photo.id.clone();
        let mut actions = div()
            .pt_1()
            .border_t_1()
            .border_color(rgb(LINE))
            .flex()
            .items_center()
            .flex_wrap()
            .justify_between()
            .gap_1();
        if linked {
            let answer = api::unlink_photo(item, field, &photo.key);
            // Unlock a formerly empty field. Never restore an unrelated original
            // when the installer explicitly asked to detach one image.
            let unedited =
                item.entered_at.is_some() && item.initial_status() == crate::visit::Status::Missing;
            let next = (!unedited || !answer["value"].is_null()).then_some(answer);
            let name = item.id.clone();
            actions = actions.child(
                button("unlink-photo", "Unlink from this field and keep the photo")
                    .child(label("Unlink from field", 14., 0x2350c8))
                    .on_click(cx.listener(move |this, _, win, cx| {
                        this.close_source(win, cx);
                        this.save_answer(name.clone(), next.clone(), cx);
                    })),
            );
        }
        actions.child(
            button(
                "review-removal",
                "Review links before deleting the visit photo",
            )
            .child(label("Delete from visit", 14., DELETE))
            .on_click(cx.listener(move |this, _, _, cx| this.review_links(&id, false, None, cx))),
        )
    }

    fn cancel_removal(&mut self, cx: &mut Context<Self>) {
        if self.gallery.removal.take().is_some() {
            cx.notify();
        } else if let Some(popup) = &mut self.nav.source {
            popup.removal = None;
            popup.scroll.set_offset(Default::default());
            cx.notify();
        }
    }

    pub(super) fn removal_panel(
        &self,
        photo: &Photo,
        review: &Review,
        cx: &mut Context<Self>,
    ) -> Div {
        let name = self.visit.photo_label(&photo.file);
        let mut body = div().flex().flex_col().gap_2().child(
            div()
                .flex()
                .gap_3()
                .items_center()
                .child(
                    img(photo.image.clone())
                        .size(px(64.))
                        .object_fit(ObjectFit::Contain)
                        .rounded_md(),
                )
                .child(
                    label(name.clone(), 15., INK)
                        .font_weight(FontWeight::MEDIUM)
                        .flex_1()
                        .min_w_0()
                        .line_height(px(20.)),
                ),
        );
        if self.connection.saving {
            return body.child(label("Updating visit photos…", 14., MUTED));
        }
        let cancel = button("cancel-removal", "Cancel deletion and keep the photo")
            .px_2()
            .child(label("Cancel", 15., 0x2350c8))
            .on_click(cx.listener(|this, _, _, cx| this.cancel_removal(cx)));
        let warning = |message: String| {
            label(message, 14., 0x85420a)
                .line_height(px(20.))
                .p_2()
                .bg(rgb(0xfff3e5))
                .rounded_md()
        };
        let id = photo.id.clone();
        let retry = button("check-again", "Check photo links again")
            .child(label("Check again", 14., 0x2350c8))
            .on_click(cx.listener(move |this, _, _, cx| {
                let in_gallery = this.gallery.removal.is_some();
                this.review_links(&id, in_gallery, None, cx)
            }));
        let usage = match &review.result {
            None => {
                return body
                    .child(label("Checking links…", 14., MUTED))
                    .child(cancel);
            }
            Some(Err(message)) => {
                let info = if message.len() <= 152 {
                    message.clone()
                } else {
                    "Check the connection and review the links again.".into()
                };
                return body
                    .child(warning(info))
                    .child(div().flex().justify_between().child(cancel).child(retry));
            }
            Some(Ok(usage)) => usage,
        };
        let used = !usage.references.is_empty();
        if used {
            body = body
                .child(label("Used in", 14., INK).font_weight(FontWeight::SEMIBOLD))
                .children(usage.references.iter().map(|reference| {
                    let text = format!("{} · {}", reference.kind, reference.label);
                    label(text, 14., INK).line_height(px(20.)).min_w_0()
                }));
        }
        if self
            .gallery
            .notes
            .get(&photo.file)
            .is_some_and(|input| !input.read(cx).text().trim().is_empty())
        {
            return body
                .child(warning(
                    "Save your draft on this photo before you delete it.".into(),
                ))
                .child(cancel);
        }
        if let Some(reason) = usage.blocked.clone() {
            return body
                .child(warning(reason))
                .child(div().flex().justify_between().child(cancel).child(retry));
        }
        let target = self
            .visit
            .photos
            .iter()
            .find(|p| review.replacement.as_ref() == Some(&p.id) && usage.accepts(photo, p));
        if used {
            let choices = self
                .visit
                .photos
                .iter()
                .filter(|p| usage.accepts(photo, p))
                .collect::<Vec<_>>();
            if choices.is_empty() {
                let detail = if usage.identical_only {
                    "This photo has marks or confirmed details. No identical copy is available."
                } else {
                    "Add a replacement photo first to keep these links."
                };
                return body.child(warning(detail.into())).child(cancel);
            }
            body = body
                .child(
                    label("Choose a replacement", 15., INK)
                        .pt_2()
                        .font_weight(FontWeight::SEMIBOLD),
                )
                .when(usage.identical_only, |s| {
                    s.child(
                        label(
                            "Only an identical copy can keep marks and confirmed details.",
                            14.,
                            MUTED,
                        )
                        .line_height(px(20.)),
                    )
                })
                .children(choices.iter().enumerate().map(|(i, other)| {
                    let id = other.id.clone();
                    let name = self.visit.photo_label(&other.file);
                    let selected = review.replacement.as_ref() == Some(&id);
                    button(
                        ("replacement", i),
                        format!("{} {name}", if selected { "Selected" } else { "Choose" }),
                    )
                    .rounded_lg()
                    .w_full()
                    .gap_2()
                    .p_1()
                    .bg(rgb(if selected { TINT } else { WHITE }))
                    .when(selected, |s| s.border_color(rgb(BLUE)))
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(
                        img(other.image.clone())
                            .size(px(64.))
                            .rounded_md()
                            .object_fit(ObjectFit::Contain),
                    )
                    .child(
                        label(name, 14., INK)
                            .flex_1()
                            .min_w_0()
                            .line_height(px(20.)),
                    )
                    .when(selected, |s| s.child(label("Selected", 13., 0x2350c8)))
                    .on_click(cx.listener(move |this, _, _, cx| {
                        if let Some(review) = this.removal_mut() {
                            review.replacement = Some(id.clone());
                            cx.notify();
                        }
                    }))
                }));
            if let Some(photo) = target {
                body = body.child(
                    label(
                        format!(
                            "All links will point to {}. This deletes {name} from the visit.",
                            self.visit.photo_label(&photo.file)
                        ),
                        14.,
                        MUTED,
                    )
                    .line_height(px(20.)),
                );
            }
        } else {
            body = body.child(
                label(
                    "No links found. This permanently deletes the photo from this visit.",
                    14.,
                    INK,
                )
                .line_height(px(21.)),
            );
        }
        let mut actions = div()
            .flex()
            .flex_wrap()
            .justify_between()
            .items_center()
            .pt_2()
            .child(cancel);
        if (!used || target.is_some()) && self.can_save() && !self.failed() {
            let title = if used {
                "Replace links and delete"
            } else {
                "Delete photo"
            };
            let version = usage.version.clone();
            let id = photo.id.clone();
            let replacement = target.map(|p| p.id.clone());
            actions = actions.child(
                button("delete-photo", title)
                    .bg(rgb(DELETE))
                    .px_3()
                    .rounded_lg()
                    .justify_center()
                    .child(label(title, 14., WHITE).font_weight(FontWeight::MEDIUM))
                    .on_click(cx.listener(move |this, _, _, cx| {
                        this.delete_photo(id.clone(), version.clone(), replacement.clone(), cx);
                    })),
            );
        }
        body.child(actions)
    }
}
