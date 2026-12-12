//! Find a field or passage without scrolling the underlying visit until a result is chosen.
use gpui::{
    Context, Div, Entity, Focusable, FontWeight, Role, ScrollAnchor, ScrollHandle, Window, div,
    prelude::*, px, rgb,
};

use crate::checklist_navigation::{section_name, trade_name};
use crate::visit::{Item, Status};
use crate::{
    BLUE, INK, LINE, Landing, MUTED, Pane, TINT, WHITE, button, checklist,
    field_input::{FieldInput, Submit},
    icon, label, timecode,
};

#[derive(Clone)]
pub(super) struct Find {
    input: Entity<FieldInput>,
    pub scroll: ScrollHandle,
}

use crate::terminology::{Query, fold};

fn matches_terms(text: &str, terms: &str) -> bool {
    let haystack = fold(text);
    fold(terms)
        .split_whitespace()
        .all(|word| haystack.contains(word))
}

fn rank(item: &Item, query: &Query) -> Option<(u8, bool, usize)> {
    let title = fold(&item.title);
    let concise = fold(crate::checklist_fields::detail_title(item));
    let names = item
        .slots
        .iter()
        .map(|s| s.title.as_str())
        .collect::<Vec<_>>()
        .join(" ");
    let field = fold(&format!("{title} {concise} {names}"));
    let context = fold(&format!(
        "{field} {} {} {} {}",
        item.trade,
        item.section,
        trade_name(&item.trade),
        section_name(&item.section)
    ));
    let priority = if query.text.is_empty() || title == query.text || concise == query.text {
        0
    } else if query.exact(&title) || query.exact(&concise) {
        1
    } else if query.contains(&field) || query.related(&field) {
        2
    } else if query.contains(&context) {
        3
    } else {
        let answer = fold(&checklist::answer(item));
        if !query.contains(&format!("{context} {answer}")) && !query.related(&answer) {
            return None;
        }
        4
    };
    Some((priority, !crate::departure::outstanding(item), title.len()))
}

#[cfg(test)]
fn matches_field(item: &Item, terms: &str) -> bool {
    rank(item, &Query::new(terms)).is_some()
}

fn excerpt(answer: &str, query: &Query) -> String {
    let text = answer.split_whitespace().collect::<Vec<_>>().join(" ");
    if text.chars().count() <= 94 {
        return text;
    }
    let lower = fold(&text);
    let at = query
        .text
        .split_whitespace()
        .filter_map(|word| lower.find(word))
        .min()
        .unwrap_or(0);
    // Find a word boundary in the original, even for an expanded umlaut.
    let before = lower[..at].split_whitespace().count().saturating_sub(5);
    let rest = text
        .split_whitespace()
        .skip(before)
        .collect::<Vec<_>>()
        .join(" ");
    let sample: String = rest.chars().take(90).collect();
    format!(
        "{}{}{}",
        if before > 0 { "…" } else { "" },
        sample,
        if rest.len() > sample.len() { "…" } else { "" }
    )
}

impl Landing {
    pub(super) fn find_button(&self, cx: &mut Context<Self>) -> gpui::Stateful<Div> {
        let name = if self.nav.pane == Pane::Audio {
            "Search transcript"
        } else {
            "Search fields"
        };
        button("find", name)
            .px_2()
            .gap_1()
            .justify_center()
            .rounded_lg()
            .hover(|s| s.bg(rgb(TINT)))
            .child(icon(include_bytes!("../assets/icons/search.svg"), 17., INK))
            .when(
                self.nav.pane == Pane::Checklist
                    && (self.checklist_state.is_index() || self.nav.wide),
                |s| s.child(label("Search fields", 13., INK).whitespace_nowrap()),
            )
            .tooltip(move |_, cx| cx.new(|_| crate::ControlHint(name.into())).into())
            .on_click(cx.listener(|this, _, win, cx| this.start_find(win, cx)))
    }

    pub(super) fn start_find(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        if self.schedule.open
            || self.nav.source.is_some()
            || self.gallery.enlarged.is_some()
            || !matches!(self.nav.pane, Pane::Checklist | Pane::Audio)
        {
            return;
        }
        if let Some(find) = &self.nav.find {
            win.focus(&find.input.focus_handle(cx), cx);
            win.request_virtual_keyboard();
            return;
        }
        let hint = if self.nav.pane == Pane::Audio {
            "Search words or speakers"
        } else {
            "Search fields and answers"
        };
        let input = cx.new(|cx| FieldInput::new(hint, hint, "", cx));
        let scroll = ScrollHandle::new();
        let results = scroll.clone();
        cx.observe(&input, move |_, _, cx| {
            results.set_offset(Default::default());
            cx.notify();
        })
        .detach();
        cx.subscribe_in(&input, win, |this, _, _: &Submit, win, cx| {
            win.focus(&this.focus.root, cx);
            win.dismiss_virtual_keyboard();
        })
        .detach();
        win.focus(&input.focus_handle(cx), cx);
        win.request_virtual_keyboard();
        self.nav.find = Some(Find { input, scroll });
        cx.notify();
    }

    pub(super) fn stop_find(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.nav.find = None;
        win.dismiss_virtual_keyboard();
        win.focus(&self.focus.root, cx);
        cx.notify();
    }

    pub(super) fn find_bar(&self, find: &Find, cx: &mut Context<Self>) -> Div {
        div()
            .flex()
            .items_center()
            .gap_2()
            .px_4()
            .py_2()
            .bg(rgb(WHITE))
            .child(div().min_w_0().flex_1().child(find.input.clone()))
            .child(
                button("cancel-find", "Cancel search")
                    .px_1()
                    .child(label("Cancel", 14., 0x2350c8))
                    .on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
            )
    }

    pub(super) fn find_results(&self, find: &Find, cx: &mut Context<Self>) -> Div {
        let terms = find.input.read(cx).text().trim();
        let transcript = self.nav.pane == Pane::Audio;
        let results: Vec<_> = if transcript {
            self.visit
                .segments
                .iter()
                .enumerate()
                .filter_map(|(i, segment)| {
                    let time = timecode(segment.time_seconds as u32);
                    matches_terms(
                        &format!("{time} {} {}", segment.speaker, segment.text),
                        terms,
                    )
                    .then(|| {
                        (
                            i,
                            format!("{time}   {}", segment.speaker),
                            segment.text.clone(),
                        )
                    })
                })
                .collect()
        } else {
            let query = Query::new(terms);
            let mut hits: Vec<_> = self
                .visit
                .items
                .iter()
                .enumerate()
                .filter_map(|(i, item)| Some((rank(item, &query)?, i, item)))
                .collect();
            if !query.text.is_empty() {
                hits.sort_by_key(|(score, _, _)| *score);
            }
            hits.into_iter()
                .map(|((priority, _, _), i, item)| {
                    let detail = match item.status {
                        Status::Missing => "Missing".into(),
                        Status::Conflict => "Conflict".into(),
                        Status::NeedsHuman => "Check on site".into(),
                        Status::NotApplicable => "Not applicable".into(),
                        Status::Filled => excerpt(&checklist::answer(item), &query),
                    };
                    let detail = if priority == 4 && item.status != Status::Filled {
                        format!("{detail} · {}", excerpt(&checklist::answer(item), &query))
                    } else {
                        detail
                    };
                    (
                        i,
                        item.display_title().to_owned(),
                        format!(
                            "{} · {} · {detail}",
                            trade_name(&item.trade),
                            section_name(&item.section)
                        ),
                    )
                })
                .collect()
        };
        let summary = match (transcript, results.len()) {
            (true, 0) => "No passages found. Try a word or speaker.".into(),
            (false, 0) => "No fields found. Try a field name or answer.".into(),
            (true, 1) => "1 passage".into(),
            (false, 1) => "1 field".into(),
            (true, n) => format!("{n} passages"),
            (false, n) => format!("{n} fields"),
        };
        div()
            .px_4()
            .py_3()
            .flex()
            .flex_col()
            .child(label(summary, 14., MUTED).pb_2())
            .children(results.into_iter().map(|(index, title, detail)| {
                div()
                    .id(("result", index))
                    .role(Role::Button)
                    .aria_label(format!("{title}. {detail}"))
                    .focusable()
                    .tab_stop(true)
                    .cursor_pointer()
                    .border_b_1()
                    .border_color(rgb(LINE))
                    .focus_visible(|s| s.bg(rgb(TINT)).border_color(rgb(BLUE)))
                    .hover(|s| s.bg(rgb(TINT)))
                    .min_h(px(60.))
                    .py_3()
                    .gap_2()
                    .flex()
                    .items_center()
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .min_w_0()
                            .flex_1()
                            .gap_1()
                            .child(
                                label(
                                    title,
                                    if transcript { 13. } else { 15. },
                                    if transcript { 0x2350c8 } else { INK },
                                )
                                .font_weight(FontWeight::MEDIUM)
                                .line_height(px(20.)),
                            )
                            .child(
                                label(
                                    detail,
                                    if transcript { 15. } else { 14. },
                                    if transcript { INK } else { MUTED },
                                )
                                .line_height(px(21.)),
                            ),
                    )
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        16.,
                        MUTED,
                    ))
                    .on_click(cx.listener(move |this, _, win, cx| {
                        this.stop_find(win, cx);
                        if transcript {
                            this.show_segment(index, win, cx);
                        } else {
                            this.go_to_field(index, win, cx);
                        }
                    }))
            }))
    }
}

pub(super) fn scroll_to_anchor(anchor: ScrollAnchor, win: &mut Window) {
    // Defer until GPUI has laid out the destination pane.
    win.on_next_frame(move |win, cx| {
        anchor.scroll_to(win, cx);
        win.on_next_frame(|win, _| win.refresh());
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn bilingual_meter_search_leads_with_the_device_number() {
        let visit = crate::visit::Visit::load(0);
        for key in ["Zähler", "Zaehler", "Stromzähler", "meter", "Zählernummer"] {
            let query = Query::new(key);
            let top = visit
                .items
                .iter()
                .filter_map(|i| Some((rank(i, &query)?, i)))
                .min_by_key(|(score, _)| *score)
                .unwrap();
            assert_eq!(top.1.title, "Meter number", "{key}");
        }
    }
    #[test]
    fn search_across_sections_answers_and_speakers() {
        let visit = crate::visit::Visit::load(0);
        let fields = |query| {
            visit
                .items
                .iter()
                .filter(|item| matches_field(item, query))
                .count()
        };
        assert_eq!(fields("CaBiNet number"), 1);
        assert_eq!(fields("Cabinet interior"), 1);
        assert_eq!(fields("Building notes"), 1);
        assert!(fields("frankfurt") > 0);
        assert!(fields("power attorney heat") > 0);
        assert_eq!(fields("unknown query"), 0);
        assert!(matches_terms("Müller said 10 kWh", "KWH müLLer"));
    }
}
