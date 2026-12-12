//! Device-local route. Browsing a customer is independent of starting or leaving a visit.
use super::*;
use crate::attendance::Attendance;
use jiff::civil::Date;
use serde::{Deserialize, Serialize};
use visit::VisitChoice;

#[derive(Default, Deserialize, Serialize)]
#[serde(default)]
struct Route {
    active: String,
    previous: String,
    date: String,
    skipped: Vec<String>,
    departed: Vec<String>,
    selected: String,
    destination: String,
    address: String,
}

#[derive(Default)]
pub(super) struct Day {
    route: Route,
    pub visible: bool,
    remaining: Option<usize>,
    count: Option<gpui::Task<()>>,
    counted: Option<(String, Option<String>)>,
}

fn date_of(v: &VisitChoice) -> Option<Date> {
    Date::strptime("%d %b %Y", &v.date).ok()
}

impl Day {
    pub fn restore() -> Self {
        let (date, saved) = talk::local_day();
        let mut route: Route = serde_json::from_str(&saved).unwrap_or_default();
        if saved.is_empty() && !api::PRACTICE_DAY.is_empty() {
            route.previous = option_env!("VISIT_PREVIOUS")
                .unwrap_or_default()
                .to_ascii_lowercase();
        }
        let mut day = Self {
            visible: true,
            route,
            ..Default::default()
        };
        day.rollover(date);
        day
    }
    fn rollover(&mut self, date: String) {
        if self.route.date != date {
            self.route.date = date;
            self.route.selected.clear();
            self.route.skipped.clear();
            self.route.departed.clear();
            self.route.destination.clear();
            self.route.address.clear();
        }
    }
    pub fn update_date(&mut self) {
        self.rollover(talk::local_day().0);
    }
    fn persist(&self) {
        if let Ok(saved) = serde_json::to_string(&self.route) {
            talk::action("day", &saved);
        }
    }
    fn upcoming<'a>(&self, choices: &'a [VisitChoice]) -> Vec<&'a VisitChoice> {
        let today = self.route.date.parse::<Date>().ok();
        let mut visits: Vec<_> = choices
            .iter()
            .filter(|v| {
                v.appointment.attendance == Attendance::Planned
                    && !self.route.skipped.contains(&v.id)
                    && !self.route.departed.contains(&v.id)
                    && v.id != self.route.active
                    && v.id != self.route.previous
                    && date_of(v).is_none_or(|date| Some(date) >= today)
            })
            .collect();
        visits.sort_by_key(|v| {
            (
                v.id != self.route.selected,
                date_of(v).is_none(),
                date_of(v),
                v.appointment.start.is_empty(),
                &v.appointment.start,
            )
        });
        visits
    }

    fn ambiguous(&self, visits: &[&VisitChoice]) -> bool {
        let Some(first) = visits.first() else {
            return false;
        };
        if first.id == self.route.selected {
            return false;
        }
        let a = &first.appointment;
        date_of(first).is_none()
            || a.start.is_empty()
            || a.end.is_empty()
            || visits.iter().skip(1).any(|v| {
                v.date == first.date
                    && (v.appointment.start.is_empty()
                        || v.appointment.end.is_empty()
                        || v.appointment.start < a.end && v.appointment.end > a.start)
            })
    }

    pub fn next_id(&self, choices: &[VisitChoice]) -> String {
        let list = self.upcoming(choices);
        if self.ambiguous(&list) {
            return String::new();
        }
        list.first().map_or_else(String::new, |v| v.id.clone())
    }
    pub fn date(&self) -> &str {
        &self.route.date
    }
    pub fn active(&self) -> &str {
        &self.route.active
    }
    pub fn previous(&self) -> &str {
        &self.route.previous
    }
    pub fn cached(&self) -> bool {
        !self.route.address.is_empty()
    }
}

const LINK: u32 = 0x2350c8;
fn text_button(id: &'static str, text: &'static str) -> Stateful<Div> {
    button(id, text)
        .rounded_md()
        .px_2()
        .hover(|s| s.bg(rgb(TINT)))
        .child(label(text, 15., LINK).font_weight(FontWeight::MEDIUM))
}

impl Landing {
    pub(super) fn refresh_day(&mut self, cx: &mut Context<Self>) {
        self.day.update_date();
        if self.schedule.choices.is_empty() {
            return;
        }
        let r = &mut self.day.route;
        if !r.active.is_empty()
            && !self
                .schedule
                .choices
                .iter()
                .any(|v| v.id == r.active && v.appointment.attendance == Attendance::Planned)
        {
            r.active.clear();
            self.day.visible = true;
        }
        if !r.previous.is_empty()
            && !self
                .schedule
                .choices
                .iter()
                .any(|v| v.id == r.previous && !v.appointment.attendance.inactive())
        {
            // A removed appointment must never prevent the next call from starting.
            r.previous.clear();
            self.day.remaining = None;
            self.day.counted = None;
            self.day.count = None;
        }
        let id = self.day.next_id(&self.schedule.choices);
        let next = self.schedule.choices.iter().find(|v| v.id == id);
        self.day.route.address = next
            .map(|v| v.appointment.address.clone())
            .unwrap_or_default();
        self.day.route.destination = next.map(|v| v.client.clone()).unwrap_or_default();
        self.day.persist();
        let Some(v) = self
            .schedule
            .choices
            .iter()
            .find(|v| v.id == self.day.previous())
        else {
            return;
        };
        let key = (v.id.clone(), v.updated_at.clone());
        if self.day.counted.as_ref() == Some(&key) {
            return;
        }
        self.day.counted = Some(key.clone());
        self.day.count = Some(cx.spawn(async move |this, cx| {
            let count = api::voice_count(&key.0).await.ok();
            let _ = this.update(cx, |this, cx| {
                this.day.remaining = count;
                if count.is_none() {
                    this.day.counted = None;
                }
                cx.notify();
            });
        }));
    }

    fn start_visit(&mut self, id: &str, cx: &mut Context<Self>) {
        if !self.can_save() || self.media.mode != "idle" {
            return;
        }
        let previous = self.day.route.previous.clone();
        if !previous.is_empty() && !self.day.route.departed.contains(&previous) {
            self.day.route.departed.push(previous);
        }
        self.day.route.selected.clear();
        self.day.route.active = id.to_owned();
        self.day.route.skipped.retain(|v| v != id);
        self.day.persist();
        self.day.visible = false;
        if id == self.visit.id {
            self.checklist_state = Default::default();
            self.set_pane(Pane::Checklist, cx);
        } else {
            self.load_visit(id.to_owned(), cx);
        }
    }

    pub(super) fn record_attendance(
        &mut self,
        choice: &VisitChoice,
        leave: bool,
        cx: &mut Context<Self>,
    ) {
        let r = &mut self.day.route;
        let id = &choice.id;
        let status = choice.appointment.attendance;
        if r.selected == *id {
            r.selected.clear();
        }
        if status != Attendance::Planned && r.active == *id {
            r.active.clear();
        }
        if status == Attendance::Planned {
            r.departed.retain(|v| v != id);
            r.skipped.retain(|v| v != id);
        }
        if r.previous == *id && status != Attendance::Attended {
            r.previous.clear();
        }
        if leave && status == Attendance::Attended {
            r.previous = id.clone();
            if !r.departed.contains(id) {
                r.departed.push(id.clone());
            }
            self.day.remaining = None;
            self.day.counted = None;
            if self.talk.open {
                self.stop_talk(cx);
            }
            self.day.visible = true;
        }
        self.day.persist();
    }

    pub(super) fn leave_button(&self, cx: &mut Context<Self>) -> Stateful<Div> {
        let active = self.day.route.active == self.visit.id
            && self.appointment_for(&self.visit.id).attendance == Attendance::Planned;
        let title = if active {
            "Finish visit"
        } else {
            "Back to day"
        };
        let enabled = self.can_save() && self.media.mode == "idle" && !self.failed();
        text_button("leave-visit", title)
            .when(!enabled, |s| {
                s.opacity(0.45).cursor_default().tab_stop(false)
            })
            .when(enabled, |s| {
                s.on_click(cx.listener(move |this, _, win, cx| {
                    win.dismiss_virtual_keyboard();
                    if active {
                        this.save_attendance(Attendance::Planned, Attendance::Attended, true, cx);
                    } else {
                        if this.talk.open {
                            this.stop_talk(cx);
                        }
                        this.go_home(cx);
                    }
                }))
            })
    }

    pub(super) fn go_home(&mut self, cx: &mut Context<Self>) {
        if self.talk.open {
            self.talk.compact = false;
            cx.notify();
            return;
        }
        if self.can_save() && self.media.mode == "idle" && !self.failed() {
            self.day.visible = true;
            self.refresh_day(cx);
            self.sync_visits(cx);
            cx.notify();
        }
    }

    pub(super) fn drive_button(&self, address: String, cx: &mut Context<Self>) -> Stateful<Div> {
        button("directions", "Directions")
            .flex_1()
            .gap_1()
            .min_h(px(50.))
            .justify_center()
            .rounded_lg()
            .bg(rgb(INK))
            .hover(|s| s.bg(rgb(0x34343a)))
            .child(icon(
                include_bytes!("../assets/icons/directions.svg"),
                18.,
                WHITE,
            ))
            .child(label("Directions", 15., WHITE).font_weight(FontWeight::MEDIUM))
            .on_click(cx.listener(move |_, _, _, _| talk::action("directions", &address)))
    }

    fn stop_block(&self, v: &VisitChoice, cx: &mut Context<Self>) -> Div {
        let id = v.id.clone();
        let active = id == self.day.route.active;
        let start = if active {
            "Resume visit"
        } else {
            "Start visit"
        };
        let today = date_of(v).is_some_and(|d| d.to_string() == self.day.date());
        let when = if today {
            v.appointment.time_label()
        } else {
            format!("{} · {}", v.date, v.appointment.time_label())
        };
        let address = v.appointment.address.clone();
        let skip = id.clone();
        div()
            .flex()
            .flex_col()
            .gap_2()
            .py_2()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .child(label(when, 16., LINK).font_weight(FontWeight::SEMIBOLD))
                    .when(!active, |s| {
                        s.child(text_button("skip-stop", "Skip").on_click(cx.listener(
                            move |this, _, _, cx| {
                                this.day.route.skipped.push(skip.clone());
                                this.day.route.selected.clear();
                                this.refresh_day(cx);
                                cx.notify();
                            },
                        )))
                    }),
            )
            .child(heading("next-customer", v.client.clone(), 1, 32.))
            .child(label(v.scope.label(), 16., MUTED))
            .child(
                label(
                    if address.is_empty() {
                        "Address pending".to_owned()
                    } else {
                        address.clone()
                    },
                    17.,
                    INK,
                )
                .line_height(px(23.)),
            )
            .child(
                div()
                    .flex()
                    .gap_2()
                    .mt_3()
                    .when(!address.is_empty(), |s| {
                        s.child(self.drive_button(address, cx))
                    })
                    .child(
                        button("start-visit", start)
                            .flex_1()
                            .justify_center()
                            .rounded_lg()
                            .min_h(px(50.))
                            .bg(rgb(TINT))
                            .hover(|s| s.bg(rgb(0xe4ecff)))
                            .child(label(start, 15., LINK).font_weight(FontWeight::SEMIBOLD))
                            .on_click(cx.listener(move |this, _, _, cx| this.start_visit(&id, cx))),
                    ),
            )
    }

    pub(super) fn day_view(&self, width: f32, cx: &mut Context<Self>) -> Div {
        let list = self.day.upcoming(&self.schedule.choices);
        let previous = self
            .schedule
            .choices
            .iter()
            .find(|v| v.id == self.day.previous());
        let active = self
            .schedule
            .choices
            .iter()
            .find(|v| v.id == self.day.route.active);
        let ambiguous = self.day.ambiguous(&list);
        let first = active.or_else(|| list.first().copied().filter(|_| !ambiguous));
        let done = previous.is_some()
            && active.is_none()
            && first.is_none_or(|v| date_of(v).is_none_or(|d| d.to_string() != self.day.date()));
        let date = self
            .day
            .date()
            .parse::<Date>()
            .map(|d| d.strftime("%A, %-d %B").to_string())
            .unwrap_or_default();
        let header = div()
            .flex()
            .items_center()
            .justify_between()
            .min_h(px(66.))
            .border_b_1()
            .border_color(rgb(LINE))
            .child(
                svg()
                    .data(include_bytes!("../../docs/brand/reonic-wordmark.svg"))
                    .w(px(100.))
                    .h(px(21.))
                    .text_color(rgb(INK)),
            )
            .child(
                button("day-agenda", "Search appointments")
                    .px_2()
                    .rounded_md()
                    .gap_2()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(icon(
                        include_bytes!("../assets/icons/calendar-days.svg"),
                        18.,
                        INK,
                    ))
                    .child(label("Appointments", 15., INK).font_weight(FontWeight::MEDIUM))
                    .on_click(cx.listener(|this, _, win, cx| this.open_agenda(win, cx))),
            );
        let mut page = div()
            .flex()
            .flex_col()
            .w_full()
            .max_w(px(680.))
            .px(px(if width < 600. { 20. } else { 32. }))
            .pb_8()
            .child(header)
            .child(
                div()
                    .mt_2()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap_1()
                    .child(
                        label(date, if width < 380. { 13. } else { 15. }, MUTED)
                            .flex_1()
                            .min_w_0(),
                    )
                    .child(text_button("day-new", "+ New appointment").on_click(
                        cx.listener(|this, _, win, cx| this.appointment_form(true, win, cx)),
                    )),
            )
            .when(self.connection.link_missing, |s| {
                s.child(
                    label(
                        "That visit is unavailable in this schedule. Choose another appointment.",
                        14.,
                        0x855307,
                    )
                    .py_2(),
                )
            })
            .children(self.retry_notice(cx));
        if self.connection.reconnecting {
            page =
                page.child(label("Offline · Showing the last known address", 14., 0x855307).pt_2());
            if self.schedule.choices.is_empty() {
                return page
                    .child(
                        heading("cached-stop", self.day.route.destination.clone(), 1, 26.).mt_5(),
                    )
                    .child(label(self.day.route.address.clone(), 16., INK).py_3())
                    .child(
                        div()
                            .flex()
                            .child(self.drive_button(self.day.route.address.clone(), cx)),
                    );
            }
        }
        let previous_id = self.day.previous().to_owned();
        let subtitle = if let Some(v) = active {
            format!("Review the visit with {}", v.client)
        } else {
            match previous {
                Some(v) => match self.day.remaining {
                    Some(0) => format!("{} · No voice questions left", v.client),
                    Some(1) => format!("1 question left for {}", v.client),
                    Some(n) => format!("{n} questions left for {}", v.client),
                    None => format!("Review the visit with {}", v.client),
                },
                None => "Ask about your next appointment".into(),
            }
        };
        let talk = div()
            .flex()
            .flex_col()
            .py_4()
            .gap_1()
            .child(
                button("talk-home", "Talk to the AI assistant")
                    .w_full()
                    .rounded_xl()
                    .bg(rgb(TINT))
                    .hover(|s| s.bg(rgb(0xe8efff)))
                    .p_2()
                    .gap_2()
                    .child(avatar::assistant(
                        if width < 360. { 60. } else { 76. },
                        Default::default(),
                    ))
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .flex_1()
                            .min_w_0()
                            .gap_1()
                            .child(
                                label(
                                    "Talk to AI assistant",
                                    if width < 360. { 16. } else { 18. },
                                    INK,
                                )
                                .font_weight(FontWeight::SEMIBOLD),
                            )
                            .child(label(subtitle, 14., MUTED).line_height(px(19.))),
                    )
                    .child(icon(include_bytes!("../assets/icons/mic.svg"), 22., LINK))
                    .pr_4()
                    .on_click(cx.listener(|this, _, win, cx| this.start_talk(false, win, cx))),
            )
            .when_some(previous, |s, v| {
                s.child(
                    button("last-visit", "Open previous checklist")
                        .w_full()
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .justify_between()
                        .px_1()
                        .child(label(format!("Previous visit · {}", v.client), 15., INK).flex_1())
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-right.svg"),
                            17.,
                            MUTED,
                        ))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            this.switch_visit(&previous_id, cx);
                            this.set_pane(Pane::Checklist, cx);
                        })),
                )
            });
        let mut body = div().flex().flex_col();
        if let Some(v) = first {
            body = body.child(self.stop_block(v, cx));
        } else {
            let title = if ambiguous {
                "Choose your next stop"
            } else if done {
                "Visits finished for today"
            } else {
                "No upcoming visits"
            };
            body = body.child(heading("day-status", title, 1, 25.).py_4());
        }
        if done && !ambiguous {
            page = page.child(talk).child(body);
        } else {
            page = page.child(body).child(talk);
        }
        let others: Vec<_> = list
            .iter()
            .filter(|v| first.is_none_or(|f| f.id != v.id))
            .collect();
        if !others.is_empty() {
            page = page.child(
                heading(
                    "later",
                    if ambiguous {
                        "Select a visit"
                    } else {
                        "Other appointments"
                    },
                    2,
                    17.,
                )
                .pt_3()
                .pb_2(),
            );
            for v in others.into_iter().take(6) {
                let id = v.id.clone();
                let when = if date_of(v).is_some_and(|d| d.to_string() == self.day.date()) {
                    v.appointment.time_label()
                } else {
                    format!("{} · {}", v.date, v.appointment.time_label())
                };
                page = page.child(
                    div().border_t_1().border_color(rgb(LINE)).child(
                        button(
                            gpui::SharedString::from(format!("choose-stop-{id}")),
                            format!("Choose {}", v.client),
                        )
                        .w_full()
                        .py_3()
                        .gap_2()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(
                            div()
                                .flex_1()
                                .min_w_0()
                                .flex()
                                .flex_col()
                                .gap_1()
                                .child(label(when, 14., MUTED))
                                .child(
                                    label(v.client.clone(), 16., INK)
                                        .font_weight(FontWeight::MEDIUM),
                                ),
                        )
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-right.svg"),
                            18.,
                            MUTED,
                        ))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            if !this.day.route.active.is_empty() {
                                this.switch_visit(&id, cx);
                                return;
                            }
                            this.day.route.selected = id.clone();
                            this.refresh_day(cx);
                            cx.notify();
                        })),
                    ),
                );
            }
        }
        page.when(!self.day.route.skipped.is_empty(), |s| {
            s.child(
                text_button("reset-stops", "Show skipped stops")
                    .self_start()
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.day.route.skipped.clear();
                        this.refresh_day(cx);
                        cx.notify();
                    })),
            )
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn stop(id: &str, start: &str, end: &str) -> VisitChoice {
        VisitChoice {
            id: id.into(),
            client: id.into(),
            date: "5 Dec 2026".into(),
            updated_at: None,
            scope: Scope::Only(Trade::Solar),
            appointment: schedule::Appointment {
                start: start.into(),
                end: end.into(),
                ..Default::default()
            },
        }
    }

    #[test]
    fn only_a_deliberate_choice_resolves_a_time_conflict() {
        let mut day = Day::default();
        day.rollover("2026-12-05".into());
        let mut choices = [
            stop("first", "09:00", "10:00"),
            stop("second", "09:45", "10:45"),
        ];
        assert_eq!(day.next_id(&choices), "");
        choices[1].appointment.start.clear();
        assert_eq!(day.next_id(&choices), "");
        day.route.selected = "second".into();
        assert_eq!(day.next_id(&choices), "second");
    }

    #[test]
    fn only_planned_stops_are_upcoming() {
        let mut day = Day::default();
        day.rollover("2026-12-05".into());
        let mut choices = [
            stop("first", "09:00", "10:00"),
            stop("later", "13:00", "14:00"),
        ];
        for status in [
            Attendance::Cancelled,
            Attendance::Missed,
            Attendance::Attended,
        ] {
            choices[0].appointment.attendance = status;
            assert_eq!(day.next_id(&choices), "later");
        }
    }

    #[test]
    fn restoring_skipped_visits_never_reopens_a_departed_visit() {
        let mut day = Day::default();
        day.rollover("2026-12-05".into());
        let choices = [
            stop("later", "16:00", "17:00"),
            stop("past", "08:00", "09:00"),
            stop("due", "09:00", "10:00"),
        ];
        assert_eq!(day.next_id(&choices), "past");
        day.route.departed.push("past".into());
        day.route.skipped.push("due".into());
        assert_eq!(day.next_id(&choices), "later");
        day.route.skipped.clear();
        assert_eq!(day.next_id(&choices), "due");
        day.route.active = "due".into();
        assert_eq!(day.next_id(&choices), "later");
        day.rollover("2026-12-06".into());
        assert_eq!(day.next_id(&choices), "");
        assert_eq!(day.route.active, "due");
    }
}
