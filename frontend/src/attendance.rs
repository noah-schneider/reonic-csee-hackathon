//! Only finished appointments go into history. The date alone never implies attendance.
use super::*;
use jiff::civil::Date;
use serde::{Deserialize, Serialize};
use std::cmp::Reverse;
use std::collections::BTreeMap;

#[derive(Clone, Copy, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
#[serde(rename_all = "UPPERCASE")]
pub(super) enum Attendance {
    #[default]
    Planned,
    Attended,
    Missed,
    Cancelled,
}

impl Attendance {
    pub fn inactive(self) -> bool {
        matches!(self, Self::Missed | Self::Cancelled)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub(super) enum Group {
    Upcoming(Date),
    Undated,
    Past(Reverse<Date>),
    History(Reverse<Option<Date>>),
    Inactive(Reverse<Option<Date>>),
}

impl Group {
    fn new(status: Attendance, date: Option<Date>, today: Option<Date>) -> Self {
        match status {
            Attendance::Attended => Self::History(Reverse(date)),
            Attendance::Missed | Attendance::Cancelled => Self::Inactive(Reverse(date)),
            Attendance::Planned => match date {
                Some(day) if Some(day) < today => Self::Past(Reverse(day)),
                Some(day) => Self::Upcoming(day),
                None => Self::Undated,
            },
        }
    }

    pub fn title(self) -> String {
        let (prefix, date) = match self {
            Self::Upcoming(d) => ("Upcoming", Some(d)),
            Self::Undated => return "Unscheduled".into(),
            Self::Past(Reverse(d)) => ("Past", Some(d)),
            Self::History(Reverse(d)) => ("History · attended", d),
            Self::Inactive(Reverse(d)) => ("Cancelled or missed", d),
        };
        date.map(|d| format!("{prefix} · {}", d.strftime("%a, %-d %b %Y")))
            .unwrap_or_else(|| prefix.to_owned())
    }
}

pub(super) fn time_order(v: &visit::VisitChoice) -> (bool, &str, &str, &str) {
    (
        v.appointment.start.is_empty(),
        &v.appointment.start,
        &v.client,
        &v.id,
    )
}

type Groups<'a> = BTreeMap<Group, Vec<(usize, &'a visit::VisitChoice)>>;

pub(super) fn group_visits(
    choices: &[visit::VisitChoice],
    today: Option<Date>,
    include_inactive: bool,
    matches: impl Fn(&visit::VisitChoice) -> bool,
) -> (Groups<'_>, usize) {
    let mut groups = Groups::new();
    let mut inactive = 0;
    for (index, choice) in choices
        .iter()
        .enumerate()
        .filter(|(_, choice)| matches(choice))
    {
        let status = choice.appointment.attendance;
        if status.inactive() {
            inactive += 1;
            if !include_inactive {
                continue;
            }
        }
        let date = Date::strptime("%d %b %Y", &choice.date).ok();
        groups
            .entry(Group::new(status, date, today))
            .or_default()
            .push((index, choice));
    }
    for visits in groups.values_mut() {
        visits.sort_by_key(|(_, v)| time_order(v));
    }
    (groups, inactive)
}

#[cfg(test)]
mod tests {
    use super::*;
    use Attendance::*;
    fn sample(name: &str, date: &str, start: &str, attendance: Attendance) -> visit::VisitChoice {
        visit::VisitChoice {
            id: name.into(),
            client: name.into(),
            updated_at: None,
            date: date.into(),
            scope: Scope::Both,
            appointment: schedule::Appointment {
                start: start.into(),
                attendance,
                ..Default::default()
            },
        }
    }
    #[test]
    fn schedule17_orders_future_then_unscheduled_and_past_then_explicit_history() {
        let choices = vec![
            sample("late", "15 Dec 2026", "08:00", Planned),
            sample("attended", "9 Dec 2026", "10:00", Attended),
            sample("later past", "8 Dec 2026", "16:00", Planned),
            sample("open", "8 Dec 2026", "11:00", Planned),
            sample("am", "12 Dec 2026", "09:00", Planned),
            sample("pm", "12 Dec 2026", "14:00", Planned),
            sample("no time", "12 Dec 2026", "", Planned),
            sample("missed", "11 Dec 2026", "", Missed),
            sample("cancelled", "14 Dec 2026", "", Cancelled),
            sample("plan", "Unscheduled", "", Planned),
        ];
        let today = Some(Date::new(2026, 12, 12).unwrap());
        let (groups, hidden) = group_visits(&choices, today, false, |_| true);
        assert_eq!(hidden, 2);
        let names = groups
            .values()
            .flatten()
            .map(|(_, v)| v.client.as_str())
            .collect::<Vec<_>>();
        assert_eq!(
            names,
            [
                "am",
                "pm",
                "no time",
                "late",
                "plan",
                "open",
                "later past",
                "attended"
            ]
        );
        assert_eq!(
            groups
                .keys()
                .find(|g| matches!(g, Group::Past(_)))
                .unwrap()
                .title(),
            "Past · Tue, 8 Dec 2026"
        );
        assert_eq!(
            group_visits(&choices, today, true, |_| true)
                .0
                .values()
                .flatten()
                .count(),
            choices.len()
        );
        assert_eq!(
            group_visits(&choices, today, false, |v| v.id == "missed").1,
            1
        );
    }
}
