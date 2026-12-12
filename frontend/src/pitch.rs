//! The standard template uses a text field so that installers can also
//! describe multiple roof surfaces. Only infer ° for a new, labelled input.
use crate::visit::Item;
use regex::Regex;
use std::sync::LazyLock;

impl Item {
    pub(super) fn degree_suffix(&self, raw: &str) -> Result<bool, &'static str> {
        if self.is_pitch() {
            degree_suffix(raw)
        } else {
            Ok(false)
        }
    }

    pub fn is_pitch(&self) -> bool {
        self.text_rows().is_some()
            && (self.title.eq_ignore_ascii_case("Roof pitch")
                || self.title.eq_ignore_ascii_case("Dachneigung"))
    }
}

/// A true result shows the ° suffix next to the input and includes it on save.
/// Legacy readings are only labelled as missing a unit until explicitly saved.
pub(super) fn degree_suffix(input: &str) -> Result<bool, &'static str> {
    static READING: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"(?i)^(?:(?:about|around|approx(?:imately)?\.?|ca\.?|circa|etwa|rund|ungefähr|~|≈)\s*)?([+−-]?[0-9]+(?:[.,][0-9]+)?)\s*(°|degrees?|deg|grad|%|percent|prozent)?$"
    ).unwrap()
    });
    let text = input.trim();
    if text.is_empty() {
        return Ok(false);
    }
    let Some(captures) = READING.captures(text) else {
        if text
            .chars()
            .all(|c| c.is_ascii_digit() || ".,−-+ %°".contains(c))
        {
            return Err("Enter a number in degrees or include the % sign.");
        }
        // Keep descriptive answers (e.g. separate angles for house and garage).
        return Ok(false);
    };
    let value = captures[1]
        .replace(',', ".")
        .replace('−', "-")
        .parse::<f64>()
        .map_err(|_| "Check the number.")?;
    let unit = captures.get(2).map(|s| s.as_str().to_lowercase());
    if matches!(unit.as_deref(), Some("%" | "percent" | "prozent")) {
        return if value.is_finite() && value >= 0. {
            Ok(false)
        } else {
            Err("Enter a non-negative slope in percent.")
        };
    }
    if !(0. ..=90.).contains(&value) {
        return Err("Use 0° to 90° for an angle. Include % for a slope.");
    }
    Ok(unit.is_none())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn pitch_13_distinguishes_display_of_a_legacy_number_from_an_explicit_save() {
        let v = crate::visit::Visit::load(0);
        let mut item = v.items.into_iter().find(|i| i.is_pitch()).unwrap();
        item.values = vec!["2".to_owned()];
        assert_eq!(crate::checklist::answer(&item), "2 · Unit missing");
        let save = |i: &Item, s: &str| crate::api::answer(i, s).unwrap().unwrap()["value"].clone();
        assert_eq!(save(&item, "2"), "2°");
        assert_eq!(save(&item, "2,5"), "2,5°");
        assert_eq!(save(&item, "2%"), "2%");
        assert!(crate::api::answer(&item, "91").is_err());
        assert!(crate::api::answer(&item, "").unwrap().is_none());
        item.title = "Meter number".into();
        assert_eq!(save(&item, "02"), "02");
    }
    #[test]
    fn pitch_13_labels_new_angles_and_keeps_percent_separate() {
        for raw in ["0", "2", "2,5", "2.5", "90", "about 38", "ca. 3"] {
            assert_eq!(degree_suffix(raw), Ok(true), "{raw}");
        }
        for raw in [
            "2 %",
            "150%",
            "35 degrees",
            "2,5°",
            "about 2 degrees",
            "Garage 2°, house 38°",
            "",
        ] {
            assert_eq!(degree_suffix(raw), Ok(false), "{raw}");
        }
        for raw in ["-3°", "−3", "91", "90.1 degrees", "2,3,4", "-5%"] {
            assert!(degree_suffix(raw).is_err(), "{raw}");
        }
    }
}
