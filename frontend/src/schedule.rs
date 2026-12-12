use crate::attendance::{Attendance, group_visits};
use crate::date_picker::parse as visit_date;

use crate::field_input::{FieldInput, Submit};
use gpui::{
    Context, Div, Entity, Focusable, FontWeight, Pixels, Role, Window, div, prelude::*, px, rgb,
};
use serde::{Deserialize, Serialize};

use crate::{BLUE, INK, LINE, Landing, MUTED, Scope, TINT, WHITE, button, icon, label};

#[derive(Default)]
pub(super) struct Schedule {
    pub choices: Vec<crate::visit::VisitChoice>,
    pub open: bool,
    pub search: Option<Entity<FieldInput>>,
    pub editor: Option<AppointmentEditor>,
    pub templates: crate::templates::Library,
    recent: String,
    show_inactive: bool,
}

#[derive(Clone, Debug, Default, PartialEq, Deserialize, Serialize)]
pub struct Appointment {
    pub date: Option<String>,
    #[serde(default)]
    pub attendance: Attendance,
    pub site_address: Option<crate::address::Address>,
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
        if let Some(address) = &self.site_address {
            let short = address.display(true);
            if !short.is_empty() {
                return short;
            }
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
            ..Default::default()
        })
    }
}

#[derive(Clone)]
pub struct NewVisit {
    pub template_id: Option<String>,
    pub client: String,
    pub date: String,
    pub scope: Scope,
    pub appointment: Appointment,
}

#[derive(Clone)]
struct NewFields {
    client: Entity<FieldInput>,
    scope: Option<Scope>,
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

#[derive(Clone)]
pub struct AppointmentEditor {
    pub(super) picker: crate::templates::Picker,
    pub(super) date: Entity<FieldInput>,
    pub(super) month: Option<jiff::civil::Date>,
    new: Option<NewFields>,
    start: Entity<FieldInput>,
    end: Entity<FieldInput>,
    pub(super) address: crate::address::AddressFields,
    pub(super) error: Option<&'static str>,
}

impl AppointmentEditor {
    pub(super) fn untouched(&self, cx: &gpui::App) -> bool {
        self.new.as_ref().is_some_and(|new| {
            new.scope.is_none()
                && !self.picker.open
                && self.picker.selected.is_none()
                && self.month.is_none()
                && self.address.is_empty(cx)
                && [&new.client, &self.date, &self.start, &self.end]
                    .iter()
                    .all(|input| input.read(cx).text().is_empty())
        })
    }
}

pub(super) fn agenda_details(
    visit: &crate::visit::VisitChoice,
    selected: bool,
    expanded: bool,
) -> Div {
    let a = &visit.appointment;
    let location = if !expanded && a.address.is_empty() {
        visit.scope.label().to_owned()
    } else if expanded {
        if a.address.is_empty() {
            "Address pending".to_owned()
        } else {
            a.address.clone()
        }
    } else {
        a.header_address()
    };
    div()
        .flex()
        .gap_3()
        .min_w_0()
        .when(!expanded, |s| s.flex_1())
        .child(
            div()
                .w(px(54.))
                .flex_shrink_0()
                .flex()
                .flex_col()
                .gap_1()
                .child(
                    label(
                        if a.start.is_empty() {
                            "Pending".to_owned()
                        } else {
                            a.start.clone()
                        },
                        14.,
                        if selected { BLUE } else { INK },
                    )
                    .font_weight(FontWeight::SEMIBOLD),
                )
                .when(!a.end.is_empty(), |s| {
                    s.child(label(a.end.clone(), 13., MUTED))
                }),
        )
        .child(
            div()
                .flex_1()
                .min_w_0()
                .flex()
                .flex_col()
                .gap_1()
                .border_l_2()
                .border_color(rgb(if selected { BLUE } else { LINE }))
                .pl_3()
                .child(
                    label(visit.client.clone(), if expanded { 21. } else { 16. }, INK)
                        .font_weight(FontWeight::SEMIBOLD),
                )
                .child(
                    label(
                        location,
                        if expanded { 15. } else { 13. },
                        if expanded { INK } else { MUTED },
                    )
                    .line_height(px(if expanded { 21. } else { 18. })),
                )
                .when(expanded, |s| {
                    s.child(label(visit.scope.label(), 14., MUTED))
                }),
        )
}

impl Landing {
    pub(crate) fn appointment_for(&self, id: &str) -> Appointment {
        self.schedule
            .choices
            .iter()
            .find(|visit| visit.id == id)
            .map(|visit| &visit.appointment)
            .cloned()
            .unwrap_or_default()
    }

    pub(crate) fn close_calendar(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        window.dismiss_virtual_keyboard();
        window.focus(&self.focus.agenda, cx);
        self.schedule.open = false;
        self.reset_builder();
        self.schedule.editor = None;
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
        let compact = height < 625. && self.schedule.editor.is_some();
        let top = if compact {
            8.
        } else if phone {
            66.
        } else {
            74.
        };
        let menu_width = (width - 2. * margin).min(392.);
        let panel = div()
            .id(
                if self
                    .schedule
                    .editor
                    .as_ref()
                    .is_some_and(|e| e.month.is_some())
                {
                    "pick-date-panel"
                } else if let Some(editor) = &self.schedule.editor
                    && editor.picker.open
                {
                    editor.picker.page.panel()
                } else if self.schedule.editor.is_some() {
                    "edit-appointment-panel"
                } else {
                    "calendar-panel"
                },
            )
            .when(self.schedule.editor.is_none(), |s| {
                s.on_back_gesture(cx.listener(Self::edge_back))
            })
            .track_focus(&self.focus.modal)
            .role(Role::Dialog)
            .aria_label("Visit calendar")
            .occlude()
            .absolute()
            .top(safe_top + px(top))
            .right(px(margin))
            .w(px(menu_width))
            .max_h(px((height - top - 12.).max(100.)))
            .overflow_y_scroll()
            .when_some(
                self.schedule
                    .editor
                    .as_ref()
                    .and_then(|e| self.schedule.templates.page_scroll(&e.picker)),
                |s, handle| s.track_scroll(handle),
            )
            .bg(rgb(WHITE))
            .border_1()
            .border_color(rgb(LINE))
            .rounded_xl()
            .shadow_lg()
            .child(if let Some(editor) = &self.schedule.editor {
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
                    .when(self.schedule.editor.is_none(), |s| {
                        s.on_back_gesture(cx.listener(Self::edge_back))
                    })
                    .absolute()
                    .inset_0()
                    .occlude()
                    .on_click(cx.listener(|this, _, win, cx| {
                        if this
                            .schedule
                            .editor
                            .as_ref()
                            .is_some_and(|e| e.month.is_some())
                        {
                            this.pick_date(None, win, cx);
                        } else if this.schedule.editor.as_ref().is_some_and(|e| e.picker.open) {
                            this.template_back(win, cx);
                        } else {
                            this.close_calendar(win, cx);
                        }
                    })),
            )
            .child(panel)
    }

    pub(super) fn edit_appointment(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.appointment_form(false, window, cx);
    }

    pub(super) fn agenda_input(cx: &mut Context<Self>) -> Entity<FieldInput> {
        let input = cx
            .new(|cx| FieldInput::new("Search visits", "Name, date or address", String::new(), cx));
        cx.observe(&input, |_, _, cx| cx.notify()).detach();
        input
    }

    pub(super) fn open_agenda(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.sync_visits(cx);
        let input = Self::agenda_input(cx);
        if window.viewport_size().width >= px(768.) {
            window.focus(&input.focus_handle(cx), cx);
        } else {
            window.focus(&self.focus.modal, cx);
        }
        self.schedule.show_inactive = false;
        self.schedule.recent = crate::media::preferred_visit();
        self.schedule.search = Some(input);
        self.schedule.open = true;
        self.schedule.editor = None;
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
            scope: None,
        });
        let formatted = appointment
            .date
            .as_deref()
            .and_then(visit_date)
            .map(|d| d.strftime("%d.%m.%Y").to_string())
            .unwrap_or_default();
        let date = cx.new(|cx| FieldInput::new("Appointment date", "DD.MM.YYYY", formatted, cx));
        let start = cx.new(|cx| FieldInput::new("Start time", "HH:MM", appointment.start, cx));
        let end = cx.new(|cx| FieldInput::new("End time", "HH:MM", appointment.end, cx));
        let address = crate::address::AddressFields::new(
            appointment.address,
            appointment.site_address,
            window,
            cx,
        );
        cx.subscribe_in(&start, window, |this, _, _: &Submit, window, cx| {
            if let Some(editor) = &this.schedule.editor {
                window.focus(&editor.end.focus_handle(cx), cx);
            }
        })
        .detach();
        cx.subscribe_in(&end, window, |this, _, _: &Submit, window, cx| {
            if let Some(editor) = &this.schedule.editor {
                window.focus(&editor.address.street().focus_handle(cx), cx);
            }
        })
        .detach();
        self.schedule.open = !self.connection.empty;
        if let Some(fields) = &new {
            if self.schedule.open {
                window.focus(&fields.client.focus_handle(cx), cx);
            }
            cx.subscribe_in(&fields.client, window, |this, _, _: &Submit, win, cx| {
                if let Some(editor) = this.schedule.editor.as_ref() {
                    win.focus(&editor.date.focus_handle(cx), cx);
                }
            })
            .detach();
        } else {
            window.focus(&self.focus.modal, cx);
        }
        cx.subscribe_in(&date, window, |this, _, _: &Submit, win, cx| {
            if let Some(editor) = &this.schedule.editor {
                win.focus(&editor.start.focus_handle(cx), cx);
            }
        })
        .detach();
        self.schedule.editor = Some(AppointmentEditor {
            picker: Default::default(),
            date,
            month: None,
            new,
            start,
            end,
            address,
            error: None,
        });
        self.reset_builder();
        if create {
            self.load_templates(cx);
        }
        cx.notify();
    }

    pub(super) fn save_appointment(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let Some(editor) = &mut self.schedule.editor else {
            return;
        };
        if editor.picker.open || editor.month.is_some() {
            return;
        }
        let (address, parts) = match editor.address.read(cx) {
            Ok(value) => value,
            Err(error) => {
                editor.error = Some(error);
                cx.notify();
                return;
            }
        };
        let result = Appointment::from_fields(
            editor.start.read(cx).text(),
            editor.end.read(cx).text(),
            &address,
        );
        match result {
            Ok(appointment) if appointment.address.chars().count() > 512 => {
                editor.error = Some("Enter a shorter address.");
                cx.notify();
            }
            Ok(mut appointment) => {
                let input = editor.date.read(cx).text().trim();
                let date = visit_date(input);
                if (editor.new.is_some() || !input.is_empty()) && date.is_none() {
                    editor.error = Some("Enter a valid date, e.g. 24.12.2026.");
                    cx.notify();
                    return;
                }
                appointment.site_address = parts;
                appointment.date = date.map(|d| d.to_string());
                if let Some(new) = &editor.new {
                    let client = new.client.read(cx).text().trim().to_owned();
                    if client.is_empty() || client.chars().count() > 255 {
                        editor.error = Some("Enter a customer name (up to 255 characters).");
                        cx.notify();
                        return;
                    }
                    let Some(scope) = new.scope else {
                        editor.error = Some("Choose solar, heat pump or both.");
                        cx.notify();
                        return;
                    };
                    let values = NewVisit {
                        template_id: editor.picker.selected.as_ref().map(|t| t.id.clone()),
                        client,
                        date: appointment.date.clone().unwrap_or_default(),
                        scope,
                        appointment,
                    };
                    self.create_visit(values, cx);
                    if self.schedule.open {
                        self.close_calendar(window, cx);
                    } else {
                        window.dismiss_virtual_keyboard();
                        window.focus(&self.focus.root, cx);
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
        if editor.picker.open {
            return self.template_list(&editor.picker, cx);
        }
        if let Some(month) = editor.month {
            return self.calendar_grid(month, visit_date(editor.date.read(cx).text()), cx);
        }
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
                .child(label("Work to be done", 13., MUTED))
                .child(
                    div()
                        .flex()
                        .gap_1()
                        .bg(rgb(crate::PAPER))
                        .rounded_lg()
                        .p_1()
                        .border_1()
                        .border_color(rgb(LINE))
                        .children(Scope::CHOICES.into_iter().enumerate().map(|(i, key)| {
                            let name = key.choice_label();
                            let selected = new.scope == Some(key);
                            button(("scope", i), name)
                                .flex_1()
                                .justify_center()
                                .rounded_md()
                                .aria_selected(selected)
                                .when(selected, |s| s.bg(rgb(WHITE)).border_color(rgb(BLUE)))
                                .hover(|s| s.bg(rgb(TINT)))
                                .child(label(name, 14., if selected { BLUE } else { INK }))
                                .on_click(cx.listener(move |this, _, _, cx| {
                                    if let Some(editor) = this.schedule.editor.as_mut()
                                        && let Some(n) = editor.new.as_mut()
                                    {
                                        n.scope = Some(key);
                                        editor.error = None;
                                        cx.notify();
                                    }
                                }))
                        })),
                )
            })
            .when(editor.new.is_some(), |s| {
                s.child(self.template_control(&editor.picker, cx))
            })
            .when(editor.new.is_none(), |s| {
                s.child(
                    label(self.visit.homeowner.clone(), 17., INK).font_weight(FontWeight::SEMIBOLD),
                )
            })
            .child(
                div()
                    .flex()
                    .gap_2()
                    .items_end()
                    .child(field("Date", editor.date.clone()))
                    .child(
                        button("pick-date", "Open date picker")
                            .rounded_lg()
                            .bg(rgb(TINT))
                            .w(px(48.))
                            .min_h(px(48.))
                            .justify_center()
                            .child(icon(
                                include_bytes!("../assets/icons/calendar-days.svg"),
                                20.,
                                INK,
                            ))
                            .on_click(
                                cx.listener(|this, _, win, cx| this.open_date_picker(win, cx)),
                            ),
                    ),
            )
            .child(
                div()
                    .w_full()
                    .flex()
                    .gap_3()
                    .child(field("Start", editor.start.clone()))
                    .child(field("End", editor.end.clone())),
            )
            .child(self.address_form(&editor.address, cx))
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

    pub(super) fn agenda(&self, cx: &mut Context<Self>) -> Div {
        let query = self
            .schedule
            .search
            .as_ref()
            .map(|s| s.read(cx).text())
            .unwrap_or_default();
        let (days, inactive) = group_visits(
            &self.schedule.choices,
            self.day.date().parse().ok(),
            self.schedule.show_inactive,
            |choice| matches_customer(choice, query),
        );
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
                .children(self.schedule.search.clone())
                .when(days.is_empty() && inactive == 0, |s| {
                    s.child(label("No visits match this search.", 14., MUTED).p_3())
                });
        for (day, visits) in days {
            list = list.child(
                label(day.title(), 12., MUTED)
                    .px_2()
                    .pt_2()
                    .font_weight(FontWeight::MEDIUM),
            );
            for (index, visit) in visits {
                let selected = !self.day.visible && visit.id == self.visit.id;
                let visit_id = visit.id.clone();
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
                        .child(agenda_details(visit, selected, false))
                        .when(self.day.visible && self.schedule.recent == visit.id, |s| {
                            s.child(label("Last opened", 12., MUTED))
                        })
                        .when(selected, |s| {
                            s.child(icon(include_bytes!("../assets/icons/check.svg"), 16., BLUE))
                        })
                        .on_click(cx.listener(move |this, _, win, cx| {
                            win.focus(&this.focus.agenda, cx);
                            this.switch_visit(&visit_id, cx)
                        })),
                );
            }
        }
        if inactive > 0 {
            let action = if self.schedule.show_inactive {
                "Hide"
            } else {
                "Show"
            };
            let caption = format!("{action} cancelled or missed ({inactive})");
            list = list.child(
                button("inactive-appointments", caption.clone())
                    .aria_expanded(self.schedule.show_inactive)
                    .px_2()
                    .rounded_md()
                    .child(label(caption, 14., BLUE))
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.schedule.show_inactive = !this.schedule.show_inactive;
                        cx.notify();
                    })),
            );
        }
        list.when(
            !self.day.visible && !self.visit.id.is_empty() && self.can_save() && query.is_empty(),
            |s| {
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
                        .on_click(
                            cx.listener(|this, _, window, cx| this.edit_appointment(window, cx)),
                        ),
                )
            },
        )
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
            scope: crate::Scope::Only(crate::Trade::Solar),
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
