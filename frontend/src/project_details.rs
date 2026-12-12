//! Photo-specific observations can qualify an answer such as "Other" without
//! silently changing the checklist choice or its completion state.
use crate::{
    INK, LINE, Landing, MUTED, TINT, WHITE, button,
    checklist_fields::detail_title,
    field_input::{FieldInput, Submit},
    icon, label,
    visit::{Photo, Visit, operator_date},
};
use gpui::{
    Context, Div, Entity, Focusable, FontWeight, ObjectFit, SharedString, Window, div, img,
    prelude::*, px, rgb,
};
use serde::Deserialize;
use serde_json::{Value, json};

const ACTION: u32 = 0x2350c8;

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
pub(super) struct Panel {
    pub version: String,
    pub error: Option<String>,
    input: Entity<FieldInput>,
}

impl Panel {
    fn detail<'a>(&self, visit: &'a Visit, index: usize) -> Option<&'a Detail> {
        let item = visit.items.get(index)?;
        visit
            .photo_details
            .iter()
            .find(|d| d.version == self.version && item.id == d.item_id)
    }
    pub fn current(&self, visit: &Visit, index: usize) -> bool {
        self.detail(visit, index)
            .is_some_and(|d| visit.photos.iter().any(|p| p.id == d.photo_id))
    }
}

fn valid(value: &str) -> bool {
    !value.trim().is_empty()
        && value.trim().encode_utf16().count() <= 160
        && !value.chars().any(char::is_control)
}

impl Landing {
    pub(super) fn project_for_field(&self, index: usize, cx: &mut Context<Self>) -> Option<Div> {
        let item = self.visit.items.get(index)?;
        let mut rows = div().flex().flex_col();
        let mut any = false;
        for detail in self
            .visit
            .photo_details
            .iter()
            .filter(|d| d.item_id == item.id && d.state != State::Dismissed)
        {
            if let Some(photo) = self.visit.photos.iter().find(|p| p.id == detail.photo_id) {
                rows = rows.child(self.detail_link(index, detail, photo, false, cx));
                any = true;
            }
        }
        any.then_some(rows)
    }

    pub(super) fn project_for_photo(&self, photo: &Photo, cx: &mut Context<Self>) -> Option<Div> {
        let mut rows = div().flex().flex_col().pt_2();
        let mut any = false;
        let mut dismissed = 0;
        for detail in self
            .visit
            .photo_details
            .iter()
            .filter(|d| d.photo_id == photo.id)
        {
            let Some(index) = self.visit.items.iter().position(|i| i.id == detail.item_id) else {
                continue;
            };
            if detail.state == State::Dismissed {
                dismissed += 1;
                if !self.gallery.dismissed_details {
                    continue;
                }
            }
            if !any {
                rows = rows.child(
                    label("Photo details", 15., INK)
                        .font_weight(FontWeight::SEMIBOLD)
                        .pb_1(),
                );
            }
            rows = rows.child(self.detail_link(index, detail, photo, true, cx));
            any = true;
        }
        if dismissed > 0 {
            let action = if self.gallery.dismissed_details {
                "Hide dismissed"
            } else {
                "Show dismissed"
            };
            rows = rows.child(
                button("review-dismissed", action)
                    .aria_expanded(self.gallery.dismissed_details)
                    .child(label(format!("{action} ({dismissed})"), 14., ACTION))
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.gallery.dismissed_details = !this.gallery.dismissed_details;
                        cx.notify();
                    })),
            );
        }
        (any || dismissed > 0).then_some(rows)
    }

    fn detail_link(
        &self,
        index: usize,
        detail: &Detail,
        photo: &Photo,
        gallery: bool,
        cx: &mut Context<Self>,
    ) -> gpui::Stateful<Div> {
        let title = detail.title();
        let caption = detail.caption();
        let context = match (gallery, detail.state) {
            (true, _) => title,
            (false, State::Confirmed) => "Photo detail",
            _ => caption,
        };
        let version = detail.version.clone();
        let input_value = detail.value.clone();
        let label_text = if gallery {
            format!("{} · {}", caption, detail.value)
        } else {
            detail.value.clone()
        };
        let id = SharedString::from(format!("detail-{gallery}-{version}"));
        button(
            id,
            format!("{title}. {caption} {}. Review photo detail", detail.value),
        )
        .w_full()
        .min_h(px(44.))
        .gap_2()
        .py_1()
        .rounded_md()
        .hover(|s| s.bg(rgb(TINT)))
        .when(!gallery, |s| {
            s.child(
                img(photo.image.clone())
                    .size(px(32.))
                    .rounded_md()
                    .object_fit(ObjectFit::Cover),
            )
        })
        .child(
            label(context, 14., MUTED)
                .line_height(px(19.))
                .flex_shrink_0(),
        )
        .child(
            label(label_text, 14., ACTION)
                .text_align(gpui::TextAlign::Right)
                .line_height(px(20.))
                .flex_1()
                .min_w_0(),
        )
        .child(icon(
            include_bytes!("../assets/icons/chevron-right.svg"),
            14.,
            MUTED,
        ))
        .on_click(cx.listener(move |this, event, win, cx| {
            this.open_source(index, title.to_owned(), event, win, cx);
            let input = cx
                .new(|cx| FieldInput::new(title, "Describe what you see", input_value.clone(), cx));
            cx.observe(&input, |_, _, cx| cx.notify()).detach();
            let expected = version.clone();
            cx.subscribe_in(&input, win, move |this, _, Submit(value), win, cx| {
                if this.nav.source.as_ref().is_some_and(|p| {
                    p.editing && p.detail.as_ref().is_some_and(|d| d.version == expected)
                }) {
                    this.submit_detail(Some(value.to_owned()), win, cx);
                }
            })
            .detach();
            if let Some(p) = this.nav.source.as_mut() {
                p.detail = Some(Panel {
                    version: version.clone(),
                    input,
                    error: None,
                });
            }
            cx.notify();
        }))
    }

    fn submit_detail(&mut self, value: Option<String>, win: &mut Window, cx: &mut Context<Self>) {
        if value.as_ref().is_some_and(|v| !valid(v)) || !self.can_save() || self.failed() {
            return;
        }
        let Some(p) = &self.nav.source else { return };
        let Some(d) = p
            .detail
            .as_ref()
            .and_then(|panel| panel.detail(&self.visit, p.index))
        else {
            return;
        };
        let decision = Decision {
            photo_id: d.photo_id.clone(),
            kind: d.kind.clone(),
            version: d.version.clone(),
            value: value.map(|v| v.trim().to_owned()),
        };
        win.dismiss_virtual_keyboard();
        self.review_photo_detail(decision, cx);
    }

    pub(super) fn project_panel(
        &self,
        panel: &Panel,
        index: usize,
        editing: bool,
        cx: &mut Context<Self>,
    ) -> Div {
        let missing = || {
            label(
                "This photo detail changed. Close and reopen it to see the latest version.",
                15.,
                MUTED,
            )
            .line_height(px(22.))
        };
        let Some(detail) = panel.detail(&self.visit, index) else {
            return missing();
        };
        let Some((number, photo)) = self
            .visit
            .photos
            .iter()
            .enumerate()
            .find(|(_, p)| p.id == detail.photo_id)
        else {
            return missing();
        };
        let item = &self.visit.items[index];
        let value = if editing {
            panel.input.read(cx).text().trim().to_owned()
        } else {
            detail.value.clone()
        };
        let ready = self.can_save() && !self.failed();
        let confirmed = detail.state == State::Confirmed;
        let action = if self.connection.saving {
            "Saving…"
        } else if editing {
            "Save detail"
        } else {
            "Confirm"
        };
        let filename = self.visit.photo_label(&photo.file);
        let mut body = div().flex().flex_col().gap_2();
        if editing {
            body = body
                .child(label("Describe the photographed feature", 14., MUTED))
                .child(panel.input.clone())
                .when(!valid(&value), |s| {
                    s.child(label(
                        "Enter 1 to 160 characters on one line.",
                        14.,
                        0x9b2518,
                    ))
                });
        } else {
            let status = match detail.state {
                State::Suggested => "Suggested from photo".to_owned(),
                _ => detail
                    .reviewed_at
                    .as_deref()
                    .map(|t| format!("{} · {}", detail.caption(), operator_date(t)))
                    .unwrap_or_else(|| detail.caption().to_owned()),
            };
            body = body
                .child(label(status, 13., MUTED).line_height(px(18.)))
                .child(
                    label(value.clone(), 18., INK)
                        .line_height(px(24.))
                        .font_weight(FontWeight::SEMIBOLD),
                )
                .child(label(detail.clue.clone(), 15., INK).line_height(px(21.)))
                .child(
                    button("project-photo", format!("Inspect {filename}"))
                        .rounded_lg()
                        .w_full()
                        .flex_col()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(
                            img(photo.image.clone())
                                .w_full()
                                .h(px(155.))
                                .object_fit(ObjectFit::Contain)
                                .rounded_md(),
                        )
                        .child(
                            label(format!("View photo · {filename}"), 14., ACTION)
                                .line_height(px(19.))
                                .pt_1(),
                        )
                        .on_click(cx.listener(move |this, _, win, cx| {
                            this.select_photo(number, cx);
                            this.enlarge_photo(win, cx);
                        })),
                );
        }
        let can_confirm = ready && valid(&value);
        let actions = div()
            .flex()
            .items_center()
            .gap_2()
            .pt_1()
            .when(!editing && detail.state != State::Dismissed, |s| {
                let name = if confirmed {
                    "Remove detail"
                } else {
                    "Dismiss"
                };
                s.child(
                    button("dismiss-detail", name)
                        .px_1()
                        .rounded_md()
                        .child(label(name, 14., MUTED))
                        .when(ready, |s| {
                            s.on_click(
                                cx.listener(|this, _, win, cx| this.submit_detail(None, win, cx)),
                            )
                        })
                        .when(!ready, |s| s.opacity(0.5).tab_stop(false).cursor_default()),
                )
            })
            .child({
                let input = panel.input.clone();
                let original = detail.value.clone();
                let change = if editing {
                    "Cancel edit"
                } else if confirmed {
                    "Edit detail"
                } else {
                    "Edit"
                };
                button("change-detail", change)
                    .px_2()
                    .justify_center()
                    .rounded_md()
                    .when(confirmed && !editing, |s| s.flex_1().bg(rgb(TINT)))
                    .child(label(change, 14., ACTION))
                    .when(!ready, |s| s.opacity(0.5).cursor_default().tab_stop(false))
                    .when(ready, |s| {
                        s.on_click(cx.listener(move |this, _, win, cx| {
                            if let Some(p) = &mut this.nav.source {
                                p.editing = !editing;
                                if let Some(detail) = &mut p.detail {
                                    detail.error = None;
                                }
                                p.scroll.set_offset(Default::default());
                                if editing {
                                    input.update(cx, |field, cx| {
                                        field.set_text(original.clone(), cx)
                                    });
                                    win.dismiss_virtual_keyboard();
                                    win.focus(&this.focus.modal, cx);
                                } else {
                                    win.focus(&input.focus_handle(cx), cx);
                                    win.request_virtual_keyboard();
                                }
                                cx.notify();
                            }
                        }))
                    })
            })
            .when(editing || !confirmed, |s| {
                s.child(
                    button("confirm-detail", action)
                        .flex_1()
                        .justify_center()
                        .rounded_lg()
                        .bg(rgb(if can_confirm { INK } else { LINE }))
                        .child(
                            label(action, 15., if can_confirm { WHITE } else { MUTED })
                                .font_weight(FontWeight::MEDIUM),
                        )
                        .when(!can_confirm, |s| s.tab_stop(false).cursor_default())
                        .when(can_confirm, |s| {
                            s.on_click(cx.listener(move |this, _, win, cx| {
                                this.submit_detail(Some(value.clone()), win, cx)
                            }))
                        }),
                )
            });
        let question = detail_title(item).to_owned();
        let answer = crate::checklist::answer(item);
        let link = if answer.is_empty() || item.text_rows().is_some() || !item.slots.is_empty() {
            question
        } else {
            format!("{question} · {answer}")
        };
        body.child(actions)
            .when_some(panel.error.as_ref(), |s, error| {
                s.child(label(error.clone(), 14., 0x9b2518).line_height(px(20.)))
            })
            .child(
                label(
                    "This detail applies only to the photo. The checklist answer stays unchanged.",
                    13.,
                    MUTED,
                )
                .line_height(px(18.)),
            )
            .when(!editing, |s| {
                s.child(
                    button("detail-field", format!("Open checklist field {link}"))
                        .w_full()
                        .gap_2()
                        .mt_1()
                        .border_t_1()
                        .border_color(rgb(LINE))
                        .child(
                            label(link, 14., ACTION)
                                .line_height(px(20.))
                                .flex_1()
                                .min_w_0(),
                        )
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-right.svg"),
                            14.,
                            MUTED,
                        ))
                        .on_click(cx.listener(move |this, _, win, cx| {
                            this.close_source(win, cx);
                            this.go_to_field(index, win, cx);
                        })),
                )
            })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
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
