#![cfg_attr(target_family = "wasm", no_main)]

mod api;
mod assistant;
mod checklist;
mod checklist_fields;
mod checklist_navigation;
mod connection;
mod customer_chat;
mod customer_reported;
mod departure;
mod field_input;
mod find;
mod floor_plan;
mod follow_up;
mod gallery;
mod gestures;
mod handover;
mod media;
mod photo_checks;
mod photo_details;
mod references;
mod review;
mod schedule;
mod source_popup;
mod text_style;
mod upsell;
mod visit;
mod visit_overview;

use std::time::Duration;

use gestures::Surface;
use gpui::{
    App, Bounds, Context, Div, FocusHandle, FontWeight, KeyBinding, ObjectFit, Role, ScrollHandle,
    SharedString, Stateful, Window, WindowBounds, WindowOptions, actions, div, img, prelude::*, px,
    rgb, rgba, size, svg,
};
use visit::{Visit, VisitChoice};

#[derive(Debug, Clone, Copy, PartialEq)]
enum Pane {
    Checklist,
    Photos,
    Audio,
    Visit,
}

impl Pane {
    const DESTINATIONS: [(Pane, &'static str, &'static str, &'static [u8]); 3] = [
        (
            Pane::Visit,
            "visit",
            "Visit",
            include_bytes!("../assets/icons/calendar-days.svg"),
        ),
        (
            Pane::Checklist,
            "checklist",
            "Checklist",
            include_bytes!("../assets/icons/clipboard-list.svg"),
        ),
        (
            Pane::Audio,
            "audio",
            "Assistant",
            include_bytes!("../assets/icons/messages-square.svg"),
        ),
    ];
}

fn timecode(seconds: u32) -> String {
    format!("{}:{:02}", seconds / 60, seconds % 60)
}

const PAPER: u32 = 0xfdfdfb;
const WHITE: u32 = 0xffffff;
const INK: u32 = 0x1b1d20;
const MUTED: u32 = 0x62626b;
const LINE: u32 = 0xe4e4e7;
const BLUE: u32 = 0x1c71ef;
const TINT: u32 = 0xf1f5fd;

actions!(
    site_visits,
    [
        FocusNext,
        FocusPrevious,
        NextPhoto,
        PreviousPhoto,
        FindInVisit,
        Dismiss
    ]
);

// A short recovery window after completing an outstanding field.
struct Completed {
    index: usize,
    previous: Option<serde_json::Value>,
    _expiry: gpui::Task<()>,
}

struct Landing {
    visit: Visit,
    photo: usize,
    enlarged: Option<gallery::Viewer>,
    find: Option<find::Find>,
    pane: Pane,
    swipe: gestures::Swipe,
    wide: bool,
    photo_origin: Pane,
    source_popup: Option<source_popup::SourcePopup>,
    visit_choices: Vec<VisitChoice>,
    switcher_open: bool,
    agenda_search: Option<gpui::Entity<field_input::FieldInput>>,
    appointment_editor: Option<schedule::AppointmentEditor>,
    checklist_state: checklist::ChecklistState,
    field_inputs: std::collections::HashMap<String, gpui::Entity<field_input::FieldInput>>,
    media: media::Media,
    connection: connection::Connection,
    analysis: visit_overview::Analysis,
    follow_up: follow_up::FollowUp,
    upsells: upsell::Upsells,
    handover: handover::Handover,
    open_document: Option<usize>,
    photo_notes: std::collections::HashMap<String, gpui::Entity<field_input::FieldInput>>,
    photo_checks_open: bool,
    photo_review: photo_checks::PhotoReview,
    note_anchor: Option<gpui::ScrollAnchor>,
    gallery_scroll: ScrollHandle,
    watching_media: bool,
    completed: Option<Completed>,
    assistant_state: assistant::AssistantState,
    root_focus: FocusHandle,
    modal_focus: FocusHandle,
    agenda_trigger: FocusHandle,
    photo_focus: FocusHandle,
    strip_scroll: ScrollHandle,
    pane_scroll: [ScrollHandle; 4],
    floor_plan: floor_plan::FloorPlanState,
}

fn label(text: impl Into<SharedString>, size: f32, color: u32) -> Div {
    div()
        .text_size(px(size))
        .text_color(rgb(color))
        .child(text.into())
}

fn heading(
    id: &'static str,
    text: impl Into<SharedString>,
    level: usize,
    size: f32,
) -> Stateful<Div> {
    let text = text.into();
    label(text.clone(), size, INK)
        .id(id)
        .role(Role::Heading)
        .aria_level(level)
        .aria_label(text)
        .font_weight(FontWeight::SEMIBOLD)
        .line_height(px(size * 1.18))
}

fn icon(data: &'static [u8], size: f32, color: u32) -> impl IntoElement {
    svg()
        .data(data)
        .size(px(size))
        .flex_shrink_0()
        .text_color(rgb(color))
}

#[derive(Clone, Copy)]
enum Trade {
    Solar,
    HeatPump,
}

impl Trade {
    fn mark(self, id: &'static str, size: f32, color: u32) -> Stateful<Div> {
        let (name, image): (&str, &[u8]) = match self {
            Self::Solar => (
                "Solar PV",
                include_bytes!("../assets/icons/solar-panel.svg"),
            ),
            Self::HeatPump => ("Heat pump", include_bytes!("../assets/icons/heat-pump.svg")),
        };
        div()
            .id(id)
            .role(Role::Image)
            .aria_label(name)
            .flex_shrink_0()
            .flex()
            .items_center()
            .child(icon(image, size, color))
            .tooltip(move |_, cx| cx.new(|_| ControlHint(name.into())).into())
    }
    fn section(section: &str) -> Option<(Self, &str)> {
        if let Some(name) = section.strip_prefix("PV: ") {
            return Some((Self::Solar, name));
        }
        if let Some(name) = section.strip_prefix("HP: ") {
            return Some((Self::HeatPump, name));
        }
        match section {
            "PV system" => Some((Self::Solar, "Grid registration")),
            "Heat pump" => Some((Self::HeatPump, "Grid registration")),
            _ => None,
        }
    }
}

fn button(id: impl Into<gpui::ElementId>, name: impl Into<SharedString>) -> Stateful<Div> {
    div()
        .id(id)
        .role(Role::Button)
        .aria_label(name)
        .focusable()
        .tab_stop(true)
        .flex()
        .items_center()
        .min_h(px(44.))
        .border_2()
        .border_color(gpui::transparent_black())
        .focus_visible(|s| s.border_color(rgb(BLUE)))
        .cursor_pointer()
        .active(|s| s.opacity(0.76))
}

/// A highlighted row: a tinted card that keeps its content in line with the rows around it.
/// The tint reaches 12 px past the column on both sides, so fields and buttons inside never
/// touch the edge of the highlight.
fn highlighted<E: Styled>(row: E) -> E {
    row.mx_neg_3().px_3().rounded_lg().bg(rgb(TINT))
}

fn back_button(name: impl Into<SharedString>) -> Stateful<Div> {
    button("back", name)
        .w(px(44.))
        .justify_center()
        .rounded_lg()
        .hover(|s| s.bg(rgb(TINT)))
        .child(icon(
            include_bytes!("../assets/icons/chevron-left.svg"),
            21.,
            INK,
        ))
}

fn page_bar() -> Div {
    div().flex().items_center().min_h(px(56.)).px_2().gap_1()
}

fn page_title(text: impl Into<SharedString>) -> Stateful<Div> {
    heading("page-title", text, 2, text_style::TITLE)
        .flex_1()
        .min_w_0()
}

impl Landing {
    fn new(window: &mut Window, cx: &mut Context<Self>) -> Self {
        let focus = cx.focus_handle();
        window.focus(&focus, cx);
        let mut view = Self {
            pane: Pane::Checklist,
            swipe: Default::default(),
            wide: false,
            photo_origin: Pane::Checklist,
            source_popup: None,
            visit_choices: vec![],
            switcher_open: false,
            agenda_search: None,
            appointment_editor: None,
            checklist_state: Default::default(),
            field_inputs: Default::default(),
            media: Default::default(),
            connection: Default::default(),
            analysis: Default::default(),
            follow_up: Default::default(),
            upsells: Default::default(),
            handover: Default::default(),
            open_document: None,
            photo_notes: Default::default(),
            photo_checks_open: false,
            photo_review: Default::default(),
            note_anchor: None,
            gallery_scroll: ScrollHandle::new(),
            watching_media: false,
            completed: None,
            photo: 0,
            enlarged: None,
            find: None,
            visit: Visit::default(),
            assistant_state: Default::default(),
            root_focus: focus,
            modal_focus: cx.focus_handle(),
            agenda_trigger: cx.focus_handle().tab_stop(true),
            photo_focus: cx.focus_handle().tab_stop(true),
            strip_scroll: ScrollHandle::new(),
            pane_scroll: Default::default(),
            floor_plan: Default::default(),
        };
        view.load_visit(media::preferred_visit(), cx);
        cx.observe_window_activation(window, |this, window, cx| {
            if window.is_window_active() {
                this.sync_visits(cx);
            }
        })
        .detach();
        view
    }

    fn move_focus(&self, forward: bool, window: &mut Window, cx: &mut Context<Self>) {
        // GPUI's tab order wraps. Skip controls behind the dialog in either direction.
        let mut first_outside = None;
        loop {
            if forward {
                window.focus_next(cx);
            } else {
                window.focus_prev(cx);
            }
            if !(self.switcher_open || self.source_popup.is_some() || self.enlarged.is_some())
                || self.modal_focus.contains_focused(window, cx)
            {
                return;
            }
            let focused = window.focused(cx);
            if focused.is_none() || focused == first_outside {
                window.focus(&self.modal_focus, cx);
                return;
            }
            if first_outside.is_none() {
                first_outside = focused;
            }
        }
    }
    fn set_pane(&mut self, pane: Pane, cx: &mut Context<Self>) {
        if pane == Pane::Visit && self.pane != Pane::Visit {
            self.sync_visits(cx);
        }
        if pane == Pane::Photos && self.pane != Pane::Photos {
            self.photo_origin = self.pane;
        }
        self.source_popup = None;
        self.completed = None;
        self.find = None;
        self.pane = pane;
        cx.notify();
    }

    fn back_to_overview(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        match self.pane {
            Pane::Checklist if self.checklist_state.review.is_some() => self.leave_review(win, cx),
            Pane::Checklist if !self.checklist_state.is_index() => self.show_sections(win, cx),
            Pane::Audio => self.leave_transcript(win, cx),
            Pane::Visit if self.follow_up.open => self.leave_follow_up(win, cx),
            Pane::Visit if self.handover.open => self.leave_handover(win, cx),
            _ => {}
        }
    }

    fn switch_visit(&mut self, id: &str, cx: &mut Context<Self>) {
        self.swipe = Default::default();
        self.switcher_open = false;
        self.appointment_editor = None;
        if self.visit.id != id && self.media.mode == "idle" {
            self.load_visit(id.to_owned(), cx);
        }
        cx.notify();
    }

    fn saved_notice(&self, saved: &Completed, cx: &mut Context<Self>) -> Div {
        let field = &self.visit.items[saved.index];
        let name = checklist_fields::detail_title(field);
        div()
            .flex()
            .gap_2()
            .items_center()
            .pl_3()
            .pr_1()
            .rounded_lg()
            .bg(rgb(INK))
            .shadow_sm()
            .max_w(px(360.))
            .occlude()
            .child(icon(
                include_bytes!("../assets/icons/check.svg"),
                16.,
                WHITE,
            ))
            .child(
                label(format!("Saved · {name}"), 14., WHITE)
                    .min_w_0()
                    .truncate(),
            )
            .child(
                button("undo-complete", "Undo last answer")
                    .px_2()
                    .flex_shrink_0()
                    .rounded_md()
                    .hover(|s| s.bg(rgb(0x52525b)))
                    .child(label("Undo", 14., WHITE).font_weight(FontWeight::SEMIBOLD))
                    .on_click(cx.listener(|this, _, _, cx| {
                        if let Some(saved) = this.completed.take() {
                            let item = &this.visit.items[saved.index];
                            let id = item.id.clone();
                            this.save_answer(id, saved.previous, cx);
                            cx.notify();
                        }
                    })),
            )
    }

    fn media_action(&mut self, action: &str, item: &str, cx: &mut Context<Self>) {
        media::action(action, &self.visit.id, item);
        self.sync_media(cx);
        if self.media.mode != "idle" && !self.watching_media {
            self.watching_media = true;
            let mut delay = 32;
            cx.spawn(async move |entity, cx| {
                loop {
                    cx.background_executor()
                        .timer(Duration::from_millis(delay))
                        .await;
                    let keep = entity
                        .update(cx, |this, cx| {
                            this.sync_media(cx);
                            delay = if matches!(this.media.mode.as_str(), "saving" | "loading") {
                                32
                            } else {
                                250
                            };
                            this.watching_media = this.media.mode != "idle";
                            this.watching_media
                        })
                        .unwrap_or(false);
                    if !keep {
                        break;
                    }
                }
            })
            .detach();
        }
    }

    fn header(&self, phone: bool, width: f32, cx: &mut Context<Self>) -> Div {
        let gutter = if width < 360. {
            10.
        } else if phone {
            16.
        } else {
            28.
        };
        let logo_width = if width < 365. {
            64.
        } else if phone {
            78.
        } else {
            104.
        };
        let appointment = self.appointment_for(&self.visit.id);
        let location = appointment.header_address();
        let selectable = self.media.mode == "idle" && self.can_save();
        let time = if phone {
            appointment.time_label()
        } else {
            format!("{} · {}", self.visit.date, appointment.time_label())
        };
        div()
            .w_full()
            .flex()
            .justify_center()
            .bg(rgb(WHITE))
            .border_b_1()
            .border_color(rgb(LINE))
            .px(px(gutter))
            .child(
                div()
                    .w_full()
                    .max_w(px(1440.))
                    .min_h(px(if phone { 66. } else { 72. }))
                    .py_2()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap(px(if phone { 10. } else { 24. }))
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .gap_1()
                            .flex_shrink_0()
                            .child(
                                svg()
                                    .data(include_bytes!("../../docs/brand/reonic-wordmark.svg"))
                                    .id("wordmark")
                                    .role(Role::Image)
                                    .aria_label("Reonic")
                                    .w(px(logo_width))
                                    .h(px(logo_width * 106. / 511.))
                                    .text_color(rgb(INK)),
                            )
                            .when_some(self.update_status(), |s, status| {
                                let color =
                                    if matches!(self.analysis, visit_overview::Analysis::Failed) {
                                        0x9b390b
                                    } else {
                                        MUTED
                                    };
                                s.child(label(status, 12., color).whitespace_nowrap())
                            }),
                    )
                    .child(
                        button(
                            "select-visit",
                            format!(
                                "Search or add visits. {time}, {}, {}, {location}",
                                self.visit.homeowner, self.visit.scope
                            ),
                        )
                        .track_focus(&self.agenda_trigger)
                        .aria_expanded(self.switcher_open)
                        .when(!selectable, |s| s.tab_stop(false).cursor_default())
                        .min_w_0()
                        .justify_end()
                        .items_center()
                        .gap_2()
                        .rounded_md()
                        .child(
                            div()
                                .min_w_0()
                                .flex()
                                .flex_col()
                                .items_end()
                                .gap(px(3.))
                                .child(
                                    div()
                                        .flex()
                                        .flex_wrap()
                                        .justify_end()
                                        .items_center()
                                        .gap_x_2()
                                        .child(
                                            label(
                                                time,
                                                if width < 360. {
                                                    12.
                                                } else if phone {
                                                    13.
                                                } else {
                                                    14.
                                                },
                                                MUTED,
                                            )
                                            .whitespace_nowrap(),
                                        )
                                        .child(heading(
                                            "visit-title",
                                            self.visit.homeowner.clone(),
                                            1,
                                            if width < 360. {
                                                15.
                                            } else if phone {
                                                16.
                                            } else {
                                                19.
                                            },
                                        )),
                                )
                                .child(
                                    div()
                                        .flex()
                                        .flex_wrap()
                                        .justify_end()
                                        .items_center()
                                        .gap_1()
                                        .when(self.visit.scope != "Heat pump", |s| {
                                            s.child(Trade::Solar.mark("visit-solar", 16., MUTED))
                                        })
                                        .when(self.visit.scope == "Solar and heat pump", |s| {
                                            s.child(label("+", 12., MUTED))
                                        })
                                        .when(self.visit.scope != "Solar", |s| {
                                            s.child(Trade::HeatPump.mark(
                                                "visit-heat-pump",
                                                16.,
                                                MUTED,
                                            ))
                                        })
                                        .child(label("·", 12., MUTED))
                                        .child(
                                            label(
                                                location.clone(),
                                                if phone { 12. } else { 14. },
                                                MUTED,
                                            )
                                            .min_w_0()
                                            .line_height(px(16.))
                                            .text_align(gpui::TextAlign::Right),
                                        ),
                                ),
                        )
                        .child(icon(
                            if self.switcher_open {
                                include_bytes!("../assets/icons/chevron-up.svg")
                            } else {
                                include_bytes!("../assets/icons/search.svg")
                            },
                            17.,
                            MUTED,
                        ))
                        .when(selectable, |s| {
                            s.hover(|s| s.bg(rgb(TINT))).on_click(cx.listener(
                                |this, _, win, cx| {
                                    this.open_agenda(win, cx);
                                },
                            ))
                        }),
                    ),
            )
    }

    fn navigation(&self, rail: bool, cx: &mut Context<Self>) -> Stateful<Div> {
        let active = if self.pane == Pane::Photos {
            self.photo_origin
        } else {
            self.pane
        };
        div()
            .id("visit-destinations")
            .role(Role::TabList)
            .aria_label("Visit sections")
            .flex()
            .flex_shrink_0()
            .gap_1()
            .when(rail, |s| {
                s.flex_col()
                    .w(px(90.))
                    .py_3()
                    .px_1()
                    .border_r_1()
                    .border_color(rgb(LINE))
            })
            .when(!rail, |s| s.w_full().p_1())
            .children(
                Pane::DESTINATIONS
                    .into_iter()
                    .map(|(pane, id, name, symbol)| {
                        let current = pane == active;
                        let color = if current { 0x2350c8 } else { MUTED };
                        button(id, name)
                            .role(Role::Tab)
                            .aria_selected(current)
                            .when(!rail, |s| s.flex_1())
                            .flex_col()
                            .justify_center()
                            .gap(px(3.))
                            .min_h(px(if rail { 62. } else { 54. }))
                            .rounded_lg()
                            .when(current, |s| s.bg(rgb(TINT)))
                            .hover(|s| s.bg(rgb(TINT)))
                            .child(icon(symbol, 21., color))
                            .child(label(name, 12., color).font_weight(if current {
                                FontWeight::SEMIBOLD
                            } else {
                                FontWeight::MEDIUM
                            }))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                if this.pane != pane {
                                    this.set_pane(pane, cx);
                                } else if this.has_detail() {
                                    this.go_back(win, cx);
                                } else {
                                    let scroll = if pane == Pane::Checklist {
                                        &this.checklist_state.index_scroll
                                    } else {
                                        &this.pane_scroll[pane as usize]
                                    };
                                    scroll.set_offset(Default::default());
                                    cx.notify();
                                }
                            }))
                    }),
            )
    }

    fn capture_bar(&self, cx: &mut Context<Self>) -> Div {
        let mode = self.media.mode.as_str();
        let recording = mode == "recording";
        let stopping = recording || mode == "playing";
        let ready = mode == "idle" && self.can_save() && !self.failed();
        let tool = |id: &'static str,
                    action: &'static str,
                    title: &'static str,
                    name: String,
                    symbol: &'static [u8],
                    enabled: bool,
                    color| {
            button(id, title)
                .flex_1()
                .min_w_0()
                .h(px(48.))
                .gap(px(6.))
                .justify_center()
                .rounded_full()
                .child(icon(symbol, 19., color))
                .child(
                    label(name, 14., color)
                        .font_weight(FontWeight::MEDIUM)
                        .whitespace_nowrap(),
                )
                .when(enabled, |s| {
                    s.hover(|s| s.bg(rgb(TINT)))
                        .on_click(cx.listener(move |this, _, _, cx| {
                            let context = this
                                .visit
                                .photos
                                .get(this.photo)
                                .filter(|_| {
                                    action == "record" && (this.wide || this.pane == Pane::Photos)
                                })
                                .map(|p| p.id.clone())
                                .unwrap_or_default();
                            this.media_action(action, &context, cx);
                        }))
                })
                .when(!enabled, |s| {
                    s.opacity(0.55).cursor_default().tab_stop(false)
                })
        };
        let rule = || div().w_px().h(px(20.)).bg(rgb(LINE));
        div()
            .flex()
            .items_center()
            .w_full()
            .gap_1()
            .px_1()
            .py(px(2.))
            .child(tool(
                "add-photos",
                "photos",
                "Add photos",
                "Photos".into(),
                include_bytes!("../assets/icons/photos.svg"),
                ready,
                INK,
            ))
            .child(rule())
            .child(tool(
                "record-audio",
                if stopping { "stop" } else { "record" },
                if recording {
                    "Stop and upload recording to this visit"
                } else if stopping {
                    "Stop playback"
                } else {
                    "Record audio"
                },
                if stopping {
                    timecode(self.media.seconds)
                } else if mode == "requesting" {
                    "Mic…".into()
                } else {
                    "Record".into()
                },
                if stopping {
                    include_bytes!("../assets/icons/stop.svg")
                } else {
                    include_bytes!("../assets/icons/mic.svg")
                },
                ready || stopping,
                if recording { 0xa81d12 } else { INK },
            ))
            .child(rule())
            .child(tool(
                "upload-source",
                "document",
                "Upload a file",
                "Upload".into(),
                include_bytes!("../assets/icons/upload.svg"),
                ready,
                INK,
            ))
    }
}

struct ControlHint(SharedString);
impl Render for ControlHint {
    fn render(&mut self, _: &mut Window, _: &mut Context<Self>) -> impl IntoElement {
        label(self.0.clone(), 13., INK)
            .px_2()
            .py_1()
            .bg(rgb(WHITE))
            .border_1()
            .border_color(rgb(LINE))
            .rounded_md()
            .shadow_sm()
    }
}

impl Render for Landing {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let safe = window.insets().safe_area;
        let width: f32 = (window.viewport_size().width - safe.left - safe.right).into();
        let height: f32 = (window.viewport_size().height - safe.top - safe.bottom).into();
        if self.connection.loading || self.connection.empty || self.visit.id.is_empty() {
            let available = height - f32::from(window.insets().effective().bottom - safe.bottom);
            if self.connection.empty
                && !self.connection.loading
                && self.appointment_editor.is_none()
            {
                self.appointment_form(true, window, cx);
            }
            return div()
                .id("first-visit-page")
                .size_full()
                .pt(safe.top)
                .pb(window.insets().effective().bottom)
                .pl(safe.left)
                .pr(safe.right)
                .font_family("Geist")
                .bg(rgb(WHITE))
                .track_focus(&self.root_focus)
                .key_context("SiteVisits")
                .on_action(cx.listener(|this, _: &Dismiss, win, cx| this.go_back(win, cx)))
                .on_action(
                    cx.listener(|this, _: &FocusNext, win, cx| this.move_focus(true, win, cx)),
                )
                .on_action(
                    cx.listener(|this, _: &FocusPrevious, win, cx| this.move_focus(false, win, cx)),
                )
                .child(self.loading_screen(available, cx))
                .when(self.switcher_open, |s| {
                    s.child(self.calendar_popover(width, available, safe.top, cx))
                })
                .into_any_element();
        }
        let wide = width >= 900.;
        self.wide = wide;
        let phone = width < 600.;
        let rail = width >= 768. || (width >= 600. && height < 540.);
        let keyboard_open = window.insets().ime.bottom > safe.bottom;
        self.reveal_editor(window, cx);
        let content_width = width.clamp(1., if rail { 1496. } else { 768. });
        let work_width = content_width - if rail { 90. } else { 0. };
        let split = self.pane == Pane::Checklist && width >= 1200. && self.media.mode != "loading";
        let directory_width = if split {
            (work_width * 0.225).clamp(288., 320.)
        } else {
            0.
        };
        if split && self.checklist_state.is_index() {
            self.checklist_state.page =
                checklist_navigation::Page::initial_detail(&self.visit.items);
        }
        let gallery_width = if wide {
            let available = work_width - directory_width;
            (available * if split { 0.54 } else { 0.58 }).min(available - 396.)
        } else {
            work_width
        };
        // Leave space wherever the floating toolbar would cover the work column.
        let dock_space = if keyboard_open {
            window.insets().ime.bottom - safe.bottom
                + if self.media.mode == "recording" {
                    px(62.)
                } else {
                    px(0.)
                }
        } else if wide && media::SUPPORTED {
            px(80.)
        } else if !rail && media::SUPPORTED {
            px(132.)
        } else if !rail || media::SUPPORTED {
            px(66.)
        } else {
            px(0.)
        };
        let gallery_height = if wide {
            (height - 495.).clamp(gallery_width * 0.40, gallery_width * 0.81)
        } else {
            // Reserve the header, photo controls, two caption lines, filename and thumbnails.
            (height - f32::from(dock_space) - 392.)
                .min(width * 0.94)
                .clamp(152., 600.)
        };
        let pane = self.pane;
        let toolbar = if let Some(find) = &self.find {
            Some(self.find_bar(find, cx))
        } else {
            match pane {
                Pane::Checklist => Some(self.checklist_bar(split, width, cx)),
                Pane::Audio => Some(self.assistant_bar(cx)),
                Pane::Visit if self.follow_up.open => Some(self.follow_up_bar(cx)),
                Pane::Visit if self.handover.open => Some(self.handover_bar(cx)),
                Pane::Visit | Pane::Photos => None,
            }
        };
        let page_offset = self.swipe.offset(Surface::Work, window, cx);
        let browsing =
            self.enlarged.is_none() && !self.switcher_open && self.source_popup.is_none();
        let body = div()
            .id(("work-scroll", pane as usize))
            .min_h_0()
            .flex_1()
            .overflow_y_scroll()
            .restrict_scroll_to_axis()
            .track_scroll(if let Some(find) = &self.find {
                &find.scroll
            } else if pane == Pane::Visit && self.follow_up.open {
                &self.follow_up.scroll
            } else if pane == Pane::Visit && self.handover.open {
                &self.handover.scroll
            } else if pane == Pane::Checklist
                && let Some(review) = &self.checklist_state.review
            {
                &review.scroll
            } else if pane == Pane::Checklist && self.checklist_state.is_index() {
                &self.checklist_state.index_scroll
            } else {
                &self.pane_scroll[pane as usize]
            })
            .child(if let Some(find) = &self.find {
                self.find_results(find, cx)
            } else {
                match pane {
                    Pane::Visit if self.follow_up.open => self.follow_up_page(height, cx),
                    Pane::Visit if self.handover.open => self.handover_page(cx),
                    Pane::Visit => self.visit_overview(cx),
                    Pane::Photos => div()
                        .flex()
                        .flex_col()
                        .when(wide, |s| {
                            s.child(
                                back_button("Return from photos").on_click(
                                    cx.listener(|this, _, win, cx| this.go_back(win, cx)),
                                ),
                            )
                            .child(self.photo_index(cx))
                        })
                        .when(!wide, |s| {
                            s.child(self.gallery(gallery_width, gallery_height, phone, window, cx))
                        }),
                    Pane::Audio => div().p_4().child(self.meeting_assistant(cx)),
                    Pane::Checklist => div()
                        .px(px(if phone { 16. } else { 24. }))
                        .when(!self.checklist_state.is_index(), |s| s.pb_5())
                        .child(self.render_checklist(phone, window, cx)),
                }
            })
            .mb(dock_space);
        div()
            .id("site-visits")
            .relative()
            .pt(safe.top)
            .pb(safe.bottom)
            .pl(safe.left)
            .pr(safe.right)
            .track_focus(&self.root_focus)
            .key_context("SiteVisits")
            .on_action(cx.listener(|this, _: &FindInVisit, window, cx| this.start_find(window, cx)))
            .on_action(cx.listener(|this, _: &Dismiss, win, cx| this.go_back(win, cx)))
            .when(browsing && self.has_detail() && !split, |s| {
                s.on_back_gesture(cx.listener(Self::edge_back))
            })
            .on_action(
                cx.listener(|this, _: &FocusNext, window, cx| this.move_focus(true, window, cx)),
            )
            .on_action(
                cx.listener(|this, _: &FocusPrevious, window, cx| {
                    this.move_focus(false, window, cx)
                }),
            )
            .size_full()
            .flex()
            .flex_col()
            .items_center()
            .bg(rgb(WHITE))
            .font_family("Geist")
            .text_color(rgb(INK))
            .child(self.header(phone, width, cx).flex_shrink_0())
            .child(
                div()
                    .w_full()
                    .min_h_0()
                    .flex_1()
                    .flex()
                    .justify_center()
                    .bg(rgb(PAPER))
                    .child(
                        div()
                            .w(px(content_width))
                            .size_full()
                            .max_w(px(content_width))
                            .flex()
                            .min_h_0()
                            .bg(rgb(WHITE))
                            .when(width > content_width, |s| {
                                s.border_x_1().border_color(rgb(LINE))
                            })
                            .when(rail, |s| s.child(self.navigation(true, cx)))
                            .when(split, |s| {
                                s.child(self.directory_panel(directory_width, cx))
                            })
                            .child(
                                div()
                                    .min_w_0()
                                    .min_h_0()
                                    .flex_1()
                                    .flex()
                                    .flex_col()
                                    .overflow_hidden()
                                    .when(
                                        browsing
                                            && !keyboard_open
                                            && self.find.is_none()
                                            && pane != Pane::Photos,
                                        |s| {
                                            s.on_scroll(cx.listener(|this, event, win, cx| {
                                                this.pan(Surface::Work, event, win, cx)
                                            }))
                                        },
                                    )
                                    .child(
                                        div()
                                            .relative()
                                            .left(page_offset.x)
                                            .flex_1()
                                            .min_h_0()
                                            .flex()
                                            .flex_col()
                                            .when_some(toolbar, |s, bar| {
                                                s.child(
                                                    bar.flex_shrink_0()
                                                        .border_b_1()
                                                        .border_color(rgb(LINE)),
                                                )
                                            })
                                            .child(body),
                                    )
                                    .when(dock_space > px(0.) && !keyboard_open, |s| {
                                        s.child(
                                            div()
                                                .absolute()
                                                .bottom(dock_space)
                                                .w_full()
                                                .h(px(16.))
                                                .bg(gpui::linear_gradient(
                                                    180.,
                                                    gpui::linear_color_stop(rgba(0xffffff00), 0.),
                                                    gpui::linear_color_stop(rgb(WHITE), 1.),
                                                )),
                                        )
                                    }),
                            )
                            .when(wide, |s| {
                                s.child(
                                    div()
                                        .id("gallery-scroll")
                                        .track_scroll(&self.gallery_scroll)
                                        .border_l_1()
                                        .border_color(rgb(LINE))
                                        .overflow_y_scroll()
                                        .restrict_scroll_to_axis()
                                        .when(media::SUPPORTED, |s| s.mb(px(80.)))
                                        .flex_shrink_0()
                                        .child(self.gallery(
                                            gallery_width,
                                            gallery_height,
                                            false,
                                            window,
                                            cx,
                                        )),
                                )
                            }),
                    ),
            )
            .when(
                (!rail || media::SUPPORTED || self.failed() || self.completed.is_some())
                    && (!keyboard_open || self.media.mode == "recording"),
                |s| {
                    s.child(
                        div()
                            .absolute()
                            .bottom(
                                window.insets().effective().bottom
                                    + px(if rail { 14. } else { 0. }),
                            )
                            .left(safe.left)
                            .w(px(width))
                            .flex()
                            .flex_col()
                            .items_center()
                            .gap_1()
                            .when_some(
                                self.completed.as_ref().filter(|_| {
                                    self.can_save()
                                        && self.media.message.is_empty()
                                        && self.find.is_none()
                                        && self.pane == Pane::Checklist
                                }),
                                |s, saved| {
                                    s.child(
                                        self.saved_notice(saved, cx)
                                            .max_w(px((width - 24.).min(360.))),
                                    )
                                },
                            )
                            .children(self.retry_notice(cx))
                            .when(!self.media.message.is_empty(), |s| {
                                s.child(
                                    label(self.media.message.clone(), 13., INK)
                                        .rounded_md()
                                        .px_3()
                                        .py_2()
                                        .bg(rgb(WHITE))
                                        .shadow_sm(),
                                )
                            })
                            .when(media::SUPPORTED, |s| {
                                s.child(
                                    div()
                                        .w(px(396f32.min(width - 16.)))
                                        .rounded_full()
                                        .border_1()
                                        .border_color(rgb(0xd4d4d8))
                                        .bg(rgb(WHITE))
                                        .shadow_md()
                                        .occlude()
                                        .child(self.capture_bar(cx)),
                                )
                            })
                            .when(!rail && !keyboard_open, |s| {
                                s.child(
                                    div()
                                        .flex()
                                        .justify_center()
                                        .w_full()
                                        .mt_1()
                                        .bg(rgb(WHITE))
                                        .border_t_1()
                                        .border_color(rgb(LINE))
                                        .occlude()
                                        .child(self.navigation(false, cx).max_w(px(460.))),
                                )
                            }),
                    )
                },
            )
            .when(self.switcher_open, |s| {
                let available =
                    height - f32::from(window.insets().effective().bottom - safe.bottom);
                s.child(self.calendar_popover(width, available, safe.top, cx))
            })
            .when_some(self.source_popup.as_ref(), |s, popup| {
                s.child(self.source_panel(popup, window, cx))
            })
            .when_some(self.enlarged.as_ref(), |s, viewer| {
                s.child(self.viewer(viewer, window, cx))
            })
            .children(self.floor_plan_viewer(window, cx))
            .into_any_element()
    }
}

fn run() {
    gpui_platform::application()
        .with_assets(floor_plan::SvgFonts)
        .with_quit_mode(gpui::QuitMode::LastWindowClosed)
        .run(|cx: &mut App| {
            cx.text_system()
                .add_fonts(vec![
                    include_bytes!("../assets/Geist.ttf").as_slice().into(),
                    include_bytes!("../assets/Geist-Medium.ttf")
                        .as_slice()
                        .into(),
                    include_bytes!("../assets/Geist-SemiBold.ttf")
                        .as_slice()
                        .into(),
                ])
                .expect("bundled Geist font");
            field_input::bind_keys(cx);
            cx.bind_keys([
                KeyBinding::new("escape", Dismiss, Some("SiteVisits")),
                KeyBinding::new("cmd-[", Dismiss, Some("SiteVisits")),
                KeyBinding::new("alt-left", Dismiss, Some("SiteVisits")),
                KeyBinding::new("cmd-f", FindInVisit, Some("SiteVisits")),
                KeyBinding::new("ctrl-f", FindInVisit, Some("SiteVisits")),
                KeyBinding::new("left", PreviousPhoto, Some("PhotoGallery")),
                KeyBinding::new("right", NextPhoto, Some("PhotoGallery")),
                KeyBinding::new("tab", FocusNext, Some("SiteVisits")),
                KeyBinding::new("shift-tab", FocusPrevious, Some("SiteVisits")),
            ]);
            let bounds = Bounds::centered(None, size(px(1200.), px(860.)), cx);
            cx.open_window(
                WindowOptions {
                    window_bounds: Some(WindowBounds::Windowed(bounds)),
                    window_min_size: Some(size(px(320.), px(350.))),
                    ..Default::default()
                },
                |window, cx| {
                    window.set_window_title("Site visits · Reonic");
                    cx.new(|cx| Landing::new(window, cx))
                },
            )
            .detach_and_log_err(cx);
            cx.activate(true);
        });
}

#[cfg(not(target_family = "wasm"))]
fn main() {
    run();
}

#[cfg(target_family = "wasm")]
#[wasm_bindgen::prelude::wasm_bindgen(start)]
pub fn start() {
    gpui_platform::web_init();
    run();
}
