//! Match installer vocabulary by concept ID, never by row position. A colloquial
//! expression may point to multiple concepts. Search can offer all of them, but
//! no search match is evidence for an answer.
use serde::Deserialize;
use std::{collections::BTreeMap, sync::LazyLock};

#[derive(Deserialize)]
struct Entry {
    id: String,
    term: String,
    #[serde(default)]
    synonyms: Vec<String>,
    #[serde(default)]
    shorthand: Vec<String>,
    #[serde(default)]
    layperson: Vec<String>,
}

pub(super) fn fold(text: &str) -> String {
    text.to_lowercase()
        .replace('ä', "ae")
        .replace('ö', "oe")
        .replace('ü', "ue")
        .replace('ß', "ss")
        .split(|c: char| !c.is_alphanumeric())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}

struct Concept {
    aliases: Vec<String>,
    labels: Vec<String>,
}

static TERMS: LazyLock<BTreeMap<String, Concept>> = LazyLock::new(|| {
    let mut concepts = BTreeMap::new();
    for file in [
        include_str!("../../datasets/terminology/terminology.de.json"),
        include_str!("../../datasets/terminology/terminology.en.json"),
    ] {
        for entry in serde_json::from_str::<Vec<Entry>>(file).expect("installer terminology") {
            let concept = concepts.entry(entry.id).or_insert_with(|| Concept {
                aliases: Vec::new(),
                labels: Vec::new(),
            });
            for name in std::iter::once(entry.term)
                .chain(entry.synonyms)
                .chain(entry.shorthand)
            {
                let name = fold(&name);
                if !name.is_empty() && !concept.labels.contains(&name) {
                    concept.labels.push(name.clone());
                    concept.aliases.push(name);
                }
            }
            concept
                .aliases
                .extend(entry.layperson.iter().map(|name| fold(name)));
        }
    }
    concepts
});

pub(super) struct Query {
    pub text: String,
    alternatives: Vec<&'static str>,
}

impl Query {
    pub fn new(terms: &str) -> Self {
        let text = fold(terms);
        let mut alternatives = vec![];
        if !text.is_empty() {
            for (id, concept) in TERMS.iter() {
                if concept.aliases.contains(&text) {
                    alternatives.extend(concept.labels.iter().map(String::as_str));
                    // In the field, "meter" often means the label on the device.
                    // Keep the readings, cabinet and identifier as separate hits.
                    if id == "electricity_meter" {
                        alternatives.push("meter number");
                    }
                }
            }
        }
        Self { text, alternatives }
    }

    pub fn contains(&self, haystack: &str) -> bool {
        self.text
            .split_whitespace()
            .all(|word| haystack.contains(word))
    }

    pub fn exact(&self, label: &str) -> bool {
        label == self.text || self.alternatives.contains(&label)
    }

    pub fn related(&self, label: &str) -> bool {
        let bounded = format!(" {label} ");
        self.alternatives
            .iter()
            .any(|phrase| bounded.contains(&format!(" {phrase} ")))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn query_expands_real_installation_terms() {
        for term in [
            "Zähler",
            "Zaehler",
            "STROMZÄHLER",
            "Meter",
            "Zähler-Nr.",
            "Gerätenummer",
        ] {
            assert!(Query::new(term).exact("meter number"), "{term}");
        }
        assert!(Query::new("Zählerschrank").exact("meter cabinet"));
        assert!(Query::new("HAK").related("photo of the service connection box"));
        assert!(Query::new("ZS").exact("meter reading"));
        assert!(Query::new("ZS").exact("meter cabinet"));
        assert!(!Query::new("Zählernummer").exact("meter cabinet number"));
    }
}
