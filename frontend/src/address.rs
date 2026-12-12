//! Address suggestions never leave the active schedule. Preserve ambiguous old
//! one-line addresses verbatim until the installer edits them.
use super::*;
use crate::field_input::{FieldInput, Submit};
use gpui::{Entity, Focusable};
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Default, PartialEq, Deserialize, Serialize)]
#[serde(default)]
pub(super) struct Address {
    pub street: String,
    pub number: String,
    pub postcode: String,
    pub city: String,
    pub country: String,
}

impl Address {
    pub fn from_line(line: &str) -> Self {
        let line = line.trim();
        let mut parts = line.splitn(3, ',').map(str::trim);
        let road = parts.next().unwrap_or_default();
        let town = parts.next().unwrap_or_default();
        let (street, number) = road
            .rsplit_once(' ')
            .filter(|(_, n)| n.starts_with(|c: char| c.is_ascii_digit()))
            .unwrap_or((road, ""));
        let (postcode, city) = town
            .split_once(' ')
            .filter(|(p, _)| (4..=6).contains(&p.len()) && p.bytes().all(|c| c.is_ascii_digit()))
            .unwrap_or(("", town));
        Self {
            street: street.into(),
            number: number.into(),
            postcode: postcode.into(),
            city: city.into(),
            country: parts.next().unwrap_or_default().into(),
        }
    }

    pub fn display(&self, short: bool) -> String {
        let street = format!("{} {}", self.street, self.number);
        let town = if short {
            self.city.clone()
        } else {
            format!("{} {}", self.postcode, self.city)
        };
        [
            street.as_str(),
            town.as_str(),
            if short { "" } else { self.country.as_str() },
        ]
        .into_iter()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(", ")
    }

    fn values(&self) -> [&str; 5] {
        [
            &self.street,
            &self.number,
            &self.postcode,
            &self.city,
            &self.country,
        ]
    }

    fn too_long(&self) -> bool {
        self.values()
            .into_iter()
            .zip([200, 40, 32, 140, 80])
            .any(|(s, max)| s.encode_utf16().count() > max)
    }
}

#[derive(Clone)]
pub(super) struct AddressFields {
    inputs: [Entity<FieldInput>; 5],
    show_country: bool,
    original: Option<(String, Address)>,
}

impl AddressFields {
    pub fn new(
        line: String,
        saved: Option<Address>,
        win: &mut Window,
        cx: &mut Context<Landing>,
    ) -> Self {
        let original = saved
            .is_none()
            .then(|| (line.clone(), Address::from_line(&line)));
        let a = saved.unwrap_or_else(|| Address::from_line(&line));
        let labels = [
            ("Street", "Street"),
            ("House number", "No."),
            ("Postcode", "Postcode"),
            ("City", "City"),
            ("Country", "Optional"),
        ];
        let inputs: [Entity<FieldInput>; 5] = std::array::from_fn(|i| {
            cx.new(|cx| FieldInput::new(labels[i].0, labels[i].1, a.values()[i].to_owned(), cx))
        });
        for (i, input) in inputs.iter().enumerate() {
            cx.observe(input, |_, _, cx| cx.notify()).detach();
            cx.subscribe_in(input, win, move |app, _, _: &Submit, win, cx| {
                if let Some(editor) = &app.schedule.editor {
                    if i < 3 || (i == 3 && editor.address.show_country) {
                        win.focus(&editor.address.inputs[i + 1].focus_handle(cx), cx);
                    } else {
                        app.save_appointment(win, cx);
                    }
                }
            })
            .detach();
        }
        Self {
            inputs,
            show_country: !a.country.is_empty(),
            original,
        }
    }

    pub fn street(&self) -> &Entity<FieldInput> {
        &self.inputs[0]
    }
    pub fn is_empty(&self, cx: &App) -> bool {
        self.inputs.iter().all(|i| i.read(cx).text().is_empty())
    }

    pub fn read(&self, cx: &App) -> Result<(String, Option<Address>), &'static str> {
        let [street, number, postcode, city, country] = self
            .inputs
            .each_ref()
            .map(|i| i.read(cx).text().trim().to_owned());
        let next = Address {
            street,
            number,
            postcode,
            city,
            country,
        };
        if let Some((line, old)) = &self.original
            && old == &next
        {
            return Ok((line.clone(), None));
        }
        if next.too_long() {
            return Err("Shorten the address before saving.");
        }
        let line = next.display(false);
        let parts = (!line.is_empty()).then_some(next);
        Ok((line, parts))
    }

    fn apply(&mut self, a: &Address, cx: &mut Context<Landing>) {
        for (input, value) in self.inputs.iter().zip(a.values()) {
            input.update(cx, |field, cx| field.set_text(value.to_owned(), cx));
        }
        self.show_country = !a.country.is_empty();
    }
}

impl Landing {
    pub(super) fn address_form(&self, address: &AddressFields, cx: &mut Context<Self>) -> Div {
        let field = |i: usize, name: &'static str, fixed: Option<f32>| {
            div()
                .flex()
                .flex_col()
                .min_w_0()
                .gap_1()
                .when(fixed.is_none(), |s| s.flex_1())
                .when_some(fixed, |s, w| s.w(px(w)).flex_shrink_0())
                .child(label(name, 13., MUTED))
                .child(address.inputs[i].clone())
        };
        let mut form = div().flex().flex_col().gap_2().child(
            div()
                .flex()
                .gap_2()
                .child(field(0, "Street", None))
                .child(field(1, "House no.", Some(84.))),
        );
        let query = address.street().read(cx).text().trim().to_lowercase();
        if query.chars().count() >= 3
            && address.inputs[1..4]
                .iter()
                .all(|i| i.read(cx).text().is_empty())
        {
            let mut shown = std::collections::BTreeSet::new();
            for addr in self
                .schedule
                .choices
                .iter()
                .filter_map(|v| v.appointment.site_address.clone())
                .filter(|a| {
                    !a.city.is_empty()
                        && a.street.to_lowercase().contains(&query)
                        && shown.insert(a.display(false))
                })
                .take(3)
                .enumerate()
            {
                let (idx, addr) = addr;
                let title = addr.display(false);
                if idx == 0 {
                    form = form.child(label("Addresses in this schedule", 12., MUTED));
                }
                form = form.child(
                    button(("recent-address", idx), title.clone())
                        .rounded_md()
                        .px_2()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(label(title, 14., BLUE).flex_1().min_w_0())
                        .on_click(cx.listener(move |app, _, win, cx| {
                            if let Some(editor) = &mut app.schedule.editor {
                                editor.address.apply(&addr, cx);
                                win.dismiss_virtual_keyboard();
                                win.focus(&app.focus.modal, cx);
                                cx.notify();
                            }
                        })),
                );
            }
        }
        form.child(
            div()
                .flex()
                .gap_2()
                .child(field(2, "Postcode", Some(112.)))
                .child(field(3, "City", None)),
        )
        .when(address.show_country, |s| s.child(field(4, "Country", None)))
        .when(!address.show_country, |s| {
            s.child(
                button("add-country", "Add country")
                    .child(label("+ Add country", 14., BLUE))
                    .on_click(cx.listener(|app, _, win, cx| {
                        if let Some(editor) = &mut app.schedule.editor {
                            editor.address.show_country = true;
                            win.focus(&editor.address.inputs[4].focus_handle(cx), cx);
                            cx.notify();
                        }
                    })),
            )
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn address04_retains_house_suffix_and_leading_zero_in_storage_and_omits_postcode_in_header() {
        let a = Address::from_line("Am Park 12b, 01067 Dresden, DE");
        assert_eq!(a.street, "Am Park");
        assert_eq!(a.number, "12b");
        assert_eq!(a.postcode, "01067");
        assert_eq!(a.display(false), "Am Park 12b, 01067 Dresden, DE");
        assert_eq!(a.display(true), "Am Park 12b, Dresden");
        assert_eq!(
            serde_json::from_str::<Address>(&serde_json::to_string(&a).unwrap()).unwrap(),
            a
        );
        assert_eq!(Address::from_line("Dresden").display(false), "Dresden");
        assert_eq!(
            Address::from_line("7 Station Road, North West").display(false),
            "7 Station Road, North West"
        );
    }
}
