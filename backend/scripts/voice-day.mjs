// By default use loopback. --hosted creates a fresh isolated appointment list for this run.
import {readFile, readdir} from 'node:fs/promises';
const practiceDay = process.argv.includes('--hosted') ? crypto.randomUUID() : '';
const between = process.argv.includes('--between');
if (between && !practiceDay) throw Error('Use --hosted --between to start a new isolated handoff.');
const base = practiceDay ? 'https://reonic-api.pitpath.net/api/v1' : 'http://127.0.0.1:8187/api/v1';
const api = base + '/visits';
const schedule = practiceDay ? api + '/days/' + practiceDay : api;
const link = 'https://reonic.pitpath.net/?day=' + practiceDay;
if (practiceDay && !between) console.log(link);
const now = new Date();
const date = d => [d.getFullYear(), d.getMonth()+1, d.getDate()].map(n=>String(n).padStart(2,'0')).join('-');
const time = d => d.toTimeString().slice(0,5);
const response = await fetch(schedule);
if (!response.ok) throw Error('Could not open the isolated schedule: ' + response.status);
const list = await response.json();
if (!Array.isArray(list) || (practiceDay && list.length)) throw Error('Expected a new isolated schedule');
const stops = [];
for (const [index, code] of ['02','08','16'].entries()) {
  const meta = JSON.parse(await readFile(new URL('../../test-suite/cases/case-'+code+'/meta.json', import.meta.url)));
  const offset = between ? [-65, 40, 125][index] : index * 75 - 55;
  const start = new Date(+now + offset * 60000);
  const title = 'Voice day ' + code;
  const visit = {title, visitDate:date(start), customerName:meta.people.find(p=>/^homeowner /i.test(p))?.slice(10)
    || ['Jörg Lindner','Piotr Nowak','Birgit Engel'][index], address:meta.appointment.address,
    details:{start:time(start),end:time(new Date(Math.min(+start + 45*60000, +new Date(start).setHours(23,59,59,999)))),scope:meta.scope}};
  const existing = list.find(v=>v.title===title);
  const res = await fetch(existing ? api + '/' + existing.id : schedule,{method:existing?'PUT':'POST',
    headers:{'Content-Type':'application/json'},body:JSON.stringify(visit)});
  if(!res.ok) throw Error(await res.text());
  const row=await res.json();
  stops.push(row);
  console.log(row.customerName,visit.visitDate,visit.details.start,visit.details.scope);
}
// Only populate a newly-created rehearsal. The reference answers are a fixed
// starting state for UI/voice exercises, never evidence or a pipeline result.
if (between) {
  const previous = stops[0].id;
  const root = new URL('../../test-suite/cases/case-02/', import.meta.url);
  const read = async file => JSON.parse(await readFile(new URL(file, root)));
  const request = async (path, method='GET', value) => {
    const form = value instanceof FormData;
    const r = await fetch(api + '/' + previous + path, {method, redirect:'error',
      headers:value && !form ? {'Content-Type':'application/json'} : {},
      body:form ? value : JSON.stringify(value), signal:AbortSignal.timeout(60000)});
    if (!r.ok) throw Error(method+' '+path+' returned '+r.status+' '+(await r.text()).slice(0,240));
    return r.json();
  };
  await request('/transcript', 'PUT', await read('input/transcript.json'));
  for (const file of await readdir(new URL('input/photos/', root))) {
    if (!/\.jpe?g$/i.test(file)) continue;
    const form = new FormData();
    form.append('file', new Blob([await readFile(new URL('input/photos/'+file,root))], {type:'image/jpeg'}),file);
    await request('/photos','POST',form);
  }
  const {checklist} = await request('/checklist');
  const answers = (await read('expected.json')).items;
  const open = new Set(['When should the project be carried out?', 'Competing offer received?',
    'Can scaffolding be put up?', 'More information about the building']);
  for (const block of checklist.blocks) for (const segment of block.segments) for (const item of segment.items) {
    const answer = answers[item.id];
    if (item.type === 'Signature' || open.has(item.title)) continue;
    const excluded = segment.name === 'PV system' && answer?.status === 'not_applicable';
    if (!excluded && answer?.status !== 'filled') continue;
    const {value, status, evidence} = answer;
    await request('/items/'+item.id, 'PATCH', {value, status, evidence});
  }
  const count = await request('/voice-count');
  console.log(count, 'voice questions remaining');
  console.log(link+'&previous='+previous);
  console.log('VISIT_PRACTICE_DAY='+practiceDay+' VISIT_PREVIOUS='+previous+' ./build-ios-simulator.sh');
}
export {stops, date, now, api, base, practiceDay};
