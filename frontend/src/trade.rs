//! Template headings and appointment scope are separate from translated UI labels.
use super::*;
use std::{collections::HashMap, sync::LazyLock};

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Deserialize)]
pub(super) enum Trade {
    #[serde(rename = "PV")]
    Solar,
    #[serde(rename = "HEAT_PUMP")]
    HeatPump,
}

impl Trade {
    pub(super) fn mark(self, id: &'static str, size: f32, color: u32) -> Stateful<Div> {
        let (name, image): (&str, &[u8]) = match self {
            Self::Solar => (
                "Solar PV",
                include_bytes!("../assets/icons/solar-panel.svg"),
            ),
            Self::HeatPump => ("Heat pump", include_bytes!("../assets/icons/heat-pump.svg")),
        };
        div()
            .id(id)
            .role(Role::Image)
            .aria_label(name)
            .flex_shrink_0()
            .flex()
            .items_center()
            .child(icon(image, size, color))
            .tooltip(move |_, cx| cx.new(|_| ControlHint(name.into())).into())
    }

    pub(super) fn from_heading(heading: &str) -> Option<Self> {
        static HEADINGS: LazyLock<HashMap<String, Trade>> = LazyLock::new(|| {
            serde_json::from_str(include_str!(
                "../../backend/src/main/resources/checklist-trades.json"
            ))
            .expect("bundled checklist trade headings")
        });
        HEADINGS.get(&heading.trim().to_lowercase()).copied()
    }

    pub(super) fn section(section: &str) -> Option<(Self, &str)> {
        let (heading, title) = section.split_once(':').unwrap_or((section, ""));
        Self::from_heading(heading).map(|trade| (trade, title.trim()))
    }

    pub(super) fn label(self) -> &'static str {
        match self {
            Self::Solar => "Solar",
            Self::HeatPump => "Heat pump",
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(super) enum Scope {
    Only(Trade),
    Both,
    #[default]
    Unspecified,
}

impl Scope {
    pub(super) const CHOICES: [Self; 3] = [
        Self::Only(Trade::Solar),
        Self::Only(Trade::HeatPump),
        Self::Both,
    ];

    pub(super) fn code(self) -> Option<&'static str> {
        match self {
            Self::Only(Trade::Solar) => Some("pv"),
            Self::Only(Trade::HeatPump) => Some("hp"),
            Self::Both => Some("both"),
            Self::Unspecified => None,
        }
    }

    pub(super) fn from_code(code: &str) -> Self {
        match code {
            "both" => Self::Both,
            _ => Trade::from_heading(code).map_or(Self::Unspecified, Self::Only),
        }
    }

    pub(super) fn label(self) -> &'static str {
        match self {
            Self::Only(trade) => trade.label(),
            Self::Both => "Solar and heat pump",
            Self::Unspecified => "Site visit",
        }
    }

    pub(super) fn choice_label(self) -> &'static str {
        if self == Self::Both {
            "Both"
        } else {
            self.label()
        }
    }

    pub(super) fn includes(self, trade: Trade) -> bool {
        !matches!(self, Self::Only(active) if active != trade)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn appointment_choices_round_trip_through_the_api() {
        for choice in Scope::CHOICES {
            assert_eq!(Scope::from_code(choice.code().unwrap()), choice);
        }
        assert_eq!(Scope::Unspecified.code(), None);
    }

    #[test]
    fn headings_have_to_match_a_whole_trade() {
        assert_eq!(Trade::section("PV: Roof"), Some((Trade::Solar, "Roof")));
        assert_eq!(
            Trade::section(" hp :Indoor"),
            Some((Trade::HeatPump, "Indoor"))
        );
        assert_eq!(Trade::section("PV system"), Some((Trade::Solar, "")));
        assert_eq!(Trade::section("WÄRMEPUMPE"), Some((Trade::HeatPump, "")));
        assert_eq!(Trade::section("Heating including heat pump"), None);
        assert_eq!(Trade::section("Solar: Other"), None);
        assert!(Scope::from_code("custom").includes(Trade::Solar));
        assert!(!Scope::from_code("hp").includes(Trade::Solar));
    }
}
