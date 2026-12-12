//! Convert reviewed tasks to the public checklist format. The server validates
//! completion and conditions for both custom and original blocks.
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::HashSet;

pub(super) const MAX_TASKS: usize = 80;
pub(super) type Result<T> = std::result::Result<T, &'static str>;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum TaskField {
    Title,
    Photos,
    Choices,
    Instructions,
}

pub(super) type TaskResult<T> = std::result::Result<T, (TaskField, &'static str)>;

#[derive(Debug, Clone, Copy, PartialEq, Deserialize, Serialize)]
pub(crate) enum Kind {
    Image,
    Freetext,
    Radio,
    Checkbox,
}

impl Kind {
    pub(super) const ALL: [Kind; 4] = [Self::Image, Self::Freetext, Self::Radio, Self::Checkbox];

    pub(super) fn label(self) -> &'static str {
        match self {
            Self::Image => "Photo",
            Self::Freetext => "Text",
            Self::Radio => "Choice",
            Self::Checkbox => "To-do",
        }
    }
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Task {
    pub title: String,
    pub description: String,
    #[serde(rename = "type")]
    pub kind: Kind,
    pub required: bool,
    pub options: Vec<String>,
    pub max_attachments: usize,
}

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Draft {
    pub name: String,
    pub tasks: Vec<Task>,
}

pub(super) fn line(value: &str) -> bool {
    !value.trim().is_empty()
        && value.encode_utf16().count() <= 160
        && !value.chars().any(char::is_control)
}

impl Task {
    pub(super) fn new(kind: Kind, title: &str) -> Self {
        Self {
            title: title.into(),
            description: String::new(),
            kind,
            required: true,
            options: if kind == Kind::Radio {
                vec!["Yes".into(), "No".into()]
            } else {
                vec![]
            },
            max_attachments: usize::from(kind == Kind::Image),
        }
    }

    fn validate(&self) -> TaskResult<()> {
        if !line(&self.title) {
            return Err((
                TaskField::Title,
                if self.title.trim().is_empty() {
                    "Enter a task title."
                } else {
                    "Use one line of up to 160 characters."
                },
            ));
        }
        if self.description.encode_utf16().count() > 1500 {
            return Err((
                TaskField::Instructions,
                "Use up to 1,500 characters for instructions.",
            ));
        }
        let count = self.options.len();
        if count > 30 || self.options.iter().any(|o| !line(o)) {
            return Err((
                TaskField::Choices,
                "Use up to 30 choices of 1 to 160 characters each.",
            ));
        }
        let mut distinct = HashSet::new();
        if self
            .options
            .iter()
            .any(|o| !distinct.insert(o.trim().to_lowercase()))
        {
            return Err((TaskField::Choices, "Remove the duplicate choice."));
        }
        if (self.kind == Kind::Radio && count < 2) || (self.kind == Kind::Checkbox && count == 1) {
            return Err((
                TaskField::Choices,
                "Enter at least two choices, one per line.",
            ));
        }
        if matches!(self.kind, Kind::Image | Kind::Freetext) && count != 0 {
            return Err((
                TaskField::Choices,
                "Only choices and to-dos can have options.",
            ));
        }
        if !(if self.kind == Kind::Image {
            (1..=50).contains(&self.max_attachments)
        } else {
            self.max_attachments == 0
        }) {
            return Err((TaskField::Photos, "Check how many photos this task allows."));
        }
        Ok(())
    }

    pub(super) fn copies(&self, count: usize) -> TaskResult<Vec<Self>> {
        if count == 0 || count > MAX_TASKS || (count != 1 && self.kind != Kind::Image) {
            return Err((TaskField::Photos, "Enter a photo count from 1 to 80."));
        }
        self.validate()?;
        if count == 1 {
            return Ok(vec![self.clone()]);
        }
        (1..=count)
            .map(|i| {
                let title = format!("{} · {i}/{count}", self.title);
                if !line(&title) {
                    return Err((
                        TaskField::Title,
                        "Shorten the title to leave room for photo numbers.",
                    ));
                }
                Ok(Self {
                    title,
                    ..self.clone()
                })
            })
            .collect()
    }

    fn item(&self, id: &str) -> Value {
        let mut item =
            json!({"id":id,"type":self.kind,"title":self.title,"description":self.description});
        match self.kind {
            Kind::Freetext => {
                item["required"] = json!(self.required);
                item["isSingleLine"] = json!(false);
                item["rows"] = json!(3);
            }
            Kind::Image => {
                item["parts"] = json!([{"id":format!("{id}-image"), "title":self.title,"description":self.description,
                    "required":self.required,"allowedAttachmentType":"Image","maxAttachments":self.max_attachments}]);
            }
            Kind::Radio | Kind::Checkbox => {
                if self.kind == Kind::Radio {
                    item["required"] = json!(self.required);
                    item["isDropdown"] = json!(false);
                }
                let mut options = self.options.clone();
                if options.is_empty() {
                    options.push("Done".into());
                }
                item["parts"] = Value::Array(
                    options
                        .into_iter()
                        .enumerate()
                        .map(|(i, text)| {
                            let mut part = json!({"id":format!("{id}-{i}"),"text":text.trim()});
                            if self.kind == Kind::Checkbox {
                                part["required"] = json!(self.required);
                            }
                            part
                        })
                        .collect(),
                );
            }
        }
        item
    }
}

impl Draft {
    pub(crate) fn validate(&self) -> Result<()> {
        if !line(&self.name) {
            return Err("Give the checklist a name of 1 to 160 characters.");
        }
        if self.tasks.is_empty() {
            return Err("Add a task before saving.");
        }
        if self.tasks.len() > MAX_TASKS {
            return Err("A checklist can include up to 80 custom tasks.");
        }
        self.tasks
            .iter()
            .try_for_each(Task::validate)
            .map_err(|(_, message)| message)
    }

    pub(crate) fn payload(&self, original: Option<Value>, stamp: u128) -> Result<Value> {
        self.validate()?;
        let mut checklist = original.unwrap_or_else(|| json!({"type":"h360Offer","blocks":[]}));
        let name = self.name.trim();
        checklist["name"] = json!(name);
        let blocks = checklist["blocks"]
            .as_array_mut()
            .ok_or("Couldn’t load the original checklist.")?;
        let items: Vec<_> = self
            .tasks
            .iter()
            .enumerate()
            .map(|(i, t)| t.item(&format!("custom-{stamp:x}-{i}")))
            .collect();
        blocks.push(json!({"name":"Site work","textColor":"#071b71","backgroundColor":"#eef4ff",
            "segments":[{"name":"Tasks","textColor":"#071b71","backgroundColor":"#eef4ff","items":items}]}));
        Ok(json!({"name":name,"checklist":checklist}))
    }
}

pub(super) const PRESETS: [(&str, &str, &[(Kind, &str)]); 4] = [
    (
        "Device check",
        "Type plate, model, serial number",
        &[
            (Kind::Image, "Type plate"),
            (Kind::Freetext, "Manufacturer and model"),
            (Kind::Freetext, "Serial number"),
            (Kind::Checkbox, "Check access for servicing"),
        ],
    ),
    (
        "Roof survey",
        "Roof surfaces, covering, obstacles",
        &[
            (Kind::Image, "Roof overview"),
            (Kind::Image, "Roof covering close-up"),
            (Kind::Freetext, "Usable dimensions and units"),
            (Kind::Radio, "Visible obstacles?"),
        ],
    ),
    (
        "Meter cabinet",
        "Overview, meter ID, readings",
        &[
            (Kind::Image, "Cabinet overview"),
            (Kind::Image, "Meter ID and display"),
            (Kind::Freetext, "Meter number"),
            (Kind::Freetext, "Meter reading and unit"),
        ],
    ),
    (
        "Heat pump survey",
        "Heating system, locations, pipe route",
        &[
            (Kind::Image, "Existing heating system"),
            (Kind::Image, "Proposed outdoor location"),
            (Kind::Image, "Proposed indoor location"),
            (Kind::Freetext, "Pipe route and available space"),
        ],
    ),
];

pub(super) fn preset(index: usize) -> Draft {
    let (name, _, entries) = PRESETS[index];
    Draft {
        name: name.into(),
        tasks: entries
            .iter()
            .map(|(kind, title)| Task::new(*kind, title))
            .collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn presets_keep_distinct_tasks_and_fit_the_same_operator_workbook() {
        for i in 0..PRESETS.len() {
            let draft = preset(i);
            let payload = draft.payload(None, 17).unwrap();
            let raw = &payload["checklist"]["blocks"][0]["segments"][0]["items"];
            assert_eq!(raw.as_array().unwrap().len(), draft.tasks.len());
            let checklist = serde_json::from_value(
                json!({"checklist":payload["checklist"],"items":{},"flags":[]}),
            )
            .unwrap();
            let mut visit = crate::visit::Visit::default();
            visit.apply_checklist(checklist);
            assert_eq!(visit.items.len(), 4);
            assert!(
                visit
                    .items
                    .iter()
                    .all(|i| i.required == 1 && i.missing_required == 1)
            );
            assert_eq!(
                visit
                    .items
                    .iter()
                    .map(|t| &t.id)
                    .collect::<HashSet<_>>()
                    .len(),
                4
            );
        }
    }

    #[test]
    fn adding_to_the_hackathon_original_preserves_every_prior_block_and_condition() {
        let original: Value = serde_json::from_str(include_str!(
            "../../../datasets/checklist/checklist.example.en.json"
        ))
        .unwrap();
        let data = preset(1).payload(Some(original.clone()), 17).unwrap();
        let base = original["blocks"].as_array().unwrap();
        let all = data["checklist"]["blocks"].as_array().unwrap();
        assert_eq!(&all[..base.len()], base);
        assert_eq!(all.len(), base.len() + 1);
        assert_eq!(data["checklist"]["type"], original["type"]);
        assert_eq!(data["checklist"]["name"], "Roof survey");
    }

    #[test]
    fn numbered_photos_are_separate_targets_and_optional_tasks_stay_optional() {
        let photo = Task::new(Kind::Image, "Meter");
        let mut tasks = photo.copies(3).unwrap();
        assert!(photo.copies(0).is_err());
        assert!(photo.copies(81).is_err());
        let mut choice = Task::new(Kind::Radio, "Cable duct present?");
        choice.required = false;
        tasks.push(choice);
        let mut todo = Task::new(Kind::Checkbox, "Inspect");
        todo.options = vec!["A".into(), "B".into()];
        tasks.push(todo);
        let data = Draft {
            name: "Meter visit".into(),
            tasks,
        }
        .payload(None, 93)
        .unwrap();
        let fields = &data["checklist"]["blocks"][0]["segments"][0]["items"];
        assert_ne!(fields[0]["parts"][0]["id"], fields[1]["parts"][0]["id"]);
        assert_eq!(fields[2]["parts"][0]["title"], "Meter · 3/3");
        assert_eq!(fields[2]["parts"][0]["maxAttachments"], 1);
        assert_eq!(fields[3]["required"], false);
        assert_eq!(fields[3]["parts"][0]["text"], "Yes");
        assert_eq!(fields[4]["parts"][1]["required"], true);
    }

    #[test]
    fn only_a_single_set_of_custom_tasks_can_skip_the_directory() {
        let mut draft = preset(0);
        draft.tasks[0].required = false;
        draft.tasks[0].title = "Photo of a roof tile".into();
        let data = draft.payload(None, 17).unwrap();
        let mut visit = crate::visit::Visit::default();
        visit.apply_checklist(
            serde_json::from_value(json!({"checklist":data["checklist"],"items":{},"flags":[]}))
                .unwrap(),
        );
        assert!(!visit.single_task_list());
        visit.template_name = Some(draft.name);
        assert!(visit.single_task_list());
        assert!(visit.items[0].optional_prompt());
        assert!(!visit.items[1].optional_prompt());
        assert_eq!(
            crate::checklist_fields::detail_title(&visit.items[0]),
            "Photo of a roof tile"
        );
        visit.items[0].status = crate::visit::Status::Filled;
        assert!(!visit.items[0].optional_prompt());
        visit.items[1].section = "Another section".into();
        assert!(!visit.single_task_list());
        visit.items[1].section = visit.items[0].section.clone();
        visit.items[0].id = "original-item".into();
        assert!(!visit.single_task_list());
    }

    #[test]
    fn report_the_field_that_needs_correction() {
        let mut task = Task::new(Kind::Radio, "");
        assert_eq!(task.validate().unwrap_err().0, TaskField::Title);
        task.title = "Service access?".into();
        task.options = vec!["Ja".into(), " ja ".into()];
        assert_eq!(
            task.validate().unwrap_err(),
            (TaskField::Choices, "Remove the duplicate choice.")
        );
        task.options[1] = "Nein".into();
        assert!(task.validate().is_ok());
        task.description = "a".repeat(1501);
        assert_eq!(task.validate().unwrap_err().0, TaskField::Instructions);
        assert_eq!(
            Task::new(Kind::Image, "Roof").copies(0).unwrap_err().0,
            TaskField::Photos
        );
    }

    #[test]
    fn reject_empty_tasks_duplicate_options_and_unrepresentable_ai_responses() {
        let mut d = Draft {
            name: "Inspection".into(),
            tasks: vec![],
        };
        assert!(d.payload(None, 1).is_err());
        d.tasks.push(Task::new(Kind::Radio, " "));
        assert!(d.payload(None, 1).is_err());
        d.tasks[0].title = "Okay?".into();
        d.tasks[0].options = vec!["Yes".into(), " YES ".into()];
        assert!(d.payload(None, 1).is_err());
        d.tasks[0].options = vec!["Yes".into()];
        assert!(d.payload(None, 1).is_err());
        d.tasks[0].options = vec!["Yes".into(), "No".into()];
        assert!(d.payload(None, 1).is_ok());
        assert!(
            serde_json::from_value::<Draft>(json!({"name":"Check","tasks":[{"type":"Signature"}]}))
                .is_err()
        );
        assert!(
            serde_json::from_value::<Draft>(json!({"name":"Check","tasks":[],"saved":true}))
                .is_err()
        );
    }
}
