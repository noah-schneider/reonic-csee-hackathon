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

pub struct AppointmentEditor {
    start: Entity<FieldInput>,
    end: Entity<FieldInput>,
    address: Entity<FieldInput>,
    error: Option<&'static str>,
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
        let top = if phone { 66. } else { 74. };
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
                self.render_appointment_editor(editor, cx)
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
        let appointment = self.appointment_for(&self.visit.id);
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
        self.switcher_open = true;
        window.focus(&start.focus_handle(cx), cx);
        self.appointment_editor = Some(AppointmentEditor {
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
            Ok(appointment) => {
                if self.can_save() {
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

    fn render_appointment_editor(&self, editor: &AppointmentEditor, cx: &mut Context<Self>) -> Div {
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
            .p_4()
            .flex()
            .flex_col()
            .gap_3()
            .child(label(self.visit.homeowner.clone(), 17., INK).font_weight(FontWeight::SEMIBOLD))
            .child(label(self.visit.date.clone(), 13., MUTED))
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
                    .child(
                        button("cancel-schedule", "Cancel")
                            .rounded_md()
                            .px_3()
                            .child(label("Cancel", 14., MUTED))
                            .on_click(cx.listener(|this, _, window, cx| {
                                this.appointment_editor = None;
                                window.focus(&this.modal_focus, cx);
                                cx.notify();
                            })),
                    )
                    .child(
                        button("save-schedule", "Save appointment")
                            .rounded_md()
                            .px_4()
                            .bg(rgb(INK))
                            .child(label("Save appointment", 14., WHITE))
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
        for (index, choice) in self.visit_choices.iter().enumerate() {
            let day = jiff::civil::Date::strptime("%d %b %Y", &choice.date).ok();
            days.entry(day)
                .or_insert_with(Vec::new)
                .push((index, choice));
        }
        let mut list = div().p_3().flex().flex_col().gap_1();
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
                let selected = index == self.selected_visit;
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
                            this.switch_visit(index, cx)
                        })),
                );
            }
        }
        list.when(self.can_save(), |s| {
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
