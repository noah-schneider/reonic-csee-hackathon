use super::builder::{Builder, Work, readable};
use super::{INK, LINK, Landing, MUTED, TINT, api, button, icon, label};
use gpui::{Context, Div, Window, div, prelude::*, px, rgb};
use wasm_bindgen::prelude::*;

#[wasm_bindgen(module = "/web/template-audio.js")]
extern "C" {
    #[wasm_bindgen(catch,js_name=requestAudio)]
    fn capture(record: bool) -> Result<js_sys::Promise, JsValue>;
    #[wasm_bindgen(js_name=stopRequestAudio)]
    fn stop(send: bool);
}

pub(super) fn cancel() {
    stop(false);
}

fn failure(error: JsValue) -> String {
    error
        .as_string()
        .unwrap_or_else(|| "Could not open audio. Type your request instead.".into())
}

impl Landing {
    pub(super) fn draft_audio(&self, b: &Builder, cx: &mut Context<Self>) -> Div {
        let body = div().flex().items_center().gap_2();
        match b.work {
            Work::Listening | Work::Picking => {
                let body = if b.work == Work::Listening {
                    body.child(
                        button("stop-request", "Stop and transcribe")
                            .flex_1()
                            .min_w_0()
                            .gap_2()
                            .rounded_md()
                            .bg(rgb(TINT))
                            .justify_center()
                            .child(icon(
                                include_bytes!("../../assets/icons/stop.svg"),
                                16.,
                                0x9b2518,
                            ))
                            .child(label("Stop and transcribe", 14., INK))
                            .on_click(cx.listener(|_, _, _, _| stop(true))),
                    )
                } else {
                    body.child(label("Choose an audio file…", 14., MUTED).flex_1())
                };
                body.child(
                    button("cancel-request", "Cancel audio")
                        .px_2()
                        .child(label("Cancel", 14., LINK))
                        .on_click(cx.listener(|_, _, _, _| cancel())),
                )
            }
            Work::Transcribing => body.child(label("Transcribing recording…", 14., MUTED).py_2()),
            Work::Idle => {
                body.children(
                    [
                        (
                            "Dictate",
                            true,
                            include_bytes!("../../assets/icons/mic.svg").as_slice(),
                        ),
                        (
                            "Audio file",
                            false,
                            include_bytes!("../../assets/icons/upload.svg").as_slice(),
                        ),
                    ]
                    .map(|(name, record, svg)| {
                        button(name, name)
                            .gap_2()
                            .px_2()
                            .flex_1()
                            .justify_center()
                            .rounded_lg()
                            .hover(|s| s.bg(rgb(TINT)))
                            .child(icon(svg, 17., LINK))
                            .child(label(name, 14., LINK))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                this.request_audio(record, win, cx)
                            }))
                    }),
                )
            }
            _ => body,
        }
    }

    fn request_audio(&mut self, record: bool, win: &mut Window, cx: &mut Context<Self>) {
        let Some(b) = self.schedule.templates.builder.as_mut() else {
            return;
        };
        if b.work != Work::Idle {
            return;
        }
        b.error = None;
        win.dismiss_virtual_keyboard();
        // Open the file chooser in the user gesture, before scheduling async work.
        let promise = match capture(record) {
            Ok(p) => p,
            Err(e) => {
                b.error = Some(failure(e));
                cx.notify();
                return;
            }
        };
        b.work = if record {
            Work::Listening
        } else {
            Work::Picking
        };
        b.request += 1;
        let request = b.request;
        let input = b.prompt.clone();
        cx.notify();
        cx.spawn(async move |entity, cx| {
            let audio = wasm_bindgen_futures::JsFuture::from(promise)
                .await
                .map_err(failure)
                .map(|value| js_sys::Uint8Array::new(&value).to_vec());
            // If the operator left this page, discard the bytes before any network call.
            let bytes = entity
                .update(cx, |this, cx| {
                    let b = this.schedule.templates.builder.as_mut()?;
                    if b.prompt != input || b.request != request {
                        return None;
                    }
                    b.work = Work::Idle;
                    cx.notify();
                    match audio {
                        Ok(bytes) if !bytes.is_empty() => {
                            b.work = Work::Transcribing;
                            Some(bytes)
                        }
                        Err(message) => {
                            b.error = Some(message);
                            None
                        }
                        _ => None,
                    }
                })
                .ok()
                .flatten();
            let Some(bytes) = bytes else { return };
            let result = api::draft_transcript(&bytes).await;
            let _ = entity.update(cx, |this, cx| {
                let Some(b) = this.schedule.templates.builder.as_mut() else {
                    return;
                };
                if b.prompt != input || b.request != request {
                    return;
                }
                b.work = Work::Idle;
                match result {
                    Ok(text) => {
                        let current = input.read(cx).text().trim();
                        let next = if current.is_empty() {
                            text
                        } else {
                            format!("{current}\n{text}")
                        };
                        if next.encode_utf16().count() > 12000 {
                            b.error = Some(
                                "This would exceed 12,000 characters. Try a shorter recording."
                                    .into(),
                            );
                        } else {
                            input.update(cx, |field, cx| field.set_text(next, cx));
                        }
                    }
                    Err(e) => {
                        b.error = Some(readable(
                            e,
                            "Could not transcribe the recording. Try again or type your request.",
                        ))
                    }
                }
                cx.notify();
            });
        })
        .detach();
    }
}
