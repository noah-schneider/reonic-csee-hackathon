use std::collections::BTreeMap;

use crate::field_input::{FieldInput, Submit};
use gpui::{
    Context, Div, Entity, Focusable, FontWeight, Pixels, Role, Window, div, prelude::*, px, rgb,
};
use serde::{Deserialize, Serialize};

use crate::{BLUE, INK, LINE, Landing, MUTED, TINT, WHITE, button, icon, label};

#[derive(Clone, Debug, Default, PartialEq, Deserialize, Serialize)]
pub struct Appointment {
    pub start: String,
    pub end: String,
    pub address: String,
}

impl Appointment {
    pub fn time_label(&self) -> String {
        if self.start.is_empty() || self.end.is_empty() {
            "Time pending".into()
        } else {
            format!("{}–{}", self.start, self.end)
        }
    }

    pub fn header_address(&self) -> String {
        if self.address.trim().is_empty() {
            return "Address pending".into();
        }
        self.address
            .split(',')
            .map(|part| {
                let mut words = part.split_whitespace().peekable();
                let mut display = Vec::new();
                while let Some(word) = words.next() {
                    let digits = word
                        .strip_prefix("DE-")
                        .or_else(|| word.strip_prefix("D-"))
                        .unwrap_or(word);
                    let postal_code =
                        digits.len() == 5 && digits.bytes().all(|b| b.is_ascii_digit());
                    if !postal_code
                        || !words
                            .peek()
                            .is_some_and(|town| town.starts_with(char::is_alphabetic))
                    {
                        display.push(word);
                    }
                }
                display.join(" ")
            })
            .collect::<Vec<_>>()
            .join(", ")
    }

    pub fn from_fields(start: &str, end: &str, address: &str) -> Result<Self, &'static str> {
        fn time(value: &str) -> Option<String> {
            let (h, m) = value.trim().split_once(':')?;
            if h.len() > 2
                || m.len() != 2
                || !h.bytes().chain(m.bytes()).all(|b| b.is_ascii_digit())
            {
                return None;
            }
            let (h, m) = (h.parse::<u8>().ok()?, m.parse::<u8>().ok()?);
            (h < 24 && m < 60).then(|| format!("{h:02}:{m:02}"))
        }
        let (start, end) = if start.trim().is_empty() && end.trim().is_empty() {
            (String::new(), String::new())
        } else {
            let start = time(start).ok_or("Enter a start time in HH:MM format.")?;
            let end = time(end).ok_or("Enter an end time in HH:MM format.")?;
            if end <= start {
                return Err("End time must be after start time.");
            }
            (start, end)
        };
        Ok(Self {
            start,
            end,
            address: address.trim().to_owned(),
        })
    }
}

#[derive(Clone)]
pub struct NewVisit {
    pub client: String,
    pub date: String,
    pub scope: &'static str,
    pub appointment: Appointment,
}

struct NewFields {
    client: Entity<FieldInput>,
    date: Entity<FieldInput>,
    scope: &'static str,
}

fn visit_date(input: &str) -> Option<jiff::civil::Date> {
    let value = input.trim();
    value
        .parse()
        .ok()
        .or_else(|| jiff::civil::Date::strptime("%d.%m.%Y", value).ok())
}

fn matches_customer(choice: &crate::visit::VisitChoice, query: &str) -> bool {
    let date = jiff::civil::Date::strptime("%d %b %Y", &choice.date)
        .ok()
        .map(|d| {
            d.strftime("%Y-%m-%d %d.%m.%Y %-d.%-m.%Y %d/%m/%Y %A %B")
                .to_string()
        })
        .unwrap_or_default();
    let text = format!(
        "{} {} {} {}",
        choice.client, choice.appointment.address, choice.date, date
    )
    .to_lowercase();
    query
        .split_whitespace()
        .all(|word| text.contains(&word.to_lowercase()))
}

pub struct AppointmentEditor {
    new: Option<NewFields>,
    start: Entity<FieldInput>,
    end: Entity<FieldInput>,
    address: Entity<FieldInput>,
    error: Option<&'static str>,
}

impl AppointmentEditor {
    pub(super) fn untouched(&self, cx: &gpui::App) -> bool {
        self.new.as_ref().is_some_and(|new| {
            new.scope == "both"
                && [
                    &new.client,
                    &new.date,
                    &self.start,
                    &self.end,
                    &self.address,
                ]
                .iter()
                .all(|input| input.read(cx).text().is_empty())
        })
    }
}

impl Landing {
    pub(crate) fn appointment_for(&self, id: &str) -> Appointment {
        self.visit_choices
            .iter()
            .find(|visit| visit.id == id)
            .map(|visit| &visit.appointment)
            .cloned()
            .unwrap_or_default()
    }

    pub(crate) fn close_calendar(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        window.dismiss_virtual_keyboard();
        window.focus(&self.agenda_trigger, cx);
        self.switcher_open = false;
        self.appointment_editor = None;
        cx.notify();
    }

    pub(crate) fn calendar_popover(
        &self,
        width: f32,
        height: f32,
        safe_top: Pixels,
        cx: &mut Context<Self>,
    ) -> Div {
        let phone = width < 600.;
        let margin = if phone {
            8.
        } else {
            ((width - 1440.) / 2.).max(20.)
        };
        let compact = height < 625. && self.appointment_editor.is_some();
        let top = if compact {
            8.
        } else if phone {
            66.
        } else {
            74.
        };
        let menu_width = (width - 2. * margin).min(392.);
        let panel = div()
            .id("calendar-panel")
            .when(self.appointment_editor.is_none(), |s| {
                s.on_back_gesture(cx.listener(Self::edge_back))
            })
            .track_focus(&self.modal_focus)
            .role(Role::Dialog)
            .aria_label("Visit calendar")
            .occlude()
            .absolute()
            .top(safe_top + px(top))
            .right(px(margin))
            .w(px(menu_width))
            .max_h(px((height - top - 12.).max(100.)))
            .overflow_y_scroll()
            .bg(rgb(WHITE))
            .border_1()
            .border_color(rgb(LINE))
            .rounded_xl()
            .shadow_lg()
            .child(if let Some(editor) = &self.appointment_editor {
                self.render_appointment_editor(editor, compact, cx)
            } else {
                self.agenda(cx)
            });
        div()
            .absolute()
            .inset_0()
            .child(
                div()
                    .id("close-calendar")
                    .when(self.appointment_editor.is_none(), |s| {
                        s.on_back_gesture(cx.listener(Self::edge_back))
                    })
                    .absolute()
                    .inset_0()
                    .occlude()
                    .on_click(cx.listener(|this, _, win, cx| this.close_calendar(win, cx))),
            )
            .child(panel)
    }

    pub(super) fn edit_appointment(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.appointment_form(false, window, cx);
    }

    pub(super) fn open_agenda(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.sync_visits(cx);
        let input = cx
            .new(|cx| FieldInput::new("Search visits", "Name, date or address", String::new(), cx));
        cx.observe(&input, |_, _, cx| cx.notify()).detach();
        if window.viewport_size().width >= px(768.) {
            window.focus(&input.focus_handle(cx), cx);
        } else {
            window.focus(&self.modal_focus, cx);
        }
        self.agenda_search = Some(input);
        self.switcher_open = true;
        self.appointment_editor = None;
        cx.notify();
    }

    pub(super) fn appointment_form(
        &mut self,
        create: bool,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let appointment = if create {
            Appointment::default()
        } else {
            self.appointment_for(&self.visit.id)
        };
        let new = create.then(|| NewFields {
            client: cx.new(|cx| FieldInput::new("Customer name", "Full name", String::new(), cx)),
            date: cx.new(|cx| FieldInput::new("Appointment date", "DD.MM.YYYY", String::new(), cx)),
            scope: "both",
        });
        let start = cx.new(|cx| FieldInput::new("Start time", "HH:MM", appointment.start, cx));
        let end = cx.new(|cx| FieldInput::new("End time", "HH:MM", appointment.end, cx));
        let address = cx.new(|cx| {
            FieldInput::new(
                "Home address",
                "Street and house number",
                appointment.address,
                cx,
            )
        });
        cx.subscribe_in(&start, window, |this, _, _: &Submit, window, cx| {
            if let Some(editor) = &this.appointment_editor {
                window.focus(&editor.end.focus_handle(cx), cx);
            }
        })
        .detach();
        cx.subscribe_in(&end, window, |this, _, _: &Submit, window, cx| {
            if let Some(editor) = &this.appointment_editor {
                window.focus(&editor.address.focus_handle(cx), cx);
            }
        })
        .detach();
        cx.subscribe_in(&address, window, |this, _, _: &Submit, window, cx| {
            this.save_appointment(window, cx)
        })
        .detach();
        self.switcher_open = !self.connection.empty;
        if let Some(fields) = &new {
            if self.switcher_open {
                window.focus(&fields.client.focus_handle(cx), cx);
            }
            cx.subscribe_in(&fields.client, window, |this, _, _: &Submit, win, cx| {
                if let Some(new) = this
                    .appointment_editor
                    .as_ref()
                    .and_then(|e| e.new.as_ref())
                {
                    win.focus(&new.date.focus_handle(cx), cx);
                }
            })
            .detach();
            cx.subscribe_in(&fields.date, window, |this, _, _: &Submit, win, cx| {
                if let Some(editor) = &this.appointment_editor {
                    win.focus(&editor.start.focus_handle(cx), cx);
                }
            })
            .detach();
        } else {
            window.focus(&start.focus_handle(cx), cx);
        }
        self.appointment_editor = Some(AppointmentEditor {
            new,
            start,
            end,
            address,
            error: None,
        });
        cx.notify();
    }

    fn save_appointment(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let Some(editor) = &mut self.appointment_editor else {
            return;
        };
        let result = Appointment::from_fields(
            editor.start.read(cx).text(),
            editor.end.read(cx).text(),
            editor.address.read(cx).text(),
        );
        match result {
            Ok(appointment) if appointment.address.chars().count() > 512 => {
                editor.error = Some("Enter a shorter address.");
                cx.notify();
            }
            Ok(appointment) => {
                if let Some(new) = &editor.new {
                    let client = new.client.read(cx).text().trim().to_owned();
                    let date = visit_date(new.date.read(cx).text());
                    if client.is_empty() || client.chars().count() > 255 {
                        editor.error = Some("Enter a customer name (up to 255 characters).");
                        cx.notify();
                        return;
                    }
                    let Some(date) = date else {
                        editor.error = Some("Enter a valid date, e.g. 24.12.2026.");
                        cx.notify();
                        return;
                    };
                    let values = NewVisit {
                        client,
                        date: date.to_string(),
                        scope: new.scope,
                        appointment,
                    };
                    self.create_visit(values, cx);
                    if self.switcher_open {
                        self.close_calendar(window, cx);
                    } else {
                        window.dismiss_virtual_keyboard();
                        window.focus(&self.root_focus, cx);
                    }
                } else if self.can_save() {
                    self.save_schedule(appointment, cx);
                    self.close_calendar(window, cx);
                }
            }
            Err(error) => {
                editor.error = Some(error);
                cx.notify();
            }
        }
    }

    pub(super) fn render_appointment_editor(
        &self,
        editor: &AppointmentEditor,
        compact: bool,
        cx: &mut Context<Self>,
    ) -> Div {
        let first = self.connection.empty;
        let field = |name, control: Entity<FieldInput>| {
            div()
                .flex()
                .flex_1()
                .min_w_0()
                .flex_col()
                .gap_1()
                .child(label(name, 13., MUTED))
                .child(control)
        };
        div()
            .px_4()
            .flex()
            .flex_col()
            .when(compact, |s| s.py_2().gap_1())
            .when(!compact, |s| s.py_4().gap_3())
            .when_some(editor.new.as_ref(), |s, new| {
                s.when(first, |s| {
                    s.child(
                        div()
                            .flex()
                            .flex_col()
                            .gap_1()
                            .pb_2()
                            .child(
                                label("Schedule your first visit", 25., INK)
                                    .font_weight(FontWeight::SEMIBOLD)
                                    .line_height(px(32.)),
                            )
                            .child(
                                label(
                                    "Save the appointment to open the installation checklist.",
                                    15.,
                                    MUTED,
                                )
                                .line_height(px(21.)),
                            ),
                    )
                })
                .when(!first, |s| {
                    s.child(label("New appointment", 18., INK).font_weight(FontWeight::SEMIBOLD))
                })
                .child(field("Customer", new.client.clone()))
                .child(
                    div()
                        .flex()
                        .gap_1()
                        .when(first, |s| {
                            s.bg(rgb(crate::PAPER))
                                .rounded_lg()
                                .p_1()
                                .border_1()
                                .border_color(rgb(LINE))
                        })
                        .children(
                            [("pv", "Solar"), ("hp", "Heat pump"), ("both", "Both")]
                                .into_iter()
                                .enumerate()
                                .map(|(i, (key, name))| {
                                    let selected = new.scope == key;
                                    button(("scope", i), name)
                                        .flex_1()
                                        .justify_center()
                                        .rounded_md()
                                        .aria_selected(selected)
                                        .when(selected, |s| s.bg(rgb(TINT)))
                                        .hover(|s| s.bg(rgb(TINT)))
                                        .child(label(name, 14., if selected { BLUE } else { INK }))
                                        .on_click(cx.listener(move |this, _, _, cx| {
                                            if let Some(n) = this
                                                .appointment_editor
                                                .as_mut()
                                                .and_then(|e| e.new.as_mut())
                                            {
                                                n.scope = key;
                                                cx.notify();
                                            }
                                        }))
                                }),
                        ),
                )
                .child(field("Date", new.date.clone()))
            })
            .when(editor.new.is_none(), |s| {
                s.child(
                    label(self.visit.homeowner.clone(), 17., INK).font_weight(FontWeight::SEMIBOLD),
                )
                .child(label(self.visit.date.clone(), 13., MUTED))
            })
            .child(
                div()
                    .w_full()
                    .flex()
                    .gap_3()
                    .child(field("Start", editor.start.clone()))
                    .child(field("End", editor.end.clone())),
            )
            .child(field("Home address", editor.address.clone()))
            .when_some(editor.error, |s, error| {
                s.child(label(error, 13., 0xa81d12))
            })
            .child(
                div()
                    .flex()
                    .justify_end()
                    .items_center()
                    .gap_2()
                    .when(!first, |s| {
                        s.child(
                            button("cancel-schedule", "Cancel")
                                .rounded_md()
                                .px_3()
                                .hover(|s| s.bg(rgb(TINT)))
                                .child(label("Cancel", 14., MUTED))
                                .on_click(cx.listener(|this, _, window, cx| {
                                    this.close_calendar(window, cx);
                                })),
                        )
                    })
                    .child(
                        button("save-schedule", "Save appointment")
                            .when(first, |s| s.flex_1().mt_2().justify_center().min_h(px(50.)))
                            .rounded_md()
                            .px_4()
                            .bg(rgb(INK))
                            .hover(|s| s.bg(rgb(0x34343a)))
                            .child(
                                label("Save appointment", 15., WHITE)
                                    .font_weight(FontWeight::MEDIUM),
                            )
                            .on_click(
                                cx.listener(|this, _, window, cx| {
                                    this.save_appointment(window, cx)
                                }),
                            ),
                    ),
            )
    }

    fn agenda(&self, cx: &mut Context<Self>) -> Div {
        let mut days = BTreeMap::new();
        let query = self
            .agenda_search
            .as_ref()
            .map(|s| s.read(cx).text())
            .unwrap_or_default();
        for (index, choice) in self.visit_choices.iter().enumerate() {
            if !matches_customer(choice, query) {
                continue;
            }
            let day = jiff::civil::Date::strptime("%d %b %Y", &choice.date).ok();
            days.entry(day)
                .or_insert_with(Vec::new)
                .push((index, choice));
        }
        let mut list =
            div()
                .p_3()
                .flex()
                .flex_col()
                .gap_1()
                .child(
                    div()
                        .flex()
                        .items_center()
                        .justify_between()
                        .px_1()
                        .child(label("Visits", 18., INK).font_weight(FontWeight::SEMIBOLD))
                        .child(
                            button("new-visit", "New appointment")
                                .rounded_md()
                                .px_2()
                                .hover(|s| s.bg(rgb(TINT)))
                                .child(label("+ New appointment", 14., 0x2350c8))
                                .on_click(cx.listener(|this, _, win, cx| {
                                    this.appointment_form(true, win, cx)
                                })),
                        ),
                )
                .children(self.agenda_search.clone())
                .when(days.is_empty(), |s| {
                    s.child(label("No visits match this search.", 14., MUTED).p_3())
                });
        for (day, mut visits) in days.into_iter().rev() {
            visits.sort_by_key(|(_, visit)| self.appointment_for(&visit.id).start);
            list = list.child(
                label(
                    day.map(|d| d.strftime("%a, %-d %b %Y").to_string())
                        .unwrap_or_else(|| "Unscheduled".into()),
                    12.,
                    MUTED,
                )
                .px_2()
                .pt_2()
                .font_weight(FontWeight::MEDIUM),
            );
            for (index, visit) in visits {
                let appointment = self.appointment_for(&visit.id);
                let selected = visit.id == self.visit.id;
                let visit_id = visit.id.clone();
                let location = if appointment.address.is_empty() {
                    visit.scope.to_owned()
                } else {
                    appointment.address
                };
                list = list.child(
                    div()
                        .id(("agenda-visit", index))
                        .role(Role::Button)
                        .aria_label(format!("Open visit for {}", visit.client))
                        .aria_selected(selected)
                        .focusable()
                        .tab_stop(true)
                        .cursor_pointer()
                        .border_2()
                        .border_color(gpui::transparent_black())
                        .focus_visible(|s| s.border_color(rgb(BLUE)))
                        .rounded_md()
                        .py_2()
                        .px_2()
                        .min_h(px(55.))
                        .flex()
                        .items_center()
                        .gap_3()
                        .when(selected, |s| s.bg(rgb(TINT)))
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(
                            div()
                                .w(px(60.))
                                .flex_shrink_0()
                                .flex()
                                .flex_col()
                                .child(label(
                                    if appointment.start.is_empty() {
                                        "Pending".into()
                                    } else {
                                        appointment.start
                                    },
                                    12.,
                                    if selected { INK } else { MUTED },
                                ))
                                .when(!appointment.end.is_empty(), |s| {
                                    s.child(label(appointment.end, 12., MUTED))
                                }),
                        )
                        .child(div().w(px(2.)).h(px(28.)).bg(rgb(if selected {
                            BLUE
                        } else {
                            LINE
                        })))
                        .child(
                            div()
                                .flex_1()
                                .min_w_0()
                                .flex()
                                .flex_col()
                                .gap(px(2.))
                                .child(
                                    label(visit.client.clone(), 15., INK)
                                        .font_weight(FontWeight::SEMIBOLD),
                                )
                                .child(label(location, 12., MUTED).line_height(px(16.))),
                        )
                        .when(selected, |s| {
                            s.child(icon(include_bytes!("../assets/icons/check.svg"), 16., BLUE))
                        })
                        .on_click(cx.listener(move |this, _, win, cx| {
                            win.focus(&this.agenda_trigger, cx);
                            this.switch_visit(&visit_id, cx)
                        })),
                );
            }
        }
        list.when(self.can_save() && query.is_empty(), |s| {
            s.child(
                button("edit-appointment", "Edit selected appointment")
                    .min_h(px(44.))
                    .rounded_md()
                    .px_2()
                    .mt_1()
                    .gap_2()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(icon(
                        include_bytes!("../assets/icons/calendar-days.svg"),
                        16.,
                        INK,
                    ))
                    .child(label("Edit appointment", 14., INK))
                    .on_click(cx.listener(|this, _, window, cx| this.edit_appointment(window, cx))),
            )
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn search_combines_customer_address_and_local_or_iso_dates() {
        let choice = crate::visit::VisitChoice {
            updated_at: None,
            id: "1".into(),
            client: "Klara Weber".into(),
            date: "5 Dec 2026".into(),
            scope: "Solar",
            appointment: Appointment {
                address: "Bahnweg 1, 10115 Berlin".into(),
                ..Default::default()
            },
        };
        for query in [
            "weber",
            "klara Berlin",
            "10115",
            "5.12.2026",
            "05.12.2026",
            "2026-12-05",
            "December 2026",
        ] {
            assert!(matches_customer(&choice, query), "{query}");
        }
        assert!(!matches_customer(&choice, "weber 2027"));
        assert_eq!(visit_date("05.12.2026"), visit_date("2026-12-05"));
        assert!(visit_date("31.02.2026").is_none());
    }

    #[test]
    fn header_omits_the_postcode_and_keeps_street_numbers_and_towns() {
        for (address, header) in [
            ("Lindenbogen 12, 59423 Unna", "Lindenbogen 12, Unna"),
            (
                "Am Kiefernring 8, 03046 Cottbus",
                "Am Kiefernring 8, Cottbus",
            ),
            (
                "Straße des 17. Juni 10, 10623 Berlin",
                "Straße des 17. Juni 10, Berlin",
            ),
            (
                "Dorfstraße 6 D-12345 Bad Nauheim",
                "Dorfstraße 6 Bad Nauheim",
            ),
            ("Building 12345", "Building 12345"),
            ("", "Address pending"),
        ] {
            let appointment = Appointment {
                address: address.to_string(),
                ..Default::default()
            };
            assert_eq!(appointment.header_address(), header);
            assert_eq!(appointment.address, address);
        }
    }

    #[test]
    fn appointments_keep_supplied_details_and_validate_time_ranges() {
        let ready = Appointment::from_fields("9:05", "10:00", "  Building 7  ").unwrap();
        assert_eq!(ready.time_label(), "09:05–10:00");
        assert_eq!(ready.address, "Building 7");
        assert!(Appointment::from_fields("10:00", "09:05", "").is_err());
        assert!(Appointment::from_fields("25:10", "23:00", "").is_err());
        assert!(Appointment::from_fields("07:00", "", "").is_err());
        assert_eq!(
            Appointment::from_fields("", "", "").unwrap().time_label(),
            "Time pending"
        );
    }
}
