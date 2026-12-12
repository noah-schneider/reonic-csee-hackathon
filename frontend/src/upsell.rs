//! "Additional offers" at the end of the checklist: rule-based suggestions for the consultant only.
//! The server recomputes them from the current checklist and photo findings; this view stores
//! what the consultant did (mentioned, customer interested, dismissed) and shows a preliminary
//! price range for the offers the customer liked.
use std::hash::{DefaultHasher, Hash, Hasher};

use gpui::{Context, Div, FontWeight, SharedString, Stateful, div, prelude::*, px, rgb};
use serde::Deserialize;
use serde_json::json;

use crate::visit::Evidence;
use crate::{INK, LINE, Landing, MUTED, TINT, WHITE, button, heading, icon, label};

const LINK: u32 = 0x2350c8;
const OK_BG: u32 = 0xd8f0dd;
const OK_TEXT: u32 = 0x166a30;
const NEUTRAL: u32 = 0xf4f4f5;
const NO_TEXT: u32 = 0x52525b;
const WARN_TEXT: u32 = 0x7a5a0a;
const WARN_BG: u32 = 0xfceec8;

#[derive(Clone, Deserialize)]
pub struct Localized {
    pub en: String,
    pub de: Option<String>,
}

#[derive(Clone, Copy, Deserialize, PartialEq, Debug)]
pub struct Range {
    pub low: u32,
    pub high: u32,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Offer {
    pub id: String,
    pub name: Localized,
    pub reason: Option<Localized>,
    #[serde(default)]
    pub evidence: Vec<Evidence>,
    pub one_off: Option<Range>,
    pub monthly: Option<Range>,
    pub price_suffix: Option<Localized>,
    #[serde(default)]
    pub mentioned: bool,
    pub interested: Option<String>,
    #[serde(default)]
    pub dismissed: bool,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MonthlyLine {
    pub name: Localized,
    pub per_month: Range,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Summary {
    pub interested_count: u32,
    pub one_off: Range,
    #[serde(default)]
    pub monthly: Vec<MonthlyLine>,
    pub text: Option<Localized>,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Offers {
    pub as_of: String,
    pub placeholder: bool,
    pub price_note: Localized,
    pub offers: Vec<Offer>,
    pub summary: Summary,
}

/// The consultant's change to one offer.
enum Change {
    Mentioned(bool),
    Interested(Option<&'static str>),
    Dismissed(bool),
}

#[derive(Default)]
pub struct Upsells {
    /// Visit and checklist state the current list was computed for.
    loaded_for: Option<(String, u64)>,
    data: Option<Offers>,
    task: Option<gpui::Task<()>>,
    failed: bool,
    save_failed: bool,
    show_dismissed: bool,
    copied: bool,
}

/// Changes whenever answers, citations or photos change, i.e. after every run or operator edit.
fn checklist_stamp(visit: &crate::visit::Visit) -> u64 {
    let mut hash = DefaultHasher::new();
    visit.id.hash(&mut hash);
    visit.photos.len().hash(&mut hash);
    visit
        .photos
        .iter()
        .filter(|p| p.observation.is_some())
        .count()
        .hash(&mut hash);
    for item in &visit.items {
        item.id.hash(&mut hash);
        (item.status as u8).hash(&mut hash);
        item.values.hash(&mut hash);
        item.photos.hash(&mut hash);
        item.evidence.len().hash(&mut hash);
        item.note.hash(&mut hash);
    }
    hash.finish()
}

/// Thousands with a comma, as in the rest of the English UI: 25,000.
fn euros(value: u32) -> String {
    let digits = value.to_string();
    let mut out = String::new();
    for (i, c) in digits.chars().enumerate() {
        if i > 0 && (digits.len() - i).is_multiple_of(3) {
            out.push(',');
        }
        out.push(c);
    }
    out
}

fn range(r: Range) -> String {
    if r.low == r.high {
        euros(r.low)
    } else {
        format!("{}–{}", euros(r.low), euros(r.high))
    }
}

/// Main price and an optional monthly add-on: ("5,000–9,000 €", None), ("0–10 € / month", None),
/// ("500–1,500 €", Some("+ 3–8 € / month")).
fn price_lines(offer: &Offer) -> (String, Option<String>) {
    let monthly = offer.monthly.map(|m| format!("{} € / month", range(m)));
    match (offer.one_off, monthly) {
        (Some(one_off), monthly) => (
            format!("{} €", range(one_off)),
            monthly.map(|m| format!("+ {m}")),
        ),
        (None, Some(monthly)) => (monthly, None),
        (None, None) => (String::new(), None),
    }
}

impl Offers {
    fn visible(&self, dismissed: bool) -> impl Iterator<Item = (usize, &Offer)> {
        self.offers
            .iter()
            .enumerate()
            .filter(move |(_, o)| o.dismissed == dismissed)
    }

    /// Recompute the summary locally so a tap updates the totals before the server replies.
    fn resummarize(&mut self) {
        let mut one_off = Range { low: 0, high: 0 };
        let mut monthly = vec![];
        let mut count = 0;
        for offer in self
            .offers
            .iter()
            .filter(|o| o.interested.as_deref() == Some("yes") && !o.dismissed)
        {
            count += 1;
            if let Some(r) = offer.one_off {
                one_off.low += r.low;
                one_off.high += r.high;
            }
            if let Some(r) = offer.monthly {
                monthly.push(MonthlyLine {
                    name: offer.name.clone(),
                    per_month: r,
                });
            }
        }
        if count != self.summary.interested_count {
            // The copy text is rebuilt by the server; never copy a stale one.
            self.summary.text = None;
        }
        self.summary = Summary {
            interested_count: count,
            one_off,
            monthly,
            text: self.summary.text.take(),
        };
    }
}

impl Landing {
    /// Fetch suggestions once per visit and again whenever the checklist changes.
    pub(crate) fn sync_upsells(&mut self, cx: &mut Context<Self>) {
        if self.visit.id.is_empty() || self.upsells.task.is_some() {
            return;
        }
        let key = (self.visit.id.clone(), checklist_stamp(&self.visit));
        if self.upsells.loaded_for.as_ref() == Some(&key) {
            return;
        }
        if self
            .upsells
            .loaded_for
            .as_ref()
            .is_some_and(|(id, _)| *id != key.0)
        {
            self.upsells = Default::default();
        }
        self.upsells.loaded_for = Some(key.clone());
        let id = key.0;
        self.upsells.task = Some(cx.spawn(async move |entity, cx| {
            let result: Result<Offers, String> =
                crate::api::json("GET", &format!("/{id}/upsells"), None).await;
            let _ = entity.update(cx, |this, cx| {
                this.upsells.task = None;
                if this.visit.id != id {
                    return;
                }
                match result {
                    Ok(data) => {
                        this.upsells.data = Some(data);
                        this.upsells.failed = false;
                    }
                    Err(_) => this.upsells.failed = true,
                }
                cx.notify();
            });
        }));
    }

    fn change_offer(&mut self, offer: usize, change: Change, cx: &mut Context<Self>) {
        let Some(data) = self.upsells.data.as_mut() else {
            return;
        };
        let Some(item) = data.offers.get_mut(offer) else {
            return;
        };
        let body = match change {
            Change::Mentioned(value) => {
                item.mentioned = value;
                json!({ "offerId": item.id, "mentioned": value })
            }
            Change::Interested(value) => {
                item.interested = value.map(str::to_owned);
                // Saying yes or no means it was brought up.
                if value.is_some() && !item.mentioned {
                    item.mentioned = true;
                }
                json!({
                    "offerId": item.id,
                    "interested": value.unwrap_or("unset"),
                    "mentioned": item.mentioned,
                })
            }
            Change::Dismissed(value) => {
                item.dismissed = value;
                json!({ "offerId": item.id, "dismissed": value })
            }
        };
        data.resummarize();
        self.upsells.copied = false;
        self.upsells.save_failed = false;
        let id = self.visit.id.clone();
        cx.spawn(async move |entity, cx| {
            let result: Result<Offers, String> =
                crate::api::json("PATCH", &format!("/{id}/upsells"), Some(body)).await;
            let _ = entity.update(cx, |this, cx| {
                if this.visit.id != id {
                    return;
                }
                match result {
                    Ok(data) => this.upsells.data = Some(data),
                    Err(_) => {
                        // Reload the saved state instead of showing an unsaved choice.
                        this.upsells.save_failed = true;
                        this.upsells.loaded_for = None;
                        this.sync_upsells(cx);
                    }
                }
                cx.notify();
            });
        })
        .detach();
        cx.notify();
    }

    fn copy_offer_summary(&mut self, cx: &mut Context<Self>) {
        let Some(text) = self
            .upsells
            .data
            .as_ref()
            .and_then(|d| d.summary.text.as_ref())
            .map(|t| t.de.clone().unwrap_or_else(|| t.en.clone()))
        else {
            return;
        };
        #[cfg(not(target_family = "wasm"))]
        {
            cx.write_to_clipboard(gpui::ClipboardItem::new_string(text));
            self.upsells.copied = true;
        }
        #[cfg(target_family = "wasm")]
        {
            use wasm_bindgen::prelude::*;
            #[wasm_bindgen(module = "/web/api.js")]
            extern "C" {
                #[wasm_bindgen(catch,js_name=copyDraft)]
                async fn copy_draft(text: &str) -> Result<(), JsValue>;
            }
            cx.spawn(async move |entity, cx| {
                let ok = copy_draft(&text).await.is_ok();
                let _ = entity.update(cx, |this, cx| {
                    this.upsells.copied = ok;
                    cx.notify();
                });
            })
            .detach();
        }
        cx.notify();
    }

    fn open_offer_evidence(
        &mut self,
        source: Evidence,
        win: &mut gpui::Window,
        cx: &mut Context<Self>,
    ) {
        match source {
            Evidence::Photo { file } => self.open_photo_file(&file, win, cx),
            Evidence::Transcript {
                segment: Some(n), ..
            } if n < self.visit.segments.len() => self.show_segment(n, win, cx),
            Evidence::Transcript { .. } => {}
        }
    }

    /// The section after the last checklist trade. None until the first response arrives.
    /// End of the checklist index. Phones and a full-width index show the list itself; the
    /// narrow desktop sidebar shows a link that opens it as a page next to the photos.
    pub(crate) fn upsell_entry(&self, phone: bool, cx: &mut Context<Self>) -> Option<Div> {
        if phone || self.checklist_state.is_index() {
            let body = self.upsell_body(phone, cx)?;
            return Some(
                section_frame()
                    .child(section_header(self.offer_count()))
                    .child(body),
            );
        }
        let count = self.offer_count()?;
        let interested = self
            .upsells
            .data
            .as_ref()
            .map_or(0, |d| d.summary.interested_count);
        let selected = matches!(
            self.checklist_state.page,
            crate::checklist_navigation::Page::Offers
        );
        let status = match interested {
            0 => format!("{count} suggested"),
            n => format!("{n} interested"),
        };
        Some(
            div().border_t_1().border_color(rgb(LINE)).child(
                button("upsell-open", format!("Additional offers, {status}"))
                    .min_h(px(44.))
                    .px(px(2.))
                    .gap_2()
                    .rounded_md()
                    .when(selected, |s| s.bg(rgb(TINT)))
                    .hover(|s| s.bg(rgb(TINT)))
                    .child(
                        label("Additional offers", 17., INK)
                            .font_weight(FontWeight::SEMIBOLD)
                            .flex_1()
                            .min_w_0(),
                    )
                    .child(label(status, 14., LINK))
                    .child(icon(
                        include_bytes!("../assets/icons/chevron-right.svg"),
                        14.,
                        LINK,
                    ))
                    .on_click(cx.listener(|this, _, win, cx| {
                        this.checklist_page(crate::checklist_navigation::Page::Offers, win, cx)
                    })),
            ),
        )
    }

    /// The offers page in the checklist column; the page bar carries the title.
    pub(crate) fn upsell_page(&self, phone: bool, cx: &mut Context<Self>) -> Div {
        let body = self.upsell_body(phone, cx).unwrap_or_else(|| {
            let text = if self.upsells.task.is_some() || self.upsells.data.is_none() {
                "Loading offers…"
            } else {
                "No offers for this visit yet. They appear once answers or photos support them."
            };
            div().child(label(text, 14., MUTED).py_2())
        });
        div().flex().flex_col().pt_1().pb_4().child(body)
    }

    fn offer_count(&self) -> Option<usize> {
        let data = self.upsells.data.as_ref()?;
        Some(data.visible(false).count())
    }

    fn upsell_body(&self, phone: bool, cx: &mut Context<Self>) -> Option<Div> {
        let state = &self.upsells;
        let data = match (&state.data, state.failed) {
            (Some(data), _) => data,
            (None, true) => {
                return Some(
                    div().child(label("Offers are unavailable right now.", 14., MUTED).py_2()),
                );
            }
            (None, false) => return None,
        };
        let active: Vec<_> = data.visible(false).collect();
        let dismissed: Vec<_> = data.visible(true).collect();
        if active.is_empty() && dismissed.is_empty() {
            return None;
        }
        // Tablet portrait gives the index the full column; elsewhere it is about 300–420 px.
        let inline = !phone && !self.wide;
        let mut list = div().flex().flex_col();
        for (n, (index, offer)) in active.iter().enumerate() {
            list = list.child(self.offer_row(*index, offer, n > 0, inline, cx));
        }
        let mut section = div()
            .flex()
            .flex_col()
            .child(
                label("Only you see this list.", 13., MUTED)
                    .line_height(px(18.))
                    .pb_1(),
            )
            .child(list);
        if !dismissed.is_empty() {
            let open = state.show_dismissed;
            section = section.child(
                button(
                    "upsell-dismissed",
                    format!(
                        "{} {} dismissed offers",
                        if open { "Hide" } else { "Show" },
                        dismissed.len()
                    ),
                )
                .aria_expanded(open)
                .gap_1()
                .rounded_md()
                .hover(|s| s.bg(rgb(TINT)))
                .child(label(
                    if open {
                        "Hide dismissed".to_owned()
                    } else {
                        format!("{} dismissed", dismissed.len())
                    },
                    14.,
                    LINK,
                ))
                .child(icon(
                    if open {
                        include_bytes!("../assets/icons/chevron-up.svg")
                    } else {
                        include_bytes!("../assets/icons/chevron-down.svg")
                    },
                    14.,
                    LINK,
                ))
                .on_click(cx.listener(|this, _, _, cx| {
                    this.upsells.show_dismissed = !this.upsells.show_dismissed;
                    cx.notify();
                })),
            );
            if open {
                section = section.children(
                    dismissed
                        .iter()
                        .map(|(index, offer)| self.dismissed_row(*index, offer, cx)),
                );
            }
        }
        if state.save_failed {
            section = section.child(
                label(
                    "Could not save. Showing the last saved choices.",
                    13.,
                    WARN_TEXT,
                )
                .py_1(),
            );
        }
        Some(section.child(self.offer_summary(data, cx)))
    }

    fn offer_row(
        &self,
        index: usize,
        offer: &Offer,
        divider: bool,
        inline: bool,
        cx: &mut Context<Self>,
    ) -> Div {
        let name = offer.name.en.clone();
        let (main_price, extra_price) = price_lines(offer);
        let title = div()
            .flex()
            .items_baseline()
            .gap_2()
            .child(
                label(name.clone(), 15., INK)
                    .font_weight(FontWeight::SEMIBOLD)
                    .line_height(px(20.))
                    .flex_1()
                    .min_w_0(),
            )
            .child(
                div()
                    .flex()
                    .flex_col()
                    .items_end()
                    .flex_shrink_0()
                    // A monthly add-on goes beneath the one-off price so long names keep their width.
                    .child(
                        label(main_price, 14., INK)
                            .line_height(px(20.))
                            .whitespace_nowrap(),
                    )
                    .when_some(extra_price, |s, extra| {
                        s.child(
                            label(extra, 13., NO_TEXT)
                                .line_height(px(18.))
                                .whitespace_nowrap(),
                        )
                    })
                    .when_some(offer.price_suffix.as_ref(), |s, suffix| {
                        s.child(
                            label(suffix.en.clone(), 12., MUTED)
                                .line_height(px(16.))
                                .whitespace_nowrap(),
                        )
                    }),
            );
        let why = self.offer_reason(index, offer, cx);
        let body = if inline {
            div()
                .flex()
                .items_center()
                .gap_4()
                .child(
                    div()
                        .flex_1()
                        .min_w_0()
                        .flex()
                        .flex_col()
                        .gap(px(2.))
                        .child(title)
                        .child(why),
                )
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap_3()
                        .flex_shrink_0()
                        .child(self.mentioned_toggle(index, offer, cx))
                        .child(self.interest_toggle(index, offer, cx)),
                )
        } else {
            div()
                .flex()
                .flex_col()
                .gap(px(2.))
                .child(title)
                .child(why)
                .child(
                    div()
                        .flex()
                        .items_center()
                        .justify_between()
                        .gap_2()
                        .child(self.mentioned_toggle(index, offer, cx))
                        .child(self.interest_toggle(index, offer, cx)),
                )
        };
        div()
            .flex()
            .items_start()
            .gap_1()
            .py_2()
            .when(divider, |s| s.border_t_1().border_color(rgb(LINE)))
            .child(body.flex_1().min_w_0())
            .child(
                button(
                    SharedString::from(format!("upsell-dismiss-{}", offer.id)),
                    format!("Dismiss {name}"),
                )
                .w(px(36.))
                .min_h(px(36.))
                .justify_center()
                .rounded_md()
                .hover(|s| s.bg(rgb(TINT)))
                .child(icon(include_bytes!("../assets/icons/x.svg"), 15., MUTED))
                .on_click(cx.listener(move |this, _, _, cx| {
                    this.change_offer(index, Change::Dismissed(true), cx)
                })),
            )
    }

    /// "Customer asked about a battery  “Just solar with a battery for now.” 0:58 ›" (link in blue)
    fn offer_reason(&self, index: usize, offer: &Offer, cx: &mut Context<Self>) -> Div {
        let reason = offer
            .reason
            .as_ref()
            .map(|r| r.en.clone())
            .unwrap_or_default();
        let line = div()
            .flex()
            .flex_wrap()
            .items_center()
            .gap_x_2()
            .child(label(reason, 13., MUTED).line_height(px(18.)));
        let Some(source) = offer.evidence.first().cloned() else {
            return line;
        };
        let (text, target) = match &source {
            Evidence::Photo { file } => {
                let shown = self
                    .visit
                    .photos
                    .iter()
                    .find(|p| p.key == *file)
                    .map_or(file.clone(), |p| p.file.clone());
                (format!("Photo {shown}"), format!("Open photo {shown}"))
            }
            Evidence::Transcript { segment, quote, .. } => {
                let short: String = if quote.chars().count() > 46 {
                    let cut: String = quote.chars().take(44).collect();
                    format!("“{}…”", cut.trim_end())
                } else {
                    format!("“{quote}”")
                };
                match segment.and_then(|n| self.visit.segments.get(n)) {
                    Some(said) => {
                        let time = crate::timecode(said.time_seconds as u32);
                        (
                            format!("{short} {time}"),
                            format!("Open transcript at {time}"),
                        )
                    }
                    None => (short, String::new()),
                }
            }
        };
        if target.is_empty() {
            return line.child(label(text, 13., MUTED).line_height(px(18.)));
        }
        line.child(
            button(("upsell-evidence", index), target)
                .min_h(px(32.))
                .min_w_0()
                .gap(px(2.))
                .rounded_md()
                .hover(|s| s.bg(rgb(TINT)))
                .child(
                    label(text, 13., LINK)
                        .line_height(px(18.))
                        .min_w_0()
                        .truncate(),
                )
                .child(icon(
                    include_bytes!("../assets/icons/chevron-right.svg"),
                    13.,
                    LINK,
                ))
                .on_click(cx.listener(move |this, _, win, cx| {
                    this.open_offer_evidence(source.clone(), win, cx)
                })),
        )
    }

    fn mentioned_toggle(
        &self,
        index: usize,
        offer: &Offer,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let checked = offer.mentioned;
        button(
            SharedString::from(format!("upsell-mentioned-{}", offer.id)),
            format!("Mentioned {} to customer", offer.name.en),
        )
        .role(gpui::Role::CheckBox)
        .aria_toggled(if checked {
            gpui::Toggled::True
        } else {
            gpui::Toggled::False
        })
        .gap_2()
        .pr_1()
        .rounded_md()
        .hover(|s| s.bg(rgb(TINT)))
        .child(
            div()
                .size(px(18.))
                .flex()
                .items_center()
                .justify_center()
                .rounded(px(4.))
                .border_1()
                .border_color(rgb(if checked { INK } else { 0xa1a1aa }))
                .bg(rgb(if checked { INK } else { WHITE }))
                .when(checked, |s| {
                    s.child(icon(
                        include_bytes!("../assets/icons/check.svg"),
                        13.,
                        WHITE,
                    ))
                }),
        )
        .child(label("Mentioned to customer", 13., INK).whitespace_nowrap())
        .on_click(cx.listener(move |this, _, _, cx| {
            this.change_offer(index, Change::Mentioned(!checked), cx)
        }))
    }

    fn interest_toggle(&self, index: usize, offer: &Offer, cx: &mut Context<Self>) -> Div {
        let current = offer.interested.clone();
        let option =
            |value: &'static str, text: &'static str, bg: u32, fg: u32, cx: &mut Context<Self>| {
                let on = current.as_deref() == Some(value);
                button(
                    SharedString::from(format!("upsell-{value}-{}", offer.id)),
                    format!("Customer interested in {}: {text}", offer.name.en),
                )
                .role(gpui::Role::RadioButton)
                .aria_selected(on)
                .min_h(px(32.))
                .px(px(10.))
                .justify_center()
                .rounded_full()
                .when(on, |s| s.bg(rgb(bg)))
                .when(!on, |s| s.hover(|s| s.bg(rgb(NEUTRAL))))
                .child(
                    label(text, 13., if on { fg } else { MUTED }).font_weight(if on {
                        FontWeight::SEMIBOLD
                    } else {
                        FontWeight::MEDIUM
                    }),
                )
                .on_click(cx.listener(move |this, _, _, cx| {
                    // Tapping the active choice clears it.
                    let next = if on { None } else { Some(value) };
                    this.change_offer(index, Change::Interested(next), cx)
                }))
            };
        div()
            .flex()
            .items_center()
            .gap_1()
            .child(label("Interested", 13., MUTED).whitespace_nowrap())
            .child(
                div()
                    .id(SharedString::from(format!("upsell-interest-{}", offer.id)))
                    .role(gpui::Role::RadioGroup)
                    .aria_label(format!("Customer interested in {}", offer.name.en))
                    .flex()
                    .items_center()
                    .p(px(2.))
                    .rounded_full()
                    .border_1()
                    .border_color(rgb(LINE))
                    .child(option("yes", "Yes", OK_BG, OK_TEXT, cx))
                    .child(option("no", "No", NEUTRAL, NO_TEXT, cx)),
            )
    }

    fn dismissed_row(&self, index: usize, offer: &Offer, cx: &mut Context<Self>) -> Div {
        div()
            .flex()
            .items_center()
            .gap_2()
            .pl_1()
            .child(
                label(offer.name.en.clone(), 14., MUTED)
                    .flex_1()
                    .min_w_0()
                    .truncate(),
            )
            .child(
                button(
                    SharedString::from(format!("upsell-restore-{}", offer.id)),
                    format!("Restore {}", offer.name.en),
                )
                .px_2()
                .rounded_md()
                .hover(|s| s.bg(rgb(TINT)))
                .child(label("Restore", 14., LINK).font_weight(FontWeight::MEDIUM))
                .on_click(cx.listener(move |this, _, _, cx| {
                    this.change_offer(index, Change::Dismissed(false), cx)
                })),
            )
    }

    fn offer_summary(&self, data: &Offers, cx: &mut Context<Self>) -> Div {
        let summary = &data.summary;
        let frame = div()
            .mt_3()
            .p_4()
            .rounded_xl()
            .bg(rgb(NEUTRAL))
            .flex()
            .flex_col()
            .gap_2()
            .child(
                label("Rough price range to give the customer", 15., INK)
                    .font_weight(FontWeight::SEMIBOLD)
                    .line_height(px(20.)),
            );
        if summary.interested_count == 0 {
            return frame.child(
                label(
                    "Mark offers the customer is interested in to see a range.",
                    13.,
                    MUTED,
                )
                .line_height(px(18.)),
            );
        }
        // Name on the left, amount on the right, so ranges line up for reading them out.
        let row = |name: String, value: String, strong: bool| {
            div()
                .flex()
                .items_start()
                .gap_3()
                .child(
                    label(name, 14., if strong { INK } else { NO_TEXT })
                        .line_height(px(20.))
                        .flex_1()
                        .min_w_0(),
                )
                .child(
                    label(value, if strong { 15. } else { 14. }, INK)
                        .when(strong, |s| s.font_weight(FontWeight::SEMIBOLD))
                        .line_height(px(20.))
                        .whitespace_nowrap(),
                )
        };
        let mut frame = frame;
        if summary.one_off.high > 0 {
            frame = frame.child(row(
                "One-off".into(),
                format!("{} €", range(summary.one_off)),
                true,
            ));
        }
        if !summary.monthly.is_empty() {
            frame = frame.child(
                label("Monthly", 13., MUTED)
                    .line_height(px(18.))
                    .when(summary.one_off.high > 0, |s| s.pt_1()),
            );
            for line in &summary.monthly {
                frame = frame.child(row(
                    line.name.en.clone(),
                    format!("{} € / month", range(line.per_month)),
                    false,
                ));
            }
        }
        let copied = self.upsells.copied;
        frame
            .child(
                div().px_2().py_1().rounded_md().bg(rgb(WARN_BG)).child(
                    label(
                        format!(
                            "Preliminary. {}.{}",
                            data.price_note.en,
                            if data.placeholder {
                                format!(" Placeholder prices as of {}.", data.as_of)
                            } else {
                                String::new()
                            }
                        ),
                        12.,
                        WARN_TEXT,
                    )
                    .line_height(px(17.)),
                ),
            )
            .when(summary.text.is_some(), |s| {
                s.child(
                    button("upsell-copy", "Copy German text for the customer")
                        .self_start()
                        .gap_2()
                        .px_3()
                        .rounded_full()
                        .bg(rgb(INK))
                        .child(icon(
                            if copied {
                                include_bytes!("../assets/icons/check.svg")
                            } else {
                                include_bytes!("../assets/icons/copy.svg")
                            },
                            15.,
                            WHITE,
                        ))
                        .child(
                            label(
                                if copied { "Copied" } else { "Copy German text" },
                                14.,
                                WHITE,
                            )
                            .font_weight(FontWeight::MEDIUM),
                        )
                        .on_click(cx.listener(|this, _, _, cx| this.copy_offer_summary(cx))),
                )
            })
    }
}

fn section_frame() -> Div {
    div()
        .mt_4()
        .pt_2()
        .pb_4()
        .border_t_1()
        .border_color(rgb(LINE))
        .flex()
        .flex_col()
}

fn section_header(count: Option<usize>) -> Div {
    div()
        .flex()
        .items_center()
        .gap_2()
        .min_h(px(44.))
        .px(px(2.))
        .child(
            heading("upsell-heading", "Additional offers", 3, 17.)
                .flex_1()
                .min_w_0(),
        )
        .when_some(count.filter(|c| *c > 0), |s, c| {
            s.child(label(c.to_string(), 14., MUTED))
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn offers() -> Offers {
        serde_json::from_value(json!({
            "asOf": "2026-12-12",
            "placeholder": true,
            "currency": "EUR",
            "priceNote": {"en": "Rough guide price, final price after planning", "de": "x"},
            "offers": [
                {"id": "battery", "name": {"en": "Battery storage"}, "reason": {"en": "Customer asked about a battery"},
                 "evidence": [{"type": "transcript", "segment": 23, "quote": "Just solar with a battery for now."}],
                 "strength": 3, "oneOff": {"low": 5000, "high": 9000},
                 "mentioned": false, "dismissed": false},
                {"id": "hems", "name": {"en": "Energy management (HEMS)"}, "evidence": [{"type": "photo", "file": "a.jpg"}],
                 "strength": 2, "service": false, "suggested": true, "oneOff": {"low": 500, "high": 1500},
                 "monthly": {"low": 3, "high": 8}, "mentioned": true, "interested": "yes", "dismissed": false},
                {"id": "dynamic_tariff", "name": {"en": "Dynamic electricity tariff"}, "evidence": [],
                 "strength": 1, "service": false, "suggested": true, "monthly": {"low": 0, "high": 10},
                 "mentioned": false, "dismissed": true}
            ],
            "summary": {"interestedCount": 1, "oneOff": {"low": 500, "high": 1500},
                        "monthly": [{"id": "hems", "name": {"en": "Energy management (HEMS)"}, "perMonth": {"low": 3, "high": 8}}],
                        "text": {"en": "e", "de": "d"}}
        }))
        .unwrap()
    }

    #[test]
    fn prices_read_like_the_installer_says_them() {
        let data = offers();
        assert_eq!(price_lines(&data.offers[0]), ("5,000–9,000 €".into(), None));
        assert_eq!(
            price_lines(&data.offers[1]),
            ("500–1,500 €".into(), Some("+ 3–8 € / month".into()))
        );
        assert_eq!(
            price_lines(&data.offers[2]),
            ("0–10 € / month".into(), None)
        );
        assert_eq!(euros(25000), "25,000");
        assert_eq!(euros(290), "290");
    }

    #[test]
    fn local_summary_follows_interest_and_drops_a_stale_copy_text() {
        let mut data = offers();
        assert_eq!(data.visible(false).count(), 2);
        data.offers[0].interested = Some("yes".into());
        data.resummarize();
        assert_eq!(data.summary.interested_count, 2);
        assert_eq!(
            data.summary.one_off,
            Range {
                low: 5500,
                high: 10500
            }
        );
        assert_eq!(data.summary.monthly.len(), 1);
        assert!(data.summary.text.is_none());
        // Dismissed offers never count, even when marked interested.
        data.offers[2].interested = Some("yes".into());
        data.resummarize();
        assert_eq!(data.summary.interested_count, 2);
    }

    #[test]
    fn the_stamp_changes_with_answers_but_not_with_navigation() {
        let mut visit = crate::visit::Visit::load(0);
        let before = checklist_stamp(&visit);
        assert_eq!(before, checklist_stamp(&visit));
        visit.items[0].values = vec!["changed".into()];
        assert_ne!(before, checklist_stamp(&visit));
    }
}
