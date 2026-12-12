//! Find a transcript passage without losing the current reading position.
use gpui::{
    Context, Div, Entity, Focusable, FontWeight, Role, ScrollAnchor, ScrollHandle, Window, div,
    prelude::*, px, rgb,
};

use crate::{
    BLUE, INK, LINE, Landing, MUTED, Pane, TINT, WHITE, button,
    field_input::{FieldInput, Submit},
    icon, label, timecode,
};

#[derive(Clone)]
pub(super) struct Find {
    input: Entity<FieldInput>,
    pub scroll: ScrollHandle,
}

fn fold(text: &str) -> String {
    text.to_lowercase()
        .replace('ä', "ae")
        .replace('ö', "oe")
        .replace('ü', "ue")
        .replace('ß', "ss")
        .split(|c: char| !c.is_alphanumeric())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}

fn matches_terms(text: &str, terms: &str) -> bool {
    let haystack = fold(text);
    fold(terms)
        .split_whitespace()
        .all(|word| haystack.contains(word))
}

impl Landing {
    pub(super) fn transcript_search_button(&self, cx: &mut Context<Self>) -> gpui::Stateful<Div> {
        let name = "Search transcript";
        button("find", name)
            .px_2()
            .gap_1()
            .justify_center()
            .rounded_lg()
            .hover(|s| s.bg(rgb(TINT)))
            .child(icon(include_bytes!("../assets/icons/search.svg"), 17., INK))
            .tooltip(move |_, cx| cx.new(|_| crate::ControlHint(name.into())).into())
            .on_click(cx.listener(|this, _, win, cx| this.start_find(win, cx)))
    }

    pub(super) fn start_find(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        if self.schedule.open
            || self.nav.source.is_some()
            || self.gallery.enlarged.is_some()
            || self.nav.pane != Pane::Conversation
        {
            return;
        }
        if let Some(find) = &self.nav.find {
            win.focus(&find.input.focus_handle(cx), cx);
            win.request_virtual_keyboard();
            return;
        }
        let hint = "Search words or speakers";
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
        let results: Vec<_> = self
            .visit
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
            .collect();
        let summary = match results.len() {
            0 => "No passages found. Try a word or speaker.".into(),
            1 => "1 passage".into(),
            n => format!("{n} passages"),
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
                                label(title, 13., 0x2350c8)
                                    .font_weight(FontWeight::MEDIUM)
                                    .line_height(px(20.)),
                            )
                            .child(label(detail, 15., INK).line_height(px(21.))),
                    )
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        16.,
                        MUTED,
                    ))
                    .on_click(cx.listener(move |this, _, win, cx| {
                        this.stop_find(win, cx);
                        this.show_segment(index, win, cx);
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
    fn transcript_search_matches_words_and_speakers() {
        assert!(matches_terms("Müller said 10 kWh", "KWH müLLer"));
        assert!(!matches_terms("Müller said 10 kWh", "Müller meter"));
    }
}
