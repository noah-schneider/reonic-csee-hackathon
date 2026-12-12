//! The helmet follows the head a little late. Eyes, gaze and mouth move independently.
use super::*;
use gpui::{PathBuilder, canvas, point, quad};
use std::sync::{Arc, LazyLock};

static BODY: LazyLock<Arc<gpui::Image>> = LazyLock::new(|| {
    Arc::new(gpui::Image::from_bytes(
        gpui::ImageFormat::Svg,
        include_bytes!("../assets/voice.svg").to_vec(),
    ))
});
static HELMET: LazyLock<Arc<gpui::Image>> = LazyLock::new(|| {
    Arc::new(gpui::Image::from_bytes(
        gpui::ImageFormat::Svg,
        include_bytes!("../assets/helmet.svg").to_vec(),
    ))
});

#[derive(Default)]
pub(super) struct Pose {
    pub time: f32,
    pub voice: f32,
    pub listening: f32,
    pub connecting: bool,
    pub resting: bool,
    pub nod: f32,
}

pub(super) fn assistant(width: f32, pose: Pose) -> Div {
    let scale = width / 320.;
    let t = pose.time;
    let speech = pose.voice.clamp(0., 1.);
    let attention = pose.listening.clamp(0., 1.);
    let breath = (t * 1.95).sin();
    let lift = 2.9 * breath + speech * 6. - pose.nod * 7. - if pose.resting { 5. } else { 0. };
    let hat = lift + 1.6 * ((t * 1.95 - 0.42).sin() - breath) + 2.4 * speech;
    let gaze = if pose.connecting {
        (t * 3.).sin() * 13.
    } else {
        (t * 0.91).sin() * 3.5
    };
    let blink = if pose.resting {
        0.05
    } else {
        let cycle = t % 9.7;
        [2.4, 6.8, 7.13]
            .into_iter()
            .map(|b| ((cycle - b).abs() / 0.115).min(1.))
            .fold(1_f32, f32::min)
    };
    let layer = |image: Arc<gpui::Image>, offset: f32| {
        img(image)
            .absolute()
            .top(px(-offset * scale))
            .left_0()
            .size(px(width))
    };
    div()
        .relative()
        .flex_shrink_0()
        .size(px(width))
        .child(
            div()
                .absolute()
                .left(px(72. * scale))
                .top(px((292. + lift * 0.4) * scale))
                .w(px(176. * scale))
                .h(px(9. * scale))
                .rounded_full()
                .bg(rgba(0x2350c812)),
        )
        .child(layer(BODY.clone(), lift))
        .child(layer(HELMET.clone(), hat))
        .child(
            canvas(
                |_, _, _| {},
                move |bounds, _, window, _| {
                    let p = |x: f32, y: f32| {
                        bounds.origin + point(px(x * scale), px((y - lift) * scale))
                    };
                    let ink = rgb(0x0b1c46);
                    for side in [-1., 1.] {
                        let x = 161. + side * 49. + gaze;
                        let y =
                            193. - side * 2. - attention * 3. + if pose.resting { 6. } else { 0. };
                        let h = 6. + blink * (35. + attention * 4. - speech * 4.);
                        let w: f32 = if width < 90. || pose.resting {
                            26.
                        } else {
                            22.
                        };
                        let rect = Bounds::new(
                            p(x - w / 2., y - h / 2.),
                            size(px(w * scale), px(h * scale)),
                        );
                        window.paint_quad(quad(
                            rect,
                            px(h.min(w) * 0.5 * scale),
                            ink,
                            px(0.),
                            gpui::transparent_black(),
                            Default::default(),
                        ));
                        if blink > 0.62 && width >= 64. {
                            let gleam = Bounds::new(
                                p(x - 5., y - h * 0.32),
                                size(px(5.5 * scale), px(6. * scale)),
                            );
                            window.paint_quad(quad(
                                gleam,
                                px(3. * scale),
                                rgba(0xf4ffffec),
                                px(0.),
                                gpui::transparent_black(),
                                Default::default(),
                            ));
                        }
                    }
                    if width > 40. {
                        let x = 161. + gaze;
                        let y = 220. + if pose.resting { 2. } else { 0. };
                        let w = 15. - 3. * speech;
                        let mut mouth = PathBuilder::fill();
                        mouth.move_to(p(x - w, y));
                        mouth.curve_to(
                            p(x + w, y),
                            p(
                                x + 1.,
                                y + if pose.resting { 1. } else { 10. - 18. * speech },
                            ),
                        );
                        mouth.curve_to(
                            p(x - w, y),
                            p(x, y + if pose.resting { 9. } else { 21. + 15. * speech }),
                        );
                        if let Ok(path) = mouth.build() {
                            window.paint_path(path, ink);
                        }
                    }
                },
            )
            .absolute()
            .inset_0(),
        )
}
