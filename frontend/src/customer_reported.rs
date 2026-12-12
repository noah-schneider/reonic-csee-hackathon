//! Technical values the customer only said. Nobody measured or photographed them yet.
use gpui::{Context, Div, Stateful, div, prelude::*, px, rgb};

use crate::visit::{Evidence, Item, Status, Visit};
use crate::{ControlHint, Landing, button, icon, text_style};

/// Orange, like the visit's priority note: a check to do, not an error.
pub(crate) const PILL_BG: u32 = 0xfff3e5;
pub(crate) const PILL_TEXT: u32 = 0x85420a;
pub(crate) const LABEL: &str = "Reported by customer";
pub(crate) const EXPLANATION: &str =
    "Said by the customer, not measured or photographed. Check on site.";

/// Measurable or visible facts in `datasets/checklist/checklist.example.en.json`.
/// Wishes, plans, personal details and free notes are deliberately absent.
/// The handover uses the same rule. Its source of truth is
/// `backend/src/main/resources/customer-reported.json`; a test keeps both identical.
pub(crate) const TECHNICAL_ITEMS: [&str; 16] = [
    "bd6aa2b7-d067-4bd8-8f8b-f002d9411e13", // Can scaffolding be put up?
    "faf31360-166e-49e0-b2e1-0448c2138fc5", // Roof pitch
    "d9a11fbf-48f0-41ce-a06a-4ff3ad12a64b", // Tile type
    "adf45a2f-3f33-4c4f-a737-c1ea25e40034", // Meter cabinet number
    "b4da743f-5a00-4b3f-b8d5-2a2760ad8a3a", // How is hot water supplied?
    "1de0a7b5-efbc-484b-8b99-b7894753754a", // Is there a solar thermal system?
    "4de79312-09c1-4786-af04-56ff91d32a12", // Narrowest and lowest passage
    "a2aa5384-bca5-49f5-8528-3055955fa440", // Distance to neighbouring buildings
    "0c08e347-ba0f-481b-875a-622e45450818", // Existing PV system
    "f730f804-c238-4e42-aa2e-a58745297225", // Existing system details (kWp, inverter, year)
    "02312763-1094-45f4-89a8-7df62a843f2e", // Meter number (PV)
    "28e68255-1c6f-4cec-93a1-f13444060f26", // Meter location (PV)
    "4e92c68d-178d-421d-bfe0-e730784e6feb", // Both meter numbers when merged
    "bbb6898c-dffd-44d9-8e06-a42e5643d9de", // Meters need merging?
    "8d990f28-3dc4-43fc-9476-e34b06c5bb4f", // Meter number (heat pump)
    "56a5c6e3-8b48-4181-9015-1ba7b54b6282", // Meter location (heat pump)
];

/// Words in a question about something an installer can measure, read or see.
const TECHNICAL_WORDS: [&str; 22] = [
    "meter",
    "fuse",
    "amp",
    "pitch",
    "distance",
    "how far",
    "dimension",
    "length",
    "width",
    "height",
    "area",
    "m²",
    "kwh",
    "consumption",
    "kwp",
    "inverter",
    "year",
    "age of",
    "cable",
    "tile",
    "nameplate",
    "capacity",
];

/// Planning decisions belong to the consultant, even when they mention a meter.
const DECISION_WORDS: [&str; 3] = ["change needed", "replacement", "apply for"];

/// Questions about what the customer wants are theirs to answer.
const PREFERENCE_WORDS: [&str; 11] = [
    "more information",
    "anything else",
    "notes",
    "wish",
    "want",
    "desired",
    "should",
    "prefer",
    "offer",
    "customer's",
    "apply for",
];

/// Other templates have no fixed IDs. Fall back to the wording of the question.
fn technical_title(title: &str) -> bool {
    let title = title.to_lowercase();
    TECHNICAL_WORDS.iter().any(|w| title.contains(w))
        && !PREFERENCE_WORDS.iter().any(|w| title.contains(w))
        && !DECISION_WORDS.iter().any(|w| title.contains(w))
}

pub(crate) fn is_technical(item: &Item) -> bool {
    TECHNICAL_ITEMS.contains(&item.id.as_str()) || technical_title(&item.title)
}

/// The operator confirmed the visit's own value without changing it.
pub(crate) fn checked(item: &Item) -> bool {
    item.entered_at.is_some()
        && !item.values.is_empty()
        && item.values == item.original_values()
        && is_technical(item)
}

/// Roles of people who work for the installer, not for the customer.
const STAFF_WORDS: [&str; 5] = [
    "consultant",
    "installer",
    "technician",
    "electrician",
    "berater",
];

/// Speaker names carry the role once a visit is loaded, e.g. "Franziska Lehmann, consultant".
fn staff(speaker: &str) -> bool {
    let speaker = speaker.to_lowercase();
    STAFF_WORDS.iter().any(|role| speaker.contains(role))
}

impl Visit {
    /// A photo note is written on site, so it counts as seen rather than said.
    fn photo_note(&self, file: &str) -> bool {
        self.documents
            .iter()
            .any(|d| d.filename == file && d.photo_filename.is_some())
    }

    pub(crate) fn customer_reported(&self, item: &Item) -> bool {
        is_technical(item)
            && item.entered_at.is_none()
            && !item.values.is_empty()
            && matches!(item.status, Status::Filled | Status::NeedsHuman)
            && item.photos.is_empty()
            && !item.evidence.is_empty()
            && item.evidence.iter().all(|source| match source {
                Evidence::Photo { .. } => false,
                Evidence::Transcript { file: Some(f), .. } => !self.photo_note(f),
                // What the consultant states on site is their own assessment.
                Evidence::Transcript {
                    segment: Some(n), ..
                } => !self.segments.get(*n).is_some_and(|s| staff(&s.speaker)),
                Evidence::Transcript { .. } => true,
            })
    }

    pub(crate) fn unchecked_reports(&self) -> impl Iterator<Item = (usize, &Item)> {
        self.items
            .iter()
            .enumerate()
            .filter(|(_, item)| self.customer_reported(item))
    }
}

/// The value as the checklist PATCH expects it, so a check never changes the answer.
pub(crate) fn unchanged_entry(item: &Item) -> String {
    match item.control {
        crate::visit::AnswerControl::Checkboxes(_) => serde_json::json!(item.values).to_string(),
        _ => item.values.first().cloned().unwrap_or_default(),
    }
}

pub(crate) fn pill(id: impl Into<gpui::ElementId>) -> Stateful<Div> {
    div()
        .id(id)
        .flex()
        .flex_shrink_0()
        .items_center()
        .gap_1()
        .px_2()
        .py(px(1.))
        .rounded_full()
        .bg(rgb(PILL_BG))
        .child(icon(
            include_bytes!("../assets/icons/alert.svg"),
            12.,
            PILL_TEXT,
        ))
        .child(
            text_style::meta_in(LABEL, PILL_TEXT)
                .font_weight(gpui::FontWeight::MEDIUM)
                .whitespace_nowrap(),
        )
        .tooltip(|_, cx| cx.new(|_| ControlHint(EXPLANATION.into())).into())
}

impl Landing {
    pub(crate) fn reported_pill(&self, index: usize) -> Option<Stateful<Div>> {
        let item = self.visit.items.get(index)?;
        self.visit
            .customer_reported(item)
            .then(|| pill(("reported", index)))
    }

    pub(crate) fn mark_checked(&mut self, index: usize, cx: &mut Context<Self>) {
        let Some(item) = self.visit.items.get(index) else {
            return;
        };
        let field = item.id.clone();
        let value = unchanged_entry(item);
        self.save_text_answer(&field, &value, cx);
    }

    /// Why the value needs a look, and the one action that clears it.
    pub(crate) fn reported_notice(&self, index: usize, cx: &mut Context<Self>) -> Option<Div> {
        let item = self.visit.items.get(index)?;
        if !self.visit.customer_reported(item) {
            return None;
        }
        let enabled = self.can_save();
        Some(
            div()
                .flex()
                .flex_col()
                .items_start()
                .gap_2()
                .p_3()
                .mb_3()
                .rounded_lg()
                .bg(rgb(PILL_BG))
                .child(pill(("reported-notice", index)))
                .child(text_style::body(EXPLANATION, crate::INK))
                .child(
                    button("mark-checked", "Mark as checked")
                        .px_3()
                        .gap_2()
                        .rounded_full()
                        .bg(rgb(crate::WHITE))
                        .border_color(rgb(0xf0d2b0))
                        .child(icon(
                            include_bytes!("../assets/icons/check.svg"),
                            16.,
                            crate::INK,
                        ))
                        .child(text_style::action("Mark as checked", crate::INK))
                        .when(!enabled, |s| s.opacity(0.55).cursor_default())
                        .when(enabled, |s| {
                            s.hover(|s| s.bg(rgb(0xfffaf3))).on_click(cx.listener(
                                move |this, _, win, cx| {
                                    this.close_source(win, cx);
                                    this.mark_checked(index, cx);
                                },
                            ))
                        }),
                ),
        )
    }
}

impl Landing {
    /// Before leaving: every technical value still resting on the customer's word.
    pub(crate) fn reported_rows(&self, cx: &mut Context<Self>) -> Option<Div> {
        let reports: Vec<_> = self.visit.unchecked_reports().map(|(i, _)| i).collect();
        if reports.is_empty() {
            return None;
        }
        let count = reports.len();
        Some(
            div()
                .flex()
                .flex_col()
                .border_t_1()
                .border_color(rgb(crate::LINE))
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap_3()
                        .pt_3()
                        .child(icon(
                            include_bytes!("../assets/icons/alert.svg"),
                            19.,
                            PILL_TEXT,
                        ))
                        .child(text_style::section(LABEL).flex_1())
                        .child(text_style::meta(format!("{count} to check"))),
                )
                .child(
                    text_style::meta("Not measured or photographed yet.")
                        .pl(px(31.))
                        .pb_2(),
                )
                .children(reports.into_iter().map(|index| {
                    let item = &self.visit.items[index];
                    let mut title = crate::checklist_fields::detail_title(item).to_owned();
                    // Both registration forms ask for the meter. Say which one.
                    if matches!(item.section.as_str(), "PV system" | "Heat pump") {
                        let form = crate::checklist_navigation::section_name(&item.section);
                        title = format!("{form} · {title}");
                    }
                    let value = crate::checklist::answer(item);
                    let question = item.title.clone();
                    button(
                        ("reported-row", index),
                        format!("{title}, {value}. {LABEL}"),
                    )
                    .w_full()
                    .gap_3()
                    .py_1()
                    .pl(px(31.))
                    .rounded_md()
                    .hover(|s| s.bg(rgb(crate::TINT)))
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .flex_1()
                            .min_w_0()
                            .child(text_style::body(title, crate::INK))
                            .child(text_style::meta(value).truncate()),
                    )
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        16.,
                        crate::MUTED,
                    ))
                    .on_click(cx.listener(move |this, event, win, cx| {
                        this.open_source(index, question.clone(), event, win, cx)
                    }))
                })),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::visit::Visit;
    use serde_json::json;

    const TEMPLATE: &str = include_str!("../../datasets/checklist/checklist.example.en.json");

    fn titles() -> Vec<(String, String)> {
        let template: serde_json::Value = serde_json::from_str(TEMPLATE).unwrap();
        let mut items = vec![];
        for block in template["blocks"].as_array().unwrap() {
            for segment in block["segments"].as_array().unwrap() {
                for item in segment["items"].as_array().unwrap() {
                    items.push((
                        item["id"].as_str().unwrap().to_owned(),
                        item["title"].as_str().unwrap().to_owned(),
                    ));
                }
            }
        }
        items
    }

    #[test]
    fn the_rule_matches_the_shared_list_the_handover_uses() {
        let shared: serde_json::Value = serde_json::from_str(include_str!(
            "../../backend/src/main/resources/customer-reported.json"
        ))
        .unwrap();
        let strings = |key: &str| -> Vec<String> {
            shared[key]
                .as_array()
                .unwrap()
                .iter()
                .map(|v| v.as_str().unwrap().to_owned())
                .collect()
        };
        let ids: Vec<String> = shared["technicalItems"]
            .as_array()
            .unwrap()
            .iter()
            .map(|i| i["id"].as_str().unwrap().to_owned())
            .collect();
        assert_eq!(ids, TECHNICAL_ITEMS);
        assert_eq!(strings("technicalWords"), TECHNICAL_WORDS);
        assert_eq!(strings("decisionWords"), DECISION_WORDS);
        assert_eq!(strings("preferenceWords"), PREFERENCE_WORDS);
        assert_eq!(strings("staffWords"), STAFF_WORDS);
    }

    #[test]
    fn the_technical_list_names_real_items_and_never_a_wish() {
        let all = titles();
        let title = |id: &str| &all.iter().find(|(i, _)| i == id).expect(id).1;
        for id in TECHNICAL_ITEMS {
            let title = title(id);
            assert!(
                !title.contains("wish") && !title.contains("want"),
                "{title}"
            );
        }
        for wish in [
            "Desired system size in kWp",
            "Does the customer want smart energy management?",
            "When should the project be carried out?",
            "Other customer wishes",
            "Competing offer received?",
            "Customer's date of birth",
            "Ownership",
        ] {
            let (id, _) = all.iter().find(|(_, t)| t == wish).unwrap();
            assert!(!TECHNICAL_ITEMS.contains(&id.as_str()), "{wish}");
            assert!(!technical_title(wish), "{wish}");
        }
    }

    #[test]
    fn the_title_fallback_adds_nothing_to_this_template() {
        let template: serde_json::Value = serde_json::from_str(TEMPLATE).unwrap();
        for block in template["blocks"].as_array().unwrap() {
            for segment in block["segments"].as_array().unwrap() {
                for item in segment["items"].as_array().unwrap() {
                    let (id, title) = (
                        item["id"].as_str().unwrap(),
                        item["title"].as_str().unwrap(),
                    );
                    let answer = matches!(
                        item["type"].as_str(),
                        Some("Freetext" | "Radio" | "Checkbox")
                    );
                    if answer && technical_title(title) {
                        assert!(TECHNICAL_ITEMS.contains(&id), "{title}");
                    }
                }
            }
        }
    }

    #[test]
    fn other_templates_fall_back_to_the_question() {
        for title in [
            "Main fuse (A)",
            "Annual consumption in kWh",
            "Year the heating was installed",
            "Usable roof area in m²",
            "Cable length to the meter cabinet",
            "Roof pitch",
        ] {
            assert!(technical_title(title), "{title}");
        }
        for title in [
            "Which colour should the panels be?",
            "Desired battery capacity",
            "Does the customer want a wallbox?",
        ] {
            assert!(!technical_title(title), "{title}");
        }
    }

    fn visit(items: serde_json::Value, locks: serde_json::Value) -> Visit {
        let wire = json!({
            "checklist": {"blocks": [{"name":"PV", "segments":[{"name":"PV: Roof planning", "items":[
                {"id":"faf31360-166e-49e0-b2e1-0448c2138fc5","type":"Freetext","title":"Roof pitch"},
                {"id":"wish","type":"Freetext","title":"Other customer wishes"},
                {"id":"tile","type":"Radio","title":"Tile type","parts":[{"id":"t1","text":"Pantile"}]}
            ]}]}]},
            "items": items, "flags": [], "lockedOverrides": locks,
        });
        let mut visit = Visit::default();
        visit.segments = vec![crate::visit::Segment {
            time_seconds: 12.,
            speaker: "Pia Lang, homeowner".into(),
            text: "The roof is about 35 degrees".into(),
        }];
        visit.apply_checklist(serde_json::from_value(wire).unwrap());
        visit
    }

    fn said() -> serde_json::Value {
        json!([{"type":"transcript","segment":0,"quote":"about 35 degrees"}])
    }

    #[test]
    fn only_said_technical_values_carry_the_label() {
        let v = visit(
            json!({
                "faf31360-166e-49e0-b2e1-0448c2138fc5": {"status":"filled","value":"35°","evidence":said()},
                "wish": {"status":"filled","value":"Black panels","evidence":said()},
                "tile": {"status":"filled","value":"t1","evidence":[
                    {"type":"transcript","segment":0,"quote":"about 35 degrees"},
                    {"type":"photo","file":"roof.jpg"}
                ]}
            }),
            json!({}),
        );
        let reported: Vec<_> = v
            .unchecked_reports()
            .map(|(_, i)| i.title.as_str())
            .collect();
        assert_eq!(reported, ["Roof pitch"]);
    }

    #[test]
    fn the_consultant_saying_it_on_site_is_not_a_customer_report() {
        let pitch = "faf31360-166e-49e0-b2e1-0448c2138fc5";
        let mut v = visit(
            json!({ pitch: {"status":"filled","value":"35°","evidence":said()} }),
            json!({}),
        );
        assert_eq!(v.unchecked_reports().count(), 1);
        v.segments[0].speaker = "Franziska Lehmann, consultant from Spreewald Energie".into();
        assert_eq!(v.unchecked_reports().count(), 0);
        assert!(!technical_title("Meter change needed?"));
        assert!(!technical_title("Meter cabinet replacement"));
    }

    #[test]
    fn a_confirmation_clears_the_label_and_keeps_the_value() {
        let pitch = "faf31360-166e-49e0-b2e1-0448c2138fc5";
        let original = json!({"status":"filled","value":"35°","evidence":said()});
        let before = visit(json!({ pitch: original }), json!({}));
        let item = &before.items[0];
        assert!(before.customer_reported(item));
        assert_eq!(unchanged_entry(item), "35°");
        let patch = crate::api::answer(item, &unchanged_entry(item))
            .unwrap()
            .unwrap();
        assert_eq!(patch["value"], "35°");
        let after = visit(
            json!({ pitch: patch }),
            json!({ pitch: {"updatedAt":"2026-12-12T10:00:00Z","original": original} }),
        );
        let item = &after.items[0];
        assert!(!after.customer_reported(item));
        assert!(checked(item));
        assert_eq!(item.values, ["35°"]);
    }

    #[test]
    fn fixture_visits_flag_spoken_measurements_only() {
        for index in 0..Visit::choices().len() {
            let visit = Visit::load(index);
            for (_, item) in visit.unchecked_reports() {
                assert!(is_technical(item), "{}", item.title);
                assert!(
                    !item
                        .evidence
                        .iter()
                        .any(|e| matches!(e, Evidence::Photo { .. })),
                    "{}",
                    item.title
                );
            }
        }
        let first = Visit::load(0);
        assert!(first.unchecked_reports().count() > 0);
    }
}
