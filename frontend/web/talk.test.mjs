import assert from 'node:assert/strict';
import test from 'node:test';
import {setImmediate as tick} from 'node:timers/promises';
import {localDay, voiceAction, voiceSnapshot} from './talk.js';

const snapshot = () => JSON.parse(voiceSnapshot());
const start = () => voiceAction('start', JSON.stringify({type:'start',url:'ws://local/talk'}));

function audio(t, pending) {
  const track = {stop:t.mock.fn(),enabled:true};
  const stream = {getTracks:()=>[track],getAudioTracks:()=>[track]};
  t.mock.getter(globalThis,'navigator',()=>({mediaDevices:{
    getUserMedia:()=>pending || Promise.resolve(stream)
  }}));
  let ws, port;
  globalThis.AudioContext = class {
    currentTime=0;
    audioWorklet={addModule:async()=>{}};
    resume = async()=>{};
    close = async()=>{};
    createMediaStreamSource=()=>({connect(){}});
    createBuffer=()=>({getChannelData:()=>[], duration:0.04});
    createBufferSource=()=>({connect(){},start(){}});
  };
  globalThis.AudioWorkletNode = class {port=port={}};
  const original=globalThis.WebSocket;
  globalThis.WebSocket = class {
    constructor(){ws=this;}
    readyState=1;
    sent=[];
    send(data){this.sent.push(data);}
    close(){this.readyState=3;}
  };
  t.after(()=>{
    voiceAction('stop','');
    globalThis.WebSocket=original;
    delete globalThis.AudioContext;
    delete globalThis.AudioWorkletNode;
  });
  return {track,stream,ws:()=>ws,capture:samples=>port.onmessage({data:samples})};
}

test('no audio before ready, distinct speech levels, silent mute and no automatic restart', async t=>{
  const mic=audio(t);
  start();
  await tick();
  const ws=mic.ws();
  ws.onopen();
  mic.capture(new Int16Array([5000]));
  assert.equal(ws.sent.length,1);
  ws.onmessage({data:'{"type":"ready"}'});
  mic.capture(new Int16Array([5000]));
  const input=snapshot();
  assert.equal(input.level,1);
  assert.equal(input.output,0);
  ws.onmessage({data:new Int16Array([6000]).buffer});
  assert.equal(snapshot().output,1);
  voiceAction('mute','');
  assert.equal(mic.track.enabled,false);
  mic.capture(new Int16Array([5000]));
  assert.deepEqual([...ws.sent.at(-1)],[0]);
  ws.onclose();
  assert.equal(mic.track.stop.mock.callCount(),1);
  assert.equal(snapshot().state,'error');
  await tick();
  assert.equal(mic.ws().readyState,3);
  assert.deepEqual(snapshot().events,[]);
});

test('opening a checklist keeps the call active until a spoken hang-up ends it',async t=>{
  const mic=audio(t);
  start();
  await tick();
  const ws=mic.ws();
  ws.onopen();
  ws.onmessage({data:'{"type":"ready"}'});
  ws.onmessage({data:'{"type":"checklist","visit":"first"}'});
  const open=snapshot();
  assert.equal(open.state,'listening');
  assert.deepEqual(open.events,[{type:'checklist',visit:'first'}]);
  assert.equal(mic.track.stop.mock.callCount(),0);
  ws.onmessage({data:'{"type":"end"}'});
  ws.onclose();
  assert.equal(mic.track.stop.mock.callCount(),1);
  assert.equal(snapshot().state,'ended');
  assert.equal(ws.readyState,3);
});

test('ending during the permission prompt releases a late microphone grant',async t=>{
  const pending=Promise.withResolvers();
  const mic=audio(t,pending.promise);
  start();
  await tick();
  voiceAction('stop','');
  pending.resolve(mic.stream);
  await tick();
  assert.equal(mic.track.stop.mock.callCount(),1);
  assert.equal(mic.ws(),undefined);
  assert.equal(snapshot().state,'ended');
});

test('day navigation survives reopening without starting a call',t=>{
  const stored=new Map();
  globalThis.localStorage={getItem:k=>stored.get(k),setItem:(k,v)=>stored.set(k,v)};
  t.after(()=>delete globalThis.localStorage);
  voiceAction('day','{"previous":"last","active":"current"}');
  const day=JSON.parse(localDay());
  assert.equal(JSON.parse(day.saved).active,'current');
  assert.match(day.date,/^\d{4}-\d{2}-\d{2}$/);
});

test('a handoff only seeds a fresh isolated day and never replaces an active visit',t=>{
  const id='20baf185-bb48-4fa2-bb64-144dc636dc79';
  const day='f8136cce-a867-4578-b0c6-412a4e018ab8';
  const stored=new Map();
  globalThis.localStorage={getItem:k=>stored.get(k),setItem:(k,v)=>stored.set(k,v)};
  globalThis.location={search:'?previous='+id};
  t.after(()=>{delete globalThis.localStorage;delete globalThis.location});
  assert.equal(JSON.parse(localDay()).saved,'');
  location.search+='&day='+day;
  assert.equal(JSON.parse(JSON.parse(localDay()).saved).previous,id);
  voiceAction('day','{"active":"current","previous":"last"}');
  assert.deepEqual(JSON.parse(JSON.parse(localDay()).saved),{active:'current',previous:'last'});
  location.search='?day='+id;
  assert.equal(JSON.parse(localDay()).saved,'');
});
