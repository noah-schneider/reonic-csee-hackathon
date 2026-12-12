//! A Monday-first civil calendar. No timezone conversion between the form and API.
use super::*;
use jiff::civil::Date;

pub(super) fn parse(text: &str) -> Option<Date> {
    let value = text.trim();
    let date = if value.contains('.') {
        Date::strptime("%d.%m.%Y", value).ok()?
    } else {
        Date::strptime("%Y-%m-%d", value).ok()?
    };
    (1..=9999).contains(&date.year()).then_some(date)
}

fn step(month: Date, delta: i32) -> Option<Date> {
    let idx = i32::from(month.year()) * 12 + i32::from(month.month()) - 1 + delta;
    let year = idx.div_euclid(12);
    if !(1..=9999).contains(&year) {
        return None;
    }
    Date::new(year as i16, (idx.rem_euclid(12) + 1) as i8, 1).ok()
}

fn cells(month: Date) -> Vec<Option<Date>> {
    let first = month.first_of_month();
    let skip = first.weekday().to_monday_zero_offset() as usize;
    let count = first.days_in_month() as usize;
    let mut result = vec![None; (skip + count).div_ceil(7) * 7];
    for day in 1..=count {
        result[skip + day - 1] = Date::new(first.year(), first.month(), day as i8).ok();
    }
    result
}

impl Landing {
    pub(super) fn open_date_picker(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        if let Some(editor) = &mut self.schedule.editor {
            let selected = parse(editor.date.read(cx).text());
            editor.month = selected
                .or_else(|| parse(self.day.date()))
                .map(|d| d.first_of_month());
            if editor.month.is_none() {
                editor.error = Some("Enter a date as DD.MM.YYYY.");
            }
            win.dismiss_virtual_keyboard();
            win.focus(&self.focus.modal, cx);
            cx.notify();
        }
    }

    pub(super) fn pick_date(
        &mut self,
        date: Option<Date>,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if let Some(editor) = &mut self.schedule.editor {
            editor.month = None;
            if let Some(date) = date {
                editor.date.update(cx, |input, cx| {
                    input.set_text(date.strftime("%d.%m.%Y").to_string(), cx)
                });
                editor.error = None;
            }
            win.focus(&self.focus.modal, cx);
            cx.notify();
        }
    }

    pub(super) fn calendar_grid(
        &self,
        month: Date,
        selected: Option<Date>,
        cx: &mut Context<Self>,
    ) -> Div {
        let today = parse(self.day.date());
        let next = |delta,
                    id: &'static str,
                    text: &'static str,
                    asset: &'static [u8],
                    cx: &mut Context<Self>| {
            let date = step(month, delta);
            button(id, text)
                .w(px(44.))
                .justify_center()
                .rounded_lg()
                .child(icon(asset, 19., INK))
                .when(date.is_none(), |s| {
                    s.opacity(0.35).tab_stop(false).cursor_default()
                })
                .when_some(date, |s, date| {
                    s.hover(|s| s.bg(rgb(TINT)))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            if let Some(editor) = &mut this.schedule.editor {
                                editor.month = Some(date);
                                cx.notify();
                            }
                        }))
                })
        };
        let mut panel = div()
            .p_3()
            .flex()
            .flex_col()
            .gap_1()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .child(next(
                        -1,
                        "prev-month",
                        "Previous month",
                        include_bytes!("../assets/icons/chevron-left.svg"),
                        cx,
                    ))
                    .child(
                        label(month.strftime("%B %Y").to_string(), 17., INK)
                            .font_weight(FontWeight::SEMIBOLD),
                    )
                    .child(next(
                        1,
                        "next-month",
                        "Next month",
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        cx,
                    )),
            )
            .child(
                div().flex().children(
                    ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"]
                        .map(|name| label(name, 13., MUTED).flex_1().text_center().py_2()),
                ),
            );
        for week in cells(month).chunks(7) {
            let mut row = div().flex();
            for date in week {
                let Some(date) = *date else {
                    row = row.child(div().flex_1().min_w_0());
                    continue;
                };
                let active = selected == Some(date);
                row =
                    row.child(
                        div().flex_1().min_w_0().child(
                            button(
                                ("date-day", date.day() as usize),
                                date.strftime("%A, %-d %B %Y").to_string(),
                            )
                            .w_full()
                            .justify_center()
                            .rounded_lg()
                            .aria_selected(active)
                            .when(active, |s| s.bg(rgb(BLUE)))
                            .when(!active, |s| s.hover(|s| s.bg(rgb(TINT))))
                            .when(!active && today == Some(date), |s| s.bg(rgb(TINT)))
                            .child(label(
                                date.day().to_string(),
                                15.,
                                if active {
                                    WHITE
                                } else if today == Some(date) {
                                    BLUE
                                } else {
                                    INK
                                },
                            ))
                            .on_click(cx.listener(
                                move |this, _, win, cx| this.pick_date(Some(date), win, cx),
                            )),
                        ),
                    );
            }
            panel = panel.child(row);
        }
        panel.child(
            div()
                .flex()
                .justify_between()
                .border_t_1()
                .border_color(rgb(LINE))
                .pt_1()
                .child(
                    button("cancel-date", "Keep current date")
                        .px_2()
                        .child(label("Cancel", 14., MUTED))
                        .on_click(cx.listener(|this, _, win, cx| this.pick_date(None, win, cx))),
                )
                .when_some(today, |s, d| {
                    s.child(
                        button("date-today", "Select today")
                            .px_2()
                            .child(label("Today", 14., BLUE))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                this.pick_date(Some(d), win, cx)
                            })),
                    )
                }),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn calendar_matches_typed_dates_including_leap_days_and_year_edges() {
        let date = parse("29.02.2028").unwrap();
        assert_eq!(parse("2028-02-29"), Some(date));
        assert_eq!(cells(date).into_iter().flatten().last(), Some(date));
        assert_eq!(cells(date).iter().flatten().count(), 29);
        assert!(parse("31.02.2026").is_none());
        assert!(parse("29.02.2027").is_none());
        assert!(parse("2027-01-11T00:00:00").is_none());
        assert_eq!(step(parse("31.12.2026").unwrap(), 1), parse("01.01.2027"));
        assert_eq!(step(parse("01.01.2027").unwrap(), -1), parse("01.12.2026"));
        assert_eq!(cells(parse("01.02.2026").unwrap())[6], parse("01.02.2026"));
        assert_eq!(cells(parse("01.06.2026").unwrap())[0], parse("01.06.2026"));
    }
}
