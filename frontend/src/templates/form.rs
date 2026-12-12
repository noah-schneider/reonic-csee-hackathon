//! Edit one pending task at a time. Back leaves the task list unchanged.
use super::builder::{Builder, input, primary, toggle};
use super::tasks::{Kind, MAX_TASKS, Task, TaskField, TaskResult};
use super::{INK, LINK, Landing, MUTED, Page, TINT, button, div, label, rgb};
use crate::field_input::FieldInput;
use gpui::{Context, Div, Entity, Window, prelude::*};

pub(super) struct Form {
    pub index: Option<usize>,
    target: usize,
    kind: Kind,
    title: Entity<FieldInput>,
    instructions: Entity<FieldInput>,
    choices: Entity<FieldInput>,
    count: Entity<FieldInput>,
    required: bool,
    group: bool,
    initial_limit: usize,
}

impl Form {
    fn new(index: Option<usize>, task: &Task, cx: &mut Context<Landing>) -> Self {
        let options = if task.options.is_empty() {
            "Yes\nNo".to_owned()
        } else {
            task.options.join("\n")
        };
        Self {
            index,
            target: index.unwrap_or(0),
            kind: task.kind,
            title: input("Task title", "What needs checking?", &task.title, 1, cx),
            instructions: input(
                "Instructions",
                "What should the installer look for?",
                &task.description,
                2,
                cx,
            ),
            choices: input("Choices", "One option per line", &options, 3, cx),
            count: input("Number of photos", "1", "1", 1, cx),
            required: task.required,
            group: task.kind == Kind::Checkbox && !task.options.is_empty(),
            initial_limit: task.max_attachments.max(1),
        }
    }

    fn has_options(&self) -> bool {
        self.kind == Kind::Radio || (self.kind == Kind::Checkbox && self.group)
    }

    fn read(&self, cx: &gpui::App) -> TaskResult<Vec<Task>> {
        let copies = if self.kind == Kind::Image && self.index.is_none() {
            self.count
                .read(cx)
                .text()
                .trim()
                .parse::<usize>()
                .unwrap_or_default()
        } else {
            1
        };
        let task = Task {
            title: self.title.read(cx).text().trim().to_owned(),
            kind: self.kind,
            description: self.instructions.read(cx).text().trim().to_owned(),
            options: if self.has_options() {
                self.choices
                    .read(cx)
                    .text()
                    .lines()
                    .map(str::trim)
                    .filter(|v| !v.is_empty())
                    .map(str::to_owned)
                    .collect()
            } else {
                vec![]
            },
            required: self.required,
            max_attachments: if self.kind == Kind::Image {
                self.initial_limit
            } else {
                0
            },
        };
        task.copies(copies)
    }
}

impl Landing {
    pub(super) fn open_task(
        &mut self,
        index: Option<usize>,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let Some(builder) = self.schedule.templates.builder.as_mut() else {
            return;
        };
        let task = if let Some(i) = index {
            let Some(t) = builder.tasks.get(i) else {
                return;
            };
            t.clone()
        } else {
            Task::new(Kind::Image, "")
        };
        builder.form = Some(Form::new(index, &task, cx));
        self.show_template_page(Page::Task, win, cx);
    }

    fn apply_task(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        let Some(builder) = self.schedule.templates.builder.as_mut() else {
            return;
        };
        let Some(form) = builder.form.as_ref() else {
            return;
        };
        let result = form.read(cx).and_then(|tasks| {
            if builder.tasks.len() + tasks.len() - usize::from(form.index.is_some()) > MAX_TASKS {
                Err((
                    TaskField::Photos,
                    "Up to 80 tasks fit in one checklist. Reduce the photo count.",
                ))
            } else {
                Ok(tasks)
            }
        });
        match result {
            Err((field, message)) => {
                let input = match field {
                    TaskField::Title => &form.title,
                    TaskField::Photos => &form.count,
                    TaskField::Choices => &form.choices,
                    TaskField::Instructions => &form.instructions,
                };
                builder.flag(input.clone(), message, win, cx);
                return;
            }
            Ok(tasks) => {
                if let Some(i) = form.index {
                    if i >= builder.tasks.len() || form.target >= builder.tasks.len() {
                        return;
                    }
                    builder.tasks.remove(i);
                    builder
                        .tasks
                        .insert(form.target, tasks.into_iter().next().unwrap());
                } else {
                    builder.tasks.extend(tasks);
                }
            }
        }
        builder.removed = None;
        builder.form = None;
        self.show_template_page(Page::Build, win, cx);
    }

    pub(super) fn task_form(&self, form: &Form, builder: &Builder, cx: &mut Context<Self>) -> Div {
        let len = builder.tasks.len();
        let types = div().flex().gap_1().child(
            div()
                .w_full()
                .flex()
                .bg(rgb(crate::PAPER))
                .border_1()
                .border_color(rgb(crate::LINE))
                .rounded_lg()
                .p_1()
                .children(Kind::ALL.into_iter().enumerate().map(|(i, kind)| {
                    let selected = form.kind == kind;
                    button(("task-type", i), kind.label())
                        .aria_selected(selected)
                        .flex_1()
                        .justify_center()
                        .rounded_md()
                        .when(selected, |s| {
                            s.bg(rgb(crate::WHITE)).border_color(rgb(crate::BLUE))
                        })
                        .child(label(kind.label(), 14., if selected { LINK } else { INK }))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            if let Some(b) = &mut this.schedule.templates.builder
                                && let Some(f) = &mut b.form
                            {
                                f.kind = kind;
                                b.invalid = None;
                                cx.notify();
                            }
                        }))
                })),
        );
        let editing = form.index.is_some();
        let action = if editing { "Apply changes" } else { "Add task" };
        div()
            .flex()
            .flex_col()
            .gap_2()
            .child(types)
            .child(builder.field("Task", form.title.clone()))
            .when(form.kind == Kind::Image && !editing, |s| {
                s.child(builder.field("Photos · one task per photo", form.count.clone()))
            })
            .when(form.has_options(), |s| {
                s.child(builder.field("Choices · one per line", form.choices.clone()))
            })
            .child(builder.field("Instructions · optional", form.instructions.clone()))
            .child(
                toggle(
                    "required-task",
                    if form.group && form.kind == Kind::Checkbox {
                        "Require every option"
                    } else {
                        "Required"
                    },
                    form.required,
                )
                .on_click(cx.listener(|this, _, _, cx| {
                    if let Some(form) = this
                        .schedule
                        .templates
                        .builder
                        .as_mut()
                        .and_then(|b| b.form.as_mut())
                    {
                        form.required = !form.required;
                        cx.notify();
                    }
                })),
            )
            .when(editing && len > 1, |s| {
                s.child(
                    div()
                        .flex()
                        .items_center()
                        .gap_2()
                        .child(
                            label(format!("Position {} of {len}", form.target + 1), 14., MUTED)
                                .flex_1()
                                .min_w_0(),
                        )
                        .children([("Up", false), ("Down", true)].map(|(text, down)| {
                            let enabled = if down {
                                form.target + 1 < len
                            } else {
                                form.target > 0
                            };
                            button(text, format!("Move task {}", text.to_lowercase()))
                                .px_2()
                                .rounded_md()
                                .bg(rgb(TINT))
                                .child(label(text, 14., LINK))
                                .when(!enabled, |s| {
                                    s.opacity(0.45).cursor_default().tab_stop(false)
                                })
                                .when(enabled, |s| {
                                    s.on_click(cx.listener(move |this, _, _, cx| {
                                        if let Some(form) = this
                                            .schedule
                                            .templates
                                            .builder
                                            .as_mut()
                                            .and_then(|b| b.form.as_mut())
                                        {
                                            form.target = if down {
                                                (form.target + 1).min(len - 1)
                                            } else {
                                                form.target.saturating_sub(1)
                                            };
                                            cx.notify();
                                        }
                                    }))
                                })
                        })),
                )
            })
            .child(
                div()
                    .flex()
                    .gap_2()
                    .items_center()
                    .when_some(form.index, |s, index| {
                        s.child(
                            button("drop-task", "Remove task")
                                .px_2()
                                .child(label("Remove", 14., 0x9b2518))
                                .on_click(cx.listener(move |this, _, win, cx| {
                                    if let Some(b) = &mut this.schedule.templates.builder
                                        && index < b.tasks.len()
                                    {
                                        b.removed = Some((index, b.tasks.remove(index)));
                                        b.form = None;
                                        this.show_template_page(Page::Build, win, cx);
                                    }
                                })),
                        )
                    })
                    .child(
                        primary("apply-task", action, true)
                            .flex_1()
                            .on_click(cx.listener(|this, _, win, cx| this.apply_task(win, cx))),
                    ),
            )
    }
}
