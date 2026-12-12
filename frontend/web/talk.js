import {practiceDay, visitKey} from './api.js';

// A live call is deliberately independent of the visit recorder and IndexedDB.
let call;
let state = 'idle';
let level = 0;
let output = 0;
let events = [];
const native = () => globalThis.ReonicVoice;

export function localDay() {
  const d = new Date();
  const date = new Date(+d - d.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
  let saved = '';
  try { saved = localStorage.getItem(visitKey('reonic-day-v1')) || ''; } catch {}
  if (!saved && practiceDay()) {
    // A handoff link seeds a fresh device only. Subsequent visits always win.
    const previous = new URLSearchParams(location.search).get('previous');
    if (/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(previous || ''))
      saved = JSON.stringify({previous:previous.toLowerCase()});
  }
  return JSON.stringify({date, saved});
}

export function voiceSnapshot() {
  if (native()) return native().snapshot();
  const result = JSON.stringify({state, level, output, events});
  events = [];
  level *= 0.6;
  output *= 0.65;
  return result;
}

function end(c, error) {
  if (c !== call || !c) return;
  call = undefined;
  clearTimeout(c.timer);
  c.stream?.getTracks().forEach(t => t.stop());
  c.ctx?.close().catch(() => {});
  if (c.ws?.readyState === 1) c.ws.send('{"type":"stop"}');
  c.ws?.close();
  level = output = 0;
  state = error ? 'error' : 'ended';
  if (error) events.push({type: 'error', text: error});
}

const worklet = `
class Capture extends AudioWorkletProcessor {
  constructor() {
    super();
    this.samples = new Int16Array(960);
    this.i = 0;
  }
  process(inputs) {
    for (const x of inputs[0]?.[0] || []) {
      this.samples[this.i++] = Math.max(-1, Math.min(1, x)) * 32767;
      if (this.i === this.samples.length) {
        this.port.postMessage(this.samples);
        this.i = 0;
      }
    }
    return true;
  }
}
registerProcessor('capture', Capture);`;

function measure(samples) {
  let sum = 0;
  for (const x of samples) sum += x*x;
  return Math.min(1, Math.sqrt(sum / samples.length) / 4000);
}

async function start(args) {
  end(call);
  events = [];
  state = 'connecting';
  const c = call = {next: 0};
  try {
    c.ctx = new AudioContext({sampleRate:24000, latencyHint:'interactive'});
    await c.ctx.resume();
    const stream = await navigator.mediaDevices.getUserMedia({audio:{
      echoCancellation:true, noiseSuppression:true, autoGainControl:true, channelCount:1
    }});
    if (call !== c) { stream.getTracks().forEach(t => t.stop()); return; }
    c.stream = stream;
    stream.getAudioTracks()[0].onended = () => end(c, 'Microphone disconnected.');
    const url = URL.createObjectURL(new Blob([worklet], {type:'text/javascript'}));
    try { await c.ctx.audioWorklet.addModule(url); } finally { URL.revokeObjectURL(url); }
    if (call !== c) return;
    const source = c.ctx.createMediaStreamSource(stream);
    const capture = new AudioWorkletNode(c.ctx,'capture',{numberOfOutputs:0});
    c.capture = capture;
    source.connect(capture);
    c.timer = setTimeout(()=>end(c,'Couldn’t connect to voice.'),20000);
    const ws = c.ws = new WebSocket(args.url);
    ws.binaryType = 'arraybuffer';
    ws.onopen = () => { if (call === c) ws.send(JSON.stringify({...args, practiceDay:practiceDay()})); };
    ws.onmessage = ({data}) => {
      if (call !== c) return;
      if (typeof data === 'string') {
        const e = JSON.parse(data);
        if (e.type === 'ready') {
          clearTimeout(c.timer);
          state = 'listening';
        } else if (e.type === 'end' || e.type === 'error') {
          end(c, e.type === 'error' ? e.text : null);
        } else if (e.type === 'directions') {
          directions(e.address);
        } else events.push(e);
        return;
      }
      const samples = new Int16Array(data);
      output = Math.max(output, measure(samples));
      const buffer = c.ctx.createBuffer(1, samples.length, 24000);
      const out = buffer.getChannelData(0);
      for (let i=0;i<out.length;i++) out[i]=samples[i]/32768;
      const player = c.ctx.createBufferSource();
      player.buffer = buffer;
      player.connect(c.ctx.destination);
      // Drop excess queued latency after a stall instead of talking over a new turn.
      if (c.next > c.ctx.currentTime + 0.7) return;
      c.next = Math.max(c.ctx.currentTime, c.next);
      player.start(c.next);
      c.next += buffer.duration;
    };
    ws.onclose = ws.onerror = () => end(c,'Disconnected. Restart to check saved answers.');
    capture.port.onmessage = ({data}) => {
      if (call !== c || state === 'connecting' || ws.readyState !== 1) return;
      if (ws.bufferedAmount > 48000) return end(c,'Connection lost. Restart to check saved answers.');
      if (state === 'muted') data.fill(0);
      else level = Math.max(level, measure(data));
      ws.send(data);
    };
  } catch (e) {
    end(c, e.name === 'NotAllowedError' ? 'Allow microphone access to talk.' : 'Check your microphone and connection.');
  }
}
function directions(address) {
  const q = encodeURIComponent(address);
  const url = /iPhone|iPad|Macintosh/.test(navigator.userAgent) ?
    'https://maps.apple.com/?daddr='+q : /Android/.test(navigator.userAgent) ?
    'geo:0,0?q='+q : 'https://www.google.com/maps/dir/?api=1&destination='+q;
  const tab = window.open('about:blank','_blank');
  if (tab) {
    tab.opener = null;
    tab.location.replace(url);
  } else if (call) {
    events.push({type:'route', address});
  } else {
    window.location.assign(url);
  }
}

export function voiceAction(cmd, payload) {
  if (cmd === 'day') {
    try { localStorage.setItem(visitKey('reonic-day-v1'),payload); } catch {}
    return;
  }
  if (native()) return native().action(cmd, payload);
  if (cmd === 'start') start(JSON.parse(payload));
  else if (cmd === 'stop') end(call);
  else if (cmd === 'directions') directions(payload);
  else if (cmd === 'mute' && call?.stream) {
    const muted = state !== 'muted';
    state = muted ? 'muted' : 'listening';
    call.stream.getAudioTracks().forEach(t => t.enabled = !muted);
    call.ws.send(JSON.stringify({type:'mute', muted}));
  }
}
globalThis.addEventListener?.('pagehide', () => end(call));
globalThis.addEventListener?.('offline', () => end(call, 'Offline. Restart to check saved answers.'));
