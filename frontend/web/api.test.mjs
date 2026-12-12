import assert from 'node:assert/strict';
import test from 'node:test';
import {canShareDraft, copyDraft, requestedVisit, shareDraft, visitKey, visitRequest} from './api.js';

test('07 an explicit visit link is parsed independently of practice day', t => {
  const id = 'a1bb9844-2bc0-4025-9d6f-6a2523a12222';
  globalThis.location = {search: '?day=' + id};
  t.after(() => delete globalThis.location);
  assert.equal(requestedVisit(), '');
  location.search += '&visit=' + id.toUpperCase();
  assert.equal(requestedVisit(), id);
  location.search = '?visitId=' + id;
  assert.equal(requestedVisit(), id);
  location.search = '?visit=invalid/value';
  assert.equal(requestedVisit(), 'invalid');
});

test('only offer Share when the browser supports sharing text', t => {
  const browser = {};
  t.mock.getter(globalThis, 'navigator', () => browser);
  assert.equal(canShareDraft(), false);
  browser.share = () => {};
  assert.equal(canShareDraft(), true);
  browser.canShare = () => false;
  assert.equal(canShareDraft(), false);
  browser.canShare = data => !!data.text;
  assert.equal(canShareDraft(), true);
});

test('start sharing immediately with only the edited message', async t => {
  const text = 'Hallo Pia!\nKönnten Sie uns noch Ihr Geburtsdatum mitteilen?\n\nDanke!';
  const share = t.mock.fn();
  t.mock.getter(globalThis, 'navigator', () => ({share}));
  const pending = shareDraft(text);
  // Waiting for another event can lose the user activation required by the browser.
  assert.equal(share.mock.callCount(), 1);
  assert.deepEqual(share.mock.calls[0].arguments, [{text}]);
  await pending;
});

test('dismissal is quiet, blocked sharing reports failure and Copy remains available', async t => {
  const text = 'Bis Freitag!';
  const writeText = t.mock.fn();
  let reason = 'AbortError';
  t.mock.getter(globalThis, 'navigator', () => ({
    share: async () => { throw new DOMException('', reason); },
    clipboard: {writeText},
  }));
  await shareDraft(text);
  reason = 'NotAllowedError';
  await assert.rejects(shareDraft(text), {name: reason});
  assert.equal(writeText.mock.callCount(), 0);
  await copyDraft(text);
  assert.deepEqual(writeText.mock.calls[0].arguments, [text]);
});

test('a practice day scopes list, creation, and local navigation to the link', async t => {
  const day = '11550a89-0274-4d27-8505-018884f76d11';
  const base = 'https://example.test/api/v1/visits';
  t.mock.method(globalThis, 'fetch', async () => new Response('[]'));
  globalThis.location = {search: '?day=' + day};
  t.after(() => delete globalThis.location);
  assert.equal(visitKey('current'), 'current:' + day);
  for (const method of ['GET','POST']) {
    await visitRequest(base, method, '', []);
    assert.equal(fetch.mock.calls.at(-1).arguments[0], base + '/days/' + day);
    const templates = 'https://example.test/api/v1/checklists';
    await visitRequest(templates, method, '', []);
    assert.equal(fetch.mock.calls.at(-1).arguments[0], templates + '/days/' + day);
  }
  await visitRequest(base + '/id/checklist', 'GET', '', []);
  assert.equal(fetch.mock.calls.at(-1).arguments[0], base + '/id/checklist');
  const templates = 'https://example.test/api/v1/checklists';
  await visitRequest(templates + '/' + day, 'GET', '', []);
  assert.equal(fetch.mock.calls.at(-1).arguments[0], templates + '/days/' + day + '/' + day);
  for (const action of ['draft', 'transcribe']) {
    await visitRequest(templates + '/' + action, 'POST', '', []);
    assert.equal(fetch.mock.calls.at(-1).arguments[0], templates + '/' + action);
  }
  location.search = '';
  assert.equal(visitKey('current'), 'current');
  await visitRequest(base, 'GET', '', []);
  assert.equal(fetch.mock.calls.at(-1).arguments[0], base);
});
