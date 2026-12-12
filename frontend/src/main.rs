#![cfg_attr(target_family = "wasm", no_main)]

mod address;
mod api;
mod assistant;
mod attendance;
mod avatar;
mod bars;
mod checklist;
mod checklist_fields;
mod checklist_navigation;
mod compare;
mod connection;
mod customer_chat;
mod customer_reported;
mod date_picker;
mod day;
mod departure;
mod drafts;
mod field_help;
mod field_input;
mod find;
mod floor_plan;
mod follow_up;
mod gallery;
mod gestures;
mod guidance;
mod handover;
mod marks;
mod media;
mod navigation;
mod photo_checks;
mod photo_details;
mod photo_quality;
mod photo_removal;
mod pitch;
mod references;
mod review;
mod schedule;
mod shell;
mod source_popup;
mod talk;
mod terminology;
mod text_style;
mod trade;
mod upsell;
mod visit;
mod visit_overview;

use std::time::Duration;

use checklist::Completed;
use gestures::Surface;
use gpui::{
    App, Bounds, Context, Div, FocusHandle, FontWeight, KeyBinding, ObjectFit, Role, ScrollHandle,
    SharedString, Stateful, Window, WindowBounds, WindowOptions, actions, div, img, prelude::*, px,
    rgb, rgba, size, svg,
};
use trade::{Scope, Trade};
use visit::Visit;

#[derive(Debug, Default, Clone, Copy, PartialEq)]
enum Pane {
    #[default]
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
            "Conversation",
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

struct Landing {
    history: navigation::History,
    day: day::Day,
    talk: talk::Talk,
    visit: Visit,
    nav: shell::Navigation,
    focus: shell::Focus,
    schedule: schedule::Schedule,
    gallery: gallery::GalleryState,
    checklist_state: checklist::ChecklistState,
    assistant_state: assistant::AssistantState,
    follow_up: follow_up::FollowUp,
    upsells: upsell::Upsells,
    handover: handover::Handover,
    photo_review: photo_checks::PhotoReview,
    floor_plan: floor_plan::FloorPlanState,
    open_document: Option<usize>,
    document_anchor: Option<gpui::ScrollAnchor>,
    media: media::Media,
    watching_media: bool,
    connection: connection::Connection,
    analysis: visit_overview::Analysis,
}

/// Mobile browsers may report the same keyboard through both viewport and IME events.
fn keyboard_inset(window: &Window) -> gpui::Pixels {
    let visible = window.visual_viewport_bounds();
    let overlap = if visible.size.height > px(0.) {
        window.viewport_size().height - visible.origin.y - visible.size.height
    } else {
        px(0.)
    };
    window
        .insets()
        .ime
        .bottom
        .max(overlap)
        .max(window.insets().safe_area.bottom)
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

impl Landing {
    fn new(window: &mut Window, cx: &mut Context<Self>) -> Self {
        let mut view = Self {
            history: navigation::History::new(window, cx),
            day: day::Day::restore(),
            talk: Default::default(),
            visit: Visit::default(),
            nav: Default::default(),
            focus: shell::Focus::new(window, cx),
            schedule: Default::default(),
            gallery: Default::default(),
            checklist_state: Default::default(),
            assistant_state: Default::default(),
            follow_up: Default::default(),
            upsells: Default::default(),
            handover: Default::default(),
            photo_review: Default::default(),
            floor_plan: Default::default(),
            open_document: None,
            document_anchor: None,
            media: media::Media {
                mode: "idle".into(),
                ..Default::default()
            },
            watching_media: false,
            connection: Default::default(),
            analysis: Default::default(),
        };
        let linked = api::requested_visit();
        view.day.visible = linked.is_empty();
        view.load_visit(linked, cx);
        cx.observe_window_activation(window, |this, window, cx| {
            if window.is_window_active() {
                this.day.update_date();
                this.sync_visits(cx);
            }
        })
        .detach();
        view
    }

    fn set_pane(&mut self, pane: Pane, cx: &mut Context<Self>) {
        if pane == Pane::Visit && self.nav.pane != Pane::Visit {
            self.sync_visits(cx);
        }
        if pane == Pane::Photos && self.nav.pane != Pane::Photos {
            self.gallery.origin = self.nav.pane;
        }
        self.nav.source = None;
        self.checklist_state.help_for = None;
        self.checklist_state.completed = None;
        self.nav.find = None;
        if pane != Pane::Photos {
            self.gallery.reference = None;
        }
        self.nav.pane = pane;
        cx.notify();
    }

    fn back_to_overview(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        match self.nav.pane {
            Pane::Checklist if self.checklist_state.review.is_some() => self.leave_review(win, cx),
            Pane::Checklist if !self.checklist_state.is_index() => self.show_sections(win, cx),
            Pane::Audio => self.leave_transcript(win, cx),
            Pane::Visit if self.follow_up.open => self.leave_follow_up(win, cx),
            Pane::Visit if self.handover.open => self.leave_handover(win, cx),
            _ => {}
        }
    }

    fn switch_visit(&mut self, id: &str, cx: &mut Context<Self>) {
        self.day.visible = false;
        self.nav.swipe = Default::default();
        self.schedule.open = false;
        self.schedule.editor = None;
        if self.visit.id != id && self.media.mode == "idle" {
            self.load_visit(id.to_owned(), cx);
        }
        cx.notify();
    }

    fn media_action(&mut self, action: &str, item: &str, cx: &mut Context<Self>) {
        #[cfg(target_family = "wasm")]
        let action = if self.visit.cached_only && action == "record" {
            "record-offline"
        } else {
            action
        };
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
