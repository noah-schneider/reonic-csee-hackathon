//! Floor plans and sketches of a visit. They are reference drawings for the
//! planner. The server never analyses them, and they never count as evidence.
use crate::{
    BLUE, Dismiss, INK, LINE, Landing, MUTED, PAPER, TINT, WHITE, api, button, heading, label,
    media,
};
use gpui::{
    Context, Div, FocusHandle, FontWeight, Image, ImageFormat, ObjectFit, Role, ScrollHandle,
    SharedString, Stateful, Window, div, img, prelude::*, px, rgb,
};
use serde::Deserialize;
use std::{borrow::Cow, collections::BTreeMap, sync::Arc};

pub const MAX_BYTES: usize = 15 * 1024 * 1024;
/// SVGs rasterize at their own size (twice that in pixels). Size them to stay
/// sharp at 2× zoom without exceeding GPU texture limits.
const SVG_RENDER_SIDE: f32 = 2048.;
const ERROR_TEXT: u32 = 0xa81d12;

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FloorPlan {
    pub id: String,
    pub filename: String,
    pub content_type: String,
    #[serde(skip, default = "empty_image")]
    pub image: Arc<Image>,
}

fn empty_image() -> Arc<Image> {
    Arc::new(Image::from_bytes(ImageFormat::Png, vec![]))
}

/// Decodes visit images by content type. SVGs keep their colours, unlike `svg()`.
pub fn image(content_type: &str, bytes: Vec<u8>) -> Arc<Image> {
    let (format, bytes) = match content_type {
        "image/svg+xml" => (ImageFormat::Svg, sized_svg(bytes, SVG_RENDER_SIDE)),
        "image/png" => (ImageFormat::Png, bytes),
        _ => (ImageFormat::Jpeg, bytes),
    };
    Arc::new(Image::from_bytes(format, bytes))
}

/// Gives the root `<svg>` an explicit size whose longer side is `side` pixels,
/// keeping its coordinate system. Unreadable or unsized drawings pass through unchanged.
pub fn sized_svg(bytes: Vec<u8>, side: f32) -> Vec<u8> {
    let Ok(text) = std::str::from_utf8(&bytes) else {
        return bytes;
    };
    let Some(start) = find_root(text) else {
        return bytes;
    };
    let Some((attributes, end)) = parse_tag(text, start + 4) else {
        return bytes;
    };
    let find = |name: &str| {
        attributes
            .iter()
            .find(|(n, _)| n == name)
            .map(|(_, v)| v.as_str())
    };
    let number = |value: Option<&str>| {
        let value = value?.trim();
        let value = value.strip_suffix("px").unwrap_or(value).trim();
        value.parse::<f32>().ok().filter(|v| *v > 0.)
    };
    let view_box: Option<Vec<f32>> = find("viewBox").and_then(|v| {
        let parts: Vec<f32> = v
            .split(|c: char| c.is_whitespace() || c == ',')
            .filter(|p| !p.is_empty())
            .filter_map(|p| p.parse().ok())
            .collect();
        (parts.len() == 4 && parts[2] > 0. && parts[3] > 0.).then_some(parts)
    });
    let (width, height) = match (number(find("width")), number(find("height")), &view_box) {
        (Some(w), Some(h), _) => (w, h),
        (_, _, Some(b)) => (b[2], b[3]),
        _ => return bytes,
    };
    let scale = side / width.max(height);
    let mut tag = String::from("<svg");
    for (name, value) in &attributes {
        if name != "width" && name != "height" {
            tag.push_str(&format!(" {name}=\"{}\"", value.replace('"', "&quot;")));
        }
    }
    if view_box.is_none() {
        tag.push_str(&format!(" viewBox=\"0 0 {width} {height}\""));
    }
    tag.push_str(&format!(
        " width=\"{:.0}\" height=\"{:.0}\"",
        width * scale,
        height * scale
    ));
    tag.push_str(if text[..end].ends_with("/>") {
        "/>"
    } else {
        ">"
    });
    let mut out = String::with_capacity(text.len() + 64);
    out.push_str(&text[..start]);
    out.push_str(&tag);
    out.push_str(&text[end..]);
    out.into_bytes()
}

fn find_root(text: &str) -> Option<usize> {
    let mut from = 0;
    while let Some(offset) = text[from..].find("<svg") {
        let at = from + offset;
        if text[at + 4..].starts_with(|c: char| c.is_whitespace() || c == '>' || c == '/') {
            return Some(at);
        }
        from = at + 4;
    }
    None
}

/// Reads the attributes of a start tag. Returns them and the byte offset after `>`.
fn parse_tag(text: &str, mut i: usize) -> Option<(Vec<(String, String)>, usize)> {
    let bytes = text.as_bytes();
    let mut attributes = vec![];
    loop {
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        match bytes.get(i)? {
            b'>' => return Some((attributes, i + 1)),
            b'/' if bytes.get(i + 1) == Some(&b'>') => return Some((attributes, i + 2)),
            _ => {}
        }
        let name_start = i;
        while i < bytes.len()
            && !matches!(bytes[i], b'=' | b'>' | b'/')
            && !bytes[i].is_ascii_whitespace()
        {
            i += 1;
        }
        let name = text[name_start..i].to_owned();
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if bytes.get(i) != Some(&b'=') {
            if name.is_empty() {
                return None;
            }
            attributes.push((name, String::new()));
            continue;
        }
        i += 1;
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        let quote = *bytes.get(i)?;
        if quote != b'"' && quote != b'\'' {
            return None;
        }
        let value_start = i + 1;
        let value_end = value_start + text[value_start..].find(quote as char)?;
        attributes.push((name, text[value_start..value_end].to_owned()));
        i = value_end + 1;
    }
}

/// Lists the floor plans of a visit and downloads new ones. Content IDs are
/// immutable, so already decoded images are reused.
pub async fn load(id: &str, cache: &mut BTreeMap<String, Arc<Image>>) -> Vec<FloorPlan> {
    let Ok(plans) = api::json::<Vec<FloorPlan>>("GET", &format!("/{id}/floor-plans"), None).await
    else {
        return vec![];
    };
    let mut loaded = Vec::with_capacity(plans.len());
    for mut plan in plans {
        plan.image = match cache.remove(&plan.id) {
            Some(image) => image,
            None => match content(id, &plan.id).await {
                Ok(bytes) => image(&plan.content_type, bytes),
                Err(_) => continue,
            },
        };
        loaded.push(plan);
    }
    loaded
}

async fn content(visit: &str, plan: &str) -> Result<Vec<u8>, String> {
    api::request(
        "GET",
        &format!("/{visit}/floor-plans/{plan}/content"),
        "",
        vec![],
    )
    .await
}

pub fn mime(name: &str) -> Option<&'static str> {
    let ext = name.rsplit('.').next()?.to_ascii_lowercase();
    Some(match ext.as_str() {
        "svg" => "image/svg+xml",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        _ => return None,
    })
}

async fn upload(visit: &str, name: &str, bytes: Vec<u8>) -> Result<FloorPlan, String> {
    let Some(mime) = mime(name) else {
        return Err("Choose an SVG, PNG or JPEG floor plan.".into());
    };
    if bytes.len() > MAX_BYTES {
        return Err("Choose a floor plan under 15 MB.".into());
    }
    let response =
        api::multipart(&format!("/{visit}/floor-plans"), name, mime, &bytes, None).await?;
    let mut plan: FloorPlan = serde_json::from_slice(&response).map_err(|e| e.to_string())?;
    plan.image = image(&plan.content_type, bytes);
    Ok(plan)
}

async fn remove(visit: &str, plan: &str) -> Result<(), String> {
    api::request(
        "DELETE",
        &format!("/{visit}/floor-plans/{plan}"),
        "",
        vec![],
    )
    .await
    .map(|_| ())
}

/// Serves a font to the SVG renderer. Browsers have no system fonts for it,
/// so without this the room names and dimensions in a plan would not appear.
pub struct SvgFonts;

impl gpui::AssetSource for SvgFonts {
    fn load(&self, path: &str) -> gpui::Result<Option<Cow<'static, [u8]>>> {
        Ok(path
            .starts_with("fonts/")
            .then(|| Cow::Borrowed(include_bytes!("../assets/Geist.ttf").as_slice())))
    }

    fn list(&self, _: &str) -> gpui::Result<Vec<SharedString>> {
        Ok(vec![])
    }
}

#[derive(Default)]
pub(super) struct FloorPlanState {
    pub viewer: Option<PlanViewer>,
    confirm_delete: Option<String>,
    busy: Option<&'static str>,
    error: Option<String>,
}

pub(super) struct PlanViewer {
    plan: String,
    zoom: usize,
    scroll: ScrollHandle,
    trigger: Option<FocusHandle>,
    focus: FocusHandle,
}

impl PlanViewer {
    fn set_zoom(&mut self, zoom: usize, target: Option<gpui::Point<gpui::Pixels>>) {
        let bounds = self.scroll.bounds();
        let center = gpui::point(bounds.size.width / 2., bounds.size.height / 2.);
        let ratio = zoom as f32 / self.zoom as f32;
        self.scroll.set_offset(
            center - (target.map_or(center, |p| p - bounds.origin) - self.scroll.offset()) * ratio,
        );
        self.zoom = zoom;
    }
}

impl Landing {
    /// Called with a file the operator picked through the floor plan button.
    pub(super) fn upload_floor_plan(
        &mut self,
        name: String,
        bytes: Vec<u8>,
        cx: &mut Context<Self>,
    ) {
        let visit = self.visit.id.clone();
        self.floor_plan.error = None;
        self.floor_plan.busy = Some("Uploading floor plan…");
        cx.notify();
        cx.spawn(async move |entity, cx| {
            let result = upload(&visit, &name, bytes).await;
            let _ = entity.update(cx, |this, cx| {
                this.floor_plan.busy = None;
                match result {
                    Ok(plan) if this.visit.id == visit => {
                        if !this.visit.floor_plans.iter().any(|p| p.id == plan.id) {
                            this.visit.floor_plans.push(plan);
                        }
                    }
                    Ok(_) => {}
                    Err(error) => this.floor_plan.error = Some(error),
                }
                cx.notify();
            });
        })
        .detach();
    }

    fn delete_floor_plan(&mut self, plan: String, cx: &mut Context<Self>) {
        let visit = self.visit.id.clone();
        self.floor_plan.confirm_delete = None;
        self.floor_plan.error = None;
        self.floor_plan.busy = Some("Deleting floor plan…");
        cx.notify();
        cx.spawn(async move |entity, cx| {
            let result = remove(&visit, &plan).await;
            let _ = entity.update(cx, |this, cx| {
                this.floor_plan.busy = None;
                match result {
                    Ok(()) => this.visit.floor_plans.retain(|p| p.id != plan),
                    Err(error) => this.floor_plan.error = Some(error),
                }
                cx.notify();
            });
        })
        .detach();
    }

    fn open_floor_plan(&mut self, plan: String, win: &mut Window, cx: &mut Context<Self>) {
        let focus = cx.focus_handle().tab_stop(true);
        self.floor_plan.viewer = Some(PlanViewer {
            plan,
            zoom: 1,
            scroll: ScrollHandle::new(),
            trigger: win.focused(cx),
            focus: focus.clone(),
        });
        win.focus(&focus, cx);
        cx.notify();
    }

    fn close_floor_plan(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        if let Some(viewer) = self.floor_plan.viewer.take() {
            win.focus(viewer.trigger.as_ref().unwrap_or(&self.focus.root), cx);
            cx.notify();
        }
    }

    pub(super) fn floor_plan_section(&self, cx: &mut Context<Self>) -> Div {
        let state = &self.floor_plan;
        let can_add = media::SUPPORTED
            && state.busy.is_none()
            && self.media.mode == "idle"
            && self.can_save()
            && !self.visit.id.is_empty();
        let link = |id: SharedString, name: String, text: &'static str, color: u32| {
            button(id, name)
                .min_w(px(44.))
                .px_2()
                .justify_center()
                .rounded_md()
                .hover(|s| s.bg(rgb(TINT)))
                .child(label(text, 15., color))
        };
        div()
            .flex()
            .flex_col()
            .gap_2()
            .py_3()
            .border_b_1()
            .border_color(rgb(LINE))
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .min_h(px(44.))
                    .child(heading("floor-plan-title", "Floor plan", 2, 17.))
                    .when(can_add, |s| {
                        s.child(
                            link(
                                "add-floor-plan".into(),
                                "Add floor plan".into(),
                                "Add floor plan",
                                0x2350c8,
                            )
                            .on_click(cx.listener(|this, _, _, cx| {
                                this.media_action("floorplan", "", cx);
                            })),
                        )
                    }),
            )
            .when(
                self.visit.floor_plans.is_empty() && state.busy.is_none(),
                |s| {
                    s.child(
                        label(
                            "No floor plan yet. Upload a plan or a sketch if you have one.",
                            15.,
                            MUTED,
                        )
                        .line_height(px(22.))
                        .pb_1(),
                    )
                },
            )
            .children(
                self.visit
                    .floor_plans
                    .iter()
                    .enumerate()
                    .map(|(index, plan)| {
                        let id = plan.id.clone();
                        let confirming = state.confirm_delete.as_deref() == Some(plan.id.as_str());
                        let name = plan.filename.clone();
                        div()
                            .flex()
                            .flex_col()
                            .rounded_xl()
                            .border_1()
                            .border_color(rgb(LINE))
                            .bg(rgb(WHITE))
                            .overflow_hidden()
                            .child(
                                div()
                                    .id(("floor-plan-preview", index))
                                    .role(Role::Button)
                                    .aria_label(format!("Open floor plan {name}"))
                                    .focusable()
                                    .tab_stop(true)
                                    .cursor_pointer()
                                    .w_full()
                                    .h(px(240.))
                                    .flex_shrink_0()
                                    .overflow_hidden()
                                    .flex()
                                    .items_center()
                                    .justify_center()
                                    .p_3()
                                    .bg(rgb(PAPER))
                                    .border_b_1()
                                    .border_color(rgb(LINE))
                                    .hover(|s| s.bg(rgb(TINT)))
                                    .child(
                                        img(plan.image.clone())
                                            .h(px(215.))
                                            .max_w_full()
                                            .object_fit(ObjectFit::Contain),
                                    )
                                    .on_click(cx.listener({
                                        let id = id.clone();
                                        move |this, _, win, cx| {
                                            this.open_floor_plan(id.clone(), win, cx)
                                        }
                                    })),
                            )
                            .child(
                                div()
                                    .flex()
                                    .items_center()
                                    .gap_1()
                                    .pl_3()
                                    .pr_1()
                                    .min_h(px(48.))
                                    .when(confirming, |s| s.bg(rgb(0xfad8d2)))
                                    .child(
                                        label(
                                            if confirming {
                                                SharedString::from("Delete this floor plan?")
                                            } else {
                                                name.clone().into()
                                            },
                                            15.,
                                            if confirming { ERROR_TEXT } else { INK },
                                        )
                                        .when(confirming, |s| s.font_weight(FontWeight::MEDIUM))
                                        .flex_1()
                                        .min_w_0()
                                        .truncate(),
                                    )
                                    .when(confirming, |s| {
                                        s.child(
                                            link(
                                                "cancel-delete-floor-plan".into(),
                                                "Keep floor plan".into(),
                                                "Cancel",
                                                INK,
                                            )
                                            .hover(|s| s.bg(rgb(WHITE)))
                                            .on_click(
                                                cx.listener(|this, _, _, cx| {
                                                    this.floor_plan.confirm_delete = None;
                                                    cx.notify();
                                                }),
                                            ),
                                        )
                                        .child(
                                            button(
                                                "confirm-delete-floor-plan",
                                                format!("Delete floor plan {name}"),
                                            )
                                            .min_h(px(36.))
                                            .px_3()
                                            .justify_center()
                                            .rounded_full()
                                            .bg(rgb(ERROR_TEXT))
                                            .hover(|s| s.bg(rgb(0x8c170f)))
                                            .child(
                                                label("Delete", 15., WHITE)
                                                    .font_weight(FontWeight::MEDIUM),
                                            )
                                            .on_click(
                                                cx.listener({
                                                    let id = id.clone();
                                                    move |this, _, _, cx| {
                                                        this.delete_floor_plan(id.clone(), cx)
                                                    }
                                                }),
                                            ),
                                        )
                                    })
                                    .when(!confirming, |s| {
                                        s.child(
                                            link(
                                                format!("open-floor-plan-{index}").into(),
                                                format!("Open floor plan {name}"),
                                                "Open",
                                                0x2350c8,
                                            )
                                            .on_click(
                                                cx.listener({
                                                    let id = id.clone();
                                                    move |this, _, win, cx| {
                                                        this.open_floor_plan(id.clone(), win, cx)
                                                    }
                                                }),
                                            ),
                                        )
                                        .when(
                                            state.busy.is_none(),
                                            |s| {
                                                s.child(
                                                    link(
                                                        format!("delete-floor-plan-{index}").into(),
                                                        format!("Delete floor plan {name}"),
                                                        "Delete",
                                                        MUTED,
                                                    )
                                                    .on_click(cx.listener({
                                                        let id = id.clone();
                                                        move |this, _, _, cx| {
                                                            this.floor_plan.confirm_delete =
                                                                Some(id.clone());
                                                            cx.notify();
                                                        }
                                                    })),
                                                )
                                            },
                                        )
                                    }),
                            )
                    }),
            )
            .when_some(state.busy, |s, busy| s.child(label(busy, 14., MUTED)))
            .when_some(state.error.clone(), |s, error| {
                s.child(label(error, 14., ERROR_TEXT).line_height(px(20.)))
            })
    }

    /// A full-screen view of one plan: fit to the screen, then 2× and 4× with scrolling.
    pub(super) fn floor_plan_viewer(
        &self,
        win: &Window,
        cx: &mut Context<Self>,
    ) -> Option<Stateful<Div>> {
        let viewer = self.floor_plan.viewer.as_ref()?;
        let plan = self
            .visit
            .floor_plans
            .iter()
            .find(|p| p.id == viewer.plan)?;
        let safe = win.insets().safe_area;
        let size = win.viewport_size();
        let width = size.width - safe.left - safe.right;
        let height = size.height - safe.top - safe.bottom - px(57.);
        let zoom = viewer.zoom as f32;
        let tool = |id: &'static str, name: &'static str| {
            button(id, name)
                .min_w(px(44.))
                .px_3()
                .justify_center()
                .rounded_full()
                .hover(|s| s.bg(rgb(TINT)))
        };
        Some(
            div()
                .id("floor-plan-viewer")
                .track_focus(&self.focus.modal)
                .role(Role::Dialog)
                .aria_label(format!("Floor plan, {}", plan.filename))
                .absolute()
                .inset_0()
                .occlude()
                .bg(rgb(PAPER))
                .pt(safe.top)
                .pb(safe.bottom)
                .pl(safe.left)
                .pr(safe.right)
                .flex()
                .flex_col()
                .on_action(cx.listener(|this, _: &Dismiss, win, cx| this.close_floor_plan(win, cx)))
                .child(
                    div()
                        .flex()
                        .h(px(56.))
                        .flex_shrink_0()
                        .items_center()
                        .gap_2()
                        .px_3()
                        .bg(rgb(WHITE))
                        .border_b_1()
                        .border_color(rgb(LINE))
                        .child(
                            label(plan.filename.clone(), 15., INK)
                                .font_weight(FontWeight::SEMIBOLD)
                                .flex_1()
                                .min_w_0()
                                .truncate(),
                        )
                        .child(
                            tool("floor-plan-zoom", "Change zoom")
                                .border_1()
                                .border_color(rgb(LINE))
                                .child(label(format!("{}×", viewer.zoom), 15., INK))
                                .on_click(cx.listener(|this, _, _, cx| {
                                    if let Some(viewer) = &mut this.floor_plan.viewer {
                                        viewer.set_zoom(
                                            if viewer.zoom == 4 { 1 } else { viewer.zoom * 2 },
                                            None,
                                        );
                                        cx.notify();
                                    }
                                })),
                        )
                        .child(
                            tool("floor-plan-done", "Close floor plan")
                                .track_focus(&viewer.focus)
                                .bg(rgb(INK))
                                .hover(|s| s.bg(rgb(0x3f3f46)))
                                .focus_visible(|s| s.border_color(rgb(BLUE)))
                                .child(label("Done", 15., WHITE).font_weight(FontWeight::MEDIUM))
                                .on_click(
                                    cx.listener(|this, _, win, cx| this.close_floor_plan(win, cx)),
                                ),
                        ),
                )
                .child(
                    div()
                        .id("floor-plan-scroll")
                        .w(width)
                        .h(height)
                        .when(viewer.zoom == 1, |s| s.overflow_hidden())
                        .when(viewer.zoom > 1, |s| s.overflow_scroll())
                        .track_scroll(&viewer.scroll)
                        .on_click(cx.listener(|this, ev: &gpui::ClickEvent, _, cx| {
                            if ev.click_count() == 2
                                && let Some(viewer) = &mut this.floor_plan.viewer
                            {
                                let next = if viewer.zoom == 1 { 2 } else { 1 };
                                viewer.set_zoom(next, Some(ev.position()));
                                cx.notify();
                            }
                        }))
                        .child(
                            img(plan.image.clone())
                                .w(width * zoom)
                                .h(height * zoom)
                                .aspect_ratio(f32::from(width) / f32::from(height))
                                .object_fit(ObjectFit::Contain)
                                .id("floor-plan-image")
                                .role(Role::Image)
                                .aria_label(plan.filename.clone()),
                        ),
                ),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sized(svg: &str) -> String {
        String::from_utf8(sized_svg(svg.as_bytes().to_vec(), 1000.)).unwrap()
    }

    #[test]
    fn svg_gets_an_explicit_render_size_and_keeps_its_coordinates() {
        let out = sized(
            r#"<?xml version="1.0"?><svg xmlns="http://www.w3.org/2000/svg" width="400" height="200px"><rect/></svg>"#,
        );
        assert!(out.starts_with(r#"<?xml version="1.0"?><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 200" width="1000" height="500"><rect/>"#), "{out}");

        let out = sized(r#"<svg viewBox="0,0 300 600" width='100%'  class="plan"/>"#);
        assert_eq!(
            out,
            r#"<svg viewBox="0,0 300 600" class="plan" width="500" height="1000"/>"#
        );
    }

    #[test]
    fn svg_without_a_size_or_root_passes_through() {
        for svg in [
            "<svg><rect/></svg>",
            "<svgx/>",
            "not xml",
            "<svg width=\"10\" height=oops>",
        ] {
            assert_eq!(sized(svg), svg);
        }
    }

    #[test]
    fn floor_plan_files_are_identified_by_extension() {
        assert_eq!(mime("Plan.SVG"), Some("image/svg+xml"));
        assert_eq!(mime("sketch.jpeg"), Some("image/jpeg"));
        assert_eq!(mime("scan.png"), Some("image/png"));
        assert_eq!(mime("plan.pdf"), None);
    }

    #[test]
    fn sample_floor_plan_renders_large_enough_to_zoom() {
        let sample = include_bytes!("../../docs/samples/floorplan-sample.svg");
        let svg = sized_svg(sample.to_vec(), SVG_RENDER_SIDE);
        let renderer = gpui::SvgRenderer::new(Arc::new(SvgFonts));
        let image = renderer
            .render_single_frame(&svg, 1.0)
            .expect("sample renders");
        let size = image.size(0);
        let pixels = size.width.0.max(size.height.0) as f32;
        assert_eq!(pixels, SVG_RENDER_SIDE * 2.);
        assert!(pixels <= 8192.);
    }

    #[test]
    fn svg_renderer_gets_a_font_without_system_fonts() {
        use gpui::AssetSource;
        let font = SvgFonts
            .load("fonts/ibm-plex-sans/IBMPlexSans-Regular.ttf")
            .unwrap()
            .expect("font for SVG text");
        assert_eq!(&font[..4], &[0, 1, 0, 0]);
        assert!(SvgFonts.load("icons/x.svg").unwrap().is_none());
    }
}
