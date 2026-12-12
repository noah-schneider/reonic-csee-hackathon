use super::form::Form;
use super::tasks::{Draft, MAX_TASKS, PRESETS, Task, preset};
use super::{
    INK, LINE, LINK, Landing, MUTED, Page, TINT, api, back_button, button, icon, label, page_bar,
    page_title,
};
use crate::{WHITE, field_input::FieldInput};
use gpui::{
    Context, Div, Entity, Focusable, FontWeight, Role, ScrollAnchor, ScrollHandle, Stateful,
    Toggled, Window, div, prelude::*, px, rgb,
};

pub(super) fn input(
    name: &'static str,
    hint: &'static str,
    value: &str,
    rows: usize,
    cx: &mut Context<Landing>,
) -> Entity<FieldInput> {
    let input = cx.new(|cx| FieldInput::new(name, hint, value.to_owned(), cx).with_rows(rows));
    let mut previous = value.to_owned();
    cx.observe(&input, move |this, field, cx| {
        let text = field.read(cx).text();
        if previous != text {
            previous.clear();
            previous.push_str(text);
            if let Some(b) = &mut this.schedule.templates.builder {
                if b.invalid
                    .as_ref()
                    .is_some_and(|(target, _, _)| target == &field)
                {
                    b.invalid = None;
                }
                if field == b.prompt || field == b.name {
                    b.error = None;
                }
            }
        }
        cx.notify();
    })
    .detach();
    input
}

impl Builder {
    pub(super) fn field(&self, name: &'static str, input: Entity<FieldInput>) -> Stateful<Div> {
        let issue = self
            .invalid
            .as_ref()
            .filter(|(target, _, _)| target == &input);
        div()
            .flex()
            .flex_col()
            .gap_1()
            .id(name)
            .anchor_scroll(issue.map(|(_, _, anchor)| anchor.clone()))
            .child(label(name, 13., MUTED).line_height(px(18.)))
            .child(input)
            .when_some(issue, |s, (_, message, _)| {
                s.child(label(*message, 14., 0x9b2518).line_height(px(19.)))
            })
    }

    pub(super) fn flag(
        &mut self,
        input: Entity<FieldInput>,
        message: &'static str,
        win: &mut Window,
        cx: &mut Context<Landing>,
    ) {
        let anchor = ScrollAnchor::for_handle(self.scroll.clone());
        win.focus(&input.focus_handle(cx), cx);
        self.invalid = Some((input, message, anchor.clone()));
        crate::find::scroll_to_anchor(anchor, win);
        cx.notify();
    }
}

impl super::Library {
    pub(crate) fn page_scroll(&self, picker: &super::Picker) -> Option<&ScrollHandle> {
        if !picker.open || picker.page == Page::Library {
            return None;
        }
        self.builder.as_ref().map(|b| &b.scroll)
    }
}

pub(super) fn primary(id: &'static str, title: &'static str, ready: bool) -> Stateful<Div> {
    button(id, title)
        .justify_center()
        .rounded_lg()
        .min_h(px(48.))
        .px_2()
        .bg(rgb(if ready { INK } else { LINE }))
        .when(!ready, |s| s.tab_stop(false).cursor_default())
        .child(label(title, 15., if ready { WHITE } else { MUTED }).font_weight(FontWeight::MEDIUM))
}

pub(super) fn toggle(id: &'static str, title: &'static str, active: bool) -> Stateful<Div> {
    button(id, title)
        .role(Role::CheckBox)
        .aria_toggled(if active {
            Toggled::True
        } else {
            Toggled::False
        })
        .gap_2()
        .rounded_md()
        .hover(|s| s.bg(rgb(TINT)))
        .child(
            div()
                .size(px(20.))
                .flex_shrink_0()
                .flex()
                .items_center()
                .justify_center()
                .rounded_sm()
                .border_1()
                .border_color(rgb(if active { LINK } else { MUTED }))
                .when(active, |s| {
                    s.bg(rgb(LINK)).child(icon(
                        include_bytes!("../../assets/icons/check.svg"),
                        14.,
                        WHITE,
                    ))
                }),
        )
        .child(
            label(title, 14., INK)
                .line_height(px(20.))
                .flex_1()
                .min_w_0(),
        )
}

fn row(id: impl Into<gpui::ElementId>, title: &str, context: &str) -> Stateful<Div> {
    button(id, format!("{title}. {context}"))
        .w_full()
        .gap_2()
        .px_1()
        .py_2()
        .rounded_md()
        .hover(|s| s.bg(rgb(TINT)))
        .child(
            div()
                .flex()
                .flex_col()
                .flex_1()
                .min_w_0()
                .gap_1()
                .child(
                    label(title.to_owned(), 15., INK)
                        .line_height(px(20.))
                        .font_weight(FontWeight::MEDIUM),
                )
                .when(!context.is_empty(), |s| {
                    s.child(label(context.to_owned(), 13., MUTED).line_height(px(18.)))
                }),
        )
        .child(icon(
            include_bytes!("../../assets/icons/chevron-right.svg"),
            16.,
            MUTED,
        ))
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum Work {
    Idle,
    Saving,
    Drafting,
    #[cfg(target_family = "wasm")]
    Listening,
    #[cfg(target_family = "wasm")]
    Picking,
    #[cfg(target_family = "wasm")]
    Transcribing,
}

/// The history captures pages. Keep the actual working list in one place so
/// Back cannot undo a task edit or resubmit a template that was already saved.
pub(super) struct Builder {
    owner: Entity<FieldInput>,
    name: Entity<FieldInput>,
    pub prompt: Entity<FieldInput>,
    pub tasks: Vec<Task>,
    original: bool,
    pub form: Option<Form>,
    pub removed: Option<(usize, Task)>,
    pub error: Option<String>,
    scroll: ScrollHandle,
    pub(super) invalid: Option<(Entity<FieldInput>, &'static str, ScrollAnchor)>,
    pub work: Work,
    pub request: usize,
}

impl Builder {
    fn new(owner: Entity<FieldInput>, cx: &mut Context<Landing>) -> Self {
        Self {
            owner,
            name: input("Checklist name", "Name this checklist", "", 1, cx),
            prompt: input(
                "Describe tasks",
                "Two meter photos, a serial number and a handover check",
                "",
                4,
                cx,
            ),
            tasks: Vec::new(),
            original: false,
            form: None,
            removed: None,
            error: None,
            invalid: None,
            scroll: ScrollHandle::new(),
            work: Work::Idle,
            request: 0,
        }
    }

    pub(super) fn started(&self, cx: &gpui::App) -> bool {
        !self.tasks.is_empty()
            || !self.prompt.read(cx).text().trim().is_empty()
            || self.removed.is_some()
    }

    fn append(&mut self, draft: Draft, cx: &mut Context<Landing>) -> Result<(), String> {
        draft.validate()?;
        if self.tasks.len() + draft.tasks.len() > MAX_TASKS {
            return Err(format!(
                "You can add {} more tasks. Shorten the request or remove a task.",
                MAX_TASKS - self.tasks.len()
            ));
        }
        if self.name.read(cx).text().trim().is_empty() {
            self.name
                .update(cx, |field, cx| field.set_text(draft.name, cx));
        }
        self.removed = None;
        self.tasks.extend(draft.tasks);
        Ok(())
    }

    fn cancel_input(&mut self) {
        if self.work == Work::Saving {
            return;
        }
        #[cfg(target_family = "wasm")]
        if matches!(self.work, Work::Listening | Work::Picking) {
            super::audio::cancel();
        }
        self.request += 1;
        self.work = Work::Idle;
    }

    fn draft(&self, cx: &gpui::App) -> Draft {
        Draft {
            name: self.name.read(cx).text().trim().to_owned(),
            tasks: self.tasks.clone(),
        }
    }
}

impl Landing {
    pub(crate) fn reset_builder(&mut self) {
        if let Some(mut b) = self.schedule.templates.builder.take() {
            b.cancel_input();
        }
    }

    pub(crate) fn restore_template_page(&mut self) {
        let Some(editor) = &mut self.schedule.editor else {
            self.reset_builder();
            return;
        };
        let picker = &mut editor.picker;
        let Some(builder) = &mut self.schedule.templates.builder else {
            picker.page = Page::Library;
            return;
        };
        if builder.owner != editor.date {
            picker.page = Page::Library;
            self.reset_builder();
            return;
        }
        builder.cancel_input();
        builder.invalid = None;
        builder.error = None;
        builder.scroll = ScrollHandle::new();
        if picker.page == Page::Task && builder.form.is_none() {
            picker.page = Page::Build;
        }
    }

    pub(super) fn open_builder(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        let Some(editor) = &self.schedule.editor else {
            return;
        };
        if self.schedule.templates.builder.is_none() {
            self.schedule.templates.builder = Some(Builder::new(editor.date.clone(), cx));
        }
        self.show_template_page(Page::Build, win, cx);
    }

    pub(super) fn show_template_page(
        &mut self,
        page: Page,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if let Some(editor) = &mut self.schedule.editor {
            editor.picker.page = page;
            if let Some(builder) = &mut self.schedule.templates.builder {
                builder.cancel_input();
                builder.invalid = None;
                builder.scroll = ScrollHandle::new();
                builder.error = None;
            }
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
    }

    pub(crate) fn template_back(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        let Some(editor) = &self.schedule.editor else {
            return;
        };
        let page = editor.picker.page;
        if page == Page::Library {
            self.toggle_templates(false, win, cx);
        } else {
            self.show_template_page(page.parent(), win, cx);
        }
    }

    fn add_preset(&mut self, idx: usize, win: &mut Window, cx: &mut Context<Self>) {
        let Some(builder) = self.schedule.templates.builder.as_mut() else {
            return;
        };
        if let Err(message) = builder.append(preset(idx), cx) {
            builder.error = Some(message);
            cx.notify();
        } else {
            self.show_template_page(Page::Build, win, cx);
        }
    }

    fn generate_tasks(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        let Some(builder) = self.schedule.templates.builder.as_mut() else {
            return;
        };
        if builder.work != Work::Idle {
            return;
        }
        let prompt = builder.prompt.read(cx).text().trim().to_owned();
        if prompt.is_empty() || prompt.encode_utf16().count() > 12000 {
            builder.flag(
                builder.prompt.clone(),
                if prompt.is_empty() {
                    "Describe at least one task."
                } else {
                    "Use up to 12,000 characters."
                },
                win,
                cx,
            );
            return;
        }
        win.dismiss_virtual_keyboard();
        builder.error = None;
        builder.work = Work::Drafting;
        builder.request += 1;
        let request = builder.request;
        let owner = builder.owner.clone();
        cx.notify();
        cx.spawn(async move |entity, cx| {
            let result = api::draft_tasks(prompt.clone()).await;
            let _ = entity.update(cx, |this, cx| {
                let Some(b) = this.schedule.templates.builder.as_mut() else {
                    return;
                };
                if b.owner != owner || request != b.request || b.work != Work::Drafting {
                    return;
                }
                b.work = Work::Idle;
                if prompt != b.prompt.read(cx).text().trim() {
                    b.error = Some("The description changed. Review it and try again.".into());
                } else {
                    match result.and_then(|d| b.append(d, cx)) {
                        Err(e) => {
                            b.error = Some(readable(
                                e,
                                "Couldn’t draft tasks. Try again or add tasks manually.",
                            ))
                        }
                        Ok(()) => {
                            b.prompt.update(cx, |f, cx| f.set_text(String::new(), cx));
                            b.scroll = ScrollHandle::new();
                            if let Some(editor) = &mut this.schedule.editor {
                                editor.picker.page = Page::Build;
                            }
                        }
                    }
                }
                cx.notify();
            });
        })
        .detach();
    }

    fn save_template(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        let library = &mut self.schedule.templates;
        let Some(b) = library.builder.as_mut() else {
            return;
        };
        if b.work != Work::Idle {
            return;
        }
        let draft = b.draft(cx);
        let original = library
            .entries
            .iter()
            .find(|t| t.is_default)
            .map(|t| t.id.clone());
        let name_issue = if !super::tasks::line(&draft.name) {
            Some(if draft.name.is_empty() {
                "Name this checklist."
            } else {
                "Use one line of up to 160 characters."
            })
        } else if library
            .entries
            .iter()
            .any(|t| t.title().trim().to_lowercase() == draft.name.to_lowercase())
        {
            Some("That name is already in use. Choose another name.")
        } else {
            None
        };
        if let Some(message) = name_issue {
            b.flag(b.name.clone(), message, win, cx);
            return;
        }
        let validation = if b.original && original.is_none() {
            Err("Reload the original checklist or clear the option.")
        } else {
            draft.validate()
        };
        if let Err(message) = validation {
            b.error = Some(message.to_owned());
            cx.notify();
            return;
        }
        let base = if b.original { original } else { None };
        let owner = b.owner.clone();
        b.work = Work::Saving;
        b.error = None;
        win.dismiss_virtual_keyboard();
        cx.notify();
        let fallback = "Couldn’t verify the save. Check the template list before trying again.";
        cx.spawn(async move |entity, cx| {
            let result = api::save_template(draft, base).await;
            let _ = entity.update(cx, |this, cx| {
                let library = &mut this.schedule.templates;
                let active = library
                    .builder
                    .as_ref()
                    .is_some_and(|b| b.owner == owner && b.work == Work::Saving);
                match result {
                    Ok(saved) => {
                        library.pending = None;
                        library.entries.retain(|t| t.id != saved.id);
                        let at = usize::from(library.entries.first().is_some_and(|t| t.is_default));
                        library.entries.insert(at, saved.clone());
                        if active {
                            library.builder = None;
                            if let Some(editor) = &mut this.schedule.editor
                                && editor.date == owner
                                && editor.picker.open
                                && editor.picker.page == Page::Build
                            {
                                editor.picker.selected = Some(saved);
                                editor.picker.open = false;
                                editor.picker.page = Page::Library;
                            }
                        }
                    }
                    Err(message) if active => {
                        if let Some(b) = &mut library.builder {
                            b.work = Work::Idle;
                            b.error = Some(readable(message, fallback));
                        }
                    }
                    Err(_) => {}
                }
                cx.notify();
            });
        })
        .detach();
    }

    pub(super) fn render_builder(&self, page: Page, b: &Builder, cx: &mut Context<Self>) -> Div {
        let title = match page {
            Page::Build => "New checklist",
            Page::Presets => "Add a preset",
            Page::Describe => "Describe tasks",
            Page::Task if b.form.as_ref().is_some_and(|f| f.index.is_some()) => "Edit task",
            Page::Task => "Add task",
            Page::Library => return div(),
        };
        let header = page_bar()
            .child(
                back_button(if page == Page::Build {
                    "Back to checklists"
                } else {
                    "Back to draft"
                })
                .on_click(cx.listener(|this, _, win, cx| this.template_back(win, cx))),
            )
            .child(page_title(title));
        let body = div().flex().flex_col().gap_2().px_4().pb_4();
        let body =
            if b.work == Work::Saving {
                body.child(label("Saving checklist…", 15., MUTED).py_3())
            } else {
                match page {
                    Page::Build => self.build_page(body, b, cx),
                    Page::Presets => {
                        body.children(PRESETS.iter().enumerate().map(
                            |(i, (name, details, tasks))| {
                                row(
                                    ("preset", i),
                                    name,
                                    &format!("{} tasks · {details}", tasks.len()),
                                )
                                .on_click(
                                    cx.listener(move |this, _, win, cx| {
                                        this.add_preset(i, win, cx)
                                    }),
                                )
                            },
                        ))
                        .children(error_label(b))
                    }
                    Page::Describe => self.prompt_page(body, b, cx),
                    Page::Task => {
                        if let Some(form) = &b.form {
                            body.child(self.task_form(form, b, cx))
                        } else {
                            body
                        }
                    }
                    Page::Library => body,
                }
            };
        div().flex().flex_col().child(header).child(body)
    }

    fn prompt_page(&self, mut body: Div, b: &Builder, cx: &mut Context<Self>) -> Div {
        let ready = b.work == Work::Idle;
        body = body.child(b.field("What should the installer collect?", b.prompt.clone()));
        #[cfg(target_family = "wasm")]
        {
            body = body.child(self.draft_audio(b, cx));
        }
        let action = if b.work == Work::Drafting {
            "Drafting…"
        } else if b.tasks.is_empty() {
            "Draft tasks"
        } else {
            "Add to draft"
        };
        let guidance = "AI processes your request. Leave out customer details. Review the tasks before saving.";
        body.children(error_label(b))
            .child(
                primary("generate-template", action, ready).when(ready, |s| {
                    s.on_click(cx.listener(|this, _, win, cx| this.generate_tasks(win, cx)))
                }),
            )
            .child(label(guidance, 13., MUTED).line_height(px(19.)))
    }

    fn build_page(&self, mut body: Div, b: &Builder, cx: &mut Context<Self>) -> Div {
        let count = b.tasks.len();
        if let Some((_, task)) = &b.removed {
            body = body.child(
                div()
                    .flex()
                    .items_center()
                    .gap_2()
                    .child(
                        label(format!("Removed “{}”", task.title), 14., MUTED)
                            .line_height(px(19.))
                            .flex_1()
                            .min_w_0(),
                    )
                    .child(
                        button("undo-task", "Undo removal")
                            .px_2()
                            .child(label("Undo", 14., LINK))
                            .on_click(cx.listener(|this, _, _, cx| {
                                if let Some(b) = &mut this.schedule.templates.builder
                                    && let Some((index, task)) = b.removed.take()
                                {
                                    b.tasks.insert(index.min(b.tasks.len()), task);
                                    cx.notify();
                                }
                            })),
                    ),
            );
        }
        if count == 0 {
            return body
                .child(
                    row(
                        "use-preset",
                        "Use a preset",
                        "Device, roof, meter cabinet or heat pump",
                    )
                    .on_click(cx.listener(|this, _, win, cx| {
                        this.show_template_page(Page::Presets, win, cx)
                    })),
                )
                .child(
                    row(
                        "describe-tasks",
                        "Describe tasks",
                        if cfg!(target_family = "wasm") {
                            "Speak or type a request for AI to draft"
                        } else {
                            "Type a request for AI to draft"
                        },
                    )
                    .on_click(cx.listener(|this, _, win, cx| {
                        this.show_template_page(Page::Describe, win, cx)
                    })),
                )
                .child(
                    row("add-task", "Add a task", "Photo, text, choice or to-do")
                        .on_click(cx.listener(|this, _, win, cx| this.open_task(None, win, cx))),
                );
        }
        let required = b.tasks.iter().filter(|t| t.required).count();
        let noun = if count == 1 { "task" } else { "tasks" };
        body = body
            .child(b.field("Checklist name", b.name.clone()))
            .when(
                self.schedule.templates.entries.iter().any(|t| t.is_default),
                |s| {
                    s.child(
                        toggle("base-original", "Include Reonic Hackathon", b.original).on_click(
                            cx.listener(|this, _, _, cx| {
                                if let Some(builder) = &mut this.schedule.templates.builder {
                                    builder.original = !builder.original;
                                    cx.notify();
                                }
                            }),
                        ),
                    )
                    .when(b.original, |s| {
                        s.child(
                            label(
                                "Your tasks follow the original checklist for the selected trade.",
                                13.,
                                MUTED,
                            )
                            .line_height(px(18.)),
                        )
                    })
                },
            )
            .child(
                label(
                    format!("{count} custom {noun} · {required} required"),
                    13.,
                    MUTED,
                )
                .pt_1(),
            )
            .child(
                div()
                    .flex()
                    .flex_col()
                    .children(b.tasks.iter().enumerate().map(|(i, t)| {
                        let description = format!(
                            "{} · {}",
                            t.kind.label(),
                            if t.required { "Required" } else { "Optional" }
                        );
                        row(("draft-task", i), &t.title, &description).on_click(
                            cx.listener(move |this, _, win, cx| this.open_task(Some(i), win, cx)),
                        )
                    })),
            );
        if count < MAX_TASKS {
            body = body.child(
                div()
                    .flex()
                    .items_center()
                    .gap_1()
                    .border_t_1()
                    .border_color(rgb(LINE))
                    .child(
                        button("add-task", "Add a task")
                            .flex_1()
                            .justify_center()
                            .rounded_md()
                            .hover(|s| s.bg(rgb(TINT)))
                            .child(label("+ Task", 14., LINK))
                            .on_click(
                                cx.listener(|this, _, win, cx| this.open_task(None, win, cx)),
                            ),
                    )
                    .children(
                        [("Presets", Page::Presets), ("Describe", Page::Describe)].map(
                            |(title, page)| {
                                button(title, title)
                                    .flex_1()
                                    .justify_center()
                                    .rounded_md()
                                    .hover(|s| s.bg(rgb(TINT)))
                                    .child(label(title, 14., LINK))
                                    .on_click(cx.listener(move |this, _, win, cx| {
                                        this.show_template_page(page, win, cx)
                                    }))
                            },
                        ),
                    ),
            );
        }
        let note =
            "This template is shared on this schedule. Keep customer details in the appointment.";
        body.children(error_label(b))
            .child(label(note, 13., MUTED).line_height(px(18.)))
            .child(
                primary("save-template", "Save and use", true)
                    .on_click(cx.listener(|this, _, win, cx| this.save_template(win, cx))),
            )
    }
}

fn error_label(b: &Builder) -> Option<Div> {
    b.error
        .as_ref()
        .map(|text| label(text.clone(), 14., 0x9b2518).line_height(px(20.)))
}

pub(super) fn readable(message: String, fallback: &str) -> String {
    if message.is_empty()
        || message.len() > 180
        || message.contains(['{', '<'])
        || message.starts_with("Invalid response")
        || message.starts_with("Visit API returned HTTP ")
        || message == "Network unavailable"
    {
        fallback.to_owned()
    } else {
        message
    }
}
