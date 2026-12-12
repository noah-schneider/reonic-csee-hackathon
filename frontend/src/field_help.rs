//! Explanations for the few terms where the unit or interpretation changes the answer.
use crate::{INK, Landing, TINT, button, label, visit::Item};
use gpui::{Context, Div, div, prelude::*, px, rgb};

fn guide(title: &str) -> Option<(&'static str, &'static str)> {
    match title {
        "Desired system size in kWp" => Some((
            "What is kWp?",
            "Kilowatt-peak measures the rated output of the panels. For example, 24 panels at 450 Wp total 10.8 kWp. Choose Max if the customer wants as many panels as will fit.",
        )),
        "Roof pitch" | "Dachneigung" => Some((
            "How to check pitch",
            "Measure the angle from horizontal in degrees (°) or use a dimensioned plan. Include % for a percentage slope. Leave the field open if you only have a photo.",
        )),
        "Photo quality check" => Some((
            "How checks work",
            "Review the highlighted photos. A basic check covers blur and low light. For different angles, look for two clear views of the same subject. You can correct the selected checks.",
        )),
        _ => None,
    }
}

impl Landing {
    pub(super) fn field_help(
        &self,
        item: &Item,
        in_sheet: bool,
        cx: &mut Context<Self>,
    ) -> Option<Div> {
        let (title, body) = item
            .instructions
            .as_deref()
            .map(|text| ("Instructions", text))
            .or_else(|| guide(&item.title))?;
        let key = (item.id.clone(), in_sheet);
        let open = self.checklist_state.help_for.as_ref() == Some(&key);
        let action = if open { "Hide help" } else { title };
        Some(
            div()
                .flex()
                .flex_col()
                .items_start()
                .child(
                    button(
                        gpui::SharedString::from(format!("field-help-{}-{in_sheet}", item.id)),
                        action,
                    )
                    .aria_expanded(open)
                    .rounded_md()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(label(action, 14., 0x2350c8))
                    .on_click(cx.listener(move |this, _, _, cx| {
                        this.checklist_state.help_for = (!open).then(|| key.clone());
                        cx.notify();
                    })),
                )
                .when(open, |s| {
                    s.child(
                        label(body.to_owned(), 14., INK)
                            .line_height(px(20.))
                            .rounded_md()
                            .bg(rgb(TINT))
                            .p_3()
                            .mb_2(),
                    )
                }),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn help_11_explains_the_unit_and_max_without_adding_generic_tooltips() {
        let (_, text) = guide("Desired system size in kWp").unwrap();
        assert!(text.contains("10.8 kWp") && text.contains("Max"));
        assert!(guide("Roof pitch").unwrap().1.contains("degrees"));
        assert!(guide("Customer's date of birth").is_none());
    }
}
