import assert from 'node:assert/strict';
import test from 'node:test';
import {mediaAction, mediaSnapshot} from './media.js';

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
