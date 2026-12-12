//! Explicit, device-local persistence for a single visit's editable customer message.
use crate::visit::Visit;
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Default, PartialEq, Deserialize, Serialize)]
pub struct Selection {
    pub selected: Vec<String>,
    pub english: bool,
    pub visit_time: bool,
}

/// Store the exact wording as well as IDs. A question can change from
/// requesting a document to offering it for signature without changing ID.
#[derive(Clone, Debug, Default, PartialEq, Deserialize, Serialize)]
pub struct Basis {
    pub run: Option<String>,
    pub questions: Vec<(String, String)>,
    pub site_checks: Vec<(String, String)>,
}

impl Basis {
    pub fn from_visit(visit: &Visit) -> Self {
        Self {
            run: visit.analysis_id.clone(),
            questions: visit
                .questions
                .iter()
                .map(|q| (q.id.clone(), q.label.clone()))
                .collect(),
            site_checks: visit
                .site_checks
                .iter()
                .filter_map(|(i, label)| Some((visit.items.get(*i)?.id.clone(), label.clone())))
                .collect(),
        }
    }

    pub fn changed(&self, visit: &Visit, selection: &Selection) -> bool {
        self.run != visit.analysis_id
            || !self.removed(visit, selection).is_empty()
            || (selection.visit_time && self.site_checks != Self::from_visit(visit).site_checks)
    }

    pub fn removed(&self, visit: &Visit, selection: &Selection) -> Vec<String> {
        self.questions
            .iter()
            .filter_map(|(id, label)| {
                (selection.selected.contains(id)
                    && !visit
                        .questions
                        .iter()
                        .any(|q| q.id == *id && q.label == *label))
                .then(|| label.clone())
            })
            .collect()
    }
}

#[derive(Clone, Debug, PartialEq, Deserialize, Serialize)]
pub struct Saved {
    pub visit: String,
    pub message: String,
    pub selection: Selection,
    pub basis: Basis,
}

#[cfg(target_family = "wasm")]
fn access(visit: &str, action: &str, value: &str) -> String {
    use wasm_bindgen::prelude::*;
    #[wasm_bindgen(module = "/web/api.js")]
    extern "C" {
        #[wasm_bindgen(js_name = visitDraft)]
        fn visit_draft(visit: &str, action: &str, value: &str) -> String;
    }
    visit_draft(visit, action, value)
}

#[cfg(not(target_family = "wasm"))]
fn access(_: &str, _: &str, _: &str) -> String {
    String::new()
}

impl Saved {
    fn decode(visit: &str, raw: &str) -> Option<Self> {
        let saved: Self = serde_json::from_str(raw).ok()?;
        (saved.visit == visit
            && !visit.is_empty()
            && !saved.message.trim().is_empty()
            && saved.selection.selected.len() <= crate::follow_up::MAX_QUESTIONS)
            .then_some(saved)
    }

    pub fn read(visit: &str) -> Option<Self> {
        Self::decode(visit, &access(visit, "read", ""))
    }

    pub fn write(&self) -> bool {
        !self.message.trim().is_empty()
            && serde_json::to_string(self)
                .is_ok_and(|raw| access(&self.visit, "save", &raw) == "ok")
    }

    pub fn remove(visit: &str) -> bool {
        access(visit, "remove", "") == "ok"
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_a_valid_matching_visit_can_restore_a_draft() {
        let saved = Saved {
            visit: "a".into(),
            message: "Vollmacht zusenden?".into(),
            selection: Selection {
                selected: vec!["poa".into()],
                ..Default::default()
            },
            basis: Basis::default(),
        };
        let raw = serde_json::to_string(&saved).unwrap();
        assert_eq!(Saved::decode("a", &raw), Some(saved));
        assert_eq!(Saved::decode("b", &raw), None);
        assert_eq!(Saved::decode("a", "error"), None);
    }

    #[test]
    fn changed_semantics_and_new_analysis_trigger_a_review() {
        let mut visit = Visit::default();
        visit.questions.push(crate::api::FollowUpItem {
            id: "poa".into(),
            label: "Send signed copy".into(),
        });
        let basis = Basis::from_visit(&visit);
        visit.analysis_id = Some("new run".into());
        assert_ne!(basis, Basis::from_visit(&visit));
        visit.questions[0].label = "Offer for signature".into();
        assert_eq!(
            basis.removed(
                &visit,
                &Selection {
                    selected: vec!["poa".into()],
                    ..Default::default()
                }
            ),
            ["Send signed copy"]
        );
    }
}
