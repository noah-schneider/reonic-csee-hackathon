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
    departed: Vec<String>,
    selected: String,
    destination: String,
    address: String,
}

#[derive(Default)]
pub(super) struct Day {
    route: Route,
    pub has_overview: bool,
    browser: bool,
    pub visible: bool,
    timeline: ScrollHandle,
    history_count: Option<usize>,
    remaining: Option<usize>,
    count: Option<gpui::Task<()>>,
    counted: Option<(String, Option<String>)>,
}

fn date_of(v: &VisitChoice) -> Option<Date> {
    Date::strptime("%d %b %Y", &v.date).ok()
}

fn stop_order(v: &VisitChoice) -> impl Ord + '_ {
    let date = date_of(v);
    (date.is_none(), date, attendance::time_order(v))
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
            has_overview: navigation::uses_day_overview(),
            browser: cfg!(target_family = "wasm"),
            route,
            ..Default::default()
        };
        day.rollover(date);
        day
    }
    fn rollover(&mut self, date: String) {
        if self.route.date != date {
            self.history_count = None;
            self.route.date = date;
            self.route.selected.clear();
            self.route.departed.clear();
            self.route.destination.clear();
            self.route.address.clear();
        }
    }
    pub fn update_date(&mut self) {
        self.rollover(talk::local_day().0);
    }

    // A request for a specific customer never falls back to another visit.
    // Browsing the workspace leaves the active stop unchanged.
    pub fn visit_to_open<'a>(
        &self,
        choices: &'a [VisitChoice],
        requested: &str,
        recent: impl FnOnce() -> String,
    ) -> Option<&'a VisitChoice> {
        if !requested.is_empty() {
            return choices.iter().find(|v| v.id == requested);
        }
        if self.has_overview {
            return None;
        }
        let recent = recent();
        choices
            .iter()
            .find(|v| v.id == self.active() && v.appointment.attendance == Attendance::Planned)
            .or_else(|| {
                choices
                    .iter()
                    .find(|v| v.id == recent && !v.appointment.attendance.inactive())
            })
            .or_else(|| {
                if self.browser {
                    // Browsing a checklist never starts the visit or changes attendance.
                    return self
                        .upcoming(choices)
                        .first()
                        .copied()
                        .or_else(|| self.earlier(choices).last().copied());
                }
                // A shared workstation has no implicit customer. Resume a known
                // visit above, otherwise let the operator choose between visits.
                let mut available = choices
                    .iter()
                    .filter(|v| !v.appointment.attendance.inactive());
                let only = available.next()?;
                available.next().is_none().then_some(only)
            })
    }

    fn persist(&self) {
        if let Ok(saved) = serde_json::to_string(&self.route) {
            talk::action("day", &saved);
        }
    }
    fn earlier<'a>(&self, choices: &'a [VisitChoice]) -> Vec<&'a VisitChoice> {
        let today = self.route.date.parse::<Date>().ok();
        let mut earlier: Vec<_> = choices
            .iter()
            .filter(|v| {
                !v.appointment.attendance.inactive()
                    && v.id != self.route.active
                    && (v.appointment.attendance == Attendance::Attended
                        || self.route.departed.contains(&v.id)
                        || v.id == self.route.previous
                        || date_of(v).is_some_and(|date| Some(date) < today))
            })
            .collect();
        earlier.sort_by_key(|v| stop_order(v));
        earlier
    }

    fn upcoming<'a>(&self, choices: &'a [VisitChoice]) -> Vec<&'a VisitChoice> {
        let today = self.route.date.parse::<Date>().ok();
        let mut visits: Vec<_> = choices
            .iter()
            .filter(|v| {
                v.appointment.attendance == Attendance::Planned
                    && !self.route.departed.contains(&v.id)
                    && v.id != self.route.active
                    && v.id != self.route.previous
                    && date_of(v).is_none_or(|date| Some(date) >= today)
            })
            .collect();
        visits.sort_by_key(|v| stop_order(v));
        visits
    }

    fn destination<'a>(&self, visits: &[&'a VisitChoice]) -> Option<&'a VisitChoice> {
        if let Some(selected) = visits.iter().find(|v| v.id == self.route.selected) {
            return Some(*selected);
        }
        let first = *visits.first()?;
        let a = &first.appointment;
        let ambiguous = date_of(first).is_none()
            || a.start.is_empty()
            || a.end.is_empty()
            || visits.iter().skip(1).any(|v| {
                v.date == first.date
                    && (v.appointment.start.is_empty()
                        || v.appointment.end.is_empty()
                        || v.appointment.start < a.end && v.appointment.end > a.start)
            });
        (!ambiguous).then_some(first)
    }

    pub fn next_id(&self, choices: &[VisitChoice]) -> String {
        self.destination(&self.upcoming(choices))
            .map_or_else(String::new, |v| v.id.clone())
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
            self.day.visible = self.day.has_overview;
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
        if !self.day.has_overview {
            return;
        }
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
        self.day.persist();
        self.day.visible = false;
        if id == self.visit.id {
            self.checklist_state = Default::default();
            self.set_pane(Pane::Checklist, cx);
        } else {
            self.load_visit(id.to_owned(), cx);
        }
    }

    pub(super) fn visit_finished(&mut self, id: &str, cx: &mut Context<Self>) {
        let r = &mut self.day.route;
        if r.selected == id {
            r.selected.clear();
        }
        if r.active == id {
            r.active.clear();
        }
        r.previous = id.to_owned();
        if !r.departed.contains(&r.previous) {
            r.departed.push(r.previous.clone());
        }
        self.day.remaining = None;
        self.day.counted = None;
        if self.talk.open {
            self.stop_talk(cx);
        }
        self.day.history_count = None;
        self.day.visible = self.day.has_overview;
        self.day.persist();
    }

    pub(super) fn visit_action(&self, cx: &mut Context<Self>) -> Option<Stateful<Div>> {
        if self.day.active() != self.visit.id
            || self.appointment_for(&self.visit.id).attendance != Attendance::Planned
        {
            return None;
        }
        let enabled = self.can_save() && self.media.mode == "idle" && !self.failed();
        Some(
            text_button("leave-visit", "Finish visit")
                .when(!enabled, |s| {
                    s.opacity(0.45).cursor_default().tab_stop(false)
                })
                .when(enabled, |s| {
                    s.on_click(cx.listener(|this, _, win, cx| {
                        win.dismiss_virtual_keyboard();
                        this.finish_visit(cx);
                    }))
                }),
        )
    }

    pub(super) fn go_home(&mut self, cx: &mut Context<Self>) {
        if self.talk.open {
            self.talk.compact = false;
            cx.notify();
            return;
        }
        if self.can_save() && self.media.mode == "idle" && !self.failed() {
            self.day.history_count = None;
            self.day.visible = self.day.has_overview;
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
        let address = v.appointment.address.clone();
        div()
            .flex()
            .flex_col()
            .py_3()
            .child(schedule::agenda_details(v, true, true))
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

    pub(super) fn day_view(&mut self, width: f32, cx: &mut Context<Self>) -> Div {
        let mut list = self.day.upcoming(&self.schedule.choices);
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
        let first = active.or_else(|| self.day.destination(&list));
        if let Some(current) = active {
            list.push(current);
            list.sort_by_key(|v| stop_order(v));
        }
        let today = self.day.date().parse::<Date>().ok();
        let date = today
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
        let column = || {
            div()
                .flex()
                .flex_col()
                .w_full()
                .max_w(px(680.))
                .px(px(if width < 600. { 20. } else { 32. }))
        };
        const ROW: f32 = 68.;
        const PEEK: f32 = ROW / 2.;
        let earlier = self.day.earlier(&self.schedule.choices);
        let has_peek = earlier.len() > 1;
        // Anchor once per opening, never on a repaint while the operator scrolls.
        if self.day.history_count != Some(earlier.len()) {
            self.day.history_count = Some(earlier.len());
            let hidden = (earlier.len() as f32 * ROW - ROW - PEEK).max(0.);
            self.day
                .timeline
                .set_offset(gpui::point(px(0.), -px(hidden)));
        }
        let mut history = column();
        for v in earlier {
            let id = v.id.clone();
            let date = date_of(v);
            let start = if v.appointment.start.is_empty() {
                "Pending"
            } else {
                &v.appointment.start
            };
            let (top, bottom) = if date == today {
                (start.to_owned(), v.appointment.end.clone())
            } else {
                (
                    date.map(|d| d.strftime("%-d %b").to_string())
                        .unwrap_or_else(|| "No date".into()),
                    start.to_owned(),
                )
            };
            history = history.child(
                div()
                    .h(px(ROW))
                    .flex_shrink_0()
                    .border_t_1()
                    .border_color(rgb(LINE))
                    .child(
                        button(
                            SharedString::from(format!("past-stop-{id}")),
                            format!("Open checklist for {}, {} {}", v.client, v.date, start),
                        )
                        .w_full()
                        .h_full()
                        .gap_3()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(
                            div()
                                .w(px(54.))
                                .flex_shrink_0()
                                .flex()
                                .flex_col()
                                .gap_1()
                                .child(label(top, 14., MUTED).font_weight(FontWeight::MEDIUM))
                                .child(label(bottom, 13., MUTED)),
                        )
                        .child(
                            div()
                                .flex_1()
                                .min_w_0()
                                .flex()
                                .flex_col()
                                .gap_1()
                                .border_l_2()
                                .border_color(rgb(LINE))
                                .pl_3()
                                .child(
                                    label(v.client.clone(), 16., MUTED)
                                        .font_weight(FontWeight::MEDIUM)
                                        .truncate(),
                                )
                                .child(
                                    label(v.appointment.header_address(), 13., MUTED).truncate(),
                                ),
                        )
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-right.svg"),
                            18.,
                            MUTED,
                        ))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            this.switch_visit(&id, cx);
                            this.set_pane(Pane::Checklist, cx);
                        })),
                    ),
            );
        }
        let top = column()
            .flex_shrink_0()
            .when(has_peek, |s| s.border_b_1().border_color(rgb(LINE)))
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
            );
        let layout = |page: Div, footer: Option<Div>| {
            div()
                .size_full()
                .flex()
                .flex_col()
                .items_center()
                .child(top)
                .child(
                    div()
                        .relative()
                        .w_full()
                        .flex_1()
                        .min_h_0()
                        .child(
                            div()
                                .id("day-page")
                                .size_full()
                                .overflow_y_scroll()
                                .track_scroll(&self.day.timeline)
                                .child(div().w_full().flex().justify_center().child(history))
                                .child(
                                    div()
                                        .w_full()
                                        .min_h(gpui::relative(1.))
                                        .flex()
                                        .justify_center()
                                        .child(page),
                                ),
                        )
                        .when(self.day.timeline.offset().y < px(0.), |s| {
                            s.child(div().absolute().top_0().w_full().h(px(12.)).bg(
                                gpui::linear_gradient(
                                    180.,
                                    gpui::linear_color_stop(rgb(WHITE), 0.),
                                    gpui::linear_color_stop(rgba(0xffffff00), 1.),
                                ),
                            ))
                        }),
                )
                .children(footer)
        };
        let mut page = column()
            .pb_2()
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
                return layout(
                    page.child(
                        heading("cached-stop", self.day.route.destination.clone(), 1, 26.).mt_5(),
                    )
                    .child(label(self.day.route.address.clone(), 16., INK).py_3())
                    .child(
                        div()
                            .flex()
                            .child(self.drive_button(self.day.route.address.clone(), cx)),
                    ),
                    None,
                );
            }
        }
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
        let talk = column().flex_shrink_0().py_3().gap_1().child(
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
        );
        if list.is_empty() {
            let title = if previous.is_some() {
                "Visits finished for today"
            } else {
                "No upcoming visits"
            };
            return layout(
                page.child(heading("day-status", title, 1, 25.).py_4()),
                Some(talk),
            );
        }
        if first.is_none() {
            page = page.child(heading("day-status", "Choose your next stop", 1, 22.).py_2());
        }
        let mut last_date = None;
        for v in list {
            let day = date_of(v);
            if last_date != Some(day) {
                if day != today || last_date.is_some() {
                    let title = day
                        .map(|d| d.strftime("%A, %-d %B %Y").to_string())
                        .unwrap_or_else(|| "Unscheduled".into());
                    page = page.child(label(title, 15., MUTED).pt_4().pb_2());
                }
                last_date = Some(day);
            }
            let row = div().border_t_1().border_color(rgb(LINE));
            if first.is_some_and(|f| f.id == v.id) {
                page = page.child(row.child(self.stop_block(v, cx)));
                continue;
            }
            let id = v.id.clone();
            page = page.child(
                row.child(
                    button(
                        gpui::SharedString::from(format!("choose-stop-{id}")),
                        format!(
                            "{} {}, {}",
                            if active.is_some() { "Open" } else { "Choose" },
                            v.client,
                            v.appointment.time_label()
                        ),
                    )
                    .w_full()
                    .py_3()
                    .gap_2()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(schedule::agenda_details(v, false, false))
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
        layout(page, Some(talk))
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
    fn browser_opens_next_or_latest_past_visit_without_a_picker() {
        let mut day = Day {
            browser: true,
            ..Default::default()
        };
        day.rollover("2026-12-05".into());
        let mut choices = [
            stop("late", "15:00", "16:00"),
            stop("early", "09:00", "10:00"),
            stop("cancelled", "08:00", "09:00"),
        ];
        choices[2].appointment.attendance = Attendance::Cancelled;
        assert_eq!(
            day.visit_to_open(&choices, "", String::new).unwrap().id,
            "early"
        );
        assert_eq!(
            day.visit_to_open(&choices, "", || "late".into())
                .unwrap()
                .id,
            "late"
        );
        assert!(
            day.visit_to_open(&choices, "missing", String::new)
                .is_none()
        );
        day.rollover("2026-12-06".into());
        assert_eq!(
            day.visit_to_open(&choices, "", || "deleted".into())
                .unwrap()
                .id,
            "late"
        );
        assert!(day.active().is_empty());
    }

    #[test]
    fn desktop07_resumes_active_then_recent_and_only_defaults_to_an_unambiguous_visit() {
        let mut day = Day::default();
        day.rollover("2026-12-05".into());
        let mut choices = [
            stop("late", "15:00", "16:00"),
            stop("early", "09:00", "10:00"),
            stop("current", "12:00", "13:00"),
        ];
        let open = |day: &Day, recent: &str| {
            day.visit_to_open(&choices, "", || recent.into())
                .unwrap()
                .id
                .as_str()
        };
        assert!(
            day.visit_to_open(&choices, "", || "deleted".into())
                .is_none()
        );
        assert!(day.visit_to_open(&choices, "", String::new).is_none());
        assert_eq!(
            day.visit_to_open(&choices[..1], "", String::new)
                .unwrap()
                .id,
            "late"
        );
        assert_eq!(open(&day, "late"), "late");
        assert!(day.active().is_empty());
        day.route.active = "current".into();
        assert_eq!(open(&day, "late"), "current");
        choices[2].appointment.attendance = Attendance::Cancelled;
        choices[0].appointment.attendance = Attendance::Missed;
        choices[1].appointment.attendance = Attendance::Attended;
        assert_eq!(
            day.visit_to_open(&choices, "", || "late".into())
                .unwrap()
                .id,
            "early"
        );
        assert!(day.visit_to_open(&choices[2..], "", String::new).is_none());
    }

    #[test]
    fn mobile_keeps_the_day_and_links_only_open_the_requested_customer_on_either_layout() {
        let choices = [
            stop("first", "09:00", "10:00"),
            stop("linked", "11:00", "12:00"),
        ];
        for has_overview in [true, false] {
            let day = Day {
                has_overview,
                ..Day::default()
            };
            let no_lookup = || panic!("unexpected lookup of a different customer");
            if has_overview {
                assert!(day.visit_to_open(&choices, "", no_lookup).is_none());
            }
            assert!(day.visit_to_open(&choices, "missing", no_lookup).is_none());
            assert_eq!(
                day.visit_to_open(&choices, "linked", no_lookup).unwrap().id,
                "linked"
            );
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
    fn choosing_a_destination_does_not_reorder_the_calendar() {
        let mut day = Day::default();
        day.rollover("2026-12-05".into());
        let mut choices = [
            stop("tomorrow", "07:00", "08:00"),
            stop("afternoon", "15:00", "16:00"),
            stop("untimed", "", ""),
            stop("morning", "09:00", "10:00"),
            stop("undated", "", ""),
        ];
        choices[0].date = "6 Dec 2026".into();
        choices[4].date.clear();
        day.route.selected = "afternoon".into();
        assert_eq!(day.next_id(&choices), "afternoon");
        assert_eq!(
            day.upcoming(&choices)
                .iter()
                .map(|v| v.id.as_str())
                .collect::<Vec<_>>(),
            ["morning", "afternoon", "untimed", "tomorrow", "undated"]
        );
    }

    #[test]
    fn earlier_visits_are_ordered_and_never_duplicate_upcoming_or_active_stops() {
        let mut day = Day::default();
        day.rollover("2026-12-05".into());
        let mut choices = [
            stop("last", "10:00", "11:00"),
            stop("active", "11:00", "12:00"),
            stop("first", "08:00", "09:00"),
            stop("due", "13:00", "14:00"),
            stop("yesterday", "15:00", "16:00"),
            stop("cancelled", "07:00", "08:00"),
        ];
        day.route.previous = "last".into();
        day.route.active = "active".into();
        choices[2].appointment.attendance = Attendance::Attended;
        choices[4].date = "4 Dec 2026".into();
        choices[5].appointment.attendance = Attendance::Cancelled;
        assert_eq!(
            day.earlier(&choices)
                .iter()
                .map(|v| v.id.as_str())
                .collect::<Vec<_>>(),
            ["yesterday", "first", "last"]
        );
        assert_eq!(day.next_id(&choices), "due");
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
    fn departed_visits_stay_out_of_the_day_and_overdue_stops_remain() {
        let mut day = Day::default();
        day.rollover("2026-12-05".into());
        let choices = [
            stop("later", "16:00", "17:00"),
            stop("past", "08:00", "09:00"),
            stop("due", "09:00", "10:00"),
        ];
        assert_eq!(day.next_id(&choices), "past");
        day.route.departed.push("past".into());
        assert_eq!(day.next_id(&choices), "due");
        day.route.active = "due".into();
        assert_eq!(day.next_id(&choices), "later");
        day.rollover("2026-12-06".into());
        assert_eq!(day.next_id(&choices), "");
        assert_eq!(day.route.active, "due");
    }
}
