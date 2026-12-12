import assert from 'node:assert/strict'
import { join } from 'node:path'
import { read } from '../checks/exports.mjs'
import { safeFields } from './visit-dataset.mjs'

const parsed = value => typeof value === 'string' ? JSON.parse(value) : value
const one = (rows, label) => {
  assert.equal(rows.length, 1, label + ': expected exactly one, found ' + rows.length)
  return rows[0]
}

export function verifyVisit(exp, local, result, filled, roots, observations) {
  const id = local.input.fixtureRef
  const pin = exp.items[id]
  const item = one(roots.filter(r => r.experimentItemId === pin.id), id + ' experiment item')
  assert.equal(item.experimentId, exp.id)
  assert.equal(item.experimentDatasetId, exp.datasetId)
  assert.equal(item.experimentItemVersion, pin.version)
  assert.equal(item.traceId, result.traceId)
  assert.equal(result.caseId, id)
  assert(!result.error && result.verification.valid)
  assert.deepEqual(parsed(item.input), local.input)
  assert.deepEqual(parsed(item.output), { fields: safeFields(filled.items) })
  const scores = item.scores.filter(s => s.source === 'API')
  assert.equal(Object.keys(result.scores).length, 15)
  assert.equal(scores.length, 15, id + ' score count')
  for (const [name, value] of Object.entries(result.scores)) {
    const score = one(scores.filter(s => s.name === name), id + ' ' + name)
    assert.equal(score.subject.id, item.traceId)
    assert(Math.abs(score.value - value) < 1e-9, id + ' score mismatch for ' + name)
    assert(!score.comment)
  }
  const spans = observations.filter(o => o.traceId === item.traceId)
  const root = one(spans.filter(o => o.isRootObservation), id + ' root')
  assert.equal(root.id, item.id)
  assert.equal(root.name, 'site-visit-checklist')
  const grade = observations.filter(o => o.name === 'checklist-grading' && o.metadata.visitTrace === item.traceId)
  if (exp.metadata.EVAL_GRADER_MODEL !== 'off') one(grade, id + ' linked grader')
  const stages = {}
  for (const span of spans.filter(s => s.type === 'GENERATION')) {
    const stage = stages[span.name] ??= { hits: 0, calls: 0, ms: 0, cost: 0 }
    const cached = span.metadata.cached === true
    if (cached) stage.hits++
    else {
      stage.calls++
      if (span.totalCost == null || span.totalCost === 0) stage.cost = null
      else if (stage.cost != null) stage.cost += span.totalCost
    }
    stage.ms += Date.parse(span.endTime) - Date.parse(span.startTime)
  }
  return { traceId: result.traceId, scores: scores.length, stages }
}

export async function verify(client, dir, audit) {
  const load = name => read(join(dir, name + '.json'))
  const exp = load('experiment')
  const draft = load('draft')
  const ids = draft.map(row => row.input.fixtureRef).sort()
  assert.deepEqual(Object.keys(exp.items).sort(), ids)
  assert.deepEqual(audit.cases.map(c => c.id).sort(), ids, 'Incomplete local score set')
  const rows = await client.list('experiment-items', { fromStartTime: load('start').started, experimentId: exp.id,
    fields: 'core,dataset,io,scores', scoreLimit: 50 })
  assert.equal(rows.length, ids.length, 'Incomplete or duplicated experiment')
  assert.equal(new Set(rows.map(r => r.traceId)).size, ids.length)
  const spans = await client.list('v2/observations', { sessionId:exp.name, fields:'core,basic,time,io,metadata,model,usage,metrics,trace_context' })
  for (const span of spans) {
    if (!span.isRootObservation) assert(span.input == null && span.output == null, 'Unexpected child content')
    else if (span.name === 'checklist-grading') {
      assert(!span.input)
      assert.deepEqual(parsed(span.output), {completed:true})
    } else assert(rows.some(r => r.id === span.id), 'Extra root in session')
    assert(!span.statusMessage, 'Unexpected status message')
  }
  return Object.fromEntries(draft.map(local => {
    const id = local.input.fixtureRef
    return [id, verifyVisit(exp, local, load(id + '.scored'), load(id + '.filled'), rows, spans)]
  }))
}

// Pool counts rather than averaging percentages. Contrast cases only score their target question.
export function groupedChecks(items, audit) {
  const groups = {}
  for (const { input, metadata } of items) {
    const visit = audit.cases.find(v => v.id === input.fixtureRef)
    assert(visit)
    if (metadata.split === 'contrast') {
      const pair = groups[metadata.pair] ??= { target:metadata.target }
      assert.equal(pair.target, metadata.target)
      assert(!Object.hasOwn(pair, metadata.side))
      assert.equal(visit.totals.keys, 1)
      pair[metadata.side] = visit.totals.passedKeys === 1
    } else {
      const group = groups[metadata.split] ??= { visits:0, matched:0, applicable:0, passedKeys:0, keys:0 }
      group.visits++
      group.matched += visit.stats.substantive?.matched ?? 0
      group.applicable += visit.stats.substantive?.total ?? 0
      group.passedKeys += visit.totals.passedKeys
      group.keys += visit.totals.keys
    }
  }
  for (const group of Object.values(groups)) {
    if (!group.target) continue
    assert([group.A, group.B].every(value => typeof value === 'boolean'))
    group.passed = group.A && group.B
  }
  return groups
}
