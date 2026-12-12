//! Photo-specific observations can qualify an answer such as "Other" without
//! silently changing the checklist choice or its completion state.
use crate::{
    INK, LINE, Landing, MUTED, TINT, button,
    field_input::{FieldInput, Submit},
    label,
    visit::{Item, Photo, Visit, operator_date},
};
use gpui::{
    Context, Div, Entity, Focusable, FontWeight, ScrollAnchor, SharedString, Window, div,
    prelude::*, px, rgb,
};
use serde::Deserialize;
use serde_json::{Value, json};

#[derive(Clone, Copy, PartialEq, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
enum State {
    Suggested,
    Confirmed,
    Dismissed,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Detail {
    photo_id: String,
    item_id: String,
    kind: String,
    value: String,
    clue: String,
    state: State,
    reviewed_at: Option<String>,
    version: String,
}

impl Detail {
    fn title(&self) -> &'static str {
        match self.kind.as_str() {
            "COVERING" => "Roof covering",
            "ROOF_SHAPE" => "Roof shape",
            "OBSTACLE" => "Obstruction",
            "BUILDING" => "Building in photo",
            _ => "Photo detail",
        }
    }

    fn caption(&self) -> &'static str {
        match self.state {
            State::Suggested => "Photo suggests",
            State::Confirmed => "Confirmed",
            State::Dismissed => "Dismissed",
        }
    }
}

#[derive(Clone)]
pub(super) struct Decision {
    photo_id: String,
    kind: String,
    pub version: String,
    value: Option<String>,
}

impl Decision {
    pub fn path(&self, visit: &str) -> String {
        format!("/{visit}/photos/{}/details/{}", self.photo_id, self.kind)
    }

    pub fn payload(&self) -> Value {
        json!({
            "expectedVersion":self.version,
            "action":if self.value.is_some() {"CONFIRM"} else {"DISMISS"},
            "value": self.value,
        })
    }
}

#[derive(Clone)]
pub(super) struct Editor {
    pub version: String,
    pub input: Entity<FieldInput>,
    anchor: ScrollAnchor,
}

impl Detail {
    fn decision(&self, value: Option<String>) -> Decision {
        Decision {
            photo_id: self.photo_id.clone(),
            kind: self.kind.clone(),
            version: self.version.clone(),
            value,
        }
    }

    pub fn dismissed(&self) -> bool {
        self.state == State::Dismissed
    }

    pub fn suggested(&self) -> bool {
        self.state == State::Suggested
    }

    pub fn summary(&self) -> String {
        format!("{} · {}", self.caption(), self.value)
    }
}

impl Visit {
    // Older reviews can outlive a removed photo or a hidden field. Never offer
    // a decision for an orphan or guess the target from its display name.
    pub fn details_for<'a>(
        &'a self,
        item: &'a Item,
    ) -> impl Iterator<Item = (&'a Detail, &'a Photo)> {
        self.photo_details
            .iter()
            .filter(move |d| d.item_id == item.id)
            .filter_map(|d| Some((d, self.photos.iter().find(|p| p.id == d.photo_id)?)))
    }

    pub fn photo_detail(&self, photo: &Photo, item: &Item) -> Option<&Detail> {
        self.photo_details
            .iter()
            .find(|d| d.item_id == item.id && d.photo_id == photo.id)
    }

    pub fn has_details(&self, item: &Item) -> bool {
        self.details_for(item).any(|(d, _)| !d.dismissed())
    }

    pub fn has_suggestions(&self, item: &Item) -> bool {
        self.details_for(item).any(|(d, _)| d.suggested())
    }
}

impl crate::review::Review {
    pub fn reconcile_editor(&mut self, visit: &Visit) {
        if let Some(editor) = &self.editor
            && !visit
                .details_for(&visit.items[self.index])
                .any(|(d, _)| d.version == editor.version)
        {
            self.editor = None;
        }
    }
}

fn valid(value: &str) -> bool {
    !value.trim().is_empty()
        && value.trim().encode_utf16().count() <= 160
        && !value.chars().any(char::is_control)
}

impl Landing {
    fn edit_detail(&mut self, version: &str, win: &mut Window, cx: &mut Context<Self>) {
        let Some(review) = self.checklist_state.review.as_mut() else {
            return;
        };
        let Some((detail, _)) = self
            .visit
            .details_for(&self.visit.items[review.index])
            .find(|(d, _)| d.version == version)
        else {
            return;
        };
        let input = cx.new(|cx| {
            FieldInput::new(
                detail.title(),
                "Describe what you see",
                detail.value.clone(),
                cx,
            )
        });
        cx.observe(&input, |_, _, cx| cx.notify()).detach();
        let expected = version.to_owned();
        cx.subscribe_in(&input, win, move |this, _, Submit(value), win, cx| {
            if this
                .checklist_state
                .review
                .as_ref()
                .and_then(|r| r.editor.as_ref())
                .is_some_and(|e| e.version == expected)
            {
                this.save_detail(&expected, Some(value.clone()), win, cx);
            }
        })
        .detach();
        let anchor = ScrollAnchor::for_handle(review.scroll.clone());
        review.editor = Some(Editor {
            version: version.to_owned(),
            input: input.clone(),
            anchor: anchor.clone(),
        });
        win.focus(&input.focus_handle(cx), cx);
        win.request_virtual_keyboard();
        crate::find::scroll_to_anchor(anchor, win);
        cx.notify();
    }

    fn save_detail(
        &mut self,
        version: &str,
        value: Option<String>,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if value.as_ref().is_some_and(|v| !valid(v)) || !self.can_save() || self.failed() {
            return;
        }
        let Some(review) = &self.checklist_state.review else {
            return;
        };
        let Some((detail, _)) = self
            .visit
            .details_for(&self.visit.items[review.index])
            .find(|(d, _)| d.version == version)
        else {
            return;
        };
        let decision = detail.decision(value.map(|v| v.trim().to_owned()));
        win.dismiss_virtual_keyboard();
        win.focus(&self.focus.root, cx);
        self.review_photo_detail(decision, cx);
    }

    /// The observation belongs to this photograph only. Its actions never call the
    /// answer endpoint, even if the suggested text matches a checklist option.
    pub(super) fn field_details(
        &self,
        review: &crate::review::Review,
        cx: &mut Context<Self>,
    ) -> Option<Div> {
        let item = &self.visit.items[review.index];
        let mut details = self.visit.details_for(item).collect::<Vec<_>>();
        if details.is_empty() {
            return None;
        }
        // Keep the photo that opened the review first, even after editing its detail.
        details.sort_by_key(|(_, photo)| review.from_photo.as_ref() != Some(&photo.id));
        let mut list = div()
            .flex()
            .flex_col()
            .pt_3()
            .border_t_1()
            .border_color(rgb(LINE))
            .child(label("Photo details", 15., INK).font_weight(FontWeight::SEMIBOLD))
            .child(label("Saved with the photo only.", 13., MUTED).pt_1());
        let dismissed = details.iter().filter(|(d, _)| d.dismissed()).count();
        for (detail, photo) in details {
            if detail.dismissed() && !review.show_dismissed {
                continue;
            }
            let version = &detail.version;
            let edit = review.editor.as_ref().filter(|e| e.version == *version);
            let value = edit
                .map(|e| e.input.read(cx).text().trim().to_owned())
                .unwrap_or_else(|| detail.value.clone());
            let ready =
                self.can_save() && !self.failed() && (review.editor.is_none() || edit.is_some());
            let confirmed = detail.state == State::Confirmed;
            let name = detail.title();
            let caption = if detail.suggested() {
                name.to_owned()
            } else if let Some(date) = &detail.reviewed_at {
                format!("{name} · {} · {}", detail.caption(), operator_date(date))
            } else {
                format!("{name} · {}", detail.caption())
            };
            let action = |id, text: &'static str, color: u32, enabled: bool| {
                button(id, format!("{text} · {name}, {}", detail.value))
                    .px_2()
                    .rounded_md()
                    .justify_center()
                    .when(enabled, |s| s.hover(|s| s.bg(rgb(TINT))))
                    .when(!enabled, |s| {
                        s.tab_stop(false).opacity(0.5).cursor_default()
                    })
                    .child(label(text, 14., color).font_weight(FontWeight::MEDIUM))
            };
            let mut row = div()
                .id(SharedString::from(format!("photo-detail-{version}")))
                .flex()
                .flex_col()
                .pt_3()
                .pb_1()
                .gap_1()
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap_3()
                        .children(self.photo_answer_button(name, &photo.key, 64., cx))
                        .child(
                            div()
                                .flex()
                                .flex_col()
                                .flex_1()
                                .min_w_0()
                                .gap_1()
                                .child(
                                    div()
                                        .flex()
                                        .items_center()
                                        .gap_1()
                                        .when(detail.suggested(), |s| {
                                            s.child(crate::review::suggestion_icon(crate::ACTION))
                                        })
                                        .child(
                                            label(caption, 13., MUTED)
                                                .min_w_0()
                                                .line_height(px(18.)),
                                        ),
                                )
                                .when(edit.is_none(), |s| {
                                    s.child(
                                        label(value.clone(), 16., INK)
                                            .font_weight(FontWeight::MEDIUM)
                                            .line_height(px(21.)),
                                    )
                                }),
                        ),
                );
            if let Some(editor) = edit {
                row = row
                    .anchor_scroll(Some(editor.anchor.clone()))
                    .child(editor.input.clone())
                    .when(!valid(&value), |s| {
                        s.child(label(
                            "Enter 1 to 160 characters on one line.",
                            14.,
                            0x9b2518,
                        ))
                    });
            } else if !detail.clue.trim().is_empty() {
                row = row.child(label(detail.clue.clone(), 14., MUTED).line_height(px(20.)));
            }
            let mut controls = div().flex().items_center().gap_1().justify_end();
            if edit.is_some() {
                controls = controls.child(action("cancel-detail", "Cancel", MUTED, ready).when(
                    ready,
                    |s| {
                        s.on_click(cx.listener(|this, _, win, cx| {
                            if let Some(r) = &mut this.checklist_state.review {
                                r.editor = None;
                            }
                            win.dismiss_virtual_keyboard();
                            win.focus(&this.focus.root, cx);
                            cx.notify();
                        }))
                    },
                ));
            } else {
                if !detail.dismissed() {
                    let id = version.clone();
                    controls = controls.child(
                        action(
                            "dismiss-detail",
                            if confirmed { "Remove" } else { "Dismiss" },
                            MUTED,
                            ready,
                        )
                        .when(ready, |s| {
                            s.on_click(cx.listener(move |this, _, win, cx| {
                                this.save_detail(&id, None, win, cx)
                            }))
                        }),
                    );
                }
                let id = version.clone();
                controls = controls.child(
                    action("edit-detail", "Edit", crate::ACTION, ready).when(ready, |s| {
                        s.on_click(
                            cx.listener(move |this, _, win, cx| this.edit_detail(&id, win, cx)),
                        )
                    }),
                );
            }
            if !confirmed || edit.is_some() {
                let id = version.clone();
                let text = if edit.is_some() {
                    "Save detail"
                } else if detail.dismissed() {
                    "Restore"
                } else {
                    "Keep detail"
                };
                let enabled = ready && valid(&value);
                controls = controls.child(
                    action("confirm-detail", text, crate::ACTION, enabled)
                        .bg(rgb(TINT))
                        .when(enabled, |s| {
                            s.on_click(cx.listener(move |this, _, win, cx| {
                                this.save_detail(&id, Some(value.clone()), win, cx)
                            }))
                        }),
                );
            }
            list = list.child(row.child(controls));
        }
        if dismissed > 0 && review.editor.is_none() {
            let action = if review.show_dismissed {
                "Hide dismissed"
            } else {
                "Show dismissed"
            };
            list = list.child(
                button("toggle-dismissed-details", action)
                    .child(label(format!("{action} ({dismissed})"), 14., crate::ACTION))
                    .on_click(cx.listener(|this, _, _, cx| {
                        if let Some(review) = &mut this.checklist_state.review {
                            review.show_dismissed = !review.show_dismissed;
                            cx.notify();
                        }
                    })),
            );
        }
        Some(list)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn multiple_observations_share_one_field_without_deciding_its_conflict() {
        use crate::{review::FieldTarget, visit::Status};
        let mut v = Visit::load(1);
        let index = v
            .items
            .iter()
            .position(|i| i.status == Status::Conflict)
            .unwrap();
        let id = v.items[index].id.clone();
        let observation = |photo: &str, field: &str| {
            serde_json::from_value::<Detail>(json!({
                "photoId":photo,"itemId":field,"kind":"BUILDING","state":"SUGGESTED",
                "clue":"Side view","value":"Garage","version":photo
            }))
            .unwrap()
        };
        v.photos[0].id = "front".into();
        v.photos[1].id = "side".into();
        v.photo_details = vec![
            observation("front", &id),
            observation("side", &id),
            observation("removed", &id),
            observation("front", "hidden"),
        ];
        let field = &v.items[index];
        assert_eq!(v.details_for(field).count(), 2);
        assert_eq!(v.field_target(field), FieldTarget::Review);
        assert_eq!(v.review_label(field), Some("Resolve conflict"));
        assert_eq!(v.field_preview(field), None);
        v.photo_details[0].state = State::Confirmed;
        assert_eq!(v.review_label(&v.items[index]), Some("Resolve conflict"));
        v.items[index].status = Status::Filled;
        v.items[index].missing_required = 0;
        v.items[index].values = vec!["House".into()];
        let field = &v.items[index];
        assert_eq!(v.review_label(field), Some("Photo suggestion"));
        assert_eq!(v.field_preview(field).as_deref(), Some("House"));
        assert!(!crate::departure::outstanding(field));
        v.photo_details[1].state = State::Dismissed;
        assert!(!v.has_suggestions(field));
        assert_eq!(v.review_label(field), Some("Photo details"));
        v.photo_details[0].state = State::Dismissed;
        assert_eq!(v.field_target(field), FieldTarget::Answer);
        assert_eq!(field.values, ["House"]);
    }

    #[test]
    fn project_16_links_a_separate_versioned_decision_to_its_own_photo() {
        let mut decision = Decision {
            photo_id: "close-up".into(),
            kind: "COVERING".into(),
            version: "v1".into(),
            value: Some("Standing seam".into()),
        };
        assert_eq!(decision.path("A"), "/A/photos/close-up/details/COVERING");
        assert_eq!(
            decision.payload(),
            json!({"action":"CONFIRM","expectedVersion":"v1","value":"Standing seam"})
        );
        decision.value = None;
        assert_eq!(
            decision.payload(),
            json!({"action":"DISMISS","expectedVersion":"v1","value":null})
        );
        assert!(valid("Zinc panels"));
        assert!(!valid("  "));
        assert!(!valid("line\nbreak"));
        assert!(valid(&"☀".repeat(160)));
        assert!(!valid(&"☀".repeat(161)));
    }
}
