//! Match guidance to the applicable field. Never dismiss a general warning merely
//! because some other field was edited, or infer a material from a template label.
use crate::visit::{Evidence, Item, Status, Visit};

impl Item {
    pub fn was_conflict(&self) -> bool {
        self.initial_status() == Status::Conflict || self.status == Status::Conflict
    }

    pub fn checked(&self) -> bool {
        self.entered_at.is_some() && self.status == Status::Filled && self.missing_required == 0
    }

    pub fn decision_name(&self) -> String {
        match self.title.as_str() {
            "Meter number" => "Check meter number".into(),
            "Existing PV system (incl. balcony solar)" => "Check existing PV".into(),
            _ if self.title.starts_with("Photo of meter ") => {
                format!("Retake {}", crate::checklist_fields::detail_title(self))
            }
            _ => format!("Check {}", crate::checklist_fields::detail_title(self)),
        }
    }

    /// The proposed number is a shortcut only if the extraction explicitly
    /// attributes it to a photo. Other proposals still need a manual decision.
    pub fn photographed_number(&self) -> Option<&str> {
        if self.title != "Meter number"
            || self.status != Status::Conflict
            || !self
                .evidence
                .iter()
                .any(|e| matches!(e, Evidence::Photo { .. }))
            || !self
                .note
                .as_ref()
                .is_some_and(|s| s.to_lowercase().contains("value comes from the photo"))
        {
            return None;
        }
        self.values
            .first()
            .map(String::as_str)
            .filter(|s| !s.trim().is_empty())
    }

    fn matches_issue(&self, issue: &str) -> bool {
        if !matches!(self.initial_status(), Status::NeedsHuman | Status::Conflict)
            && !crate::review::needs_review(self)
        {
            return false;
        }
        let title = self.title.to_lowercase();
        if title.is_empty() {
            return false;
        }
        if issue.contains(&title) {
            return true;
        }
        match title.as_str() {
            "existing pv system (incl. balcony solar)" => {
                issue.contains("existing pv") || issue.contains("balcony pv")
            }
            "meter number" => issue.contains("zählernummer") || issue.contains("meter id "),
            s if s.starts_with("photo of meter ") => {
                (issue.contains("meter reading")
                    && !issue.contains("2.8.0")
                    && !issue.contains("1.8.0"))
                    || ["1.8.0", "2.8.0"]
                        .iter()
                        .any(|code| s.contains(code) && issue.contains(code))
            }
            _ => false,
        }
    }

    pub fn retake_needed(&self) -> bool {
        self.status == Status::NeedsHuman
            && self.note.as_ref().is_some_and(|note| {
                let text = note.to_lowercase();
                [
                    "unusable",
                    "unreadable",
                    "cannot be read",
                    "underexposed",
                    "new photo",
                    "retake",
                    "too dark",
                ]
                .iter()
                .any(|phrase| text.contains(phrase))
            })
    }

    pub fn meter_capture(&self) -> bool {
        self.title == "Meter number"
            && self.status == Status::NeedsHuman
            && self.photographed_number().is_none()
    }
}

impl Visit {
    /// Detect reuse by storage key or identical file contents. A similar-looking
    /// image is not the same view and must not trigger this confirmation.
    pub fn assigned_elsewhere(&self, photo: &crate::visit::Photo, target: &str) -> Option<String> {
        self.items.iter().find_map(|item| {
            item.slots.iter().find_map(|slot| {
                if slot.id == target {
                    return None;
                }
                item.slot_files(slot)
                    .iter()
                    .any(|key| {
                        *key == photo.key
                            || photo.sha256.as_ref().is_some_and(|sha| {
                                self.photos
                                    .iter()
                                    .any(|p| p.key == *key && p.sha256.as_ref() == Some(sha))
                            })
                    })
                    .then(|| item.capture_title.unwrap_or(&slot.title).to_owned())
            })
        })
    }

    /// Flags are free text, not stable IDs. Ambiguous/general hazards stay visible.
    pub fn flag_targets(&self, text: &str) -> Vec<usize> {
        let lower = text.to_lowercase();
        if [
            "asbest",
            "hazard",
            "danger",
            "unsafe",
            "fire risk",
            "shock",
            "safety",
        ]
        .iter()
        .any(|s| lower.contains(s))
        {
            return vec![];
        }
        self.items
            .iter()
            .enumerate()
            .filter_map(|(i, item)| item.matches_issue(&lower).then_some(i))
            .collect()
    }

    pub fn decisions(&self) -> Vec<usize> {
        self.items
            .iter()
            .enumerate()
            .filter_map(|(i, item)| (item.status == Status::Conflict).then_some(i))
            .collect()
    }

    pub fn priority_checks(&self) -> Vec<usize> {
        let mut checks = vec![];
        for flag in &self.notes {
            if !flag.level.eq_ignore_ascii_case("high") {
                continue;
            }
            for index in self.flag_targets(&flag.text) {
                if self.items[index].status == Status::NeedsHuman && !checks.contains(&index) {
                    checks.push(index);
                }
            }
        }
        checks
    }

    pub fn handoff(&self, index: usize) -> Option<&'static str> {
        let item = &self.items[index];
        if !item.checked() {
            return None;
        }
        for flag in &self.notes {
            if !self.flag_targets(&flag.text).contains(&index) {
                continue;
            }
            let issue = flag.text.to_lowercase();
            if !issue.contains("registration") && !issue.contains("anmeldung") {
                continue;
            }
            return Some(match item.title.as_str() {
                "Meter number" if issue.contains("portal") => {
                    "Office · Reconcile the portal number before registration"
                }
                "Existing PV system (incl. balcony solar)" => {
                    "Office · Check the PV declaration before registration"
                }
                _ => "Office · Review the registration note",
            });
        }
        None
    }

    pub fn capture_titles(&mut self) {
        for item in &mut self.items {
            if item.title != "Photo of a roof tile" {
                continue;
            }
            let text = self
                .notes
                .iter()
                .map(|n| n.text.as_str())
                .chain(item.note.as_deref())
                .map(str::to_lowercase)
                .find(|t| {
                    ["standing-seam", "standing seam", "stehfalz"]
                        .iter()
                        .any(|w| t.contains(w))
                        && ["detail", "close-up", "close up", "nahaufnahme"]
                            .iter()
                            .any(|w| t.contains(w))
                        && !t.contains("not a standing")
                        && !t.contains("no standing")
                });
            if let Some(text) = text {
                item.capture_title = Some(if text.contains("garage") {
                    "Garage roof · Metal seam close-up"
                } else {
                    "Roof · Metal seam close-up"
                });
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn sample(status: &str, locks: serde_json::Value, warning: &str) -> Visit {
        let mut v = Visit::default();
        v.apply_checklist(serde_json::from_value(json!({
            "checklist":{"blocks":[{"name":"Solar","segments":[{"name":"PV system","items":[
                {"type":"Image","id":"roof","title":"Photo of a roof tile"},
                {"type":"Freetext","id":"cab","title":"Meter cabinet number"},
                {"type":"Freetext","id":"m","title":"Meter number"},
                {"type":"Image","id":"r","title":"Photo of meter 1.8.0"}
            ]}]}]},
            "items":{"m":{"status":status,"value":"X1234","evidence":[{"type":"photo","file":"a.jpg"}],
                "note":"The value comes from the photo."}, "r":{"status":"needs_human"}},
            "lockedOverrides":locks, "flags":[{"level":"high","text":warning}]
        })).unwrap());
        v
    }

    #[test]
    fn only_a_confirmed_decision_becomes_a_handoff() {
        let warning = "Reconcile the meter number with the portal before registration.";
        let before = sample("conflict", json!({}), warning);
        assert_eq!(before.decisions(), vec![2]);
        assert_eq!(before.items[2].photographed_number(), Some("X1234"));
        assert_eq!(before.handoff(2), None);
        let after = sample(
            "filled",
            json!({"m":{"updatedAt":"2026-01-05","original":{"status":"conflict"}}}),
            warning,
        );
        assert!(after.decisions().is_empty());
        assert!(after.handoff(2).unwrap().contains("portal"));
        assert!(
            after
                .flag_targets("Asbestos hazard near meter number")
                .is_empty()
        );
        assert!(
            after
                .flag_targets("Meter cabinet number missing")
                .is_empty()
        );
        assert_eq!(
            after.flag_targets("Meter number and meter reading unreadable"),
            vec![2, 3]
        );
    }

    #[test]
    fn unreadable_photos_are_site_checks_not_conflicting_statements() {
        let visit = sample(
            "needs_human",
            json!({}),
            "Meter number and meter reading unreadable",
        );
        assert_eq!(visit.priority_checks(), vec![2, 3]);
        assert!(visit.decisions().is_empty());
    }

    #[test]
    fn use_roof_specific_evidence_only() {
        let v = sample(
            "missing",
            json!({}),
            "Garage roof requires a standing-seam profile close-up.",
        );
        assert_eq!(
            v.items[0].capture_title,
            Some("Garage roof · Metal seam close-up")
        );
        let v = sample("missing", json!({}), "Garage roof tile close-up needed.");
        assert_eq!(v.items[0].capture_title, None);
    }
}
