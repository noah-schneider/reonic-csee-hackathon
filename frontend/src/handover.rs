//! Planner handover: a private link to a printable summary of the visit, plus
//! the paperwork checklist (KfW, grid operator, Marktstammdatenregister).
//! The app never sends anything. WhatsApp and email only open a draft, and
//! the customer's document list is copied to the clipboard.
use crate::{
    INK, LINE, Landing, MUTED, Pane, TINT, WHITE, api, back_button, button, heading, label,
    page_bar, page_title,
};
use gpui::{
    Context, Div, FontWeight, ScrollHandle, Stateful, Task, Window, div, prelude::*, px, rgb,
};
use serde::Deserialize;

const LINK: u32 = 0x2350c8;
const ERROR: u32 = 0xa81d12;
const POINT_PREVIEW: usize = 5;

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Response {
    pub handover: Summary,
    pub share: Option<Share>,
    pub texts: Option<Texts>,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Summary {
    pub header: Header,
    pub risks: Vec<serde_json::Value>,
    pub open_points: Vec<OpenPoint>,
    pub photos: Vec<serde_json::Value>,
    pub paperwork: Paperwork,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Header {
    pub customer_name: Option<String>,
    pub completion_percent: u32,
    pub open_required_tasks: u32,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct OpenPoint {
    pub title: String,
    pub owner: String,
    pub action: String,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Paperwork {
    pub as_of: Option<String>,
    pub blocks: Vec<Block>,
    pub customer_message: Option<String>,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Block {
    pub title: String,
    pub groups: Vec<Group>,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Group {
    pub entries: Vec<Entry>,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Entry {
    pub label: String,
    pub value: Option<String>,
    pub status: String,
    pub detail: Option<String>,
    pub origin: Option<String>,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Share {
    pub url: String,
    pub pdf_url: String,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Texts {
    pub whatsapp: String,
    pub whatsapp_url: String,
    pub mailto: String,
    pub customer_documents: String,
}

impl Block {
    fn entries(&self) -> impl Iterator<Item = &Entry> {
        self.groups.iter().flat_map(|g| g.entries.iter())
    }

    /// Entries that still need someone: missing first, then the ones to check.
    fn open(&self) -> Vec<&Entry> {
        let mut open: Vec<_> = self.entries().filter(|e| e.status != "DONE").collect();
        open.sort_by_key(|e| e.status != "MISSING");
        open
    }

    fn missing(&self) -> usize {
        self.entries().filter(|e| e.status == "MISSING").count()
    }
}

/// Pill colors from the design language: done, check, missing.
fn status_pill(status: &str) -> Div {
    let (text, bg, fg) = match status {
        "DONE" => ("Done", 0xd8f0dd, 0x166a30),
        "CHECK" => ("Check", 0xfceec8, 0x7a5a0a),
        _ => ("Missing", 0xfad8d2, ERROR),
    };
    pill(text, bg, fg)
}

fn pill(text: impl Into<gpui::SharedString>, bg: u32, fg: u32) -> Div {
    label(text, 12., fg)
        .flex_shrink_0()
        .px(px(9.))
        .py(px(2.))
        .rounded_full()
        .bg(rgb(bg))
        .font_weight(FontWeight::SEMIBOLD)
}

fn owner(owner: &str) -> &'static str {
    match owner {
        "CUSTOMER" => "Customer",
        "PLANNER" => "Planner",
        "INSTALLER" => "Installer",
        _ => "Consultant",
    }
}

/// `2026-12-12` → `12 Dec 2026`, the app's date style.
fn day(iso: &str) -> String {
    const MONTHS: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    ];
    let mut parts = iso.splitn(3, '-');
    match (
        parts.next(),
        parts.next().and_then(|m| m.parse::<usize>().ok()),
        parts.next(),
    ) {
        (Some(y), Some(m @ 1..=12), Some(d)) => {
            format!("{} {} {y}", d.trim_start_matches('0'), MONTHS[m - 1])
        }
        _ => iso.to_owned(),
    }
}

fn plural(n: usize, one: &str, many: &str) -> String {
    format!("{n} {}", if n == 1 { one } else { many })
}

fn summary_line(h: &Summary) -> String {
    [
        plural(h.risks.len(), "risk", "risks"),
        plural(h.open_points.len(), "open point", "open points"),
        plural(h.photos.len(), "photo", "photos"),
    ]
    .join(" · ")
}

#[derive(Clone, Copy, PartialEq)]
enum Confirm {
    Rotate,
    Revoke,
}

#[derive(Default)]
pub(super) struct Handover {
    pub open: bool,
    pub scroll: ScrollHandle,
    response: Option<Response>,
    task: Option<Task<()>>,
    error: Option<String>,
    copied: Option<&'static str>,
    copy_failed: bool,
    confirm: Option<Confirm>,
    points_expanded: bool,
}

impl Handover {
    pub fn action(&self) -> &'static str {
        match &self.response {
            Some(r) if r.share.is_some() => "Link ready",
            Some(_) => "Create link",
            None => "Open",
        }
    }
}

impl Landing {
    pub(super) fn open_handover(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.handover.open = true;
        self.handover.scroll.set_offset(Default::default());
        self.handover.confirm = None;
        self.handover.copied = None;
        win.focus(&self.root_focus, cx);
        self.load_handover("GET", "", cx);
    }

    /// `GET` reads the summary, `POST` creates or rotates the link and
    /// `DELETE` turns it off. Every call returns the fresh state.
    fn load_handover(&mut self, method: &'static str, query: &str, cx: &mut Context<Self>) {
        let visit = self.visit.id.clone();
        let path = match method {
            "GET" => format!("/{visit}/handover"),
            _ => format!("/{visit}/handover/share{query}"),
        };
        let state = &mut self.handover;
        state.error = None;
        state.confirm = None;
        state.copied = None;
        state.task = Some(cx.spawn(async move |entity, cx| {
            let result = api::json::<Response>(method, &path, None).await;
            let _ = entity.update(cx, |this, cx| {
                if this.visit.id != visit {
                    return;
                }
                let state = &mut this.handover;
                state.task = None;
                match result {
                    Ok(response) => state.response = Some(response),
                    Err(e) => state.error = Some(e),
                }
                cx.notify();
            });
        }));
        cx.notify();
    }

    pub(super) fn handover_bar(&self, cx: &mut Context<Self>) -> Div {
        page_bar()
            .child(
                back_button("Back to visit")
                    .on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
            )
            .child(page_title("Planner handover"))
    }

    pub(super) fn leave_handover(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        self.handover.open = false;
        self.handover.confirm = None;
        win.focus(&self.root_focus, cx);
        self.set_pane(Pane::Visit, cx);
    }

    fn copy_text(&mut self, key: &'static str, text: String, cx: &mut Context<Self>) {
        self.handover.copied = None;
        self.handover.copy_failed = false;
        #[cfg(not(target_family = "wasm"))]
        {
            cx.write_to_clipboard(gpui::ClipboardItem::new_string(text));
            self.handover.copied = Some(key);
        }
        #[cfg(target_family = "wasm")]
        {
            use wasm_bindgen::prelude::*;
            #[wasm_bindgen(module = "/web/api.js")]
            extern "C" {
                #[wasm_bindgen(catch, js_name = copyDraft)]
                async fn copy_text(text: &str) -> Result<(), JsValue>;
            }
            cx.spawn(async move |entity, cx| {
                let ok = copy_text(&text).await.is_ok();
                let _ = entity.update(cx, |this, cx| {
                    if ok {
                        this.handover.copied = Some(key);
                    } else {
                        this.handover.copy_failed = true;
                    }
                    cx.notify();
                });
            })
            .detach();
        }
        cx.notify();
    }

    pub(super) fn handover_page(&self, cx: &mut Context<Self>) -> Div {
        let state = &self.handover;
        let page = div().flex().flex_col().p_4().gap_4();
        let Some(response) = &state.response else {
            return page.child(match &state.error {
                Some(e) => label(format!("Couldn’t load the handover. {e}"), 14., ERROR),
                None => label("Preparing the handover…", 15., MUTED),
            });
        };
        let h = &response.handover;
        let name = h
            .header
            .customer_name
            .clone()
            .unwrap_or_else(|| self.visit.homeowner.clone());
        let mut meta = vec![summary_line(h)];
        if h.header.open_required_tasks > 0 {
            meta.push(format!("checklist {}% done", h.header.completion_percent));
        }
        page.child(
            div()
                .flex()
                .flex_col()
                .gap_1()
                .child(
                    label(name, 17., INK)
                        .font_weight(FontWeight::SEMIBOLD)
                        .line_height(px(22.)),
                )
                .child(label(meta.join(" · "), 14., MUTED).line_height(px(19.))),
        )
        .when_some(state.error.clone(), |s, e| {
            s.child(label(format!("That didn’t work. {e}"), 14., ERROR))
        })
        .child(self.share_section(response, cx))
        .when(!h.open_points.is_empty(), |s| {
            s.child(self.open_points(h, cx))
        })
        .when(!h.paperwork.blocks.is_empty(), |s| {
            s.child(self.paperwork(&h.paperwork, cx))
        })
    }

    fn share_section(&self, response: &Response, cx: &mut Context<Self>) -> Div {
        let state = &self.handover;
        let busy = state.task.is_some();
        let section = div().flex().flex_col().gap_2().child(heading(
            "handover-share",
            "Share with the planner",
            3,
            16.,
        ));
        let (Some(share), Some(texts)) = (&response.share, &response.texts) else {
            return section
                .child(
                    label(
                        "Creates a private link to a printable summary with photos, risks and open points. Nothing is sent until you share it.",
                        14.,
                        MUTED,
                    )
                    .line_height(px(20.)),
                )
                .child(
                    primary("create-handover", if busy { "Creating…" } else { "Create handover link" }, !busy)
                        .when(!busy, |s| {
                            s.on_click(cx.listener(|this, _, _, cx| this.load_handover("POST", "", cx)))
                        }),
                );
        };
        let copied = |key| state.copied == Some(key);
        let url = share.url.clone();
        let pdf = format!("{}?download=true", share.pdf_url);
        let whatsapp = texts.whatsapp_url.clone();
        let whatsapp_text = texts.whatsapp.clone();
        let mailto = texts.mailto.clone();
        let link_text = url.clone();
        section
            .child(
                div()
                    .id("handover-url")
                    .px_3()
                    .py_2()
                    .rounded_lg()
                    .border_1()
                    .border_color(rgb(LINE))
                    .bg(rgb(WHITE))
                    .child(label(link_text, 13., MUTED).truncate()),
            )
            .child(primary("open-handover", "Open summary", true).on_click({
                let url = url.clone();
                cx.listener(move |_, _, _, cx| cx.open_url(&url))
            }))
            .child(
                div()
                    .grid()
                    .grid_cols(2)
                    .gap_2()
                    .child(
                        secondary(
                            "copy-handover-link",
                            if copied("link") {
                                "Copied"
                            } else {
                                "Copy link"
                            },
                        )
                        .on_click({
                            let url = url.clone();
                            cx.listener(move |this, _, _, cx| {
                                this.copy_text("link", url.clone(), cx)
                            })
                        }),
                    )
                    .child(
                        secondary("download-handover", "Download PDF")
                            .on_click(cx.listener(move |_, _, _, cx| cx.open_url(&pdf))),
                    )
                    .child(
                        secondary("whatsapp-handover", "WhatsApp")
                            .on_click(cx.listener(move |_, _, _, cx| cx.open_url(&whatsapp))),
                    )
                    .child(
                        secondary("email-handover", "Email")
                            .on_click(cx.listener(move |_, _, _, cx| cx.open_url(&mailto))),
                    ),
            )
            .child(
                text_button(
                    "copy-whatsapp-text",
                    if copied("whatsapp") {
                        "Message copied"
                    } else {
                        "Copy WhatsApp message"
                    },
                    LINK,
                )
                .on_click(cx.listener(move |this, _, _, cx| {
                    this.copy_text("whatsapp", whatsapp_text.clone(), cx)
                })),
            )
            .when(state.copy_failed, |s| {
                s.child(label(
                    "Clipboard unavailable. Open the summary and copy the address.",
                    13.,
                    0x855307,
                ))
            })
            .child(
                label(
                    "WhatsApp and email open a draft. You choose who receives it.",
                    13.,
                    MUTED,
                )
                .line_height(px(18.)),
            )
            .child(match state.confirm {
                None => {
                    div()
                        .flex()
                        .gap_3()
                        .child(text_button("rotate-handover", "New link", LINK).on_click(
                            cx.listener(|this, _, _, cx| {
                                this.handover.confirm = Some(Confirm::Rotate);
                                cx.notify();
                            }),
                        ))
                        .child(
                            text_button("revoke-handover", "Turn off link", ERROR).on_click(
                                cx.listener(|this, _, _, cx| {
                                    this.handover.confirm = Some(Confirm::Revoke);
                                    cx.notify();
                                }),
                            ),
                        )
                }
                Some(confirm) => {
                    let (text, action) = match confirm {
                        Confirm::Rotate => ("The old link stops working.", "Create new link"),
                        Confirm::Revoke => ("The planner can no longer open it.", "Turn off"),
                    };
                    div()
                        .flex()
                        .flex_col()
                        .gap_1()
                        .child(label(text, 14., INK).px_1())
                        .child(
                            div()
                                .flex()
                                .gap_3()
                                .child(text_button("confirm-handover", action, ERROR).on_click(
                                    cx.listener(move |this, _, _, cx| match confirm {
                                        Confirm::Rotate => {
                                            this.load_handover("POST", "?rotate=true", cx)
                                        }
                                        Confirm::Revoke => this.load_handover("DELETE", "", cx),
                                    }),
                                ))
                                .child(text_button("cancel-handover", "Cancel", INK).on_click(
                                    cx.listener(|this, _, _, cx| {
                                        this.handover.confirm = None;
                                        cx.notify();
                                    }),
                                )),
                        )
                }
            })
    }

    fn open_points(&self, h: &Summary, cx: &mut Context<Self>) -> Div {
        let expanded = self.handover.points_expanded;
        let points = &h.open_points;
        let more = points.len() > POINT_PREVIEW + 1;
        let shown = if expanded || !more {
            points.len()
        } else {
            POINT_PREVIEW
        };
        div()
            .flex()
            .flex_col()
            .border_t_1()
            .border_color(rgb(LINE))
            .pt_3()
            .gap_2()
            .child(heading(
                "handover-open",
                format!("Open points ({})", points.len()),
                3,
                16.,
            ))
            .children(points.iter().take(shown).map(|p| {
                div()
                    .flex()
                    .gap_2()
                    .items_start()
                    .child(
                        pill(owner(&p.owner), 0xf4f4f5, 0x52525b)
                            .w(px(84.))
                            .flex()
                            .justify_center()
                            .mt(px(1.)),
                    )
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .min_w_0()
                            .flex_1()
                            .child(label(p.title.clone(), 15., INK).line_height(px(20.)))
                            .child(label(p.action.clone(), 13., MUTED)),
                    )
            }))
            .when(more, |s| {
                let text = if expanded {
                    "Show fewer".to_owned()
                } else {
                    format!("Show {} more", points.len() - POINT_PREVIEW)
                };
                s.child(
                    text_button("more-points", text, LINK)
                        .aria_expanded(expanded)
                        .on_click(cx.listener(|this, _, _, cx| {
                            this.handover.points_expanded = !this.handover.points_expanded;
                            cx.notify();
                        })),
                )
            })
    }

    fn paperwork(&self, paperwork: &Paperwork, cx: &mut Context<Self>) -> Div {
        let message = paperwork.customer_message.clone().unwrap_or_default();
        let copied = self.handover.copied == Some("documents");
        let as_of = paperwork
            .as_of
            .as_deref()
            .map(|d| format!(" Rules as of {}.", day(d)))
            .unwrap_or_default();
        div()
            .flex()
            .flex_col()
            .border_t_1()
            .border_color(rgb(LINE))
            .pt_3()
            .gap_3()
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap_1()
                    .child(heading("handover-paperwork", "Paperwork", 3, 16.))
                    .child(
                        label(
                            format!("Nothing is submitted.{as_of} Needs a final check."),
                            13.,
                            MUTED,
                        )
                        .line_height(px(18.)),
                    ),
            )
            .children(paperwork.blocks.iter().map(block_card))
            .when(!message.trim().is_empty(), |s| {
                s.child(
                    secondary(
                        "copy-documents",
                        if copied {
                            "Document list copied"
                        } else {
                            "Send document list to customer"
                        },
                    )
                    .on_click(cx.listener(move |this, _, _, cx| {
                        this.copy_text("documents", message.clone(), cx)
                    })),
                )
                .child(
                    label(
                        "Copies a German message with the documents the customer still needs to provide.",
                        13.,
                        MUTED,
                    )
                    .line_height(px(18.)),
                )
            })
    }
}

fn block_card(block: &Block) -> Div {
    let total = block.entries().count();
    let open = block.open();
    let missing = block.missing();
    let done = total - open.len();
    let badge = if missing > 0 {
        pill(format!("{missing} missing"), 0xfad8d2, ERROR)
    } else if open.is_empty() {
        pill("Ready", 0xd8f0dd, 0x166a30)
    } else {
        pill(format!("{} to check", open.len()), 0xfceec8, 0x7a5a0a)
    };
    div()
        .flex()
        .flex_col()
        .gap_2()
        .p_3()
        .rounded_xl()
        .border_1()
        .border_color(rgb(LINE))
        .bg(rgb(WHITE))
        .child(
            div()
                .flex()
                .items_center()
                .gap_2()
                .child(
                    label(block.title.clone(), 15., INK)
                        .font_weight(FontWeight::SEMIBOLD)
                        .flex_1()
                        .min_w_0(),
                )
                .child(badge),
        )
        .child(label(format!("{done} of {total} ready"), 13., MUTED))
        .children(open.into_iter().map(|e| {
            let value = e
                .value
                .clone()
                .filter(|v| !v.trim().is_empty())
                .or_else(|| e.detail.clone())
                .unwrap_or_default();
            let reported = e.origin.as_deref() == Some("CUSTOMER");
            div()
                .flex()
                .gap_2()
                .items_start()
                .pt_2()
                .border_t_1()
                .border_color(rgb(LINE))
                .child(
                    div()
                        .flex()
                        .flex_col()
                        .min_w_0()
                        .flex_1()
                        .child(label(e.label.clone(), 14., INK).line_height(px(19.)))
                        .when(!value.is_empty(), |s| {
                            s.child(
                                label(
                                    value,
                                    13.,
                                    if e.status == "MISSING" { ERROR } else { MUTED },
                                )
                                .line_height(px(18.)),
                            )
                        })
                        .when(reported, |s| {
                            s.child(label("Reported by customer", 12., 0x7a5a0a))
                        }),
                )
                .child(status_pill(&e.status))
        }))
}

fn primary(id: &'static str, name: &'static str, enabled: bool) -> Stateful<Div> {
    button(id, name)
        .rounded_full()
        .justify_center()
        .w_full()
        .min_h(px(48.))
        .bg(rgb(INK))
        .when(enabled, |s| s.hover(|s| s.bg(rgb(0x34343a))))
        .when(!enabled, |s| {
            s.opacity(0.45).cursor_default().tab_stop(false)
        })
        .child(label(name, 15., WHITE).font_weight(FontWeight::MEDIUM))
}

fn secondary(id: &'static str, name: &'static str) -> Stateful<Div> {
    button(id, name)
        .rounded_full()
        .justify_center()
        .px_3()
        .bg(rgb(WHITE))
        .border_1()
        .border_color(rgb(LINE))
        .hover(|s| s.bg(rgb(TINT)))
        .child(label(name, 15., INK).font_weight(FontWeight::MEDIUM))
}

fn text_button(id: &'static str, name: impl Into<gpui::SharedString>, color: u32) -> Stateful<Div> {
    let name = name.into();
    button(id, name.clone())
        .px_1()
        .rounded_md()
        .hover(|s| s.bg(rgb(TINT)))
        .child(label(name, 14., color))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn response() -> Response {
        serde_json::from_value(json!({
            "handover": {
                "header": {"customerName": "Piotr Nowak", "completionPercent": 76, "openRequiredTasks": 6},
                "risks": [{"level": "high"}],
                "openPoints": [{"title": "Power of attorney", "owner": "CUSTOMER", "action": "Ask the customer"}],
                "photos": [{}, {}],
                "floorPlan": null,
                "paperwork": {
                    "asOf": "2026-12-12",
                    "customerMessage": "Guten Tag Herr Nowak, vielen Dank für den Termin.",
                    "blocks": [{
                        "id": "grid", "title": "Grid operator registration",
                        "groups": [{"title": "Customer", "entries": [
                            {"label": "Customer name", "value": "Piotr Nowak", "status": "DONE"},
                            {"label": "Main fuse", "status": "CHECK", "detail": "Read it from photo", "origin": "CUSTOMER"},
                            {"label": "Meter number", "status": "MISSING"}
                        ]}]
                    }]
                }
            },
            "share": null,
            "texts": null
        }))
        .unwrap()
    }

    #[test]
    fn reads_the_handover_response_and_counts_open_paperwork() {
        let r = response();
        assert!(r.share.is_none());
        assert_eq!(
            summary_line(&r.handover),
            "1 risk · 1 open point · 2 photos"
        );
        let block = &r.handover.paperwork.blocks[0];
        assert_eq!(block.missing(), 1);
        let open: Vec<_> = block.open().iter().map(|e| e.label.as_str()).collect();
        assert_eq!(open, ["Meter number", "Main fuse"]);
        assert_eq!(owner(&r.handover.open_points[0].owner), "Customer");
        assert_eq!(day("2026-12-02"), "2 Dec 2026");
        assert_eq!(day("soon"), "soon");
    }

    #[test]
    fn an_active_share_switches_the_overview_action() {
        let mut state = Handover::default();
        assert_eq!(state.action(), "Open");
        state.response = Some(response());
        assert_eq!(state.action(), "Create link");
        let mut r = response();
        r.share = Some(Share {
            url: "https://x/handover/t".into(),
            pdf_url: "https://x/handover/t.pdf".into(),
        });
        state.response = Some(r);
        assert_eq!(state.action(), "Link ready");
    }
}
