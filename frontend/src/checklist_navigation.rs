//! Keep the template order, including when a finished trade folds in the directory.
use gpui::{
    Context, Div, FontWeight, ObjectFit, ScrollAnchor, Window, div, img, prelude::*, px, rgb,
};
use std::ops::Range;

use crate::checklist::is_open;
use crate::visit::{Item, Status};
use crate::{
    INK, LINE, Landing, MUTED, Pane, TINT, Trade, back_button, button, icon, label, page_bar,
    page_title,
};

const LINK: u32 = 0x2350c8;
const DONE: u32 = 0x166a30;

#[derive(Default, Clone)]
pub(super) enum Page {
    #[default]
    Index,
    /// Any field in the current section, including a search result.
    Section(usize),
    /// Snapshot membership only. Always render live answers so save and undo stay in place.
    Remaining(Vec<usize>),
    Departure(crate::departure::Departure),
}

impl Page {
    pub(super) fn initial_detail(items: &[Item]) -> Self {
        match Self::remaining(items) {
            Self::Index if !items.is_empty() => Self::Section(0),
            Self::Remaining(_) => Self::Departure(crate::departure::Departure::new(items)),
            page => page,
        }
    }

    pub(super) fn includes(&self, section: &Section<'_>, index: usize) -> bool {
        match self {
            Self::Index | Self::Departure(_) => false,
            Self::Section(current) => section.range().contains(current),
            Self::Remaining(fields) => fields.binary_search(&index).is_ok(),
        }
    }

    fn remaining(items: &[Item]) -> Self {
        let fields: Vec<_> = items
            .iter()
            .enumerate()
            .filter_map(|(i, item)| is_open(item.status).then_some(i))
            .collect();
        if fields.is_empty() {
            Self::Index
        } else {
            Self::Remaining(fields)
        }
    }
}

pub(super) struct Section<'a> {
    start: usize,
    items: &'a [Item],
}

pub(super) fn sections(items: &[Item]) -> Vec<Section<'_>> {
    let mut start = 0;
    items
        .chunk_by(|a, b| a.trade == b.trade && a.section == b.section)
        .map(|items| {
            let section = Section { start, items };
            start += items.len();
            section
        })
        .collect()
}

pub(super) fn trade_name(trade: &str) -> &str {
    if trade == "Step 1 - Grid operator registration" {
        return "Grid registration";
    }
    match Trade::from_heading(trade) {
        Some(known) => known.label(),
        None => trade,
    }
}

pub(super) fn section_name(section: &str) -> &str {
    match Trade::section(section) {
        Some((Trade::Solar, "Basic customer information")) => "Customer wishes",
        Some((Trade::Solar, "Building and scaffolding")) => "Building & scaffolding",
        Some((Trade::HeatPump, "Basic planning information")) => "Hot water",
        Some((Trade::HeatPump, "Indoor technical feasibility")) => "Indoor unit & access",
        Some((Trade::HeatPump, "Outdoor technical feasibility")) => "Outdoor unit",
        Some((trade, "")) => trade.label(),
        Some((_, name)) => name,
        None => section,
    }
}

pub(super) fn trade_icon(trade: &str) -> Div {
    let mark = div().flex().items_center().justify_center().size(px(20.));
    match Trade::from_heading(trade) {
        Some(Trade::Solar) => mark.child(Trade::Solar.mark("solar", 19., INK)),
        Some(Trade::HeatPump) => mark.child(Trade::HeatPump.mark("heat-pump", 19., INK)),
        None => mark.child(icon(
            include_bytes!("../assets/icons/clipboard-list.svg"),
            18.,
            INK,
        )),
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Closed {
    Complete,
    NotApplicable,
}

impl Closed {
    fn for_items<'a>(items: impl IntoIterator<Item = &'a Item>) -> Option<Self> {
        let mut state = Self::NotApplicable;
        for item in items {
            if is_open(item.status) {
                return None;
            }
            if item.status == Status::Filled {
                state = Self::Complete;
            }
        }
        Some(state)
    }

    fn label(self) -> &'static str {
        match self {
            Self::Complete => "Complete",
            Self::NotApplicable => "Not applicable",
        }
    }

    // Share both trailing columns so the parent's check aligns with its children.
    fn indicator(self, expanded: bool) -> Div {
        div()
            .flex()
            .items_center()
            .flex_shrink_0()
            .gap_2()
            .map(|row| match self {
                Self::Complete => {
                    row.child(icon(include_bytes!("../assets/icons/check.svg"), 17., DONE))
                }
                Self::NotApplicable => row.child(label("N/A", 13., MUTED)),
            })
            .child(disclosure(expanded))
    }
}

fn disclosure(expanded: bool) -> impl IntoElement {
    icon(
        if expanded {
            include_bytes!("../assets/icons/chevron-down.svg")
        } else {
            include_bytes!("../assets/icons/chevron-right.svg")
        },
        16.,
        MUTED,
    )
}

impl Section<'_> {
    pub(super) fn range(&self) -> Range<usize> {
        self.start..self.start + self.items.len()
    }

    fn trade(&self) -> &str {
        &self.items[0].trade
    }

    pub(super) fn is_grid(&self) -> bool {
        self.trade() == "Step 1 - Grid operator registration"
    }

    fn name(&self) -> &str {
        section_name(&self.items[0].section)
    }

    fn next_open(&self, after: Option<usize>) -> Option<usize> {
        let open = || {
            self.range()
                .filter(|&i| is_open(self.items[i - self.start].status))
        };
        open()
            .find(|&i| after.is_none_or(|current| i > current))
            .or_else(|| open().next())
    }

    fn open(&self) -> usize {
        self.items
            .iter()
            .filter(|item| is_open(item.status))
            .count()
    }

    pub(super) fn context_heading(&self) -> gpui::Stateful<Div> {
        div()
            .id(("open-section", self.start))
            .flex()
            .items_center()
            .gap_2()
            .pt_1()
            .pb_2()
            .child(trade_icon(self.trade()))
            .child(
                label(
                    format!("{} · {}", trade_name(self.trade()), self.name()),
                    16.,
                    INK,
                )
                .font_weight(FontWeight::SEMIBOLD)
                .min_w_0()
                .flex_1()
                .line_height(px(22.)),
            )
    }
}

impl Landing {
    pub(super) fn checklist_page(&mut self, page: Page, win: &mut Window, cx: &mut Context<Self>) {
        self.checklist_state.review = None;
        self.checklist_state.page = page;
        self.checklist_state.help_for = None;
        self.checklist_state.target = None;
        self.nav.scroll[Pane::Checklist as usize] = gpui::ScrollHandle::new();
        win.focus(&self.focus.root, cx);
        win.dismiss_virtual_keyboard();
        self.set_pane(Pane::Checklist, cx);
    }

    pub(super) fn show_sections(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.checklist_page(Page::Index, win, cx);
    }

    pub(super) fn show_departure(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.checklist_page(
            Page::Departure(crate::departure::Departure::new(&self.visit.items)),
            win,
            cx,
        );
    }

    pub(super) fn show_open_fields(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.checklist_page(Page::remaining(&self.visit.items), win, cx);
    }

    pub(super) fn go_to_field(&mut self, index: usize, win: &mut Window, cx: &mut Context<Self>) {
        self.checklist_page(Page::Section(index), win, cx);
        if crate::review::needs_review(&self.visit.items[index]) {
            self.start_review(index, win, cx);
        } else {
            self.reveal_field(index, win, cx);
        }
    }

    fn reveal_field(&mut self, index: usize, win: &mut Window, cx: &mut Context<Self>) {
        let anchor = ScrollAnchor::for_handle(self.nav.scroll[Pane::Checklist as usize].clone());
        self.checklist_state.target = Some((index, anchor.clone()));
        crate::find::scroll_to_anchor(anchor, win);
        cx.notify();
    }

    fn gallery_link(&self, width: f32, cx: &mut Context<Self>) -> Div {
        let total = self.visit.photos.len();
        let name = if total == 1 {
            "1 photo".to_owned()
        } else {
            format!("{total} photos")
        };
        let limit = if width >= 390. {
            3
        } else if width >= 338. {
            2
        } else {
            1
        };
        div()
            .flex()
            .flex_1()
            .min_w_0()
            .items_center()
            .children(self.visit.gallery_order.iter().take(limit).map(|&index| {
                let photo = &self.visit.photos[index];
                let key = photo.key.clone();
                button(
                    ("open-preview", index),
                    photo.with_check_label(format!("Open {}", self.visit.photo_label(&photo.file))),
                )
                .w(px(44.))
                .flex_shrink_0()
                .justify_center()
                .rounded_md()
                .hover(|s| s.bg(rgb(TINT)))
                .child(
                    div()
                        .relative()
                        .size(px(38.))
                        .overflow_hidden()
                        .rounded_md()
                        .child(
                            img(photo.image.clone())
                                .size(px(38.))
                                .aspect_square()
                                .rounded_md()
                                .object_fit(ObjectFit::Cover),
                        )
                        .children(photo.photo_badge(true)),
                )
                .on_click(cx.listener(move |this, _, win, cx| this.open_photo_file(&key, win, cx)))
            }))
            .child(
                button("checklist-gallery", name.clone())
                    .rounded_md()
                    .px_1()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(label(name, 14., INK).font_weight(FontWeight::MEDIUM))
                    .on_click(cx.listener(|this, _, win, cx| this.open_gallery(win, cx))),
            )
    }

    fn index_bar(&self, split: bool, width: f32, cx: &mut Context<Self>) -> Div {
        page_bar()
            .pl_4()
            .when(self.nav.wide, |s| s.child(page_title("Checklist")))
            .when(!self.nav.wide, |s| s.child(self.gallery_link(width, cx)))
            .when(!split, |s| s.child(self.find_button(cx)))
    }

    pub(super) fn directory_panel(&self, width: f32, cx: &mut Context<Self>) -> Div {
        div()
            .w(px(width))
            .flex_shrink_0()
            .flex()
            .flex_col()
            .border_r_1()
            .border_color(rgb(LINE))
            .child(
                self.index_bar(true, width, cx)
                    .border_b_1()
                    .border_color(rgb(LINE)),
            )
            .child(
                div()
                    .id("section-scroll")
                    .flex_1()
                    .min_h_0()
                    .px_3()
                    .overflow_y_scroll()
                    .track_scroll(&self.checklist_state.index_scroll)
                    .child(self.section_index(false, cx)),
            )
    }

    pub(super) fn checklist_bar(&self, split: bool, width: f32, cx: &mut Context<Self>) -> Div {
        if let Some(review) = &self.checklist_state.review {
            return self.review_bar(review, width, cx);
        }
        let bar = page_bar()
            .when(!split, |s| {
                s.child(
                    back_button("Back to checklist sections")
                        .on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
                )
            })
            .when(split, |s| s.pl_4());
        let bar = match &self.checklist_state.page {
            Page::Index => return self.index_bar(false, width, cx),
            Page::Departure(_) => bar.child(self.departure_title()),
            Page::Remaining(fields) => {
                let open = fields
                    .iter()
                    .filter(|&&i| is_open(self.visit.items[i].status))
                    .count();
                bar.child(page_title("Open items")).when(!split, |s| {
                    s.child(if open == 0 {
                        label("Complete", 14., DONE)
                    } else {
                        label(format!("{open} left"), 14., MUTED)
                    })
                })
            }
            Page::Section(selected) => {
                let all = sections(&self.visit.items);
                let (n, section) = all
                    .iter()
                    .enumerate()
                    .find(|(_, s)| s.range().contains(selected))
                    .expect("selected field belongs to the current visit");
                let count = section.open();
                bar.child(
                    div()
                        .flex_1()
                        .min_w_0()
                        .flex()
                        .flex_col()
                        .py_2()
                        .child(
                            label(section.name().to_owned(), 16., INK)
                                .font_weight(FontWeight::SEMIBOLD)
                                .line_height(px(21.)),
                        )
                        .child(
                            label(
                                if width < 360. {
                                    format!(
                                        "{} · {}/{}",
                                        trade_name(section.trade()),
                                        n + 1,
                                        all.len()
                                    )
                                } else {
                                    format!(
                                        "{} · {} of {}",
                                        trade_name(section.trade()),
                                        n + 1,
                                        all.len()
                                    )
                                },
                                13.,
                                MUTED,
                            )
                            .line_height(px(18.)),
                        ),
                )
                .when_some(
                    section.next_open(self.checklist_state.target.as_ref().map(|(i, _)| *i)),
                    |s, next| {
                        s.child(
                            button(
                                "next-open",
                                format!("Go to {}", self.visit.items[next].display_title()),
                            )
                            .gap_1()
                            .rounded_md()
                            .hover(|s| s.bg(rgb(TINT)))
                            .child(label(format!("{count} open"), 14., LINK))
                            .child(icon(
                                include_bytes!("../assets/icons/chevron-down.svg"),
                                15.,
                                LINK,
                            ))
                            .on_click(cx.listener(
                                move |this, _, win, cx| {
                                    this.reveal_field(next, win, cx);
                                },
                            )),
                        )
                    },
                )
            }
        };
        bar.child(self.find_button(cx))
    }

    fn selected_field(&self) -> Option<usize> {
        if let Some(review) = &self.checklist_state.review {
            Some(review.index)
        } else if let Page::Section(index) = self.checklist_state.page {
            Some(index)
        } else {
            None
        }
    }

    pub(super) fn section_index(&self, phone: bool, cx: &mut Context<Self>) -> Div {
        let mut list = div().flex().flex_col();
        let inline = self.inline_tasks();
        if !inline && !self.nav.wide && self.first_capture() && crate::media::SUPPORTED {
            list = list.child(self.capture_intro(cx));
        } else {
            list = list.children(self.analysis_banner(false));
            // In the desktop split the active departure pane already shows decisions.
            let in_departure = !phone
                && matches!(self.checklist_state.page, Page::Departure(_))
                && self.checklist_state.review.is_none();
            if !in_departure {
                list = list.children(self.priority_link(cx));
            }
            if (inline || self.has_results()) && !in_departure {
                list = list.child(self.departure_link(cx));
            }
        }
        if inline {
            return list.child(
                label(
                    self.visit.template_name.clone().unwrap_or_default(),
                    17.,
                    INK,
                )
                .font_weight(FontWeight::SEMIBOLD)
                .line_height(px(22.))
                .pt_2(),
            );
        }
        if self.has_results() {
            let open = self
                .visit
                .items
                .iter()
                .filter(|i| crate::departure::outstanding(i))
                .count();
            list = list.child(
                label(
                    format!(
                        "{} · {open} open in total",
                        self.visit
                            .template_name
                            .as_deref()
                            .unwrap_or("Full checklist")
                    ),
                    13.,
                    MUTED,
                )
                .line_height(px(19.))
                .pt_2()
                .pb_1(),
            );
        } else if let Some(name) = &self.visit.template_name {
            list = list.child(
                label(name.clone(), 15., INK)
                    .font_weight(FontWeight::SEMIBOLD)
                    .line_height(px(21.))
                    .pt_2(),
            );
        }
        let all = sections(&self.visit.items);
        for group in all.chunk_by(|a, b| a.trade() == b.trade()) {
            let index = group[0].start;
            let trade = group[0].trade();
            let name = trade_name(trade);
            let closed = Closed::for_items(group.iter().flat_map(|section| section.items));
            let expanded = closed.is_none() || self.checklist_state.trade_expanded(trade);
            let selected = self
                .selected_field()
                .is_some_and(|i| group.iter().any(|section| section.range().contains(&i)));
            let id = ("trade", index);
            let header = if let Some(state) = closed {
                let key = trade.to_owned();
                button(id, format!("{name}, {}", state.label()))
                    .aria_expanded(expanded)
                    .rounded_md()
                    .when(selected && !expanded, |s| s.bg(rgb(TINT)))
                    .hover(|s| s.bg(rgb(TINT)))
                    .on_click(cx.listener(move |this, _, _, cx| {
                        this.checklist_state.toggle_trade(&key);
                        cx.notify();
                    }))
            } else {
                div().id(id).flex().items_center().min_h(px(44.)).px(px(2.))
            };
            let header = header
                .gap_2()
                .child(trade_icon(trade))
                .child(
                    label(name.to_owned(), 17., INK)
                        .font_weight(FontWeight::SEMIBOLD)
                        .flex_1()
                        .min_w_0(),
                )
                .when_some(closed, |s, state| s.child(state.indicator(expanded)));
            list = list.child(
                div()
                    .when(index > 0, |s| s.border_t_1().border_color(rgb(LINE)))
                    .child(header),
            );
            if expanded {
                for section in group {
                    list = list.child(self.section_row(section, cx));
                }
            }
        }
        list
    }

    fn section_row(&self, section: &Section<'_>, cx: &mut Context<Self>) -> gpui::Stateful<Div> {
        let index = section.start;
        let selected = self
            .selected_field()
            .is_some_and(|i| section.range().contains(&i));
        let name = section.name().to_owned();
        let trade = section.trade();
        let conflict = section
            .range()
            .find(|&i| self.visit.items[i].status == Status::Conflict);
        let review = section
            .range()
            .find(|&i| self.visit.items[i].status == Status::NeedsHuman);
        let jump = conflict.or(review).or_else(|| section.next_open(None));
        let closed = Closed::for_items(section.items);
        let open = section.open();
        let mixed = conflict.is_some() && open > 1;
        let status = match closed {
            Some(state) => state.label().to_owned(),
            None if conflict.is_some() && open == 1 => "1 conflict".to_owned(),
            None => format!("{open} open"),
        };
        let alert = if mixed { ", includes a conflict" } else { "" };
        let description = format!("{}, {name}, {status}{alert}", trade_name(trade));
        let color = if conflict.is_some() {
            crate::review::CONFLICT
        } else {
            LINK
        };
        div()
            .id(("section-hover", index))
            .hover(|s| s.bg(rgb(TINT)))
            .flex()
            .items_center()
            .rounded_md()
            .when(selected, |s| s.bg(rgb(TINT)))
            .child(
                button(("section", index), description)
                    .flex_1()
                    .min_w_0()
                    .pl(px(26.))
                    .gap_2()
                    .rounded_md()
                    .child(
                        label(name, 15., INK)
                            .line_height(px(20.))
                            .flex_1()
                            .min_w_0(),
                    )
                    .when_some(closed, |s, state| s.child(state.indicator(false)))
                    .on_click(cx.listener(move |this, _, win, cx| {
                        this.checklist_page(Page::Section(index), win, cx)
                    })),
            )
            .when_some(jump.filter(|_| self.has_results()), |s, i| {
                let name = format!(
                    "Go to {} in {}",
                    self.visit.items[i].display_title(),
                    trade_name(trade)
                );
                s.child(
                    button(("section-open", index), name)
                        .gap_2()
                        .rounded_md()
                        .when(mixed, |s| {
                            s.child(icon(
                                include_bytes!("../assets/icons/alert.svg"),
                                15.,
                                color,
                            ))
                        })
                        .child(label(status, 14., color).font_weight(FontWeight::MEDIUM))
                        .child(disclosure(false))
                        .on_click(cx.listener(move |this, _, win, cx| {
                            if crate::review::needs_review(&this.visit.items[i]) {
                                this.start_review(i, win, cx);
                            } else {
                                this.go_to_field(i, win, cx);
                            }
                        })),
                )
            })
    }

    pub(super) fn section_footer(
        &self,
        all: &[Section<'_>],
        n: usize,
        cx: &mut Context<Self>,
    ) -> Div {
        let next = all.get(n + 1);
        let title = next.map_or_else(
            || "All sections".to_owned(),
            |s| format!("Next · {}", s.name()),
        );
        let index = next.map(|s| s.start);
        div()
            .flex()
            .justify_end()
            .pt_2()
            .border_t_1()
            .border_color(rgb(LINE))
            .child(
                button("next-section", title.clone())
                    .gap_2()
                    .rounded_md()
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(label(title, 15., LINK).font_weight(FontWeight::MEDIUM))
                    .child(icon(
                        include_bytes!("../assets/icons/arrow-right.svg"),
                        16.,
                        LINK,
                    ))
                    .on_click(cx.listener(move |this, _, win, cx| {
                        this.checklist_page(index.map_or(Page::Index, Page::Section), win, cx)
                    })),
            )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::visit::Visit;

    fn visible(page: &Page, items: &[Item]) -> Vec<usize> {
        sections(items)
            .into_iter()
            .flat_map(|section| section.range().filter(move |&i| page.includes(&section, i)))
            .collect()
    }

    #[test]
    fn a_trade_folds_only_after_its_last_actionable_field_is_complete() {
        let mut visit = Visit::load(0);
        let trade = visit
            .items
            .chunk_by_mut(|a, b| a.trade == b.trade)
            .next()
            .unwrap();
        assert!(sections(trade).len() > 1);
        for item in trade.iter_mut() {
            item.status = Status::NotApplicable;
        }
        assert_eq!(Closed::for_items(&*trade), Some(Closed::NotApplicable));
        trade[0].status = Status::Filled;
        assert_eq!(Closed::for_items(&*trade), Some(Closed::Complete));
        for status in [Status::Missing, Status::Conflict, Status::NeedsHuman] {
            trade.last_mut().unwrap().status = status;
            assert_eq!(Closed::for_items(&*trade), None);
        }
        trade.last_mut().unwrap().status = Status::Filled;
        assert_eq!(Closed::for_items(&*trade), Some(Closed::Complete));
    }

    #[test]
    fn reopened_drawers_are_independent_and_reset_when_work_returns() {
        let mut visit = Visit::load(0);
        let mut state = crate::checklist::ChecklistState::default();
        for item in &mut visit.items {
            item.status = Status::Filled;
        }
        assert!(!state.trade_expanded("PV"));
        state.toggle_trade("PV");
        state.toggle_trade("Heat pump");
        state.toggle_trade("Heat pump");
        state.forget_reopened_trades(&visit.items);
        assert!(state.trade_expanded("PV"));
        assert!(!state.trade_expanded("Heat pump"));
        visit.items[0].status = Status::Missing;
        state.forget_reopened_trades(&visit.items);
        assert!(!state.trade_expanded("PV"));
    }

    #[test]
    fn applicable_fields_keep_the_same_section_and_template_order_across_visits() {
        let first = Visit::load(0);
        let other = Visit::load(1);
        let common = Visit::applicable_ids(0)
            .intersection(&Visit::applicable_ids(1))
            .cloned()
            .collect::<std::collections::BTreeSet<_>>();
        let directory = |visit: &Visit| {
            sections(&visit.items)
                .iter()
                .flat_map(|section| {
                    section
                        .items
                        .iter()
                        .filter(|item| common.contains(&item.id))
                        .map(|item| {
                            (
                                section.trade().to_owned(),
                                section.name().to_owned(),
                                item.id.clone(),
                            )
                        })
                        .collect::<Vec<_>>()
                })
                .collect::<Vec<_>>()
        };
        assert_eq!(sections(&first.items).len(), 9);
        assert_eq!(sections(&other.items).len(), 9);
        assert_eq!(directory(&first).len(), common.len());
        assert_eq!(directory(&first), directory(&other));
        assert_ne!(
            visible(&Page::remaining(&first.items), &first.items),
            visible(&Page::remaining(&other.items), &other.items)
        );
        for section in sections(&other.items) {
            for target in section.range() {
                assert_eq!(
                    visible(&Page::Section(target), &other.items),
                    section.range().collect::<Vec<_>>()
                );
            }
        }
    }

    #[test]
    fn open_work_keeps_its_order_until_reopened_even_after_the_last_answer() {
        let mut visit = Visit::load(1);
        let page = Page::remaining(&visit.items);
        let expected = visit
            .items
            .iter()
            .enumerate()
            .filter_map(|(i, item)| is_open(item.status).then_some(i))
            .collect::<Vec<_>>();
        assert_eq!(visible(&page, &visit.items), expected);
        for &i in &expected {
            visit.items[i].status = Status::Filled;
            assert_eq!(visible(&page, &visit.items), expected);
            assert!(!visible(&Page::remaining(&visit.items), &visit.items).contains(&i));
        }
        assert!(matches!(Page::remaining(&visit.items), Page::Index));
        assert!(matches!(
            Page::initial_detail(&visit.items),
            Page::Section(0)
        ));
        visit.items[expected[0]].status = Status::Missing;
        assert_eq!(visible(&page, &visit.items), expected);
        assert_eq!(
            visible(&Page::remaining(&visit.items), &visit.items),
            [expected[0]]
        );
    }

    #[test]
    fn next_open_wraps_inside_a_section_without_skipping_reviews() {
        let visit = Visit::load(1);
        for section in sections(&visit.items) {
            let open = section
                .range()
                .filter(|&i| is_open(visit.items[i].status))
                .collect::<Vec<_>>();
            assert_eq!(section.next_open(None), open.first().copied());
            for (position, &index) in open.iter().enumerate() {
                assert_eq!(
                    section.next_open(Some(index)),
                    Some(open[(position + 1) % open.len()])
                );
            }
        }
    }
}
