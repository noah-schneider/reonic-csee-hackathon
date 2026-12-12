//! Share Back between platform gestures, browser history and in-app arrows.
//! Only screen state is restorable. The current Visit is always authoritative.
use crate::{
    Landing, Pane, assistant::AssistantState, checklist::Position, checklist_navigation::Page,
    field_input::FieldInput, find::Find, gallery::Viewer, schedule::AppointmentEditor,
    source_popup::SourcePopup,
};
use gpui::{Context, Entity, ScrollHandle, Window};

#[cfg(target_family = "wasm")]
use wasm_bindgen::prelude::*;

#[cfg(target_family = "wasm")]
#[wasm_bindgen(module = "/web/history.js")]
extern "C" {
    #[wasm_bindgen(js_name = usesDayOverview)]
    pub(super) fn uses_day_overview() -> bool;
    #[wasm_bindgen(js_name = bindSteps, catch)]
    fn bind_steps(callback: &js_sys::Function) -> Result<(), JsValue>;
    #[wasm_bindgen(js_name = changeStep)]
    fn change_step(action: &str, position: usize);
}

#[cfg(not(target_family = "wasm"))]
pub(super) fn uses_day_overview() -> bool {
    cfg!(any(target_os = "ios", target_os = "android"))
}

#[cfg(not(target_family = "wasm"))]
fn change_step(_: &str, _: usize) {}

#[derive(PartialEq, Debug, Clone, Copy)]
enum Screen {
    Day,
    PickDate,
    PickTemplate(crate::templates::Page),
    Root(Pane),
    Departure,
    Section,
    Review(usize),
    EditDetail(usize),
    EditAnswer(usize),
    Conversation,
    Transcript,
    Document(usize),
    Gallery,
    LinkedPhoto(usize),
    Viewer,
    Mark,
    Comparison,
    Find,
    Source(usize),
    Edit(usize),
    Preview(usize),
    Removal(usize),
    Agenda,
    Appointment,
    FollowUp,
    ChangeQuestions,
}

#[derive(Clone)]
struct Step {
    screen: Screen,
    pane: Pane,
    photo_origin: Pane,
    photo: Option<String>,
    reference: Option<String>,
    visit_files_expanded: bool,
    document: Option<String>,
    document_anchor: Option<gpui::ScrollAnchor>,
    viewer: Option<Viewer>,
    mark: Option<crate::marks::Editor>,
    comparison: Option<crate::compare::Pair>,
    find: Option<Find>,
    popup: Option<SourcePopup>,
    day: bool,
    calendar: bool,
    agenda_search: Option<Entity<FieldInput>>,
    appointment: Option<AppointmentEditor>,
    checklist: Position,
    layout: Vec<String>,
    conversation: AssistantState,
    follow_up: bool,
    choosing: bool,
    scroll: [ScrollHandle; 4],
}

impl Step {
    fn capture(app: &Landing, split: bool) -> Self {
        Self {
            screen: app.screen(split),
            pane: app.nav.pane,
            photo_origin: app.gallery.origin,
            photo: app
                .visit
                .photos
                .get(app.gallery.selected)
                .map(|p| p.key.clone()),
            reference: app.gallery.reference.clone(),
            visit_files_expanded: app.nav.visit_files_expanded,
            document: app
                .open_document
                .and_then(|i| app.visit.documents.get(i))
                .map(|d| d.filename.clone()),
            document_anchor: app.document_anchor.clone(),
            viewer: app.gallery.enlarged.clone(),
            mark: app.gallery.editor.clone(),
            comparison: app.gallery.comparison.clone(),
            find: app.nav.find.clone(),
            popup: app.nav.source.clone(),
            day: app.day.visible,
            calendar: app.schedule.open,
            agenda_search: app.schedule.search.clone(),
            appointment: app.schedule.editor.clone(),
            checklist: app.checklist_state.position(),
            layout: app.visit.items.iter().map(|i| i.id.clone()).collect(),
            conversation: app.assistant_state.clone(),
            follow_up: app.follow_up.open,
            choosing: app.follow_up.choosing,
            scroll: app.nav.scroll.clone(),
        }
    }

    fn restore(mut self, app: &mut Landing, win: &mut Window, cx: &mut Context<Landing>) {
        let items = &app.visit.items;
        // A conditional answer can remove fields between Back and Forward.
        // Never apply old positions to a different checklist or reopen an
        // outdated decision as if it still needed confirmation.
        if self.layout.iter().ne(items.iter().map(|item| &item.id)) {
            self.popup = None;
            self.checklist.review = None;
            self.checklist.target = None;
            match &mut self.checklist.page {
                Page::Departure(page) => page.remember(items),
                Page::Section(index) => {
                    let mapped = self
                        .layout
                        .get(*index)
                        .and_then(|id| items.iter().position(|i| i.id == *id));
                    self.checklist.page = mapped.map(Page::Section).unwrap_or_default();
                }
                Page::Index => {}
            }
        }
        if self.checklist.review.as_ref().is_some_and(|r| {
            items.get(r.index).is_none_or(|i| {
                !crate::departure::outstanding(i) && !app.visit.has_details(i) && !r.show_dismissed
            })
        }) {
            self.checklist.review = None;
        }
        if let Some(review) = self.checklist.review.as_mut() {
            review.reconcile_editor(&app.visit);
        }
        if let Page::Departure(page) = &mut self.checklist.page {
            page.remember(items);
        }
        self.conversation.watching = app.assistant_state.watching;
        app.assistant_state = self.conversation;
        app.nav.pane = self.pane;
        app.gallery.origin = self.photo_origin;
        let available = |key: &str| app.visit.photos.iter().position(|p| p.key == key);
        app.gallery.reference = self.reference.filter(|key| available(key).is_some());
        app.nav.visit_files_expanded = self.visit_files_expanded;
        app.open_document = self.document.and_then(|name| {
            app.visit
                .documents
                .iter()
                .position(|doc| doc.filename == name)
        });
        app.document_anchor = self.document_anchor;
        let photo = self.photo.as_deref().and_then(available);
        app.gallery.selected = photo.unwrap_or_else(|| app.visit.lead_photo());
        app.gallery.comparison = self.comparison.filter(|p| p.available(&app.visit));
        app.gallery.removal = None;
        app.gallery.editor = self.mark.filter(|e| e.current(&app.visit));
        app.gallery.enlarged = self.viewer.filter(|_| photo.is_some());
        app.nav.find = self.find;
        app.nav.source = self.popup.filter(|p| {
            p.selected_photo
                .as_deref()
                .is_none_or(|key| available(key).is_some())
        });
        if let Some(popup) = &mut app.nav.source {
            // Moving forward must never revive a pending destructive request.
            popup.removal = None;
        }
        app.day.visible = self.day;
        app.schedule.open = self.calendar;
        app.schedule.search = self.agenda_search;
        app.schedule.editor = self.appointment;
        app.restore_template_page();
        app.checklist_state.restore_position(self.checklist);
        app.nav.scroll = self.scroll;
        app.follow_up.open = self.follow_up;
        app.follow_up.choosing = self.choosing || app.follow_up.draft.is_none();
        app.nav.swipe = Default::default();
        win.dismiss_virtual_keyboard();
        win.focus(
            if app.schedule.open
                || app.nav.source.is_some()
                || app.gallery.enlarged.is_some()
                || app.gallery.comparison.is_some()
                || app.gallery.editor.is_some()
            {
                &app.focus.modal
            } else {
                &app.focus.root
            },
            cx,
        );
        cx.notify();
    }
}

#[derive(Default)]
pub(super) struct History {
    visit: String,
    steps: Vec<Step>,
    cursor: usize,
    #[cfg(target_family = "wasm")]
    _listener: Option<Closure<dyn FnMut(usize)>>,
}

#[derive(Debug, PartialEq, Eq)]
enum Transition {
    Stay,
    Return(usize),
    Push,
}

fn transition(
    target: Screen,
    prior: impl DoubleEndedIterator<Item = (usize, Screen)>,
) -> Transition {
    let mut reversed = prior.rev();
    let Some((cursor, current)) = reversed.next() else {
        return Transition::Stay;
    };
    if target == current {
        return Transition::Stay;
    }
    if matches!(target, Screen::Root(_) | Screen::Day) {
        return if cursor == 0 {
            Transition::Stay
        } else {
            Transition::Return(0)
        };
    }
    if let Some((index, _)) = reversed.find(|(_, screen)| *screen == target) {
        return Transition::Return(index);
    }
    Transition::Push
}

impl History {
    pub(super) fn new(_window: &Window, _cx: &Context<Landing>) -> Self {
        #[cfg(target_family = "wasm")]
        {
            let entity = _cx.weak_entity();
            let mut context = _window.to_async(_cx);
            let listener = Closure::<dyn FnMut(usize)>::new(move |cursor| {
                let _ = context.update(|win, cx| {
                    entity.update(cx, |this, cx| {
                        this.restore_step(cursor, win, cx);
                    })
                });
            });
            let _ = bind_steps(listener.as_ref().unchecked_ref());
            Self {
                _listener: Some(listener),
                ..Self::default()
            }
        }
        #[cfg(not(target_family = "wasm"))]
        Self::default()
    }
}

impl Landing {
    fn screen(&self, split: bool) -> Screen {
        if self
            .schedule
            .editor
            .as_ref()
            .is_some_and(|e| e.month.is_some())
        {
            return Screen::PickDate;
        }
        if let Some(editor) = &self.schedule.editor
            && editor.picker.open
        {
            return Screen::PickTemplate(editor.picker.page);
        }
        if self.day.visible && !self.schedule.open {
            return Screen::Day;
        }
        if self.gallery.comparison.is_some() {
            return Screen::Comparison;
        }
        if self.gallery.editor.is_some() {
            return Screen::Mark;
        }
        if self.gallery.enlarged.is_some() {
            return Screen::Viewer;
        }
        if self.schedule.open {
            return if self.schedule.editor.is_some() {
                Screen::Appointment
            } else {
                Screen::Agenda
            };
        }
        if let Some(p) = &self.nav.source {
            return if p.editing {
                Screen::Edit(p.index)
            } else if p.removal.is_some() {
                Screen::Removal(p.index)
            } else if p.selected_photo.is_some() {
                Screen::Preview(p.index)
            } else {
                Screen::Source(p.index)
            };
        }
        if self.nav.find.is_some() {
            return Screen::Find;
        }
        match self.nav.pane {
            Pane::Checklist => {
                if let Some(review) = &self.checklist_state.review {
                    return if review.editor.is_some() {
                        Screen::EditDetail(review.index)
                    } else if review.editing_answer {
                        Screen::EditAnswer(review.index)
                    } else {
                        Screen::Review(review.index)
                    };
                }
                match self.checklist_state.page {
                    Page::Departure(_) if !split => Screen::Departure,
                    Page::Section(_) => Screen::Section,
                    _ => Screen::Root(Pane::Checklist),
                }
            }
            Pane::Conversation if self.assistant_state.in_detail() => Screen::Transcript,
            Pane::Conversation => Screen::Conversation,
            Pane::Photos => self
                .gallery
                .reference
                .as_ref()
                .and_then(|key| self.visit.photos.iter().position(|p| &p.key == key))
                .map_or(Screen::Gallery, Screen::LinkedPhoto),
            Pane::Visit
                if self.follow_up.open
                    && self.follow_up.choosing
                    && self.follow_up.draft.is_some() =>
            {
                Screen::ChangeQuestions
            }
            Pane::Visit if self.follow_up.open => Screen::FollowUp,
            Pane::Visit if self.open_document.is_some() => {
                Screen::Document(self.open_document.unwrap())
            }
            pane => Screen::Root(pane),
        }
    }

    pub(super) fn remember_step(&mut self, split: bool) {
        let step = Step::capture(self, split);
        let history = &mut self.history;
        if history.visit != self.visit.id {
            if history.cursor > 0 {
                change_step("return", 0);
            }
            history.cursor = 0;
            history.steps.clear();
            history.visit.clone_from(&self.visit.id);
        }
        if history.steps.is_empty() {
            history.steps.push(step);
            return;
        }
        let prior = history.steps[..=history.cursor]
            .iter()
            .enumerate()
            .map(|(i, s)| (i, s.screen));
        match transition(step.screen, prior) {
            Transition::Stay => {}
            Transition::Return(cursor) => {
                history.cursor = cursor;
                change_step("return", cursor);
            }
            Transition::Push => {
                history.cursor += 1;
                history.steps.truncate(history.cursor);
                history.steps.push(step);
                change_step("push", history.cursor);
                return;
            }
        }
        history.steps[history.cursor] = step;
    }

    fn restore_step(&mut self, cursor: usize, win: &mut Window, cx: &mut Context<Self>) -> bool {
        if self.connection.loading || self.history.visit != self.visit.id {
            return false;
        }
        let Some(step) = self.history.steps.get(cursor).cloned() else {
            return false;
        };
        self.history.cursor = cursor;
        step.restore(self, win, cx);
        true
    }

    pub(super) fn previous_step(&mut self, win: &mut Window, cx: &mut Context<Self>) -> bool {
        let Some(previous) = self.history.cursor.checked_sub(1) else {
            return false;
        };
        if !self.restore_step(previous, win, cx) {
            return false;
        }
        change_step("return", previous);
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn conversation_and_transcript_step_back_to_the_visit() {
        let visit = Screen::Root(Pane::Visit);
        let steps = [visit, Screen::Conversation, Screen::Transcript];
        let prior = || steps.into_iter().enumerate();
        assert_eq!(
            transition(Screen::Conversation, [visit].into_iter().enumerate()),
            Transition::Push
        );
        assert_eq!(
            transition(Screen::Conversation, prior()),
            Transition::Return(1)
        );
        assert_eq!(transition(visit, prior()), Transition::Return(0));
    }

    #[test]
    fn screen_layers_close_in_order_and_root_changes_never_trap_back() {
        let root = Screen::Root(Pane::Checklist);
        let trail = [
            root,
            Screen::Departure,
            Screen::Review(2),
            Screen::Source(2),
            Screen::Preview(2),
        ];
        let prior = || trail.into_iter().enumerate();
        assert_eq!(
            transition(Screen::Source(2), prior()),
            Transition::Return(3)
        );
        assert_eq!(
            transition(Screen::Review(2), prior()),
            Transition::Return(2)
        );
        assert_eq!(
            transition(Screen::Departure, prior()),
            Transition::Return(1)
        );
        assert_eq!(
            transition(Screen::Root(Pane::Visit), prior()),
            Transition::Return(0)
        );
        assert_eq!(
            transition(Screen::Root(Pane::Visit), [root].into_iter().enumerate()),
            Transition::Stay
        );
        assert_eq!(transition(Screen::Transcript, prior()), Transition::Push);
        assert_eq!(transition(Screen::Preview(2), prior()), Transition::Stay);
    }
}
