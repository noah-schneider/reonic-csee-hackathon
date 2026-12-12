//! A checklist belongs to the visit at creation. Reopening an appointment
//! must never change its questions, evidence or prior operator edits.
use crate::{
    INK, LINE, Landing, MUTED, TINT, api, back_button, button, icon, label, page_bar, page_title,
};
use gpui::{Context, Div, FontWeight, Window, div, prelude::*, px, rgb};
use serde::Deserialize;

#[cfg(target_family = "wasm")]
mod audio;
mod builder;
mod form;
pub(super) mod tasks;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(super) enum Page {
    #[default]
    Library,
    Build,
    Presets,
    Describe,
    Task,
}

impl Page {
    pub(super) fn panel(self) -> &'static str {
        match self {
            Self::Library => "template-library",
            Self::Build => "template-build",
            Self::Presets => "template-presets",
            Self::Describe => "template-describe",
            Self::Task => "template-task",
        }
    }

    fn parent(self) -> Self {
        match self {
            Self::Library | Self::Build => Self::Library,
            _ => Self::Build,
        }
    }
}

const LINK: u32 = 0x2350c8;
const ORIGINAL: &str = "Reonic Hackathon";

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Template {
    pub id: String,
    pub name: String,
    pub is_default: bool,
}

impl Template {
    fn title(&self) -> &str {
        if self.is_default && self.name == "Site visit checklist" {
            ORIGINAL
        } else {
            &self.name
        }
    }
}

#[derive(Default)]
pub(super) struct Library {
    builder: Option<builder::Builder>,
    entries: Vec<Template>,
    pending: Option<gpui::Task<()>>,
    failed: bool,
}

#[derive(Default, Clone)]
pub(super) struct Picker {
    pub open: bool,
    pub page: Page,
    pub selected: Option<Template>,
}

impl Picker {
    fn selects(&self, template: &Template) -> bool {
        self.selected
            .as_ref()
            .map(|t| t.id == template.id)
            .unwrap_or(template.is_default)
    }

    fn title<'a>(&'a self, library: &'a Library) -> &'a str {
        self.selected
            .as_ref()
            .or_else(|| library.entries.iter().find(|t| t.is_default))
            .map(Template::title)
            .unwrap_or("Default checklist")
    }
}

impl Landing {
    pub(super) fn load_templates(&mut self, cx: &mut Context<Self>) {
        self.schedule.templates.failed = false;
        self.schedule.templates.pending = Some(cx.spawn(async move |entity, cx| {
            let result = api::templates().await;
            let _ = entity.update(cx, |this, cx| {
                let library = &mut this.schedule.templates;
                library.pending = None;
                match result {
                    Ok(mut entries) => {
                        entries.reverse();
                        entries.sort_by_key(|item| !item.is_default);
                        library.entries = entries;
                    }
                    Err(_) => library.failed = true,
                }
                cx.notify();
            });
        }));
        cx.notify();
    }

    pub(super) fn toggle_templates(
        &mut self,
        open: bool,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let Some(editor) = &mut self.schedule.editor else {
            return;
        };
        editor.picker.open = open;
        editor.picker.page = Page::Library;
        win.dismiss_virtual_keyboard();
        win.focus(
            if self.schedule.open {
                &self.focus.modal
            } else {
                &self.focus.root
            },
            cx,
        );
        cx.notify();
    }

    pub(super) fn template_control(
        &self,
        picker: &Picker,
        cx: &mut Context<Self>,
    ) -> impl IntoElement {
        let value = picker.title(&self.schedule.templates);
        button(
            "select-template",
            format!("Change checklist, currently {value}"),
        )
        .w_full()
        .gap_2()
        .rounded_md()
        .hover(|s| s.bg(rgb(TINT)))
        .child(label("Checklist", 14., MUTED).flex_shrink_0())
        .child(
            label(value.to_owned(), 15., LINK)
                .line_height(px(20.))
                .flex_1()
                .min_w_0()
                .text_align(gpui::TextAlign::Right),
        )
        .child(icon(
            include_bytes!("../assets/icons/chevron-right.svg"),
            16.,
            MUTED,
        ))
        .on_click(cx.listener(|this, _, win, cx| this.toggle_templates(true, win, cx)))
    }

    pub(super) fn template_list(&self, picker: &Picker, cx: &mut Context<Self>) -> Div {
        let library = &self.schedule.templates;
        if picker.page != Page::Library
            && let Some(builder) = library.builder.as_ref()
        {
            return self.render_builder(picker.page, builder, cx);
        }
        let mut list = div().flex().flex_col().py_2().px_2().child(
            page_bar()
                .child(back_button("Back to appointment").on_click(
                    cx.listener(|this, _, win, cx| this.toggle_templates(false, win, cx)),
                ))
                .child(page_title("Choose checklist")),
        );
        let new = if library.builder.as_ref().is_some_and(|b| b.started(cx)) {
            "Continue draft"
        } else {
            "+ New checklist"
        };
        list = list.child(
            button("new-template", new)
                .w_full()
                .rounded_lg()
                .px_3()
                .hover(|s| s.bg(rgb(TINT)))
                .child(label(new, 15., LINK).font_weight(FontWeight::MEDIUM))
                .on_click(cx.listener(|this, _, win, cx| this.open_builder(win, cx))),
        );
        if library.pending.is_some() && library.entries.is_empty() {
            list = list.child(label("Loading checklists…", 14., MUTED).p_3());
        } else if library.failed {
            list = list.child(
                div()
                    .flex()
                    .gap_2()
                    .items_center()
                    .px_2()
                    .child(
                        label("Couldn’t load the latest checklists.", 14., MUTED)
                            .flex_1()
                            .min_w_0(),
                    )
                    .child(
                        button("retry-templates", "Reload checklists")
                            .child(label("Retry", 14., LINK))
                            .on_click(cx.listener(|this, _, _, cx| this.load_templates(cx))),
                    ),
            );
        } else if library.entries.is_empty() {
            list = list.child(label("No saved checklists yet.", 14., MUTED).p_3());
        }
        for (index, template) in library.entries.iter().enumerate() {
            let selected = picker.selects(template);
            let name = template.title().to_owned();
            let choice = template.clone();
            list = list.child(
                button(("template", index), format!("Use {name}"))
                    .w_full()
                    .min_h(px(54.))
                    .px_3()
                    .py_2()
                    .gap_2()
                    .rounded_lg()
                    .aria_selected(selected)
                    .when(selected, |s| s.bg(rgb(TINT)))
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(
                        div()
                            .flex_1()
                            .min_w_0()
                            .flex()
                            .flex_col()
                            .gap_1()
                            .child(
                                label(name, 15., INK)
                                    .line_height(px(20.))
                                    .font_weight(FontWeight::MEDIUM),
                            )
                            .when(template.is_default, |s| {
                                s.child(
                                    label("Original · Includes grid registration", 13., MUTED)
                                        .line_height(px(18.)),
                                )
                            }),
                    )
                    .when(selected, |s| {
                        s.child(icon(include_bytes!("../assets/icons/check.svg"), 17., LINK))
                    })
                    .on_click(cx.listener(move |this, _, win, cx| {
                        if let Some(editor) = &mut this.schedule.editor {
                            editor.picker.selected = Some(choice.clone());
                        }
                        this.toggle_templates(false, win, cx);
                    })),
            );
        }
        list.child(
            label("Your choice applies to this new appointment.", 13., MUTED)
                .line_height(px(19.))
                .mx_3()
                .mt_2()
                .border_t_1()
                .border_color(rgb(LINE))
                .py_3(),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn original_is_available_by_default_and_duplicate_names_are_selected_by_id() {
        let original = Template {
            id: "original".into(),
            name: "Site visit checklist".into(),
            is_default: true,
        };
        let meter = Template {
            id: "meter".into(),
            name: "Meter survey".into(),
            is_default: false,
        };
        let copy = Template {
            id: "copy".into(),
            ..meter.clone()
        };
        let mut library = Library {
            entries: vec![meter.clone(), original.clone(), copy.clone()],
            ..Default::default()
        };
        let mut picker = Picker::default();
        assert_eq!(picker.title(&library), "Reonic Hackathon");
        assert!(picker.selects(&original));
        assert!(!picker.selects(&copy));
        picker.selected = Some(copy.clone());
        library.entries.reverse();
        assert!(picker.selects(&copy));
        assert!(!picker.selects(&meter));
        assert!(!picker.selects(&original));
        assert_eq!(picker.title(&library), "Meter survey");
    }
}
