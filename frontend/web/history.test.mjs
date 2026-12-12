import assert from 'node:assert/strict';
import test from 'node:test';
import {bindSteps, changeStep, usesDayOverview} from './history.js';
import {visitDraft} from './api.js';

function replace(t, key, value) {
  const descriptor = Object.getOwnPropertyDescriptor(globalThis, key);
  Object.defineProperty(globalThis, key, {configurable: true, value});
  t.after(() => {
    if (descriptor) Object.defineProperty(globalThis, key, descriptor);
    else delete globalThis[key];
  });
}

test('browsers open a visit even on touchscreens, Android app keeps the day overview', t => {
  let touch = false;
  replace(t, 'matchMedia', query => ({matches: touch && query === '(pointer: coarse)'}));
  assert.equal(usesDayOverview(), false);
  touch = true;
  assert.equal(usesDayOverview(), false);
  touch = false;
  replace(t, 'ReonicVoice', {});
  assert.equal(usesDayOverview(), true);
});

test('back and forward reveal each layer once and add no trap at the visit root', t => {
  const stack = [{app: 'day'}];
  let at = 0;
  let pop;
  replace(t, 'window', {
    addEventListener(name, fn) { assert.equal(name, 'popstate'); pop = fn; },
    removeEventListener() {},
  });
  replace(t, 'history', {
    get state() { return stack[at]; },
    get length() { return stack.length; },
    replaceState(value) { stack[at] = value; },
    pushState(value) { stack.splice(++at, stack.length, value); },
    go(delta) { at += delta; pop({state: stack[at]}); },
  });
  const returned = [];
  bindSteps(index => returned.push(index));
  assert.equal(stack.length, 1);
  changeStep('push', 1);
  changeStep('push', 2);
  assert.deepEqual(Object.keys(stack[2].reonicStep).sort(), ['position', 'session']);
  assert.equal(stack[2].app, 'day');
  history.go(-1);
  history.go(1);
  changeStep('return', 0);
  assert.deepEqual(returned, [1, 2]);
  assert.equal(at, 0);
  changeStep('push', 1);
  assert.equal(stack.length, 2);
  bindSteps(index => returned.push(index));
  assert.equal(at, 0);
  assert.deepEqual(returned, [1, 2]);
});

test('saving a draft is explicit and isolated by visit and practice day', t => {
  const stored = new Map();
  replace(t, 'location', {search: ''});
  replace(t, 'localStorage', {
    setItem(key, value) { stored.set(key, value); },
    getItem(key) { return stored.get(key); },
    removeItem(key) { stored.delete(key); },
  });
  assert.equal(visitDraft('a', 'read'), '');
  assert.equal(stored.size, 0);
  assert.equal(visitDraft('a', 'save', 'message'), 'ok');
  assert.equal(visitDraft('b', 'read'), '');
  location.search = '?day=11550a89-0274-4d27-8505-018884f76d11';
  assert.equal(visitDraft('a', 'read'), '');
  assert.equal(visitDraft('a', 'save', 'practice'), 'ok');
  assert.equal(visitDraft('a', 'remove'), 'ok');
  location.search = '';
  assert.equal(visitDraft('a', 'read'), 'message');
  localStorage.setItem = () => { throw Error('quota'); };
  assert.equal(visitDraft('a', 'save', 'changed'), 'error');
  assert.equal(visitDraft('a', 'read'), 'message');
});
