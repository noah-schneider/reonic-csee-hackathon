//! A short phone check before leaving site. The full directory stays in template order.
use std::collections::HashMap;

use gpui::{Context, Div, FontWeight, Stateful, div, prelude::*, px, rgb};

use crate::{
    INK, LINE, Landing, MUTED, TINT, WHITE, button,
    checklist::is_open,
    checklist_fields::detail_title,
    checklist_navigation::{Page, section_name},
    heading, icon, label, text_style,
    visit::{AnswerControl, Item, PhotoSlot, Status},
};

/// The warning orange of the priority banner.
const URGENT_BG: u32 = 0xfff3e5;
const URGENT_TEXT: u32 = 0x85420a;

const LINK: u32 = 0x2350c8;
const DONE: u32 = 0x166a30;
const CAMERA: &[u8] = include_bytes!("../assets/icons/camera.svg");
const NEXT: &[u8] = include_bytes!("../assets/icons/chevron-right.svg");
const LIST: &[u8] = include_bytes!("../assets/icons/clipboard-list.svg");

pub(super) fn outstanding(item: &Item) -> bool {
    item.missing_required > 0 || is_open(item.status)
}

fn missing_photo(item: &Item) -> Option<&PhotoSlot> {
    item.slots
        .iter()
        .find(|s| s.required && item.slot_files(s).is_empty())
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Group {
    Required,
    Review,
    Site,
    Grid,
    Other,
}

impl Group {
    fn of(item: &Item) -> Self {
        if item.status == Status::Conflict {
            return Self::Review;
        }
        if item.missing_required > 0 {
            return Self::Required;
        }
        // Keep conflicts visible even when the underlying field is optional.
        if item.required > 0 {
            return Self::Review;
        }
        // Meter details belong with the readings even on the registration form.
        if item.group.as_deref() == Some("Meter information")
            || item.title.starts_with("Photo of meter ")
            || item.title == "Photo of the service connection box"
            || item.title == "Roof pitch"
        {
            Self::Site
        } else if item.trade == "Step 1 - Grid operator registration" {
            Self::Grid
        } else if !item.slots.is_empty()
            || matches!(
                crate::Trade::section(&item.section),
                Some((crate::Trade::HeatPump, _))
            )
        {
            Self::Site
        } else {
            Self::Other
        }
    }
}

#[derive(Clone)]
pub(super) struct Departure {
    // Answers can reveal or hide conditional fields. Only retain IDs, never positions or answers.
    seen: HashMap<String, Group>,
    featured: Option<String>,
    expanded: [bool; 3],
}

impl Departure {
    pub(super) fn new(items: &[Item]) -> Self {
        let mut page = Self {
            seen: HashMap::new(),
            featured: items
                .iter()
                .find(|i| {
                    i.status != Status::Conflict
                        && !i.photos.is_empty()
                        && missing_photo(i).is_some()
                })
                .map(|i| i.id.clone()),
            expanded: [true, false, false],
        };
        page.remember(items);
        page
    }

    pub(super) fn remember(&mut self, items: &[Item]) {
        for item in items.iter().filter(|i| outstanding(i)) {
            let group = Group::of(item);
            self.seen.entry(item.id.clone()).or_insert(group);
        }
    }
}

fn count(n: usize, one: &str, many: &str) -> String {
    format!("{n} {}", if n == 1 { one } else { many })
}

#[derive(Default, Debug, PartialEq, Eq)]
struct Summary {
    missing: usize,
    photos: usize,
    reviews: usize,
}

impl Summary {
    fn new(items: &[Item]) -> Self {
        let mut summary = Self::default();
        for item in items.iter().filter(|i| outstanding(i)) {
            match Group::of(item) {
                Group::Required => {
                    summary.missing += item.missing_required;
                    if matches!(item.control, AnswerControl::Photos) {
                        summary.photos += item.missing_required;
                    }
                }
                Group::Review => summary.reviews += 1,
                _ => {}
            }
        }
        summary
    }

    fn status(&self) -> String {
        match (self.missing, self.reviews) {
            (0, 0) => "Required items complete".into(),
            (0, n) => format!("{n} to review"),
            (n, 0) => count(n, "required item open", "required items open"),
            (n, r) => format!("{n} required · {r} to review"),
        }
    }

    fn preview(&self, items: &[Item]) -> String {
        if self.missing == 0 && self.reviews == 0 {
            return self.status();
        }
        if self.missing + self.reviews <= 3 && (self.missing == 0 || self.reviews == 0) {
            let names = items
                .iter()
                .filter(|i| {
                    outstanding(i) && matches!(Group::of(i), Group::Required | Group::Review)
                })
                .map(|i| match i.title.as_str() {
                    "Photos of the roof surfaces" => "Roof photo",
                    "Photos of the current heating system"
                        if missing_photo(i).is_some_and(|s| s.title.starts_with("Nameplate")) =>
                    {
                        "Nameplate"
                    }
                    "Wall penetration, inside" => "Inside wall",
                    "Wall penetration, outside" => "Outside wall",
                    "Meter cabinet number" => "Meter cabinet number",
                    _ => detail_title(i),
                })
                .collect::<Vec<_>>()
                .join(" · ");
            if names.chars().count() <= 38 {
                return names;
            }
        }
        let mut kinds = Vec::new();
        if self.photos > 0 {
            kinds.push(count(self.photos, "photo", "photos"));
        }
        if self.missing > self.photos {
            kinds.push(count(self.missing - self.photos, "answer", "answers"));
        }
        if self.reviews > 0 {
            kinds.push(format!("{} to review", self.reviews));
        }
        kinds.join(" · ")
    }
}

/// Wrap a "2 photos · 1 retake" line only between its parts, never inside one.
fn keep_parts_whole(text: &str) -> String {
    text.split(" · ")
        .map(|part| part.replace(' ', "\u{a0}"))
        .collect::<Vec<_>>()
        .join(" · ")
}

pub(super) fn progress(items: &[Item]) -> String {
    let summary = Summary::new(items);
    let optional = items
        .iter()
        .filter(|item| {
            outstanding(item) && !matches!(Group::of(item), Group::Required | Group::Review)
        })
        .count();
    match (summary.missing, summary.reviews, optional) {
        (0, 0, 0) => "Complete".into(),
        (0, 0, n) => format!("Required complete · {n} optional"),
        (0, r, _) => format!("Required complete · {r} to review"),
        _ => summary.status(),
    }
}

impl Landing {
    pub(super) fn departure_link(&self, cx: &mut Context<Self>) -> Stateful<Div> {
        let summary = Summary::new(&self.visit.items);
        let mut preview = if summary.missing == 0 && summary.reviews == 0 {
            progress(&self.visit.items)
        } else {
            summary.preview(&self.visit.items)
        };
        let retakes = self.visit.retakes().len();
        if retakes > 0 {
            preview = format!("{preview} · {}", count(retakes, "retake", "retakes"));
        }
        let status = match (summary.missing, summary.reviews) {
            (0, 0) => None,
            (0, n) => Some(format!("{n} to review")),
            (n, _) => Some(format!("{n} required")),
        };
        let name = match &status {
            Some(status) => format!("Before leaving, {status}. {preview}"),
            None => format!("Before leaving, {preview}"),
        };
        // Required items or retakes would mean a second trip: show the card in warning orange.
        let urgent = summary.missing > 0 || retakes > 0;
        let accent = if urgent { URGENT_TEXT } else { LINK };
        button("departure", name)
            .my_2()
            .pl_3()
            .pr_1()
            .py_2()
            .gap_2()
            .rounded_lg()
            .bg(rgb(if urgent { URGENT_BG } else { TINT }))
            .child(
                div()
                    .flex()
                    .flex_col()
                    .flex_1()
                    .min_w_0()
                    .gap_1()
                    .child(text_style::section("Before leaving"))
                    .child(text_style::body(keep_parts_whole(&preview), MUTED)),
            )
            .when(status.is_none(), |s| {
                s.child(icon(include_bytes!("../assets/icons/check.svg"), 18., DONE))
            })
            .when_some(status, |s, text| {
                s.child(
                    text_style::action(text, accent)
                        .whitespace_nowrap()
                        .flex_shrink_0(),
                )
            })
            .child(icon(NEXT, 16., accent))
            .on_click(cx.listener(|this, _, win, cx| {
                this.checklist_page(Page::Departure(Departure::new(&this.visit.items)), win, cx)
            }))
    }

    /// Retakes and customer statements to check, beside the open checklist work.
    pub(super) fn has_site_checks(&self) -> bool {
        !self.visit.retakes().is_empty() || self.visit.unchecked_reports().next().is_some()
    }

    fn departure_status(&self) -> String {
        let mut parts = vec![progress(&self.visit.items)];
        let retakes = self.visit.retakes().len();
        if retakes > 0 {
            parts.push(count(retakes, "retake", "retakes"));
        }
        let reports = self.visit.unchecked_reports().count();
        if reports > 0 {
            parts.push(format!("{reports} reported"));
        }
        parts.join(" · ")
    }

    pub(super) fn departure_title(&self) -> Div {
        div()
            .flex()
            .flex_col()
            .flex_1()
            .min_w_0()
            .py_2()
            .child(heading(
                "page-title",
                "Before leaving",
                2,
                text_style::TITLE,
            ))
            .child(text_style::meta(self.departure_status()))
    }

    pub(super) fn departure_view(&self, page: &Departure, cx: &mut Context<Self>) -> Div {
        let items = &self.visit.items;
        let mut list = div().flex().flex_col().children(self.priority_link(cx));
        let decisions = &self.visit.decisions();
        let featured = items
            .iter()
            .position(|i| Some(&i.id) == page.featured.as_ref());
        if let Some(index) = featured {
            list = list.child(self.departure_photo(index, cx));
        }
        let rows = |group| {
            items.iter().enumerate().filter(move |(index, item)| {
                Some(*index) != featured
                    && !decisions.contains(index)
                    && !(item.was_conflict() && item.checked())
                    && page.seen.get(&item.id) == Some(&group)
            })
        };
        // Even a new appointment starts with the views that can only be taken here.
        let photos = rows(Group::Required).filter(|(_, i)| !i.slots.is_empty());
        let details = photos.clone().filter(|(_, i)| i.capture_title.is_some());
        let photos = details.chain(photos.filter(|(_, i)| i.capture_title.is_none()));
        let answers = rows(Group::Required).filter(|(_, i)| i.slots.is_empty());
        for (index, _) in photos.chain(answers).chain(rows(Group::Review)) {
            list = list.child(self.departure_row(index, true, cx));
        }
        // Only photos that cannot do their job and values nobody checked yet.
        list = list
            .children(self.retake_rows(cx))
            .children(self.reported_rows(cx));
        let groups: [(Group, &str, &[u8]); 3] = [
            (
                Group::Site,
                "Optional on site",
                include_bytes!("../assets/icons/map-pin.svg"),
            ),
            (Group::Grid, "Office · Grid registration", LIST),
            (
                Group::Other,
                "Other details",
                include_bytes!("../assets/icons/book-open.svg"),
            ),
        ];
        for (n, (group, title, symbol)) in groups.into_iter().enumerate() {
            let group_rows = rows(group);
            if group_rows.clone().next().is_none() {
                continue;
            }
            let left = group_rows.clone().filter(|(_, i)| outstanding(i)).count();
            let subtitle = if left == 0 {
                "Complete".to_string()
            } else {
                count(left, "optional item", "optional items")
            };
            let expanded = page.expanded[n];
            list = list.child(
                div().border_t_1().border_color(rgb(LINE)).child(
                    button(("departure-group", n), format!("{title}, {subtitle}"))
                        .aria_expanded(expanded)
                        .gap_3()
                        .py_3()
                        .w_full()
                        .child(icon(symbol, 19., INK))
                        .child(
                            div()
                                .flex()
                                .flex_col()
                                .flex_1()
                                .min_w_0()
                                .gap_1()
                                .child(text_style::section(title))
                                .child(text_style::meta(subtitle)),
                        )
                        .child(icon(
                            if expanded {
                                include_bytes!("../assets/icons/chevron-up.svg")
                            } else {
                                include_bytes!("../assets/icons/chevron-down.svg")
                            },
                            17.,
                            MUTED,
                        ))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            if let Page::Departure(page) = &mut this.checklist_state.page {
                                page.expanded[n] = !expanded;
                                cx.notify();
                            }
                        })),
                ),
            );
            if expanded {
                if group == Group::Site && !self.visit.priority_checks().is_empty() {
                    list = list.child(
                        label("Check these on site to avoid a return trip.", 14., MUTED)
                            .line_height(px(19.))
                            .pl_3()
                            .pb_2(),
                    );
                }
                for (index, _) in group_rows {
                    list = list.child(self.departure_row(index, false, cx));
                }
            }
        }
        if !items.iter().any(|i| page.seen.contains_key(&i.id)) && !self.has_site_checks() {
            list = list.child(text_style::body("No open checklist items", INK).py_4());
        }
        if items.iter().any(|i| is_open(i.status)) {
            list = list.child(
                button("all-open-fields", "All open fields in checklist order")
                    .w_full()
                    .justify_center()
                    .my_2()
                    .child(label("All open fields in checklist order", 14., LINK))
                    .on_click(cx.listener(|this, _, win, cx| this.show_open_fields(win, cx))),
            );
        }
        list.child(div().flex().justify_center().child(self.leave_button(cx)))
    }

    fn departure_photo(&self, index: usize, cx: &mut Context<Self>) -> Div {
        let item = &self.visit.items[index];
        let name = match item.title.as_str() {
            "Photos of the roof surfaces" => "Roof",
            _ => detail_title(item),
        };
        let filled = item.required - item.missing_required;
        let mut thumbnails = item.photos.iter().filter_map(|(name, files)| {
            files
                .iter()
                .find_map(|key| self.photo_answer_button(name, key, 72., cx))
        });
        let panel = div()
            .flex()
            .flex_col()
            .gap_3()
            .mt_3()
            .mb_2()
            .p_3()
            .rounded_xl()
            .bg(rgb(TINT));
        let title = text_style::section(format!("{name} · {filled} of {} photos", item.required));
        if !outstanding(item) {
            return panel
                .min_h(px(160.))
                .justify_center()
                .child(
                    div()
                        .flex()
                        .items_center()
                        .justify_between()
                        .child(title)
                        .child(icon(include_bytes!("../assets/icons/check.svg"), 18., DONE)),
                )
                .child(div().flex().flex_wrap().gap_2().children(thumbnails));
        }
        let Some(slot) = missing_photo(item).filter(|_| item.status != Status::Conflict) else {
            return self.departure_row(index, true, cx);
        };
        let thumbnail = thumbnails.next();
        let hint = match slot.title.as_str() {
            "Roof surfaces not to cover" => "Show which part of the roof needs to stay clear.",
            "Roof surfaces to cover" => "Photograph the area for the panels.",
            "Nameplate of the current heating system" => {
                "Take a close-up of the heating system nameplate."
            }
            "Current heating system" => "Take a wide shot of the heating system.",
            _ => &slot.title,
        };
        panel
            .child(
                div()
                    .flex()
                    .items_center()
                    .gap_3()
                    .children(thumbnail)
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .flex_1()
                            .min_w_0()
                            .gap_1()
                            .child(title)
                            .child(text_style::body(hint.to_owned(), MUTED)),
                    ),
            )
            .child(
                self.photo_action(index, slot, "Add missing photo", cx)
                    .w_full()
                    .min_h(px(48.))
                    .gap_2()
                    .justify_center()
                    .rounded_lg()
                    .bg(rgb(INK))
                    .child(icon(CAMERA, 19., WHITE))
                    .child(text_style::action("Add missing photo", WHITE)),
            )
            .when_some(item.reminder.as_ref(), |s, reminder| {
                s.child(label(reminder.label(), 14., crate::review::CONFLICT))
            })
    }

    fn departure_row(&self, index: usize, prominent: bool, cx: &mut Context<Self>) -> Div {
        let item = &self.visit.items[index];
        let photo = matches!(item.control, AnswerControl::Photos);
        let mut title = detail_title(item).to_owned();
        if crate::Trade::from_heading(&item.section).is_some()
            && self.visit.scope == crate::Scope::Both
        {
            title = format!("{} · {title}", section_name(&item.section));
        }
        if item.title == "Meter cabinet number" {
            title = "Meter cabinet".into();
        }
        let done = !outstanding(item);
        let conflict = item.status == Status::Conflict;
        let slot = missing_photo(item).or_else(|| {
            item.slots
                .first()
                .filter(|_| item.slots.len() == 1 && item.photos.is_empty())
        });
        let completed;
        let action = if let Some(reminder) = &item.reminder {
            reminder.label()
        } else if done {
            completed = if photo {
                "View photo".to_owned()
            } else {
                crate::checklist::answer(item)
            };
            &completed
        } else if conflict {
            "Resolve conflict"
        } else if let Some(slot) = slot {
            if item.capture_title.is_some() {
                "Add detail photo"
            } else if item.slots.len() > 1 {
                &slot.title
            } else {
                "Add photo"
            }
        } else if item.retake_needed() && photo {
            "Retake photo"
        } else if item.meter_capture() {
            "Check label"
        } else if photo {
            if item.slots.len() > 1 {
                "Check photos"
            } else {
                "Check photo"
            }
        } else if item.title == "Meter cabinet number" {
            "Enter cabinet number"
        } else if item.status == Status::NeedsHuman && item.missing_required == 0 {
            "Review"
        } else if item.choices().is_some() {
            "Choose answer"
        } else {
            "Add answer"
        };
        let row = if let Some(slot) = slot.filter(|_| !done && !conflict && item.reminder.is_none())
        {
            self.photo_action(index, slot, action, cx)
        } else {
            button(("departure-row", index), format!("{title}, {action}")).on_click(cx.listener(
                move |this, event, win, cx| {
                    let item = &this.visit.items[index];
                    if outstanding(item) {
                        this.start_review(index, win, cx);
                    } else if let Some(file) = item
                        .photos
                        .iter()
                        .find_map(|(_, files)| files.first())
                        .cloned()
                    {
                        this.open_photo_file(&file, win, cx);
                    } else {
                        this.open_source(index, item.title.clone(), event, win, cx);
                    }
                },
            ))
        };
        let color = if conflict || item.retake_needed() {
            crate::review::CONFLICT
        } else {
            MUTED
        };
        let symbol = if photo {
            CAMERA
        } else if crate::Trade::section(&item.section)
            == Some((crate::Trade::Solar, "Meter cabinet"))
        {
            include_bytes!("../assets/icons/meter.svg")
        } else {
            LIST
        };
        div()
            .flex()
            .flex_col()
            .when(prominent, |s| s.border_t_1().border_color(rgb(LINE)))
            .when(!prominent, |s| s.pl(px(31.)))
            .child(
                row.gap_2()
                    .w_full()
                    .rounded_md()
                    .hover(|s| s.bg(rgb(TINT)))
                    .when(prominent, |s| {
                        s.py_3().gap_3().child(icon(symbol, 19., INK))
                    })
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .flex_1()
                            .min_w_0()
                            .gap_1()
                            .child(
                                text_style::body(title, if done { MUTED } else { INK })
                                    .when(prominent, |s| s.font_weight(FontWeight::MEDIUM)),
                            )
                            .when(prominent, |s| {
                                s.child(text_style::meta_in(action.to_owned(), color).truncate())
                            }),
                    )
                    .when(!prominent && !done, |s| {
                        s.child(text_style::meta_in(action.to_owned(), color))
                    })
                    .when(done, |s| {
                        s.child(icon(include_bytes!("../assets/icons/check.svg"), 18., DONE))
                    })
                    .when(!done, |s| s.child(icon(NEXT, 16., MUTED))),
            )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{checklist::ChecklistState, visit::Visit};
    use serde_json::{Value, json};

    #[test]
    fn the_preview_wraps_between_parts_only() {
        assert_eq!(
            keep_parts_whole("5 photos · 1 to review · 1 retake"),
            "5\u{a0}photos · 1\u{a0}to\u{a0}review · 1\u{a0}retake"
        );
    }

    fn visit(answers: Value) -> Visit {
        let wire = json!({
            "checklist": {"blocks": [
                {"name":"PV", "segments":[{"name":"PV: Roof planning", "items":[
                    {"id":"roof","type":"Image","title":"Photos of the roof surfaces","parts":[
                        {"id":"cover","title":"Roof surfaces to cover","required":true,"allowedAttachmentType":"Image"},
                        {"id":"clear","title":"Roof surfaces not to cover","required":true,"allowedAttachmentType":"Image"}
                    ]},
                    {"id":"cabinet","type":"Freetext","title":"Meter cabinet number","required":true},
                    {"id":"hidden","type":"Freetext","title":"Notes","required":true}
                ]}]},
                {"name":"Step 1 - Grid operator registration", "segments":[{"name":"PV system", "items":[
                    {"id":"grid","type":"Radio","title":"Connection to the control box"},
                    {"id":"heading","type":"Title","title":"Meter information"},
                    {"id":"meter","type":"Freetext","title":"Meter number"}
                ]}]},
                {"name":"Heat pump","segments":[{"name":"HP: Outdoor technical feasibility","items":[
                    {"id":"hp","type":"Freetext","title":"Outdoor notes","required":true}
                ]}]}
            ]}, "items":answers, "hiddenItemIds":["hidden"], "flags":[]
        });
        let mut visit = Visit {
            scope: crate::Scope::Only(crate::Trade::Solar),
            ..Default::default()
        };
        visit.apply_checklist(serde_json::from_value(wire).unwrap());
        visit
    }

    #[test]
    fn one_missing_slot_not_one_task_per_file_or_optional_answer() {
        let v = visit(json!({"roof":{"status":"needs_human","value":{"cover":["a.jpg","b.jpg"]}}}));
        let page = Departure::new(&v.items);
        assert_eq!(v.items.len(), 4);
        assert_eq!(page.featured.as_deref(), Some("roof"));
        assert_eq!(page.seen["meter"], Group::Site);
        assert_eq!(page.seen["grid"], Group::Grid);
        assert_eq!(missing_photo(&v.items[0]).unwrap().id, "clear");
        let summary = Summary::new(&v.items);
        assert_eq!(
            summary,
            Summary {
                missing: 2,
                photos: 1,
                reviews: 0
            }
        );
        assert_eq!(
            summary.preview(&v.items),
            "Roof photo · Meter cabinet number"
        );
        let saved = crate::api::photo_answer(&v.items[0], Some(("clear", "c.jpg")));
        assert_eq!(saved["value"]["cover"], json!(["a.jpg", "b.jpg"]));
        assert_eq!(saved["value"]["clear"], json!(["c.jpg"]));
    }

    #[test]
    fn supplied_photos_and_conflicts_need_review_without_counting_as_missing() {
        let v = visit(json!({
            "roof":{"status":"needs_human","value":{"cover":["a.jpg"], "clear":["b.jpg"]}},
            "cabinet":{"status":"not_applicable"},
            "grid":{"status":"conflict"},
            "meter":{"status":"needs_human"}
        }));
        let page = Departure::new(&v.items);
        assert_eq!(page.featured, None);
        assert_eq!(page.seen["roof"], Group::Review);
        assert_eq!(page.seen["grid"], Group::Review);
        assert_eq!(page.seen["meter"], Group::Site);
        assert_eq!(Summary::new(&v.items).status(), "2 to review");
    }

    #[test]
    fn saved_answers_stay_put_until_reentry_and_conditional_changes_follow_ids() {
        let start = visit(json!({"roof":{"status":"not_applicable"}}));
        let saved = visit(json!({"cabinet":{"status":"filled","value":"1234"}}));
        let mut state = ChecklistState::default();
        state.page = Page::Departure(Departure::new(&start.items));
        state.reconcile(&start.items, &saved.items);
        let Page::Departure(page) = &state.page else {
            panic!("lost departure view")
        };
        assert_eq!(page.seen["cabinet"], Group::Required);
        assert_eq!(page.seen["roof"], Group::Required);
        assert_eq!(Summary::new(&saved.items).photos, 2);
        assert!(!Departure::new(&saved.items).seen.contains_key("cabinet"));
        let done = visit(
            json!({"cabinet":{"status":"filled","value":"1234"},"roof":{"status":"not_applicable"}}),
        );
        assert_eq!(
            Summary::new(&done.items).status(),
            "Required items complete"
        );
        state.reconcile(&saved.items, &start.items);
        assert_eq!(Summary::new(&start.items).status(), "1 required item open");
    }
}
