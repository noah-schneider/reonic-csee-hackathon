import assert from 'node:assert/strict';
import test from 'node:test';
import {mediaAction, mediaSnapshot} from './media.js';

test('Camera requests capture and Photo library opens the image picker', async t => {
  const {mediaAction, mediaSnapshot} = await import('./media.js?photo-chooser');
  const inputs = [];
  globalThis.ReonicVoice = {};
  t.after(() => delete globalThis.ReonicVoice);
  globalThis.document = {
    createElement(type) {
      assert.equal(type, 'input');
      return {click() { inputs.push(this); }};
    }
  };
  t.after(() => delete globalThis.document);
  mediaAction('camera', undefined, 'cabinet');
  assert.equal(inputs[0].accept, 'image/*');
  assert.equal(inputs[0].capture, 'environment');
  inputs[0].oncancel();
  assert.equal(JSON.parse(mediaSnapshot()).mode, 'idle');
  mediaAction('photo-library', undefined, 'cabinet');
  assert.equal(inputs[1].accept, 'image/*');
  assert.equal(inputs[1].capture, undefined);
  assert.equal(inputs[1].multiple, false);
  inputs[1].oncancel();
  mediaAction('photo-library', undefined, '');
  assert.equal(inputs[2].multiple, true);
  assert.equal(inputs[2].capture, undefined);
  inputs[2].oncancel();
  mediaAction('document', undefined, '');
  assert.match(inputs[3].accept, /[.]pdf/);
  assert.match(inputs[3].accept, /[.]mp3/);
  inputs[3].oncancel();
  assert.equal(JSON.parse(mediaSnapshot()).mode, 'idle');
});

test('06a recording links seek only within an explicitly identified clip of this visit', async t => {
  const local = {kind: 'audio', id: '1000000000000-local', visit: 'here', duration: 80, original: new Blob(['audio'])};
  const foreign = {...local, id: '1000000000001-other', visit: 'there'};
  const store = {
    index: () => ({getAll: visit => ({result: [local, foreign].filter(c => c.visit === visit)})}),
    get: key => ({result: [local, foreign].find(c => key === c.id)})
  };
  globalThis.indexedDB = {
    open() {
      const connection = {result: {transaction() {
        const tx = {objectStore: () => store};
        queueMicrotask(() => tx.oncomplete());
        return tx;
      }}};
      queueMicrotask(() => connection.onsuccess());
      return connection;
    }
  };
  const plays = [];
  globalThis.Audio = class {
    constructor(src) { this.src = src; this.currentTime = 0; }
    async play() { plays.push(this.currentTime); }
    pause() {}
  };
  t.after(() => {
    delete globalThis.Audio;
    delete globalThis.indexedDB;
  });
  async function act(action, item = '') {
    mediaAction(action, 'here', item);
    await new Promise(resolve => setImmediate(resolve));
    return JSON.parse(mediaSnapshot());
  }
  await act('load');
  assert.equal((await act('play-at', '54/' + local.id)).seconds, 54);
  await act('stop');
  assert.match((await act('play-at', '55/' + foreign.id)).message, /unavailable/);
  assert.match((await act('play-at', '81/' + local.id)).message, /outside/);
  await act('play', local.id);
  await act('stop');
  assert.deepEqual(plays, [54, 0]);
});

test('desktop camera requests video only and releases it on cancel', async t => {
  const {mediaAction, mediaSnapshot} = await import('./media.js?webcam');
  const cancel = {}, capture = {};
  const dialog = {
    querySelector: () => ({play: async () => {}}),
    querySelectorAll: () => [cancel, capture],
    setAttribute() {},
    showModal() { this.isConnected = true; },
    remove() { this.isConnected = false; }
  };
  let constraints, stopped = false;
  const mocks = {
    window: new EventTarget(),
    document: {createElement: () => dialog, body: {append() {}}},
    navigator: {mediaDevices: {async getUserMedia(options) {
      constraints = options;
      return {getTracks: () => [{stop() { stopped = true; }}]};
    }}}
  };
  for (const [name, value] of Object.entries(mocks)) {
    const original = Object.getOwnPropertyDescriptor(globalThis, name);
    Object.defineProperty(globalThis, name, {value, configurable: true});
    t.after(() => {
      if (original) Object.defineProperty(globalThis, name, original);
      else delete globalThis[name];
    });
  }
  mediaAction('camera', undefined, '');
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(constraints.audio, false);
  assert.ok(constraints.video);
  assert.equal(capture.disabled, false);
  cancel.onclick();
  assert.equal(stopped, true);
  assert.equal(dialog.isConnected, false);
  assert.equal(JSON.parse(mediaSnapshot()).mode, 'idle');
});
