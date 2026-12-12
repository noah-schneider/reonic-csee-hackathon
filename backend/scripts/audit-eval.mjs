// Reconcile one saved Docker run against its inputs and the operator's completion rules.
import assert from 'node:assert/strict'
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { hiddenElements, tasksOf, validateFill } from '../../visualizer/src/lib/checklist.ts'

const dir = process.argv[2]
if (!dir) throw new Error('Usage: node scripts/audit-eval.mjs RUN_DIR [SUITE_DIR]')
const root = resolve(import.meta.dirname, '../..')
const suite = process.argv[3] ? resolve(process.argv[3]) : join(root, 'test-suite')
const read = file => JSON.parse(readFileSync(file, 'utf8'))
const names = dir => new Set(existsSync(dir) ? readdirSync(dir) : [])
const template = read(join(root, 'datasets/checklist/checklist.example.en.json'))
const fields = template.blocks.flatMap(b => b.segments.flatMap(s => s.items))
const ids = [...names(dir)].filter(f => /^case-\d+\.scored\.json$/.test(f)).map(f => f.split('.')[0]).sort()
assert.ok(ids.length, 'No exported cases')
const summary = {}
const perField = {}
const add = (stats, key, match) => {
  for (const pool of [stats, summary]) {
    const counter = pool[key] ??= { matched: 0, total: 0 }
    counter.total++
    if (match) counter.matched++
  }
}

function verifySource(source, label, photos, documents, transcript) {
  if (source.type === 'photo') {
    assert.ok(photos.has(source.file), label + ' unknown photo')
    return
  }
  assert.equal(source.type, 'transcript')
  const text = source.file ? documents.get(source.file) : transcript[source.segment]?.text
  assert.ok(source.quote?.trim() && text?.includes(source.quote), label + ' quote not found in source')
}

function auditClaims(id, report, photos, documents, transcript) {
  if (!report.evidence) return // Earlier exports predate the claim comparison.
  const { claims, comparisons } = report.evidence
  for (const [i, claim] of claims.entries()) {
    const label = id + ' claim ' + i
    assert.equal(claim.index, i, label)
    verifySource(claim.source, label, photos, documents, transcript)
    const segment = claim.source.segment
    assert.equal(claim.timeSeconds, segment == null ? null : transcript[segment].timeSeconds, label)
    if (claim.source.type === 'photo' && claim.attribute !== 'appearance') {
      const readings = report.ocrReadings[claim.source.file] ?? []
      assert.ok(readings.some(r => r.legible && r.value === claim.value && r.field === claim.attribute),
        label + ' unsupported OCR claim')
    }
  }
  const corrected = new Set(comparisons.filter(c => c.relation === 'CORRECTION').map(c => c.first))
  for (const { first, second, relation } of comparisons) {
    const a = claims[first]
    const b = claims[second]
    assert.ok(a && b && first !== second, id + ' invalid claim comparison')
    assert.notDeepEqual(a.source, b.source, id + ' same source compared to itself')
    if (relation === 'CORRECTION') {
      assert.ok(a.source.segment != null && b.source.segment != null && a.source.segment < b.source.segment &&
        a.timeSeconds <= b.timeSeconds && b.certainty === 'REPORTED', id + ' invalid correction order')
    }
    if (relation === 'CONTRADICTION') {
      assert.ok([a, b].every(c => !corrected.has(c.index) && ['REPORTED', 'OBSERVED'].includes(c.certainty)),
        id + ' inactive claim used in a contradiction')
    }
  }
}

function audit(id) {
  const folder = join(suite, 'cases', id)
  const report = read(join(dir, id + '.scored.json'))
  assert.equal(report.caseId, id)
  assert.ok(!report.error && report.verification.valid, id + ' failed verification')
  const fill = read(join(dir, id + '.filled.json'))
  assert.deepEqual(validateFill(template, fill).issues, [], id + ' failed visualizer validation')
  const expected = read(join(folder, 'expected.json'))
  const assertions = read(join(folder, 'meta.json')).key_assertions
  const input = join(folder, 'input')
  const photos = names(join(input, 'photos'))
  const documents = new Map([...names(join(input, 'extra'))].map(file =>
    ['extra/' + file, readFileSync(join(input, 'extra', file), 'utf8')]))
  const transcript = read(join(input, 'transcript.json')).segments
  auditClaims(id, report, photos, documents, transcript)
  const stats = {}
  const hidden = hiddenElements(template, fill)
  const hiddenExpected = hiddenElements(template, expected)
  const scored = new Map(report.items.map(r => [r.itemId, r]))
  const totals = { photos: photos.size, answers: 0, quotes: 0, photoCitations: 0, imageCitationsOnly: 0, inapplicableTasks: 0,
    expectedConflicts: 0, detectedConflicts: 0, falseConflicts: 0, correctConflicts: 0, twoSourceConflicts: 0,
    flags: fill.flags?.length ?? 0, referenceFlags: expected.flags?.length ?? 0, coveredFlags: report.grade.coveredReferences.length,
    relevantFlags: report.grade.relevantPredictions.length }
  const keys = assertions.items.length + assertions.flags_any_of.length + assertions.must_stay_unassigned.length
  totals.keys = keys
  totals.passedKeys = Math.round(report.scores.key_assertion_score * keys)
  // Keep the published weighting, but expose repeated checks against the same whole item.
  const seen = new Set()
  const repeated = []
  for (const { key, item_id, status, value } of assertions.items) {
    const identity = JSON.stringify([item_id, status, value])
    if (seen.has(identity)) repeated.push(key)
    seen.add(identity)
  }
  totals.repeatedItemChecks = repeated.length
  totals.keywordGroups = assertions.flags_any_of.length
  totals.keywordHits = Math.round(report.scores.flag_recall * totals.keywordGroups)
  // Measure whole blocks separately. A single wrong trade can affect dozens of fields.
  // Keep the blocks distinct even when both registration headings are identical.
  let scopeMatches = true
  for (const block of template.blocks) {
    const items = block.segments.flatMap(s => s.items)
      .filter(field => expected.items[field.id] && !hiddenExpected.has(field))
    if (!items.length) continue
    const inactive = items.every(field => expected.items[field.id].status === 'not_applicable')
    const suppressed = field => !hidden.has(field) && fill.items[field.id]?.status === 'not_applicable'
    const correct = inactive === items.every(suppressed)
    add(stats, inactive ? 'inactiveBlocks' : 'activeBlocks', correct)
    scopeMatches &&= correct
    for (const field of items) {
      if (inactive) add(stats, 'inactiveFields', suppressed(field))
      else if (expected.items[field.id].status !== 'not_applicable') add(stats, 'retainedFields', !suppressed(field))
    }
  }
  add(stats, 'scopeVisits', scopeMatches)
  for (const slot of report.photoSlots ?? []) {
    if (slot.expectedStatus !== 'not_applicable' && (slot.expected.length || slot.assigned.length)) {
      const actual = new Set(slot.assigned)
      add(stats, 'slots', actual.size === slot.expected.length && slot.expected.every(file => actual.has(file)))
    }
  }
  for (const field of fields) {
    const answer = fill.items[field.id]
    const want = expected.items[field.id]
    const label = id + ' ' + field.title
    if (want && !hiddenExpected.has(field)) {
      const item = scored.get(field.id)
      assert.equal(item?.expectedStatus, want.status, label + ' reference status changed')
      assert.equal(item.actualStatus, hidden.has(field) ? 'missing' : answer?.status ?? 'missing', label + ' fill status changed')
      const good = item.statusMatches && item.valueMatches
      if (want.status === 'conflict') totals.expectedConflicts++
      if (item.actualStatus === 'conflict') {
        if (want.status === 'conflict') {
          totals.detectedConflicts++
          if (item.valueMatches) totals.correctConflicts++
        } else totals.falseConflicts++
        const sources = new Set(answer.evidence?.map(e => e.type))
        if (sources.has('photo') && sources.has('transcript')) totals.twoSourceConflicts++
      }
      const applicable = !['missing', 'not_applicable'].includes(want.status)
      const entry = perField[field.id] ??= { pass: [], fail: [], unexpected: [] }
      if (applicable || !good) entry[applicable ? (good ? 'pass' : 'fail') : 'unexpected'].push(id)
      add(stats, 'status', item.statusMatches)
      add(stats, want.status, good)
      if (applicable) {
        add(stats, 'substantive', good)
        add(stats, field.type, good)
      }
      if (['Checkbox', 'Radio'].includes(field.type) && want.value?.length) add(stats, 'choices', item.valueMatches)
    }
    if (hidden.has(field)) continue
    if (want) {
      for (const task of tasksOf(field, answer).filter(t => t.required)) {
        add(stats, 'tasks', task.done)
        if (answer?.status === 'not_applicable') totals.inapplicableTasks++
      }
    }
    const evidence = answer?.evidence ?? []
    if (answer?.value != null && (answer.status === 'filled' || Object.keys(answer.value).length)) {
      totals.answers++
      assert.ok(evidence.length, label + ' has no evidence')
    }
    for (const source of evidence) {
      verifySource(source, label, photos, documents, transcript)
      if (source.type === 'photo') totals.photoCitations++
      else totals.quotes++
    }
    if (field.type === 'Image') {
      const assigned = new Set(Object.values(answer?.value ?? {}).flat())
      for (const file of assigned) {
        assert.ok(evidence.some(e => e.type === 'photo' && e.file === file), label + ' missing photo citation')
      }
      totals.imageCitationsOnly += new Set(evidence
        .filter(e => e.type === 'photo' && !assigned.has(e.file)).map(e => e.file)).size
    }
  }
  for (const [pool, metric] of [['slots', 'slot_accuracy'], ['choices', 'choice_accuracy'],
    ['status', 'status_accuracy'], ['Freetext', 'freetext_accuracy']]) {
    const counter = stats[pool]
    if (counter) assert.equal(counter.matched / counter.total, report.scores[metric], id + ' inconsistent ' + metric)
  }
  return { id, traceId: report.traceId, stats, totals, repeated, failures: report.failures }
}

const cases = ids.map(audit)
const totals = Object.fromEntries(Object.keys(cases[0].totals).map(key =>
  [key, cases.reduce((sum, visit) => sum + visit.totals[key], 0)]))
console.log(JSON.stringify({ cases, summary, totals, perField }, null, 2))
