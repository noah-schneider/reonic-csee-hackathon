// This opt-in integration test opens a billable GPT-Live session. Requires macOS say and Node 24.
import {stops, date, now, api, base, practiceDay} from './voice-day.mjs';
import {execFileSync} from 'node:child_process';
import {mkdtempSync,readFileSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import assert from 'node:assert/strict';
import {setTimeout as wait} from 'node:timers/promises';
const dir=mkdtempSync(join(tmpdir(),'voice-smoke-'));
function audio(line) {
  const path=join(dir,'speech.wav');
  execFileSync('say',['-v','Samantha','-o',path,'--file-format=WAVE','--data-format=LEI16@24000',line]);
  const b=readFileSync(path);
  return b.subarray(b.indexOf('data')+8);
}
const lines=[
  'For the last visit, the customer does want smart energy management. Please save that to the checklist.',
  'Actually, I need to correct that. They do not want smart energy management. Save no instead.',
  'Undo that last correction, please.'
].map(audio);
rmSync(dir,{recursive:true});
const url=api+'/'+stops[0].id+'/checklist';
const get=async()=>await (await fetch(url)).json();
const initial=await get();
const key=initial.checklist.blocks.flatMap(b=>b.segments.flatMap(s=>s.items)).find(i=>i.title?.includes('smart energy management')).id;
if (!practiceDay && initial.items[key]?.note?.startsWith('Voice answer · ')) {
  const reset = await fetch(api+'/'+stops[0].id+'/items/'+key,{method:'DELETE'});
  assert(reset.ok);
}
assert(!(await get()).items[key]?.value,'Use a fresh voice day, or restore the previously edited smart energy answer.');
const ws=new WebSocket(base.replace(/^http/, 'ws') + '/talk');
let ready=false,finished=false,count=0,bytes=0;
ws.binaryType='arraybuffer';
ws.onopen=()=>ws.send(JSON.stringify({type:'start',practiceDay,visit:stops[0].id,next:stops[1].id,date:date(now)}));
ws.onmessage=({data})=>{
  if(typeof data!=='string'){ bytes+=data.byteLength; return; }
  const msg=JSON.parse(data);
  if(['user','assistant'].includes(msg.type))process.stdout.write(msg.text);
  else console.log('\n',msg);
  if(msg.type==='ready')ready=true;
  if(msg.type==='change')count++;
};
ws.onclose=()=>{finished=true};
let timer;
try{
  for(let i=0;i<180&&!ready&&!finished;i++)await wait(100);
  assert(ready,'Live did not start');
  let sample=Buffer.alloc(0);
  timer=setInterval(()=>{
    if(ws.readyState!==1)return;
    const frame=Buffer.alloc(1920);
    sample.copy(frame,0,0,1920);
    sample=sample.subarray(1920);
    ws.send(frame);
  },40);
  await wait(8500);
  for(const [i,line] of lines.entries()) {
    sample=line;
    for(let n=0;n<230&&count<=i&&!finished;n++)await wait(100);
    const actual=(await get()).items[key];
    console.log('\nChecked persisted answer', actual?.value);
    assert.equal(actual?.value,i===1?'No':'Yes');
    assert.match(actual.note,/^Voice answer/);
    await wait(3800);
  }
  assert(bytes>24000);
  console.log('Verified speech, save, correction and undo');
}finally{
  clearInterval(timer);
  if(ws.readyState===1)ws.send(JSON.stringify({type:'stop'}));
  ws.close();
}
