// Store only opaque positions here. Scroll handles, form values and visit
// identifiers live in the app for the lifetime of this document.
let listener;
let pending = null;
const session = Math.random().toString(36).slice(2);
const current = () => history.state?.reonicStep;
const entry = position => ({ ...history.state, reonicStep: { session, position } });

// Choose once at launch so resizing a desktop window never changes the current visit.
export function usesDayOverview() {
  return !!globalThis.ReonicVoice || !!globalThis.matchMedia?.('(pointer: coarse)').matches;
}

export function bindSteps(onStep) {
  if (listener) window.removeEventListener('popstate', listener);
  listener = event => {
    const target = event.state?.reonicStep;
    if (pending !== null && target?.position === pending) {
      pending = null;
      history.replaceState(entry(target.position), '');
      return;
    }
    pending = null;
    if (target?.session === session && Number.isInteger(target.position)) {
      onStep(target.position);
    }
  };
  window.addEventListener('popstate', listener);
  // A reload starts with a new in-memory stack. Collapse only this app's
  // previous layers, never add a dummy entry that would trap Back at the root.
  const prior = current();
  if (Number.isSafeInteger(prior?.position) && prior.position > 0 && prior.position < history.length) {
    pending = 0;
    history.go(-prior.position);
  } else {
    history.replaceState(entry(0), '');
  }
}

export function changeStep(action, position) {
  try {
    if (action === 'push') {
      history.pushState(entry(position), '');
    } else if (action === 'return' && current()?.position > position) {
      pending = position;
      history.go(position - current().position);
    } else {
      history.replaceState(entry(position), '');
    }
  } catch {
    // Embedded webviews may restrict pushState. In-app navigation still works.
    pending = null;
  }
}
