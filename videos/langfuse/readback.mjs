// Rebuild the recording's evidence from Langfuse. No raw visit input, notes or generation payloads.
import assert from 'node:assert/strict'
import { api } from '../../backend/eval/langfuse/langfuse-api.mjs'

const client = api()
const evaluator = 'cmxkjgk1x0dnvad0eiwe6kphq'
const first = '2026-12-11T00:00:00.000Z'
const last = '2026-12-12T15:00:40.000Z'
// Client acknowledgement and persisted run start come from correction.mjs.
// The corresponding root span opens a few milliseconds later, after loading the template.
const pairs = [
  {version:'before', sessionId:'c1cea200-8029-4f39-83f8-f44e60a76f2b',
    correctedAt:'2026-12-12T14:56:37.582Z', startedAt:'2026-12-12T14:57:08.400562Z',
    live:11, drafts:2, cost:'0.158236'},
  {version:'after', sessionId:'e8f2fbf5-d248-4500-bc3b-83fcb1d758d8',
    correctedAt:'2026-12-12T14:59:43.428Z', startedAt:'2026-12-12T14:59:45.557076Z',
    live:9, drafts:0, cost:'0.099750'}
]
const rootName = 'site-visit-checklist'
const observations = options => client.list('v2/observations', {fromStartTime:first, toStartTime:last, ...options})
const roots = await observations({name:rootName, isRootObservation:true, fields:'core,basic,trace_context,io',
  filter: JSON.stringify([{column:'tags',type:'arrayOptions',operator:'any of',value:['visit']}])})
const scores = (await client.list('v3/scores', {source:'EVAL', fields:'subject,details',
  fromTimestamp:first, toTimestamp:'2026-12-12T15:10:00.000Z'})).filter(s => s.metadata?.evaluator_id === evaluator)
const outcomes = new Map()
for (const root of roots) {
  const values = scores.filter(s => s.subject.kind === 'observation' && s.subject.traceId === root.traceId && s.subject.id === root.id)
  const output = typeof root.output === 'string' ? JSON.parse(root.output) : root.output
  const expected = {visit_superseded: output.status === 'superseded'}
  if (expected.visit_superseded && output.draftCalls != null) expected.stale_draft_calls = output.draftCalls
  if (output.completion) {
    expected.review_fields = output.completion.conflictItems + output.completion.needsHumanItems
    expected.verification_valid = Number(output.verificationValid)
  }
  assert.equal(values.length, Object.keys(expected).length, 'Missing or duplicate evaluation on ' + root.traceId)
  assert.deepEqual(Object.fromEntries(values.map(s => [s.name, s.value])), expected)
  outcomes.set(root.traceId, expected)
}
const runtime = r => Date.parse(r.endTime) - Date.parse(r.startTime)
const production = roots.filter(r => r.environment === 'production').sort((a,b) => a.startTime.localeCompare(b.startTime))
assert.equal(production.length,7)
assert.equal(outcomes.size,11)
assert.equal(scores.length,24)
assert.equal(production.filter(root => outcomes.get(root.traceId).visit_superseded).length,3)
console.log('Langfuse   /   site-visit-checklist   /   production')
console.log('Started UTC      Outcome                    Duration')
for(const root of production) {
  const changed = outcomes.get(root.traceId).visit_superseded
  console.log(root.startTime.slice(11,19) + '         ' + (changed ? 'superseded' : 'published ').padEnd(28) +
      (runtime(root)/1000).toFixed(1).padStart(4) + ' s')
}
for(const expected of pairs) {
  const {version,sessionId,correctedAt,startedAt} = expected
  const rows = await observations({sessionId, fields:'core,basic,trace_context,metadata,usage,model'})
  const runs = roots.filter(r => r.sessionId === sessionId).sort((a,b)=>a.startTime.localeCompare(b.startTime))
  assert.equal(runs.length,2)
  const [old, latest] = runs
  assert(outcomes.get(old.traceId).visit_superseded && !outcomes.get(latest.traceId).visit_superseded)
  assert.equal(outcomes.get(latest.traceId).verification_valid, 1)
  assert.equal(outcomes.get(latest.traceId).review_fields, 1)
  const setupMs = Date.parse(latest.startTime) - Date.parse(startedAt)
  assert(setupMs >= 0 && setupMs < 100, 'Trace start inconsistent with saved run')
  const calls = rows.filter(r=>r.type==='GENERATION').sort((a,b)=>a.startTime.localeCompare(b.startTime))
  assert(calls.length && calls.every(c => c.metadata.cached === false && c.usageDetails.total > 0 && c.totalCost > 0))
  assert(rows.every(r=>!r.parentObservationId || rows.some(p=>p.traceId===r.traceId && p.id===r.parentObservationId)))
  const stale = calls.filter(c=>c.traceId===old.traceId)
  const drafts = stale.filter(c=>/^stage4-(synthesize-block-|complete-items)/.test(c.name))
  assert.equal(drafts.length, expected.drafts)
  assert.equal(calls.length, expected.live)
  assert(drafts.every(c=>Date.parse(c.startTime)>Date.parse(correctedAt)))
  if(version==='after') assert.equal(outcomes.get(old.traceId).stale_draft_calls,drafts.length)
  const cost = calls.reduce((sum,c)=>sum+c.totalCost,0)
  assert.equal(cost.toFixed(6),expected.cost)
  console.log('\nLangfuse   /   ' + version + '   /   ' + old.traceId)
  console.log('Started UTC    Generation                     Cost')
  for(const c of stale) console.log(c.startTime.slice(11,23)+'   '+c.name.padEnd(30)+' $'+c.totalCost.toFixed(5))
  console.log('Correction     '+correctedAt.slice(11,23)+' UTC')
  console.log('Both runs      '+calls.length+' live calls    $'+cost.toFixed(6))
  console.log('Published      '+latest.traceId)
  console.log('Scores         '+JSON.stringify(outcomes.get(latest.traceId)))
  console.log('Replaced       '+JSON.stringify(outcomes.get(old.traceId)))
  console.log('Next run       '+(Date.parse(startedAt)-Date.parse(correctedAt))+' ms after correction (application timestamps)')
}
console.log('\nVerified '+scores.length+' scores on '+outcomes.size+' visit roots')
