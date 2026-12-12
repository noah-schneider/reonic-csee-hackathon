//! Short fields and wrapping visit notes with IME, selection, clipboard and phone keyboard support.
//! Return submits a short field and inserts a line break in a note.

use std::ops::Range;
use unicode_segmentation::UnicodeSegmentation;

use gpui::{
    App, Autocapitalize, Bounds, ClipboardItem, Context, CursorStyle, ElementId,
    ElementInputHandler, EntityInputHandler, EventEmitter, FocusHandle, Focusable, GlobalElementId,
    KeyBinding, LayoutId, MouseButton, MouseDownEvent, MouseMoveEvent, MouseUpEvent, PaintQuad,
    Pixels, Point, Role, ShapedLine, SharedString, Style, TextInputAction, TextInputConfiguration,
    TextRun, UTF16Selection, UnderlineStyle, Window, actions, div, fill, point, prelude::*, px,
    relative, rgb, rgba, size,
};

use crate::{BLUE, MUTED};

actions!(
    field_input,
    [
        Backspace,
        Delete,
        Left,
        Right,
        Up,
        Down,
        SelectLeft,
        SelectRight,
        SelectAll,
        Home,
        End,
        Paste,
        Cut,
        Copy,
        Enter,
    ]
);

/// Call once at startup next to the app's other bindings.
pub fn bind_keys(cx: &mut App) {
    let context = Some("FieldInput");
    cx.bind_keys([
        KeyBinding::new("backspace", Backspace, context),
        KeyBinding::new("delete", Delete, context),
        KeyBinding::new("left", Left, context),
        KeyBinding::new("right", Right, context),
        KeyBinding::new("up", Up, context),
        KeyBinding::new("down", Down, context),
        KeyBinding::new("shift-left", SelectLeft, context),
        KeyBinding::new("shift-right", SelectRight, context),
        KeyBinding::new("home", Home, context),
        KeyBinding::new("end", End, context),
        KeyBinding::new("enter", Enter, context),
        KeyBinding::new("cmd-a", SelectAll, context),
        KeyBinding::new("ctrl-a", SelectAll, context),
        KeyBinding::new("cmd-v", Paste, context),
        KeyBinding::new("ctrl-v", Paste, context),
        KeyBinding::new("cmd-c", Copy, context),
        KeyBinding::new("ctrl-c", Copy, context),
        KeyBinding::new("cmd-x", Cut, context),
        KeyBinding::new("ctrl-x", Cut, context),
    ]);
}

/// Return pressed; carries the trimmed text.
pub struct Submit(pub String);

pub struct FieldInput {
    focus_handle: FocusHandle,
    name: SharedString,
    content: SharedString,
    placeholder: SharedString,
    selected_range: Range<usize>,
    selection_reversed: bool,
    marked_range: Option<Range<usize>>,
    last_layout: Option<ShapedLine>,
    rows: usize,
    wrapped_layout: Option<gpui::TextLayout>,
    last_bounds: Option<Bounds<Pixels>>,
    scroll_x: Pixels,
    is_selecting: bool,
}

impl EventEmitter<Submit> for FieldInput {}

impl FieldInput {
    /// `name` is the accessible label, usually the checklist item title.
    pub fn new(
        name: impl Into<SharedString>,
        placeholder: impl Into<SharedString>,
        text: impl Into<SharedString>,
        cx: &mut Context<Self>,
    ) -> Self {
        let content: SharedString = text.into();
        Self {
            focus_handle: cx.focus_handle().tab_stop(true),
            name: name.into(),
            selected_range: content.len()..content.len(),
            content,
            placeholder: placeholder.into(),
            selection_reversed: false,
            marked_range: None,
            last_layout: None,
            rows: 1,
            wrapped_layout: None,
            last_bounds: None,
            scroll_x: px(0.),
            is_selecting: false,
        }
    }

    pub fn text(&self) -> &str {
        &self.content
    }

    pub(super) fn set_text(&mut self, value: String, cx: &mut Context<Self>) {
        self.replace(0..self.content.len(), &value);
        self.selected_range = value.len()..value.len();
        self.selection_reversed = false;
        self.marked_range = None;
        self.scroll_x = px(0.);
        cx.notify();
    }

    pub fn with_rows(mut self, rows: usize) -> Self {
        self.rows = rows;
        self
    }

    pub fn multiline(&self) -> bool {
        self.rows > 1
    }

    fn submit(&mut self, cx: &mut Context<Self>) {
        cx.emit(Submit(self.content.trim().to_owned()));
    }

    fn enter(&mut self, _: &Enter, window: &mut Window, cx: &mut Context<Self>) {
        self.replace_text_in_range(None, "\n", window, cx);
    }

    fn move_line(&mut self, direction: f32, window: &Window, cx: &mut Context<Self>) {
        let Some(layout) = &self.wrapped_layout else {
            return;
        };
        if let Some(mut point) = layout.position_for_index(self.cursor_offset()) {
            point.y += layout.line_height() * (direction + 0.5);
            self.move_to(self.index_for_mouse_position(point), window, cx);
        }
    }

    fn left(&mut self, _: &Left, window: &mut Window, cx: &mut Context<Self>) {
        let to = if self.selected_range.is_empty() {
            self.previous_boundary(self.cursor_offset())
        } else {
            self.selected_range.start
        };
        self.move_to(to, window, cx);
    }

    fn right(&mut self, _: &Right, window: &mut Window, cx: &mut Context<Self>) {
        let to = if self.selected_range.is_empty() {
            self.next_boundary(self.selected_range.end)
        } else {
            self.selected_range.end
        };
        self.move_to(to, window, cx);
    }

    fn select_left(&mut self, _: &SelectLeft, window: &mut Window, cx: &mut Context<Self>) {
        self.select_to(self.previous_boundary(self.cursor_offset()), window, cx);
    }

    fn select_right(&mut self, _: &SelectRight, window: &mut Window, cx: &mut Context<Self>) {
        self.select_to(self.next_boundary(self.cursor_offset()), window, cx);
    }

    fn select_all(&mut self, _: &SelectAll, window: &mut Window, cx: &mut Context<Self>) {
        self.move_to(0, window, cx);
        self.select_to(self.content.len(), window, cx)
    }

    fn home(&mut self, _: &Home, window: &mut Window, cx: &mut Context<Self>) {
        self.move_to(0, window, cx);
    }

    fn end(&mut self, _: &End, window: &mut Window, cx: &mut Context<Self>) {
        self.move_to(self.content.len(), window, cx);
    }

    fn backspace(&mut self, _: &Backspace, window: &mut Window, cx: &mut Context<Self>) {
        if self.selected_range.is_empty() {
            self.select_to(self.previous_boundary(self.cursor_offset()), window, cx)
        }
        self.replace_text_in_range(None, "", window, cx)
    }

    fn delete(&mut self, _: &Delete, window: &mut Window, cx: &mut Context<Self>) {
        if self.selected_range.is_empty() {
            self.select_to(self.next_boundary(self.cursor_offset()), window, cx)
        }
        self.replace_text_in_range(None, "", window, cx)
    }

    fn on_mouse_down(
        &mut self,
        event: &MouseDownEvent,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        self.is_selecting = true;
        window.focus(&self.focus_handle, cx);
        window.request_virtual_keyboard();
        let at = self.index_for_mouse_position(event.position);
        if event.modifiers.shift {
            self.select_to(at, window, cx);
        } else {
            self.move_to(at, window, cx)
        }
    }

    fn on_mouse_up(&mut self, _: &MouseUpEvent, _: &mut Window, _: &mut Context<Self>) {
        self.is_selecting = false;
    }

    fn on_mouse_move(
        &mut self,
        event: &MouseMoveEvent,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if self.is_selecting {
            self.select_to(self.index_for_mouse_position(event.position), window, cx);
        }
    }

    fn paste(&mut self, _: &Paste, window: &mut Window, cx: &mut Context<Self>) {
        if let Some(text) = cx.read_from_clipboard().and_then(|item| item.text()) {
            self.replace_text_in_range(None, &text, window, cx);
        }
    }

    fn copy(&mut self, _: &Copy, _: &mut Window, cx: &mut Context<Self>) {
        if !self.selected_range.is_empty() {
            cx.write_to_clipboard(ClipboardItem::new_string(
                self.content[self.selected_range.clone()].to_string(),
            ));
        }
    }

    fn cut(&mut self, _: &Cut, window: &mut Window, cx: &mut Context<Self>) {
        self.copy(&Copy, window, cx);
        if !self.selected_range.is_empty() {
            self.replace_text_in_range(None, "", window, cx)
        }
    }

    fn move_to(&mut self, offset: usize, window: &Window, cx: &mut Context<Self>) {
        self.selected_range = offset..offset;
        self.selection_reversed = false;
        window.notify_text_selection_changed(&self.focus_handle);
        cx.notify()
    }

    fn cursor_offset(&self) -> usize {
        if self.selection_reversed {
            self.selected_range.start
        } else {
            self.selected_range.end
        }
    }

    fn index_for_mouse_position(&self, position: Point<Pixels>) -> usize {
        if let Some(layout) = &self.wrapped_layout {
            let index = layout.index_for_position(position).unwrap_or_else(|i| i);
            return index.min(self.content.len());
        }
        let (Some(bounds), Some(line)) = (self.last_bounds.as_ref(), self.last_layout.as_ref())
        else {
            return 0;
        };
        if self.content.is_empty() || position.y < bounds.top() {
            return 0;
        }
        if position.y > bounds.bottom() {
            return self.content.len();
        }
        line.closest_index_for_x(position.x - bounds.left() + self.scroll_x)
    }

    fn select_to(&mut self, offset: usize, window: &Window, cx: &mut Context<Self>) {
        if self.selection_reversed {
            self.selected_range.start = offset
        } else {
            self.selected_range.end = offset
        };
        if self.selected_range.end < self.selected_range.start {
            self.selection_reversed = !self.selection_reversed;
            self.selected_range = self.selected_range.end..self.selected_range.start;
        }
        window.notify_text_selection_changed(&self.focus_handle);
        cx.notify()
    }

    fn offset_from_utf16(&self, offset: usize) -> usize {
        let mut utf8 = 0;
        let mut utf16 = 0;
        for ch in self.content.chars() {
            if utf16 >= offset {
                break;
            }
            utf16 += ch.len_utf16();
            utf8 += ch.len_utf8();
        }
        utf8
    }

    fn offset_to_utf16(&self, offset: usize) -> usize {
        let mut utf16 = 0;
        let mut utf8 = 0;
        for ch in self.content.chars() {
            if utf8 >= offset {
                break;
            }
            utf8 += ch.len_utf8();
            utf16 += ch.len_utf16();
        }
        utf16
    }

    fn range_to_utf16(&self, range: &Range<usize>) -> Range<usize> {
        self.offset_to_utf16(range.start)..self.offset_to_utf16(range.end)
    }

    fn range_from_utf16(&self, range: &Range<usize>) -> Range<usize> {
        self.offset_from_utf16(range.start)..self.offset_from_utf16(range.end)
    }

    fn previous_boundary(&self, offset: usize) -> usize {
        previous_char(&self.content, offset)
    }

    fn next_boundary(&self, offset: usize) -> usize {
        next_char(&self.content, offset)
    }

    fn replace(&mut self, range: Range<usize>, text: &str) {
        self.wrapped_layout = None;
        self.last_layout = None;
        self.content = format!(
            "{}{text}{}",
            &self.content[..range.start],
            &self.content[range.end..]
        )
        .into();
    }
}

impl EntityInputHandler for FieldInput {
    fn text_for_range(
        &mut self,
        range_utf16: Range<usize>,
        actual_range: &mut Option<Range<usize>>,
        _: &mut Window,
        _: &mut Context<Self>,
    ) -> Option<String> {
        let range = self.range_from_utf16(&range_utf16);
        actual_range.replace(self.range_to_utf16(&range));
        Some(self.content[range].to_string())
    }

    fn selected_text_range(
        &mut self,
        _: bool,
        _: &mut Window,
        _: &mut Context<Self>,
    ) -> Option<UTF16Selection> {
        Some(UTF16Selection {
            range: self.range_to_utf16(&self.selected_range),
            reversed: self.selection_reversed,
        })
    }

    fn set_selected_text_range(
        &mut self,
        range_utf16: Range<usize>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        self.selected_range = self.range_from_utf16(&range_utf16);
        self.selection_reversed = false;
        window.notify_text_selection_changed(&self.focus_handle);
        cx.notify();
    }

    fn text_length_utf16(&mut self, _: &mut Window, _: &mut Context<Self>) -> Option<usize> {
        Some(self.content.encode_utf16().count())
    }

    fn marked_text_range(&self, _: &mut Window, _: &mut Context<Self>) -> Option<Range<usize>> {
        self.marked_range.as_ref().map(|r| self.range_to_utf16(r))
    }

    fn unmark_text(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.marked_range = None;
        window.notify_text_input_changed(&self.focus_handle);
        cx.notify();
    }

    fn replace_text_in_range(
        &mut self,
        range_utf16: Option<Range<usize>>,
        new_text: &str,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        // Phone keyboards send their return key as a newline.
        if !self.multiline() && (new_text == "\n" || new_text == "\r") {
            self.submit(cx);
            return;
        }
        let new_text = new_text.replace("\r\n", "\n").replace('\r', "\n");
        let new_text = if self.multiline() {
            new_text
        } else {
            new_text.replace('\n', " ")
        };
        let range = range_utf16
            .as_ref()
            .map(|r| self.range_from_utf16(r))
            .or(self.marked_range.clone())
            .unwrap_or(self.selected_range.clone());
        self.replace(range.clone(), &new_text);
        let end = range.start + new_text.len();
        self.selected_range = end..end;
        self.selection_reversed = false;
        self.marked_range = None;
        window.notify_text_input_changed(&self.focus_handle);
        cx.notify();
    }

    fn replace_and_mark_text_in_range(
        &mut self,
        range_utf16: Option<Range<usize>>,
        new_text: &str,
        new_selected_range_utf16: Option<Range<usize>>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let range = range_utf16
            .as_ref()
            .map(|r| self.range_from_utf16(r))
            .or(self.marked_range.clone())
            .unwrap_or(self.selected_range.clone());
        self.replace(range.clone(), new_text);
        self.marked_range =
            (!new_text.is_empty()).then(|| range.start..range.start + new_text.len());
        let start_utf16 = self.offset_to_utf16(range.start);
        let len_utf16 = new_text.encode_utf16().count();
        self.selected_range = new_selected_range_utf16
            .map(|s| {
                self.range_from_utf16(
                    &(start_utf16 + s.start.min(len_utf16)..start_utf16 + s.end.min(len_utf16)),
                )
            })
            .unwrap_or_else(|| range.start + new_text.len()..range.start + new_text.len());
        self.selection_reversed = false;
        window.notify_text_input_changed(&self.focus_handle);
        cx.notify();
    }

    fn bounds_for_range(
        &mut self,
        range_utf16: Range<usize>,
        bounds: Bounds<Pixels>,
        _: &mut Window,
        _: &mut Context<Self>,
    ) -> Option<Bounds<Pixels>> {
        let range = self.range_from_utf16(&range_utf16);
        if let Some(layout) = &self.wrapped_layout {
            let start = layout.position_for_index(range.start)?;
            let end = layout.position_for_index(range.end)?;
            let right = if start.y == end.y {
                end.x
            } else {
                bounds.right()
            };
            return Some(Bounds::from_corners(
                start,
                point(right, start.y + layout.line_height()),
            ));
        }
        let line = self.last_layout.as_ref()?;
        if line.text != self.content {
            return None;
        }
        Some(Bounds::from_corners(
            point(
                bounds.left() - self.scroll_x + line.x_for_index(range.start),
                bounds.top(),
            ),
            point(
                bounds.left() - self.scroll_x + line.x_for_index(range.end),
                bounds.bottom(),
            ),
        ))
    }

    fn selection_bounds_for_range(
        &mut self,
        range_utf16: Range<usize>,
        bounds: Bounds<Pixels>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Vec<Bounds<Pixels>> {
        self.bounds_for_range(range_utf16, bounds, window, cx)
            .into_iter()
            .collect()
    }

    fn character_index_for_point(
        &mut self,
        point: Point<Pixels>,
        _: &mut Window,
        _: &mut Context<Self>,
    ) -> Option<usize> {
        let local = self.last_bounds?.localize(&point)?;
        if self.multiline() {
            return Some(self.offset_to_utf16(self.index_for_mouse_position(point)));
        }
        let line = self.last_layout.as_ref()?;
        if line.text != self.content {
            return None;
        }
        Some(self.offset_to_utf16(line.closest_index_for_x(local.x + self.scroll_x)))
    }

    fn text_input_configuration(
        &mut self,
        _: &mut Window,
        _: &mut Context<Self>,
    ) -> TextInputConfiguration {
        // Meter, serial and contract numbers: no autocorrect or suggestions rewriting them.
        TextInputConfiguration {
            autocorrect: false,
            autocapitalize: Autocapitalize::None,
            suggestions: false,
            input_action: if self.multiline() {
                TextInputAction::Enter
            } else {
                TextInputAction::Done
            },
        }
    }
}

fn previous_char(text: &str, offset: usize) -> usize {
    text.grapheme_indices(true)
        .map(|(i, _)| i)
        .take_while(|i| *i < offset)
        .last()
        .unwrap_or(0)
}

fn next_char(text: &str, offset: usize) -> usize {
    text.grapheme_indices(true)
        .map(|(i, _)| i)
        .find(|i| *i > offset)
        .unwrap_or(text.len())
}

struct TextElement {
    input: gpui::Entity<FieldInput>,
}

struct PrepaintState {
    scroll_x: Pixels,
    line: Option<ShapedLine>,
    cursor: Option<PaintQuad>,
    selection: Option<PaintQuad>,
}

impl Element for TextElement {
    type RequestLayoutState = ();
    type PrepaintState = PrepaintState;

    fn id(&self) -> Option<ElementId> {
        None
    }

    fn source_location(&self) -> Option<&'static core::panic::Location<'static>> {
        None
    }

    fn request_layout(
        &mut self,
        _: Option<&GlobalElementId>,
        _: Option<&gpui::InspectorElementId>,
        window: &mut Window,
        cx: &mut App,
    ) -> (LayoutId, ()) {
        let mut style = Style::default();
        style.size.width = relative(1.).into();
        style.size.height = window.line_height().into();
        (window.request_layout(style, [], cx), ())
    }

    fn prepaint(
        &mut self,
        _: Option<&GlobalElementId>,
        _: Option<&gpui::InspectorElementId>,
        bounds: Bounds<Pixels>,
        _: &mut (),
        window: &mut Window,
        cx: &mut App,
    ) -> PrepaintState {
        let input = self.input.read(cx);
        let style = window.text_style();
        let (text, color) = if input.content.is_empty() {
            (input.placeholder.clone(), rgb(MUTED).into())
        } else {
            (input.content.clone(), style.color)
        };
        let run = TextRun {
            len: text.len(),
            font: style.font(),
            color,
            background_color: None,
            underline: None,
            strikethrough: None,
        };
        let runs = match input.marked_range.as_ref() {
            Some(marked) => [
                TextRun {
                    len: marked.start,
                    ..run.clone()
                },
                TextRun {
                    len: marked.end - marked.start,
                    underline: Some(UnderlineStyle {
                        color: Some(run.color),
                        thickness: px(1.),
                        wavy: false,
                    }),
                    ..run.clone()
                },
                TextRun {
                    len: text.len() - marked.end,
                    ..run
                },
            ]
            .into_iter()
            .filter(|run| run.len > 0)
            .collect(),
            None => vec![run],
        };
        let font_size = style.font_size.to_pixels(window.rem_size());
        let line = window
            .text_system()
            .shape_line(text, font_size, &runs, None);
        let range = input.selected_range.clone();
        let x = if input.content.is_empty() {
            px(0.)
        } else {
            line.x_for_index(input.cursor_offset())
        };
        let scroll_x = if input.focus_handle.is_focused(window) {
            let visible = (bounds.size.width - px(2.)).max(px(0.));
            input
                .scroll_x
                .max(x - visible)
                .min(x)
                .min((line.width - visible).max(px(0.)))
        } else {
            px(0.)
        };
        let left = bounds.left() - scroll_x;
        let (selection, cursor) = if range.is_empty() {
            let caret = Bounds::new(
                point(left + x, bounds.top()),
                size(px(2.), bounds.size.height),
            );
            (None, Some(fill(caret, rgb(BLUE))))
        } else {
            let marked = Bounds::from_corners(
                point(left + line.x_for_index(range.start), bounds.top()),
                point(left + line.x_for_index(range.end), bounds.bottom()),
            );
            (Some(fill(marked, rgba((BLUE << 8) | 0x33))), None)
        };
        PrepaintState {
            scroll_x,
            line: Some(line),
            cursor,
            selection,
        }
    }

    fn paint(
        &mut self,
        _: Option<&GlobalElementId>,
        _: Option<&gpui::InspectorElementId>,
        bounds: Bounds<Pixels>,
        _: &mut (),
        prepaint: &mut PrepaintState,
        window: &mut Window,
        cx: &mut App,
    ) {
        let focus = self.input.read(cx).focus_handle.clone();
        window.handle_input(
            &focus,
            ElementInputHandler::new(bounds, self.input.clone()),
            cx,
        );
        if let Some(selection) = prepaint.selection.take() {
            window.paint_quad(selection)
        }
        let line = prepaint.line.take().expect("shaped in prepaint");
        let empty = self.input.read(cx).content.is_empty();
        line.paint(
            point(bounds.left() - prepaint.scroll_x, bounds.top()),
            window.line_height(),
            gpui::TextAlign::Left,
            None,
            window,
            cx,
        )
        .ok();
        if focus.is_focused(window)
            && let Some(cursor) = prepaint.cursor.take()
        {
            window.paint_quad(cursor);
        }
        self.input.update(cx, |input, _| {
            // The placeholder's layout must not map clicks into empty content.
            input.last_layout = (!empty).then_some(line);
            input.last_bounds = Some(bounds);
            input.scroll_x = prepaint.scroll_x;
        });
    }
}

impl FieldInput {
    /// Let GPUI wrap the text, then use its exact line layout for taps, IME placement and the caret.
    fn note_text(&self, cx: &mut Context<Self>) -> gpui::Div {
        let empty = self.content.is_empty();
        let text = if empty {
            self.placeholder.clone()
        } else {
            self.content.clone()
        };
        let highlight = if let Some(range) = &self.marked_range {
            Some((
                range.clone(),
                gpui::HighlightStyle {
                    underline: Some(UnderlineStyle {
                        thickness: px(1.),
                        ..Default::default()
                    }),
                    ..Default::default()
                },
            ))
        } else {
            (!self.selected_range.is_empty()).then(|| {
                (
                    self.selected_range.clone(),
                    gpui::HighlightStyle {
                        background_color: Some(rgba((BLUE << 8) | 0x33).into()),
                        ..Default::default()
                    },
                )
            })
        };
        let text = gpui::StyledText::new(text).with_highlights(highlight);
        let layout = text.layout().clone();
        let input = cx.entity();
        div()
            .relative()
            .w_full()
            .min_w_0()
            .min_h(px(self.rows as f32 * 22.))
            .whitespace_normal()
            .when(empty, |s| s.text_color(rgb(MUTED)))
            .child(text)
            .child(
                gpui::canvas(
                    |_, _, _| (),
                    move |bounds, _, window, cx| {
                        let field = input.read(cx);
                        let focus = field.focus_handle.clone();
                        if focus.is_focused(window)
                            && field.selected_range.is_empty()
                            && let Some(origin) = layout.position_for_index(field.cursor_offset())
                        {
                            window.paint_quad(fill(
                                Bounds::new(origin, size(px(2.), layout.line_height())),
                                rgb(BLUE),
                            ));
                        }
                        window.handle_input(
                            &focus,
                            ElementInputHandler::new(bounds, input.clone()),
                            cx,
                        );
                        input.update(cx, |field, _| {
                            field.last_bounds = Some(bounds);
                            field.wrapped_layout = Some(layout);
                        });
                    },
                )
                .absolute()
                .inset_0(),
            )
    }
}

impl Render for FieldInput {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let focused = self.focus_handle.is_focused(window);
        div()
            .id("field-input")
            .role(if self.multiline() {
                Role::MultilineTextInput
            } else {
                Role::TextInput
            })
            .aria_label(self.name.clone())
            .aria_placeholder(self.placeholder.clone())
            .aria_value(self.content.clone())
            .flex()
            .items_center()
            .w_full()
            .min_h(px(48.))
            .px_3()
            .rounded_lg()
            .border_1()
            .border_color(rgb(if focused { BLUE } else { 0xd4d4d8 }))
            .bg(rgb(crate::WHITE))
            .overflow_hidden()
            .key_context("FieldInput")
            .track_focus(&self.focus_handle)
            .cursor(CursorStyle::IBeam)
            .on_action(cx.listener(Self::backspace))
            .on_action(cx.listener(Self::delete))
            .on_action(cx.listener(Self::left))
            .on_action(cx.listener(Self::right))
            .on_action(cx.listener(Self::select_left))
            .on_action(cx.listener(Self::select_right))
            .on_action(cx.listener(Self::select_all))
            .on_action(cx.listener(Self::home))
            .on_action(cx.listener(Self::end))
            .on_action(cx.listener(Self::paste))
            .on_action(cx.listener(Self::cut))
            .on_action(cx.listener(Self::copy))
            .on_action(cx.listener(Self::enter))
            .on_mouse_down(MouseButton::Left, cx.listener(Self::on_mouse_down))
            .on_mouse_up(MouseButton::Left, cx.listener(Self::on_mouse_up))
            .on_mouse_up_out(MouseButton::Left, cx.listener(Self::on_mouse_up))
            .on_mouse_move(cx.listener(Self::on_mouse_move))
            .text_size(px(16.))
            .line_height(px(22.))
            .text_color(rgb(crate::INK))
            .when(self.multiline(), |s| {
                s.py_2()
                    .items_start()
                    .on_action(cx.listener(|this, _: &Up, win, cx| this.move_line(-1., win, cx)))
                    .on_action(cx.listener(|this, _: &Down, win, cx| this.move_line(1., win, cx)))
                    .child(self.note_text(cx))
            })
            .when(!self.multiline(), |s| {
                s.child(TextElement { input: cx.entity() })
            })
    }
}

impl Focusable for FieldInput {
    fn focus_handle(&self, _: &App) -> FocusHandle {
        self.focus_handle.clone()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cursor_steps_over_whole_characters() {
        let composed = "a\u{308}b";
        assert_eq!(next_char(composed, 0), 3);
        assert_eq!(previous_char(composed, 3), 0);
        let text = "Zähler 1ü";
        assert_eq!(next_char(text, 1), 3);
        assert_eq!(previous_char(text, 3), 1);
        assert_eq!(previous_char(text, 0), 0);
        assert_eq!(next_char(text, text.len()), text.len());
        assert_eq!(previous_char(text, text.len()), text.len() - 'ü'.len_utf8());
    }
}
