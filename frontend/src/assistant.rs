//! Visit conversation, cited findings and the operator's own recordings.
use std::time::Duration;

use gpui::{
    Context, Div, ElementId, FontWeight, Pixels, Point, Role, ScrollAnchor, SharedString, Stateful,
    Window, div, prelude::*, px, rgb,
};

use crate::visit::{Evidence, Item, Status};
use crate::{BLUE, INK, LINE, Landing, MUTED, Pane, TINT, WHITE, icon, label, media, timecode};

#[derive(Default, Clone)]
pub struct AssistantState {
    /// Full transcript instead of the summary.
    transcript: bool,
    notes: bool,
    /// The passage opened from a finding; highlighted and scrolled to.
    segment: Option<usize>,
    anchor: Option<ScrollAnchor>,
    /// Where to go back to after inspecting a passage.
    return_to: Option<(Pane, Point<Pixels>)>,
    /// Selected recording id; defaults to the newest.
    clip: Option<String>,
    pub(super) watching: bool,
}

impl AssistantState {
    pub(super) fn in_detail(&self) -> bool {
        self.transcript || self.notes
    }
}

/// First transcript passage cited by this answer.
fn cited_segment(item: &Item, segments: usize) -> Option<usize> {
    item.evidence.iter().find_map(|e| match e {
        Evidence::Transcript {
            segment: Some(n), ..
        } if *n < segments => Some(*n),
        _ => None,
    })
}

fn action(id: impl Into<ElementId>, name: impl Into<SharedString>) -> Stateful<Div> {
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
}

fn section_title(text: impl Into<SharedString>) -> Div {
    label(text, 15., INK)
        .font_weight(FontWeight::SEMIBOLD)
        .pt_3()
}

impl Landing {
    pub(super) fn open_conversation(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        // A previous timestamp link may have left a transcript or voice note open.
        // Entering from the visit always starts at the conversation summary.
        self.assistant_state = AssistantState {
            clip: self.assistant_state.clip.take(),
            watching: self.assistant_state.watching,
            ..Default::default()
        };
        self.nav.scroll[Pane::Conversation as usize] = Default::default();
        win.focus(&self.focus.root, cx);
        self.set_pane(Pane::Conversation, cx);
    }

    /// Opens the full transcript at `segment` and remembers the current pane and scroll
    /// position, so "Back" returns the operator to the same place.
    pub(crate) fn show_segment(
        &mut self,
        segment: usize,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let from = self.nav.pane as usize;
        let state = &mut self.assistant_state;
        if !state.transcript || self.nav.pane != Pane::Conversation {
            state.return_to = Some((self.nav.pane, self.nav.scroll[from].offset()));
            // History owns the prior scroll handle. Jumping to a timestamp must
            // not also scroll the summary that Back will restore.
            self.nav.scroll[Pane::Conversation as usize] = Default::default();
        }
        state.transcript = true;
        state.notes = false;
        state.segment = Some(segment);
        let anchor = ScrollAnchor::for_handle(self.nav.scroll[Pane::Conversation as usize].clone());
        state.anchor = Some(anchor.clone());
        window.focus(&self.focus.root, cx);
        self.set_pane(Pane::Conversation, cx);
        crate::find::scroll_to_anchor(anchor, window);
    }

    /// Return to the field or summary that opened a transcript or voice note.
    pub(super) fn leave_transcript(&mut self, win: &mut Window, cx: &mut Context<Self>) {
        win.focus(&self.focus.root, cx);
        let state = &mut self.assistant_state;
        state.transcript = false;
        state.notes = false;
        state.segment = None;
        state.anchor = None;
        match state.return_to.take() {
            Some((pane, offset)) => {
                self.nav.scroll[pane as usize].set_offset(offset);
                self.set_pane(pane, cx);
            }
            None => {
                self.nav.scroll[Pane::Conversation as usize].set_offset(Default::default());
                cx.notify();
            }
        }
    }

    /// Refreshes recording state while a transcript is being produced on the device.
    fn watch_transcription(&mut self, cx: &mut Context<Self>) {
        let working = |this: &Landing| {
            this.media
                .clips
                .iter()
                .any(|c| c.transcription == "working")
        };
        if self.assistant_state.watching || !working(self) {
            return;
        }
        self.assistant_state.watching = true;
        cx.spawn(async move |entity, cx| {
            loop {
                cx.background_executor().timer(Duration::from_secs(1)).await;
                let keep = entity
                    .update(cx, |this, cx| {
                        this.sync_media(cx);
                        this.assistant_state.watching = working(this);
                        this.assistant_state.watching
                    })
                    .unwrap_or(false);
                if !keep {
                    break;
                }
            }
        })
        .detach();
    }

    pub(super) fn go_to_recording(
        &mut self,
        id: &str,
        seconds: u32,
        win: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if !self
            .media
            .clips
            .iter()
            .any(|clip| clip.id == id && seconds < clip.duration)
        {
            return;
        }
        let state = &mut self.assistant_state;
        if !state.notes || self.nav.pane != Pane::Conversation {
            state.return_to = Some((
                self.nav.pane,
                self.nav.scroll[self.nav.pane as usize].offset(),
            ));
            self.nav.scroll[Pane::Conversation as usize] = Default::default();
        }
        let anchor = ScrollAnchor::for_handle(self.nav.scroll[Pane::Conversation as usize].clone());
        state.anchor = Some(anchor.clone());
        state.clip = Some(id.to_owned());
        state.notes = true;
        state.transcript = false;
        state.segment = None;
        win.focus(&self.focus.root, cx);
        self.set_pane(Pane::Conversation, cx);
        crate::find::scroll_to_anchor(anchor, win);
        if self.media.mode == "playing" {
            self.media_action("stop", "", cx);
        }
        if self.media.mode == "idle" {
            self.media_action("play-at", &format!("{seconds}/{id}"), cx);
        }
    }

    fn play_clip(&mut self, id: &str, cx: &mut Context<Self>) {
        let playing = self.media.playing == id;
        if self.media.mode == "playing" {
            self.media_action("stop", "", cx);
        }
        if !playing {
            self.assistant_state.clip = Some(id.to_owned());
            self.media_action("play", id, cx);
        }
    }

    pub(super) fn conversation_bar(&self, cx: &mut Context<Self>) -> Div {
        let state = &self.assistant_state;
        let bar = crate::page_bar();
        let bar = if state.in_detail() {
            let from = match state.return_to {
                Some((Pane::Checklist, _)) => "Checklist",
                Some((Pane::Visit, _)) => "Visit",
                Some((Pane::Photos, _)) => "Site photos",
                _ => "Conversation",
            };
            bar.child(
                crate::back_button(format!("Back to {from}"))
                    .on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
            )
            .child(crate::page_title(if state.notes {
                "Voice notes"
            } else {
                "Transcript"
            }))
        } else {
            bar.child(
                crate::back_button("Back to visit")
                    .on_click(cx.listener(|this, _, win, cx| this.go_back(win, cx))),
            )
            .child(crate::page_title("Conversation"))
        };
        bar.child(self.transcript_search_button(cx))
    }

    fn assistant_links(&self, cx: &mut Context<Self>) -> Div {
        let transcript = (
            "assistant-transcript",
            "Transcript",
            self.visit.segments.len(),
            false,
        );
        let notes = (
            "assistant-notes",
            "Voice notes",
            self.media.clips.len(),
            true,
        );
        div()
            .flex()
            .flex_col()
            .border_b_1()
            .border_color(rgb(LINE))
            .pb_2()
            .mb_1()
            .children(
                [transcript, notes]
                    .into_iter()
                    .map(|(id, name, count, notes)| {
                        action(id, name)
                            .gap_2()
                            .rounded_md()
                            .hover(|s| s.bg(rgb(TINT)))
                            .child(icon(
                                if notes {
                                    include_bytes!("../assets/icons/mic.svg")
                                } else {
                                    include_bytes!("../assets/icons/messages-square.svg")
                                },
                                18.,
                                MUTED,
                            ))
                            .child(
                                label(name, 15., INK)
                                    .font_weight(FontWeight::MEDIUM)
                                    .flex_1(),
                            )
                            .child(label(
                                if notes {
                                    count.to_string()
                                } else {
                                    format!("{count} passages")
                                },
                                14.,
                                MUTED,
                            ))
                            .child(icon(
                                include_bytes!("../assets/icons/chevron-right.svg"),
                                16.,
                                MUTED,
                            ))
                            .on_click(cx.listener(move |this, _, win, cx| {
                                win.focus(&this.focus.root, cx);
                                let scroll = &mut this.nav.scroll[Pane::Conversation as usize];
                                let state = &mut this.assistant_state;
                                state.return_to = Some((Pane::Conversation, scroll.offset()));
                                state.segment = None;
                                state.anchor = None;
                                state.notes = notes;
                                state.transcript = !notes;
                                *scroll = Default::default();
                                cx.notify();
                            }))
                    }),
            )
    }

    pub(crate) fn conversation_page(&mut self, cx: &mut Context<Self>) -> Div {
        self.watch_transcription(cx);
        let showing_transcript = self.assistant_state.transcript;
        div()
            .w_full()
            .max_w(px(760.))
            .mx_auto()
            .flex()
            .flex_col()
            .gap_3()
            .child(if showing_transcript {
                self.transcript_view()
            } else if self.assistant_state.notes {
                self.recordings(cx)
            } else {
                self.summary_view(cx)
            })
    }

    fn summary_view(&self, cx: &mut Context<Self>) -> Div {
        let visit = &self.visit;
        let segments = visit.segments.len();
        let open = |item: &Item| matches!(item.status, Status::Conflict | Status::NeedsHuman);
        let discussed: Vec<(usize, &Item, usize)> = visit
            .items
            .iter()
            .enumerate()
            .filter(|(_, item)| !item.recorded_values().is_empty())
            .filter_map(|(ix, item)| cited_segment(item, segments).map(|seg| (ix, item, seg)))
            .collect();
        let unresolved: Vec<(usize, &Item)> = visit
            .items
            .iter()
            .enumerate()
            .filter(|(_, item)| open(item))
            .collect();

        let passage_link = |ix: usize, seg: usize, cx: &mut Context<Self>| {
            let said = &visit.segments[seg];
            let speaker = said
                .speaker
                .split(',')
                .next()
                .unwrap_or_default()
                .to_owned();
            let time = timecode(said.time_seconds as u32);
            action(
                ("finding-source", ix),
                format!("Open {time}, {speaker} in transcript"),
            )
            .min_h(px(44.))
            .gap_2()
            .rounded_sm()
            .hover(|s| s.bg(rgb(TINT)))
            .child(label(time, 13., BLUE).font_weight(FontWeight::MEDIUM))
            .child(label(speaker, 13., MUTED))
            .on_click(cx.listener(move |this, _, window, cx| this.show_segment(seg, window, cx)))
        };

        let mut body = div()
            .flex()
            .flex_col()
            .children(self.analysis_banner(false))
            .child(self.assistant_links(cx));
        if discussed.is_empty() && unresolved.is_empty() {
            body = body.child(label(
                if segments > 0 {
                    "Open the transcript to read the conversation. No checklist answers are linked yet."
                } else if self.analysing() {
                    "The transcript will appear here when it is ready."
                } else {
                    "Record the conversation or import a transcript to review it here."
                },
                14.,
                MUTED,
            ));
        }
        // A meeting brief follows the questions the installer takes away from the visit.
        // Look up stable template IDs; each displayed answer still links to its actual speaker.
        const TOPICS: &[(&str, &str, &str)] = &[
            (
                "Customer priorities",
                "3a610b58-00e9-4a9f-8250-dfde30075803",
                "",
            ),
            (
                "Discussed solutions",
                "6c27d96c-a094-4a04-a792-66b929c22029",
                "Solar array",
            ),
            (
                "Discussed solutions",
                "b5e75f13-f2fc-4213-8877-e749616d3f8e",
                "Smart energy management",
            ),
            (
                "Requested timing",
                "9e6950c6-70b7-4121-acb7-f4a348826585",
                "",
            ),
        ];
        let mut last_group = "";
        for &(group, id, title) in TOPICS {
            let Some(&(ix, item, seg)) = discussed.iter().find(|(_, field, _)| field.id == id)
            else {
                continue;
            };
            if group != last_group {
                last_group = group;
                body = body.child(section_title(group));
            }
            let quote = item.evidence.iter().find_map(|e| match e {
                Evidence::Transcript {
                    segment: Some(n),
                    quote,
                    ..
                } if *n == seg => Some(quote),
                _ => None,
            });
            let value = if let Some(quote) = quote.filter(|_| group == "Customer priorities") {
                format!("“{quote}”")
            } else if title.is_empty() {
                item.recorded_values().join(", ")
            } else {
                format!("{title} · {}", item.recorded_values().join(", "))
            };
            body = body.child(
                div()
                    .flex()
                    .flex_col()
                    .pt_1()
                    .child(label(value, 16., INK).line_height(px(23.)))
                    .child(passage_link(ix, seg, cx)),
            );
        }
        if !unresolved.is_empty() {
            body = body.child(section_title("To clarify on site"));
        }
        for (ix, item) in unresolved {
            let seg = cited_segment(item, segments);
            body = body.child(
                div()
                    .flex()
                    .flex_col()
                    .gap_1()
                    .py_2()
                    .border_b_1()
                    .border_color(rgb(LINE))
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .gap_2()
                            .child(
                                label(item.title.clone(), 15., INK).font_weight(FontWeight::MEDIUM),
                            )
                            .when(item.status == Status::Conflict, |s| {
                                s.child(label("Conflict", 12., crate::ATTENTION))
                            }),
                    )
                    .when_some(item.note.clone(), |s, note| {
                        s.child(
                            self.linked_text(("summary-note", ix), &note, 14., MUTED, cx)
                                .line_height(px(20.)),
                        )
                    })
                    .when_some(seg, |s, seg| s.child(passage_link(ix, seg, cx)))
                    .child(
                        action(
                            ("review-field", ix),
                            format!("Review {} in checklist", item.title),
                        )
                        .self_start()
                        .gap_1()
                        .child(label("Review in checklist", 14., crate::ACTION))
                        .child(icon(
                            include_bytes!("../assets/icons/chevron-right.svg"),
                            16.,
                            crate::ACTION,
                        ))
                        .on_click(cx.listener(
                            move |this, event, win, cx| this.go_to_field(ix, event, win, cx),
                        )),
                    ),
            );
        }
        body
    }

    fn transcript_view(&self) -> Div {
        let visit = &self.visit;
        let state = &self.assistant_state;
        if visit.segments.is_empty() {
            return div().child(label(
                "No conversation transcript for this visit.",
                14.,
                MUTED,
            ));
        }
        div().flex().flex_col().children(visit.segments.iter().enumerate().map(|(ix, said)| {
            let open = state.segment == Some(ix);
            let fields: Vec<&str> = if open {
                visit
                    .items
                    .iter()
                    .filter(|item| {
                        item.evidence.iter().any(|e| matches!(e, Evidence::Transcript { segment: Some(n), .. } if *n == ix))
                    })
                    .map(|item| item.title.as_str())
                    .collect()
            } else {
                Vec::new()
            };
            div()
                .id(("passage", ix))
                .flex()
                .flex_col()
                .gap_1()
                .py_2()
                .px_3()
                .border_l_2()
                .border_color(rgb(if open { BLUE } else { WHITE }))
                .when(open, |s| s.bg(rgb(TINT)).anchor_scroll(state.anchor.clone()))
                .child(
                    div()
                        .flex()
                        .gap_2()
                        .child(label(timecode(said.time_seconds as u32), 13., crate::ACTION).font_weight(FontWeight::MEDIUM))
                        .child(label(said.speaker.split(',').next().unwrap_or(&said.speaker).to_string(), 14., INK).flex_1().min_w_0().line_height(px(18.)).font_weight(FontWeight::SEMIBOLD)),
                )
                .child(label(said.text.clone(), 15., INK).line_height(px(22.)))
                .when(!fields.is_empty(), |s| {
                    s.child(label(fields.join(" · "), 13., MUTED))
                })
        }))
    }

    fn recordings(&self, cx: &mut Context<Self>) -> Div {
        let media = &self.media;
        let selected = self
            .assistant_state
            .clip
            .as_deref()
            .filter(|id| media.clips.iter().any(|c| c.id == *id))
            .or(media.clips.last().map(|c| c.id.as_str()));
        let idle = media.mode == "idle" || media.mode == "playing";
        div()
            .flex()
            .flex_col()
            .gap_2()

            .when(media.clips.is_empty(), |s| {
                s.child(label(
                    if media::SUPPORTED { "Record a voice note with the microphone button below." } else { "Recording is not available on this device." },
                    14.,
                    MUTED,
                ))
            })
            .children(media.clips.iter().enumerate().rev().map(|(index, clip)| {
                let playing = media.playing == clip.id;
                let chosen = selected == Some(clip.id.as_str());
                let title = format!("Recording {}", index + 1);
                let position = if playing { media.seconds.min(clip.duration) } else { 0 };
                let progress = if clip.duration == 0 { 0. } else { position as f32 / clip.duration as f32 };
                let id = clip.id.clone();
                let select_id = clip.id.clone();
                let retry_id = clip.id.clone();
                let upload_id=clip.id.clone();
                let added=self.visit.documents.iter().any(|d| d.kind=="AUDIO_VOICE_NOTE" && d.filename.strip_prefix("extra/").is_some_and(|file|file==clip.id||file.rsplit_once('.').is_some_and(|(stem,_)|stem==clip.id)));
                let status: Option<&str> = match clip.transcription.as_str() {
                    "done" if clip.lines.is_empty() => Some("No speech was recognised in this recording."),
                    "done" => None,
                    "working" => Some("Transcribing on this device…"),
                    "denied" => Some("Speech recognition is off for this app. Allow it in Settings, then transcribe again."),
                    "restricted" => Some("Speech recognition is restricted on this device."),
                    "unavailable" => Some("On-device transcription is not available for this language on this device."),
                    "failed" => Some("The transcription stopped before it finished."),
                    "none" => Some("Not transcribed yet."),
                    _ if !added => Some("Only on this device."),
                    _=>None,
                };
                let can_retry = media::TRANSCRIBES && matches!(clip.transcription.as_str(), "denied" | "failed" | "none" | "unavailable");
                div()
                    .id(("recording", index))
                    .when(chosen, |s| s.anchor_scroll(self.assistant_state.anchor.clone()))
                    .flex()
                    .flex_col()
                    .gap_2()
                    .p_3()
                    .rounded_lg()
                    .bg(rgb(WHITE))
                    .border_1()
                    .border_color(rgb(if chosen { BLUE } else { LINE }))
                    .on_click(cx.listener(move |this, _, _, cx| {
                        this.assistant_state.clip = Some(select_id.clone());
                        cx.notify();
                    }))
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .gap_3()
                            .child(
                                action(("recording-play", index), format!("{} {title}", if playing { "Stop" } else { "Play" }))
                                    .size(px(44.))
                                    .flex_shrink_0()
                                    .justify_center()
                                    .rounded_md()
                                    .bg(rgb(INK))
                                    .child(icon(
                                        if playing { include_bytes!("../assets/icons/stop.svg") } else { include_bytes!("../assets/icons/play.svg") },
                                        16.,
                                        WHITE,
                                    ))
                                    .when(idle, |s| s.on_click(cx.listener(move |this, _, _, cx| this.play_clip(&id, cx))))
                                    .when(!idle, |s| s.opacity(0.55)),
                            )
                            .child(
                                div()
                                    .min_w_0()
                                    .flex_1()
                                    .flex()
                                    .flex_col()
                                    .gap_1()
                                    .child(
                                        div()
                                            .flex()
                                            .justify_between()
                                            .gap_2()
                                            .child(label(title, 15., INK).font_weight(FontWeight::SEMIBOLD))
                                            .child(label(clip.created.clone(), 12., MUTED)),
                                    )
                                    .child(
                                        div()
                                            .flex()
                                            .items_center()
                                            .gap_2()
                                            .child(
                                                div()
                                                    .flex_1()
                                                    .h(px(3.))
                                                    .rounded_sm()
                                                    .bg(rgb(LINE))
                                                    .child(div().h_full().rounded_sm().bg(rgb(BLUE)).w(gpui::relative(progress))),
                                            )
                                            .child(label(
                                                if playing { format!("{} / {}", timecode(position), timecode(clip.duration)) } else { timecode(clip.duration) },
                                                13.,
                                                MUTED,
                                            )),
                                    ),
                            ),
                    )
                    .when(added,|s|s.child(label("Added to visit",14.,MUTED)))
                    .when(chosen && !added && self.can_save() && media.mode=="idle",|s|s.child(
                        action(("share-clip",index),"Upload recording to visit").self_start().rounded_md().px_2().hover(|s|s.bg(rgb(TINT)))
                            .child(label("Add to visit",15.,crate::ACTION)).on_click(cx.listener(move|this,_,_,cx|this.media_action("share-recording",&upload_id,cx)))))
                    .children(clip.lines.iter().enumerate().map(|(n,line)| {
                        let time = line.seconds;
                        let key = clip.id.clone();
                        action(("recording-line",n),format!("Play from {}",timecode(time)))
                            .w_full().rounded_md().hover(|s|s.bg(rgb(TINT)))
                            .when(idle, |s|s.on_click(cx.listener(move|this,_,win,cx|{
                                this.go_to_recording(&key,time,win,cx)
                            })))
                            .flex()
                            .gap_2()
                            .child(label(timecode(line.seconds), 13., BLUE).font_weight(FontWeight::MEDIUM).flex_shrink_0())
                            .child(label(line.text.clone(), 15., INK).line_height(px(22.)))
                    }))
                    .when(clip.transcription == "done" && !clip.lines.is_empty(), |s| {
                        s.child(label("Transcribed on this device", 12., MUTED))
                    })
                    .when_some(status, |s, status| s.child(label(status, 14., MUTED).line_height(px(20.))))
                    .when(can_retry && media.mode == "idle", |s| {
                        s.child(
                            action(("recording-transcribe", index), format!("Transcribe {}", index + 1))
                                .self_start()
                                .px_3()
                                .rounded_md()
                                .border_1()
                                .border_color(rgb(LINE))
                                .hover(|s| s.bg(rgb(TINT)))
                                .child(label("Transcribe", 14., INK).font_weight(FontWeight::MEDIUM))
                                .on_click(cx.listener(move |this, _, _, cx| this.media_action("transcribe", &retry_id, cx))),
                        )
                    })
            }))
    }
}
