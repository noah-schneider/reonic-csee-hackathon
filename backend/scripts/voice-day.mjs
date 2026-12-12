// By default use loopback. --hosted creates a fresh isolated appointment list for this run.
import {readFile} from 'node:fs/promises';
const practiceDay = process.argv.includes('--hosted') ? crypto.randomUUID() : '';
const base = practiceDay ? 'https://reonic-api.pitpath.net/api/v1' : 'http://127.0.0.1:8187/api/v1';
const api = base + '/visits';
const schedule = practiceDay ? api + '/days/' + practiceDay : api;
if (practiceDay) console.log('https://reonic.pitpath.net/?day=' + practiceDay);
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
  const start = new Date(+now + (index * 75 - 55) * 60000);
  const title = 'Voice day ' + code;
  const visit = {title, visitDate:date(start), customerName:meta.people.find(p=>/^homeowner /i.test(p))?.slice(10)
    || ['Jörg Lindner','Piotr Nowak','Birgit Engel'][index], address:meta.appointment.address,
    details:{start:time(start),end:time(new Date(Math.min(+start + 45*60000, +new Date(start).setHours(23,59)))),scope:meta.scope}};
  const existing = list.find(v=>v.title===title);
  const res = await fetch(existing ? api + '/' + existing.id : schedule,{method:existing?'PUT':'POST',
    headers:{'Content-Type':'application/json'},body:JSON.stringify(visit)});
  if(!res.ok) throw Error(await res.text());
  const row=await res.json();
  stops.push(row);
  console.log(row.customerName,visit.visitDate,visit.details.start,visit.details.scope);
}
export {stops, date, now, api, base, practiceDay};
