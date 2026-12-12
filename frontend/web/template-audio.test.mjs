import test from 'node:test';
import assert from 'node:assert/strict';
import {requestAudio, stopRequestAudio} from './template-audio.js';

function setup(t, open) {
  const page = new EventTarget();
  const doc = new EventTarget();
  const track = {stop: t.mock.fn()};
  const stream = {getTracks: () => [track]};
  let recorder, picker;
  class Recorder {
    static isTypeSupported(type) { return type.startsWith('audio/webm'); }
    constructor(input, options) {
      assert.equal(input, stream);
      this.mimeType = options.mimeType;
      recorder = this;
    }
    start() { this.state = 'recording'; }
    stop() {
      this.state = 'inactive';
      this.ondataavailable({data: new Blob(['last'])});
      this.onstop();
    }
  }
  doc.body = {append: item => {picker = item;}};
  doc.createElement = () => ({click: t.mock.fn(), remove: t.mock.fn()});
  t.mock.getter(globalThis, 'navigator', () => ({mediaDevices:{getUserMedia: open || (() => Promise.resolve(stream))}}));
  Object.assign(globalThis, {document: doc, window: page, MediaRecorder: Recorder});
  t.after(() => {
    stopRequestAudio(false);
    for (const name of ['document', 'window', 'MediaRecorder']) delete globalThis[name];
  });
  return {stream, track, doc, recorder:() => recorder, picker:() => picker};
}

test('dictation returns ordered audio only after an explicit stop', async t => {
  const env = setup(t);
  const bytes = requestAudio(true);
  await Promise.resolve();
  env.recorder().ondataavailable({data:new Blob(['first-'])});
  assert.equal(env.track.stop.mock.callCount(), 0);
  stopRequestAudio(true);
  assert.equal(new TextDecoder().decode(await bytes), 'first-last');
  assert.equal(env.recorder().state, 'inactive');
  assert.ok(env.track.stop.mock.callCount() > 0);
});

test('leaving the draft discards all chunks and releases the mic', async t => {
  const env = setup(t);
  const bytes = requestAudio(true);
  await Promise.resolve();
  env.doc.hidden = true;
  env.doc.dispatchEvent(new Event('visibilitychange'));
  assert.equal((await bytes).length, 0);
  assert.equal(env.recorder().state, 'inactive');
  assert.equal(env.track.stop.mock.callCount(), 1);
});

test('leaving before microphone permission resolves cannot start a background recording', async t => {
  const opening = Promise.withResolvers();
  const env = setup(t, () => opening.promise);
  const bytes = requestAudio(true);
  stopRequestAudio(false);
  opening.resolve(env.stream);
  assert.equal((await bytes).length, 0);
  assert.equal(env.recorder(), undefined);
  assert.equal(env.track.stop.mock.callCount(), 1);
});

test('audio chooser supports cancellation and rejects oversized recordings before reading', async t => {
  const env = setup(t);
  const first = requestAudio(false);
  env.picker().oncancel();
  assert.equal((await first).length, 0);
  const second = requestAudio(false);
  env.picker().files = [{size:15 * 1024 * 1024 + 1}];
  env.picker().onchange();
  await assert.rejects(second, /15 MiB/);
  const third = requestAudio(false);
  env.picker().files = [new Blob(['selected'])];
  env.picker().onchange();
  assert.equal(new TextDecoder().decode(await third), 'selected');
  assert.equal(env.recorder(), undefined);
});

test('microphone failure leaves a usable text or audio file path', async t => {
  setup(t, async () => { throw Error('private device information'); });
  await assert.rejects(requestAudio(true), /Use an audio file/);
});
