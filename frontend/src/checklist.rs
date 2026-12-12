//! Fields keep their template order in both the section and the open-items working list.

use gpui::{
    Context, Div, Entity, FontWeight, ObjectFit, SharedString, Stateful, div, img, prelude::*, px,
    rgb,
};

use crate::checklist_navigation::{Page, sections};
use crate::field_input::{FieldInput, Submit};
use crate::visit::{Evidence, Item, Status};
use crate::{INK, LINE, Landing, MUTED, TINT, WHITE, icon, label};

const NEUTRAL: u32 = 0xf4f4f5;
const CHECK_TEXT: u32 = 0x7a5a0a;
const PLACEHOLDER: &str = "Type the answer";

// A short recovery window after completing an outstanding field.
pub(super) struct Completed {
    pub field: String,
    pub reminder: bool,
    pub previous_reminder: Option<crate::visit::Reminder>,
    pub previous: Option<serde_json::Value>,
    pub _expiry: gpui::Task<()>,
}

#[derive(Default)]
pub struct ChecklistState {
    pub(super) help_for: Option<(String, bool)>,
    pub(super) inputs: std::collections::HashMap<String, Entity<FieldInput>>,
    pub(super) completed: Option<Completed>,
    pub(super) page: Page,
    pub(super) review: Option<crate::review::Review>,
    pub(super) index_scroll: gpui::ScrollHandle,
    pub(super) target: Option<(usize, gpui::ScrollAnchor)>,
    pub(super) editing: Option<usize>,
    visible_height: gpui::Pixels,
    /// Only completed categories need an explicit expansion choice.
    expanded_trades: std::collections::HashSet<String>,
}

/// A position contains no answers, user input, focus or delayed actions.
#[derive(Clone)]
pub(super) struct Position {
    pub page: Page,
    pub review: Option<crate::review::Review>,
    index_scroll: gpui::ScrollHandle,
    pub target: Option<(usize, gpui::ScrollAnchor)>,
    expanded_trades: std::collections::HashSet<String>,
}

impl ChecklistState {
    pub(super) fn position(&self) -> Position {
        Position {
            page: self.page.clone(),
            review: self.review.clone(),
            index_scroll: self.index_scroll.clone(),
            target: self.target.clone(),
            expanded_trades: self.expanded_trades.clone(),
        }
    }

    pub(super) fn restore_position(&mut self, pos: Position) {
        self.page = pos.page;
        self.review = pos.review;
        self.target = pos.target;
        self.index_scroll = pos.index_scroll;
        self.expanded_trades = pos.expanded_trades;
        self.editing = None;
    }

    /// Keep a section or open-items snapshot anchored to field IDs as conditions change.
    pub(super) fn reconcile(&mut self, before: &[Item], after: &[Item]) {
        self.forget_reopened_trades(after);
        if let Page::Departure(page) = &mut self.page {
            page.remember(after);
        }
        if before.iter().map(|i| &i.id).eq(after.iter().map(|i| &i.id)) {
            return;
        }
        let moved = |index: usize| {
            let item = before.get(index)?;
            after.iter().position(|i| i.id == item.id)
        };
        self.target = None;
        self.editing = None;
        self.page = match &self.page {
            Page::Departure(_) => return,
            Page::Index => Page::Index,
            Page::Section(i) => moved(*i).map(Page::Section).unwrap_or_default(),
            Page::Remaining(fields) => {
                let mut anchors: Vec<_> = fields.iter().copied().filter_map(moved).collect();
                anchors.sort_unstable();
                if anchors.is_empty() {
                    Page::Index
                } else {
                    Page::Remaining(anchors)
                }
            }
        };
    }

    pub(super) fn trade_expanded(&self, trade: &str) -> bool {
        self.expanded_trades.contains(trade)
    }

    pub(super) fn toggle_trade(&mut self, trade: &str) {
        if !self.expanded_trades.remove(trade) {
            self.expanded_trades.insert(trade.to_owned());
        }
    }

    pub(super) fn forget_reopened_trades(&mut self, items: &[Item]) {
        // If undo reopens a category, fold it again the next time it is completed.
        for item in items.iter().filter(|item| is_open(item.status)) {
            self.expanded_trades.remove(&item.trade);
        }
    }

    pub(super) fn is_index(&self) -> bool {
        self.review.is_none() && matches!(self.page, Page::Index)
    }
}

pub(super) fn is_open(status: Status) -> bool {
    matches!(
        status,
        Status::Missing | Status::Conflict | Status::NeedsHuman
    )
}

fn plural(count: usize, one: &str, many: &str) -> String {
    format!("{count} {}", if count == 1 { one } else { many })
}

/// The answer as an installer would say it.
pub(crate) fn answer(item: &Item) -> String {
    if !item.values.is_empty() {
        if item.values.len() == 1 && item.degree_suffix(&item.values[0]) == Ok(true) {
            return format!("{} · Unit missing", item.values[0]);
        }
        return item.values.join(" · ");
    }
    if let [(_, files)] = item.photos.as_slice() {
        return plural(files.len(), "photo", "photos");
    }
    item.photos
        .iter()
        .map(|(slot, files)| format!("{slot} · {}", plural(files.len(), "photo", "photos")))
        .collect::<Vec<_>>()
        .join("\n")
}

/// A file can be the answer in one slot and evidence for a different field.
pub(super) fn photo_sources(item: &Item) -> Vec<&str> {
    let mut sources = Vec::new();
    for source in &item.evidence {
        if let Evidence::Photo { file } = source
            && !item.photos.iter().any(|(_, files)| files.contains(file))
            && !sources.contains(&file.as_str())
        {
            sources.push(file.as_str());
        }
    }
    sources
}

pub(super) fn source_count(item: &Item) -> usize {
    let quotes = item
        .evidence
        .iter()
        .filter(|source| matches!(source, Evidence::Transcript { .. }))
        .count();
    let typed_entry = item.entered_at.is_some() && item.photos.is_empty();
    photo_sources(item).len() + quotes + usize::from(typed_entry)
}

impl Landing {
    pub(super) fn inline_tasks(&self) -> bool {
        !self.nav.wide && self.checklist_state.is_index() && self.visit.single_task_list()
    }

    /// Reposition once on focus/keyboard changes, never on every keystroke or scroll.
    pub(super) fn reveal_editor(&mut self, win: &mut gpui::Window, cx: &mut Context<Self>) {
        use gpui::Focusable;
        let height = win.viewport_size().height - crate::keyboard_inset(win);
        let editing = if self.nav.pane == crate::Pane::Checklist
            && self.nav.source.is_none()
            && self.nav.find.is_none()
            && (!self.checklist_state.is_index() || self.inline_tasks())
        {
            self.visit.items.iter().position(|item| {
                is_open(item.status)
                    && self
                        .checklist_state
                        .inputs
                        .get(&item.id)
                        .is_some_and(|input| input.focus_handle(cx).is_focused(win))
            })
        } else {
            None
        };
        if editing != self.checklist_state.editing
            || (editing.is_some() && self.checklist_state.visible_height != height)
        {
            self.checklist_state.visible_height = height;
            self.checklist_state.editing = editing;
            if let Some(index) = editing {
                if let Some(review) = &self.checklist_state.review {
                    review.reveal_answer(win);
                    return;
                }
                let scroll = if self.inline_tasks() {
                    self.checklist_state.index_scroll.clone()
                } else {
                    self.nav.scroll[crate::Pane::Checklist as usize].clone()
                };
                let anchor = gpui::ScrollAnchor::for_handle(scroll);
                self.checklist_state.target = Some((index, anchor.clone()));
                crate::find::scroll_to_anchor(anchor, win);
            }
        }
    }

    /// One field per typed item, kept for the visit so text and cursor survive re-renders.
    fn ensure_field_inputs(&mut self, window: &mut gpui::Window, cx: &mut Context<Self>) {
        for item in &self.visit.items {
            let Some(rows) = item.text_rows() else {
                continue;
            };
            if self.checklist_state.inputs.contains_key(&item.id) {
                continue;
            }
            let value = item.values.first().cloned().unwrap_or_default();
            let placeholder = if item.is_pitch() {
                "Angle in degrees (°)"
            } else if item.title == "Meter cabinet number" {
                "Enter cabinet number"
            } else {
                PLACEHOLDER
            };
            let input = cx.new(|cx| {
                FieldInput::new(item.title.clone(), placeholder, value, cx).with_rows(rows)
            });
            cx.observe(&input, |_, _, cx| cx.notify()).detach();
            let field = item.id.clone();
            cx.subscribe_in(&input, window, move |this, _, Submit(value), win, cx| {
                if this.save_entry(&field, value.trim(), cx) {
                    win.dismiss_virtual_keyboard();
                }
            })
            .detach();
            self.checklist_state.inputs.insert(item.id.clone(), input);
        }
    }

    fn save_entry(&mut self, field: &str, value: &str, cx: &mut Context<Self>) -> bool {
        let Some(item) = self.visit.items.iter().find(|item| item.id == field) else {
            return false;
        };
        if !self.can_save() || value.is_empty() {
            return false;
        }
        let Ok(suffix) = item.degree_suffix(value) else {
            return false;
        };
        let unchanged = !suffix && item.values.first().map_or("", String::as_str) == value;
        if !unchanged || is_open(item.status) {
            self.save_text_answer(field, value, cx);
        }
        if let Some(popup) = &mut self.nav.source {
            popup.editing = false;
        }

        cx.notify();
        true
    }

    fn target(&self, index: usize) -> Option<gpui::ScrollAnchor> {
        self.checklist_state
            .target
            .as_ref()
            .filter(|(ix, _)| *ix == index)
            .map(|(_, anchor)| anchor.clone())
    }

    pub(crate) fn render_checklist(
        &mut self,
        phone: bool,
        window: &mut gpui::Window,
        cx: &mut Context<Self>,
    ) -> Div {
        let inline = self.inline_tasks();
        if self.checklist_state.is_index() && !inline {
            return self.section_index(phone, cx);
        }
        self.ensure_field_inputs(window, cx);
        if let Some(review) = &self.checklist_state.review {
            return self.render_review(review, cx);
        }
        if let Page::Departure(page) = &self.checklist_state.page {
            return self.departure_view(page, cx);
        }
        let mut list = if inline {
            self.section_index(phone, cx).pb_5()
        } else {
            div().flex().flex_col()
        };
        let all = sections(&self.visit.items);
        let remaining = matches!(self.checklist_state.page, Page::Remaining(_));
        for (n, section) in all.iter().enumerate() {
            let mut first = true;
            let mut group = None;
            for index in section.range() {
                let item = &self.visit.items[index];
                if !inline && !self.checklist_state.page.includes(section, index) {
                    continue;
                }
                let mut heading = false;
                if remaining && first {
                    list = list.child(section.context_heading().mt_2());
                    heading = true;
                } else if !remaining && section.is_grid() && item.group.as_ref() != group {
                    group = item.group.as_ref();
                    if let Some(name) = group {
                        list = list.child(
                            label(name.clone(), 16., INK)
                                .font_weight(FontWeight::SEMIBOLD)
                                .pt_4()
                                .pb_2(),
                        );
                        heading = true;
                    }
                }
                let target = self.target(index);
                let highlight = target.is_some() && self.checklist_state.editing != Some(index);
                let compact = crate::review::needs_review(item)
                    || crate::checklist_fields::compact_answer(item, remaining);
                list = list.child(
                    div()
                        .flex()
                        .flex_col()
                        .when(!first && !heading, |s| {
                            s.border_t_1().border_color(rgb(LINE))
                        })
                        .when(!compact, |s| s.py_3())
                        .when(highlight, |s| s.bg(rgb(TINT)))
                        .when(item.optional_prompt(), |s| {
                            s.child(label("Optional", 13., MUTED).line_height(px(18.)))
                        })
                        .child(self.item_row(index, item, cx).anchor_scroll(target))
                        .children(self.project_for_field(index, cx)),
                );
                first = false;
            }
            if !inline && !remaining && !first {
                list = list.child(self.section_footer(&all, n, cx));
                break;
            }
        }
        list
    }

    pub(super) fn photo_target(
        &self,
        index: usize,
        slot: &crate::visit::PhotoSlot,
        replace: bool,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let action = if replace {
            "Change photo"
        } else if self.visit.items[index].capture_title.is_some() {
            "Add detail photo"
        } else {
            "Add photo"
        };
        self.photo_action(index, slot, action, cx)
            .justify_center()
            .gap_2()
            .rounded_md()
            .when(self.checklist_state.review.is_some() && !replace, |s| {
                s.w_full().bg(rgb(TINT))
            })
            .child(icon(
                include_bytes!("../assets/icons/photos.svg"),
                18.,
                0x2350c8,
            ))
            .child(label(action, 14., 0x2350c8).font_weight(FontWeight::MEDIUM))
    }

    pub(super) fn photo_action(
        &self,
        index: usize,
        slot: &crate::visit::PhotoSlot,
        action: &str,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let id = slot.id.clone();
        let name = self.visit.items[index]
            .capture_title
            .unwrap_or(&slot.title)
            .to_owned();
        let enabled = (crate::media::SUPPORTED || !self.visit.photos.is_empty())
            && self.media.mode == "idle"
            && self.can_save();
        crate::button(
            SharedString::from(format!("capture-{id}")),
            format!("{action} for {name}"),
        )
        .when(!enabled, |s| {
            s.opacity(0.55).cursor_default().tab_stop(false)
        })
        .when(enabled, |s| {
            s.on_click(cx.listener(move |this, event, win, cx| {
                this.open_source(index, name.clone(), event, win, cx);
                if let Some(popup) = &mut this.nav.source {
                    popup.slot = Some(id.clone());
                }
            }))
        })
    }

    fn item_row(&self, index: usize, item: &Item, cx: &mut Context<Self>) -> Stateful<Div> {
        if crate::review::needs_review(item) {
            return self.review_row(index, item, cx);
        }
        if item.choices().is_some() || item.status == Status::Filled || !item.slots.is_empty() {
            return self.typed_checklist_row(index, item, cx);
        }
        let title = crate::checklist_fields::detail_title(item).to_owned();
        let mut row = div().id(("checklist-row", index)).flex().flex_col().gap_1();
        row = row.child(
            label(title, 16., INK)
                .font_weight(FontWeight::MEDIUM)
                .line_height(px(22.)),
        );
        row.children(self.field_help(item, false, cx)).when_some(
            self.checklist_state.inputs.get(&item.id).cloned(),
            |s, input| s.child(self.entry(item, input, cx)),
        )
    }

    /// The text field with its save button.
    pub(super) fn entry(
        &self,
        item: &Item,
        input: Entity<FieldInput>,
        cx: &mut Context<Self>,
    ) -> Div {
        let value = input.read(cx).text().trim();
        let suffix = item.degree_suffix(value);
        let disabled = value.is_empty() || suffix.is_err() || !self.can_save();
        let review = self.checklist_state.review.is_some() && self.nav.source.is_none();
        let multiline = input.read(cx).multiline();
        let review = review && multiline;
        let field = item.id.clone();
        let read = input.clone();
        let row = div()
            .mt_1()
            .flex()
            .when(multiline, |s| s.flex_col().items_end())
            .when(!multiline, |s| s.items_center())
            .gap_2()
            .child(
                div()
                    .when(multiline, |s| s.w_full())
                    .when(!multiline, |s| s.flex_1())
                    .min_w_0()
                    .child(input),
            )
            .when(suffix == Ok(true), |s| s.child(label("°", 19., INK)))
            .child(
                crate::button("save-entry", if review { "Save answer" } else { "Save" })
                    .when(review, |s| s.w_full().justify_center())
                    .flex_shrink_0()
                    .min_h(px(48.))
                    .px_4()
                    .rounded_lg()
                    .bg(rgb(if disabled { NEUTRAL } else { INK }))
                    .child(
                        label(
                            if review { "Save answer" } else { "Save" },
                            15.,
                            if disabled { MUTED } else { WHITE },
                        )
                        .font_weight(FontWeight::SEMIBOLD),
                    )
                    .when(disabled, |s| s.cursor_default().tab_stop(false))
                    .when(!disabled, |s| {
                        s.on_click(cx.listener(move |this, _, win, cx| {
                            let value = read.read(cx).text().trim().to_owned();
                            if this.save_entry(&field, &value, cx) {
                                win.dismiss_virtual_keyboard();
                            }
                        }))
                    }),
            );
        if let Err(message) = suffix {
            div()
                .flex()
                .flex_col()
                .gap_1()
                .child(row)
                .child(label(message, 14., 0x9b2518).line_height(px(19.)))
        } else {
            row
        }
    }

    pub(crate) fn sources(&self, index: usize, item: &Item, cx: &mut Context<Self>) -> Div {
        let compact = self.nav.source.is_none()
            && self
                .checklist_state
                .review
                .as_ref()
                .is_some_and(|r| r.index == index && !r.expanded);
        let mut files = photo_sources(item);
        let extra = files.len().saturating_sub(1)
            + item
                .evidence
                .iter()
                .filter(|e| matches!(e, Evidence::Transcript { .. }))
                .count()
                .saturating_sub(1);
        if compact {
            files.truncate(1);
        }
        let photos = files.chunks(3).map(|row| {
            div()
                .flex()
                .gap_2()
                .pb_2()
                .children(row.iter().map(|&file| {
                    let Some((position, photo)) = self
                        .visit
                        .photos
                        .iter()
                        .enumerate()
                        .find(|(_, photo)| photo.key == file)
                    else {
                        return self
                            .linked_text(("missing-photo", index), file, 14., MUTED, cx)
                            .into_any_element();
                    };
                    let key = photo.key.clone();
                    // The gallery already displays the full photo next to the decision.
                    if self.nav.wide
                        && files.len() == 1
                        && self.nav.source.is_none()
                        && self.gallery.selected == position
                    {
                        return crate::button(
                            "inspect-evidence",
                            format!("Enlarge {}", photo.file),
                        )
                        .gap_2()
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(icon(
                            include_bytes!("../assets/icons/expand.svg"),
                            16.,
                            0x2350c8,
                        ))
                        .child(label("Inspect photo", 14., 0x2350c8))
                        .on_click(cx.listener(move |this, _, win, cx| {
                            this.select_photo(position, cx);
                            this.enlarge_photo(win, cx);
                        }))
                        .into_any_element();
                    }
                    let selected = self.nav.wide && position == self.gallery.selected;
                    crate::button(
                        SharedString::from(format!("evidence-{index}-{key}")),
                        format!("Open photo {}", photo.file),
                    )
                    .flex_1()
                    .min_w_0()
                    .h(px(if self.nav.wide {
                        96.
                    } else if compact {
                        112.
                    } else {
                        132.
                    }))
                    .rounded_lg()
                    .bg(rgb(NEUTRAL))
                    .when(selected, |s| s.border_color(rgb(crate::BLUE)))
                    .hover(|s| s.opacity(0.9))
                    .relative()
                    .child(
                        img(photo.image.clone())
                            .size_full()
                            .rounded_md()
                            .object_fit(ObjectFit::Cover),
                    )
                    .children(photo.photo_badge(false))
                    .on_click(
                        cx.listener(move |this, _, win, cx| this.open_photo_file(&key, win, cx)),
                    )
                    .into_any_element()
                }))
        });
        let quotes = item.evidence.iter().enumerate().filter_map(|(i, source)| {
            let Evidence::Transcript {
                segment,
                file,
                quote,
            } = source
            else {
                return None;
            };
            let passage = label(format!("“{quote}”"), 15., INK)
                .line_height(px(21.))
                .w_full();
            let Some((n, said)) =
                segment.and_then(|n| self.visit.segments.get(n).map(|said| (n, said)))
            else {
                let name = file
                    .as_deref()
                    .map(|s| s.strip_prefix("extra/").unwrap_or(s))
                    .unwrap_or("Transcript");
                let target = file
                    .as_deref()
                    .map(|path| self.visit.file_reference(path))
                    .unwrap_or(Err("Passage unavailable in this visit"));
                return Some(match target {
                    Ok(target) => crate::button(("document-quote", i), format!("Open {name}"))
                        .w_full()
                        .flex_col()
                        .items_start()
                        .gap_1()
                        .py_2()
                        .rounded_md()
                        .hover(|s| s.bg(rgb(TINT)))
                        .child(
                            label(format!("{name} ›"), 14., 0x2350c8)
                                .max_w_full()
                                .truncate(),
                        )
                        .child(passage)
                        .on_click(cx.listener(move |this, _, win, cx| {
                            this.open_reference(&target, win, cx)
                        }))
                        .into_any_element(),
                    Err(reason) => div()
                        .py_2()
                        .child(label(format!("{name} · {reason}"), 14., CHECK_TEXT))
                        .child(passage)
                        .into_any_element(),
                });
            };
            let time = crate::timecode(said.time_seconds as u32);
            Some(
                crate::button(
                    ("quote-passage", i),
                    format!("Open transcript at {time}, {}", said.speaker),
                )
                .w_full()
                .flex_col()
                .items_start()
                .gap_1()
                .py_2()
                .rounded_md()
                .hover(|s| s.bg(rgb(TINT)))
                .child(
                    div()
                        .w_full()
                        .flex()
                        .items_center()
                        .gap_1()
                        .child(
                            label(said.speaker.clone(), 14., MUTED)
                                .truncate()
                                .flex_1()
                                .min_w_0()
                                .line_height(px(19.)),
                        )
                        .child(label(time, 14., 0x2350c8).font_weight(FontWeight::MEDIUM))
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-right.svg"),
                            14.,
                            0x2350c8,
                        )),
                )
                .child(passage)
                .on_click(cx.listener(move |this, _, window, cx| this.show_segment(n, window, cx)))
                .into_any_element(),
            )
        });
        div()
            .pb_3()
            .flex()
            .flex_col()
            .when_some(item.entered_at.clone(), |s, date| {
                let quote = item
                    .note
                    .as_deref()
                    .filter(|n| n.starts_with("Voice answer · "))
                    .and_then(|n| n.split_once('\n'))
                    .map(|(_, q)| q.to_owned());
                let source = if quote.is_some() {
                    "Voice answer"
                } else {
                    "Operator entry"
                };
                s.child(label(format!("{source} · {date}"), 13., MUTED))
                    .when_some(quote, |s, q| s.child(label(q, 15., INK).pt_1()))
                    .when(source_count(item) > 1, |s| {
                        s.child(
                            label("Original visit evidence", 13., MUTED)
                                .pt_3()
                                .font_weight(FontWeight::SEMIBOLD),
                        )
                    })
            })
            .when(
                item.status == Status::Filled
                    && item.capture_slot.is_none()
                    && item.entered_at.is_none(),
                |s| {
                    s.when_some(item.note.clone(), |s, note| {
                        s.child(
                            self.linked_text("filled-note", &note, 13., MUTED, cx)
                                .line_height(px(19.))
                                .pb_2(),
                        )
                    })
                },
            )
            .children(photos)
            .children(quotes.take(if compact { 1 } else { usize::MAX }))
            .when(
                extra > 0 && self.nav.source.is_none() && self.checklist_state.review.is_some(),
                |s| {
                    let title = if compact {
                        format!("More evidence ({extra})")
                    } else {
                        "Less evidence".into()
                    };
                    s.child(
                        crate::button("more-evidence", title.clone())
                            .aria_expanded(!compact)
                            .self_start()
                            .child(label(title, 14., 0x2350c8))
                            .on_click(cx.listener(|this, _, _, cx| {
                                if let Some(review) = &mut this.checklist_state.review {
                                    review.expanded = !review.expanded;
                                }
                                cx.notify();
                            })),
                    )
                },
            )
            .when(item.status == Status::Filled && item.uncited(), |s| {
                s.child(
                    label(
                        "No source cited. Confirm this answer on site.",
                        13.,
                        CHECK_TEXT,
                    )
                    .line_height(px(19.)),
                )
            })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::visit::Visit;

    #[test]
    fn sync_keeps_the_same_section_and_open_fields_as_conditions_change() {
        let before = Visit::load(0).items;
        let mut after = Visit::load(0).items;
        after.remove(0);
        after[1].status = Status::Filled;
        let mut state = ChecklistState {
            page: Page::Section(2),
            ..Default::default()
        };
        state.reconcile(&before, &after);
        assert!(matches!(state.page, Page::Section(1)));
        state.page = Page::Remaining(vec![0, 2, 3]);
        state.reconcile(&before, &after);
        assert!(matches!(state.page, Page::Remaining(ref fields) if fields == &[1, 2]));
        state.page = Page::Section(0);
        state.reconcile(&before, &after);
        assert!(state.is_index());
    }

    #[test]
    fn filled_answers_have_a_photo_a_source_or_an_uncited_label() {
        for index in 0..Visit::choices().len() {
            let visit = Visit::load(index);
            for item in visit
                .items
                .iter()
                .filter(|item| item.status == Status::Filled)
            {
                assert!(!answer(item).is_empty(), "{}: {}", visit.id, item.title);
                assert_eq!(
                    item.photos.is_empty() && source_count(item) == 0,
                    item.uncited(),
                    "{}",
                    item.title
                );
                for file in photo_sources(item) {
                    assert!(
                        visit.photos.iter().any(|photo| photo.file == file),
                        "{file}"
                    );
                }
            }
        }
    }

    #[test]
    fn photo_answers_do_not_cite_themselves() {
        let mut visit = Visit::load(0);
        let slot = visit
            .items
            .iter_mut()
            .find(|item| {
                item.photos
                    .first()
                    .is_some_and(|(_, files)| files.len() == 2)
            })
            .unwrap();
        let assigned = slot.photos[0].1.clone();
        slot.entered_at = Some("2026-10-17".into());
        assert_eq!(source_count(slot), 0);
        assert!(!slot.uncited());
        let other = visit
            .photos
            .iter()
            .find(|photo| !assigned.contains(&photo.key))
            .unwrap()
            .key
            .clone();
        for file in [&assigned[0], &assigned[1], &other, &other] {
            slot.evidence.push(Evidence::Photo { file: file.clone() });
        }
        assert_eq!(photo_sources(slot), [other]);
        assert_eq!(source_count(slot), 1);
        let field = visit
            .items
            .iter_mut()
            .find(|item| item.photos.is_empty())
            .unwrap();
        field.evidence.push(Evidence::Photo {
            file: assigned[0].clone(),
        });
        assert!(photo_sources(field).contains(&assigned[0].as_str()));
    }
}
