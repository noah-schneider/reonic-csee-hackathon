import {visitKey} from './api.js';

// Keep a local original before submitting a new recording to the visit.
let visit, dbPromise, recorder, player;
let started = 0;
const previews = new Map();
const state = {
  mode: 'idle',
  message: '',
  clips: [],
  photos: [],
  playing: '',
  seconds: 0
};
function database() {
  if (!dbPromise)
    dbPromise = new Promise((resolve, reject) => {
      const request = indexedDB.open('reonic-visit-material', 1);
      request.onupgradeneeded = () =>
          request.result.createObjectStore('material', {keyPath: 'id'}).createIndex('visit', 'visit');
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
  return dbPromise;
}
async function request(mode, operation) {
  const db = await database();
  return new Promise((resolve, reject) => {
    const tx = db.transaction('material', mode);
    const result = operation(tx.objectStore('material'));
    tx.oncomplete = () => resolve(result.result);
    tx.onabort = tx.onerror = () => reject(tx.error);
  });
}
async function reload() {
  const assets = await request('readonly', store => store.index('visit').getAll(visit));
  state.clips = [];
  state.photos = [];
  previews.clear();
  for (const asset of assets) {
    if (asset.kind === 'audio')
      state.clips.push({
        id: asset.id,
        duration: asset.duration,
        created: new Date(Number(asset.id.split('-')[0]))
                     .toLocaleString(undefined, {dateStyle: 'medium', timeStyle: 'short'})
      });
    else if (asset.kind === 'photo') {
      previews.set(asset.id, new Uint8Array(await asset.preview.arrayBuffer()));
      state.photos.push(
          {id: asset.id, name: asset.name, field: asset.field || '', preview: asset.id});
    }
  }
}
function idle(message = '') {
  Object.assign(state, {mode: 'idle', message, playing: '', seconds: 0});
}
async function importPhoto(file, field) {
  const bitmap = await createImageBitmap(file);
  const scale = Math.min(1, 2048 / Math.max(bitmap.width, bitmap.height));
  const canvas = document.createElement('canvas');
  canvas.width = Math.max(1, Math.round(bitmap.width * scale));
  canvas.height = Math.max(1, Math.round(bitmap.height * scale));
  canvas.getContext('2d').drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  bitmap.close();
  const preview = await new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.9));
  if (!preview) throw new Error('Photo could not be decoded.');
  await request(
      'readwrite',
      store => store.add(
          {id: uniqueID(), visit, kind: 'photo', field, name: file.name, original: file, preview}));
}
function uniqueID() {
  return Date.now() + '-' +
      Array.from(crypto.getRandomValues(new Uint32Array(4)), x => x.toString(16).padStart(8, '0'))
          .join('');
}
export function supportsCameraCapture() {
  const {userAgent = '', maxTouchPoints = 0} = globalThis.navigator || {};
  return !!globalThis.ReonicVoice || /iPhone|iPad|Android/.test(userAgent) ||
      (/Macintosh/.test(userAgent) && maxTouchPoints > 1);
}
async function takeWebcamPhoto(field) {
  if (!navigator.mediaDevices?.getUserMedia)
    return idle('Camera unavailable. Choose Upload → Gallery.');
  state.mode = 'picking';
  const dialog = document.createElement('dialog');
  dialog.setAttribute('aria-label', 'Camera');
  dialog.innerHTML = `
    <video autoplay muted playsinline></video>
    <div><button type="button">Cancel</button><button type="button" disabled>Take photo</button></div>`;
  dialog.className = 'visit-camera';
  const video = dialog.querySelector('video');
  const [cancel, capture] = dialog.querySelectorAll('button');
  let stream;
  const stop = () => {
    stream?.getTracks().forEach(track => track.stop());
    video.srcObject = null;
    dialog.remove();
    window.removeEventListener('pagehide', close);
  };
  const close = () => { stop(); idle(); };
  cancel.onclick = close;
  dialog.oncancel = close;
  dialog.onkeydown = event => event.stopPropagation();
  window.addEventListener('pagehide', close);
  document.body.append(dialog);
  try {
    dialog.showModal();
    stream = await navigator.mediaDevices.getUserMedia({
      audio: false, video: {width: {ideal: 1920}, height: {ideal: 1080}}
    });
    if (!dialog.isConnected) return stop();
    video.srcObject = stream;
    await video.play();
  } catch (error) {
    if (!dialog.isConnected) return;
    stop();
    return idle(error.name === 'NotAllowedError' ?
      'Allow camera access or choose Upload → Gallery.' : 'Camera unavailable. Choose Upload → Gallery.');
  }
  capture.disabled = false;
  capture.onclick = async () => {
    state.mode = 'saving';
    try {
      const canvas = document.createElement('canvas');
      canvas.width = video.videoWidth;
      canvas.height = video.videoHeight;
      canvas.getContext('2d').drawImage(video, 0, 0);
      stop();
      const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.96));
      if (!blob) throw new Error('Empty image');
      await importPhoto(new File([blob], 'IMG_' + Date.now() + '.jpg', {type: 'image/jpeg'}), field);
      await reload();
      idle();
    } catch {
      stop();
      idle('The photo could not be saved. Take it again.');
    }
  };
}
function pickPhotos(field, camera = false) {
  state.mode = 'picking';
  const input = document.createElement('input');
  input.type = 'file';
  input.multiple = !camera && !field;
  input.accept = 'image/*';
  if (camera) input.capture = 'environment';
  input.oncancel = () => idle();
  input.onchange = async () => {
    const failed = [];
    state.mode = 'loading';
    let index = 0;
    for (const file of input.files) {
      state.message = 'Preparing ' + (++index) + '/' + input.files.length + ' · ' + file.name;
      try {
        await importPhoto(file, field);
      } catch {
        failed.push(file.name);
      }
    }
    try {
      await reload();
      const extra = failed.length > 1 ? ' + ' + (failed.length - 1) + ' more' : '';
      idle(failed.length ? 'Could not open ' + failed[0] + extra + '. Choose another image.' : '');
    } catch {
      idle('Unable to read the saved photos.');
    }
  };
  input.click();
}
async function attach(file, name, photo = '') {
  if (file.size > 50 * 1024 * 1024) return idle('Choose a file under 50 MB.');
  const preview = uniqueID();
  previews.set(preview, new Uint8Array(await file.arrayBuffer()));
  state.attachment = {preview, name, photo};
  idle();
}
function pickDocument() {
  const input = document.createElement('input');
  input.type = 'file';
  input.accept = '.txt,.md,.pdf,.json,.srt,.vtt,.wav,.mp3,.m4a,.mp4,.ogg,.webm,.flac,.aac';
  input.oncancel = () => idle();
  input.onchange = () => {
    const file = input.files[0];
    if (!file) return idle();
    state.mode = 'saving';
    if (file.type.startsWith('image/')) return idle('Choose Upload → Gallery to add photos.');
    attach(file, file.name).catch(() => idle('Unable to read this file.'));
  };
  state.mode = 'picking';
  input.click();
}
function attachRecording(clip) {
  const type = clip.original.type;
  const ext = type.includes('mp4') ? 'm4a' : type.includes('ogg') ? 'ogg' : 'webm';
  return attach(clip.original, clip.id + '.' + ext, clip.photo);
}
let recordingExplained;
async function record(photo, cachedOnly) {
  if (recordingExplained !== cachedOnly) {
    const analysis = cachedOnly
      ? 'Automatic transcription is unavailable in this workspace.'
      : 'The visit analysis will use the recording to update the transcript and checklist.';
    if (!window.confirm('Start recording with everyone’s permission? A copy stays in this browser. Stopping uploads it to this visit. ' + analysis)) return;
    recordingExplained = cachedOnly;
  }
  state.mode = 'requesting';
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder !== 'function') {
    idle('Microphone recording requires a supported browser and a secure connection.');
    return;
  }
  const stream = await navigator.mediaDevices.getUserMedia({audio: true});
  let chunks = [];
  try {
    recorder = new MediaRecorder(stream);
    recorder.ondataavailable = event => {
      if (event.data.size) chunks.push(event.data);
    };
    recorder.onstop = async () => {
      stream.getTracks().forEach(track => track.stop());
      const duration = Math.floor((performance.now() - started) / 1000);
      const original = new Blob(chunks, {type: recorder.mimeType});
      recorder = null;
      chunks = [];
      try {
        if (!original.size) throw new Error('Empty recording');
        const clip = {id: uniqueID(), kind: 'audio', visit, duration, original, photo};
        await request('readwrite', store => store.add(clip));
        await reload();
        await attachRecording(clip);
      } catch {
        idle('The recording could not be saved on this device.');
      }
    };
    recorder.start();
    started = performance.now();
    state.mode = 'recording';
  } catch (error) {
    stream.getTracks().forEach(track => track.stop());
    throw error;
  }
}
function stopPlayer() {
  if (player) {
    player.pause();
    URL.revokeObjectURL(player.src);
    player = null;
  }
  idle();
}
async function play(id, seconds = 0) {
  state.mode = 'loading';
  const clip = await request('readonly', store => store.get(id));
  if (clip?.visit !== visit || clip.kind !== 'audio') throw new Error('Recording unavailable.');
  if (!Number.isInteger(seconds) || seconds < 0 || (seconds && seconds >= clip.duration))
    throw new Error('Time outside this recording.');
  player = new Audio(URL.createObjectURL(clip.original));
  player.onended = stopPlayer;
  player.onerror = () => {
    stopPlayer();
    idle('Unable to play this recording.');
  };
  try {
    if (seconds) player.currentTime = seconds;
    await player.play();
    state.mode = 'playing';
    state.playing = id;
  } catch (error) {
    stopPlayer();
    throw error;
  }
}
export function preferredVisit() {
  try {
    return localStorage.getItem(visitKey('reonic-current-visit')) || '';
  } catch {
    return '';
  }
}
export function mediaAction(action, target, item) {
  if (action === 'stop') {
    if (state.mode === 'recording') {
      state.mode = 'saving';
      recorder.stop();
    } else if (state.mode === 'playing')
      stopPlayer();
    return;
  }
  if (state.mode !== 'idle') return;
  state.message = '';
  async function run() {
    if (action === 'load') {
      visit = target;
      state.mode = 'loading';
      previews.clear();
      state.photos = [];
      state.clips = [];
      try {
        localStorage.setItem(visitKey('reonic-current-visit'), target);
      } catch {
      }
      await reload();
      idle();
      return;
    }
    if (target !== visit) return;
    if (action === 'camera' && !supportsCameraCapture()) return takeWebcamPhoto(item);
    if (action === 'photos' || action === 'photo-library' || action === 'camera')
      pickPhotos(item, action === 'camera');
    if (action === 'document') pickDocument();
    if (action === 'consume') {
      previews.delete(state.attachment?.preview);
      state.attachment = null;
    }
    if (action === 'share-recording') {
      state.mode = 'loading';
      const clip = await request('readonly', store => store.get(item));
      if (clip?.visit !== visit || clip.kind !== 'audio') throw new Error('Recording unavailable.');
      await attachRecording(clip);
    }
    if (action === 'record' || action === 'record-offline') await record(item, action === 'record-offline');
    if (action === 'play') await play(item);
    if (action === 'play-at') {
      const split = item.indexOf('/');
      if (split <= 0) throw new Error('Missing recording time.');
      await play(item.slice(split + 1), Number(item.slice(0, split)));
    }
  }
  run().catch(
      error => idle(
          error.name === 'NotAllowedError' ? 'Allow microphone access to record this visit.' :
                                             error.message));
}
export function mediaSnapshot() {
  state.seconds = state.mode === 'recording' ? Math.floor((performance.now() - started) / 1000) :
      state.mode === 'playing'               ? Math.floor(player.currentTime) :
                                               0;
  return JSON.stringify(state);
}
export function photoBytes(id) {
  return previews.get(id) || new Uint8Array();
}
