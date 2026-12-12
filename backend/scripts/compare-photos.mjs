// Compare exported fills without provider calls. Supports runs that predate per-slot diagnostics.
import assert from 'node:assert/strict'
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { hiddenElements, validateFill } from '../../visualizer/src/lib/checklist.ts'
import { pairedChanges, placementRates, qualityOutcomes } from './photo-metrics.mjs'

const [before, after] = process.argv.slice(2)
if (!before || !after) throw new Error('Usage: node scripts/compare-photos.mjs BEFORE_DIR AFTER_DIR')
const root = resolve(import.meta.dirname, '../..')
const read = file => JSON.parse(readFileSync(file, 'utf8'))
const template = read(join(root, 'datasets/checklist/checklist.example.en.json'))
const fields = template.blocks.flatMap(b => b.segments.flatMap(s => s.items))
const ids = dir => readdirSync(dir).filter(f => /^case-\d+\.scored\.json$/.test(f)).map(f => f.split('.')[0]).sort()
const cases = ids(before)
assert.ok(cases.length, 'No exported cases')
assert.deepEqual(ids(after), cases, 'Both runs must contain exactly the same visits')

function load(dir, id) {
  const report = read(join(dir, id + '.scored.json'))
  assert.equal(report.caseId, id)
  assert.ok(!report.error && report.verification.valid, id + ' failed verification')
  const fill = read(join(dir, id + '.filled.json'))
  assert.deepEqual(validateFill(template, fill).issues, [], id + ' failed visualizer validation')
  return { fill, report, hidden: hiddenElements(template, fill) }
}

function inspect(id) {
  const folder = join(root, 'test-suite/cases', id)
  const expected = read(join(folder, 'expected.json'))
  const hidden = hiddenElements(template, expected)
  const assertions = read(join(folder, 'meta.json')).key_assertions
  const optional = new Set(assertions.optional_duplicates ?? [])
  const forbidden = new Set(assertions.must_stay_unassigned ?? [])
  const names = (answer, part) => new Set((answer?.value?.[part.id] ?? []).filter(f => !optional.has(f)))
  const runs = [load(before, id), load(after, id)]
  const distractors = runs.map(({ fill }) => [...forbidden].flatMap(file => {
    const uses = fields.filter(f => f.type === 'Image').map(f => fill.items[f.id])
      .filter(answer => Object.values(answer?.value ?? {}).flat().includes(file))
    return uses.length ? [{ file, confirmed: uses.some(answer => answer.status === 'filled') }] : []
  }))
  const photos = []
  const quality = []
  const stages = runs.map(({ report }) => report.photoSlots
    ? new Map(report.photoSlots.map(slot => [slot.partId, slot])) : null)
  for (const field of fields) {
    if (hidden.has(field)) continue
    const want = expected.items[field.id]
    const answers = runs.map(run => run.hidden.has(field) ? undefined : run.fill.items[field.id])
    if (field.type === 'Checkbox' && field.title === 'Photo quality check' && want?.status === 'filled') {
      const assess = answer => {
        if (answer?.status !== 'filled' || !Array.isArray(answer.value)) return null
        const checked = new Set(answer.value)
        return field.parts.filter(part => want.value.includes(part.id) !==
          (checked.has(part.id) || checked.has(part.text))).map(part => part.text)
      }
      const expectedOptions = Object.fromEntries(field.parts.map(part => [part.text, want.value.includes(part.id)]))
      quality.push({ itemId: field.id, expected: expectedOptions, before: assess(answers[0]), after: assess(answers[1]) })
    }
    if (field.type !== 'Image' || !want) continue
    for (const part of field.parts) {
      const expectedFiles = names(want, part)
      const actual = answers.map(answer => names(answer, part))
      for (const [i, slots] of stages.entries()) {
        if (!slots) continue
        const slot = slots.get(part.id)
        assert.deepEqual(new Set(slot?.expected), expectedFiles, id + ' reference photos changed for ' + part.title)
        assert.deepEqual(new Set(slot?.assigned), actual[i], id + ' exported photos changed for ' + part.title)
      }
      for (const file of new Set([...expectedFiles, ...actual[0], ...actual[1]])) {
        assert.ok(existsSync(join(folder, 'input/photos', file)), id + ' has an unknown photo ' + file)
        const states = actual.map((files, i) => files.has(file) ? answers[i].status : null)
        photos.push({ slot: part.title, partId: part.id, file, expected: expectedFiles.has(file) ? want.status : null,
          before: states[0], after: states[1] })
      }
    }
  }
  for (const [i, key] of ['before', 'after'].entries()) {
    const { expected, predicted, correct, statusF1 } = placementRates(photos, key)
    const report = runs[i].report
    assert.deepEqual({ expected, predicted, correct }, report.photos, id + ' inputs or reference assignments changed')
    if (report.scores.slot_status_f1 != null) {
      assert.equal(report.scores.slot_status_f1, statusF1 ?? 1)
    }
    if (report.scores.photo_quality_accuracy != null && quality.length) {
      assert.equal(report.scores.photo_quality_accuracy, quality.filter(q => q[key]?.length === 0).length / quality.length)
    }
  }
  const stagesByRun = stages.map(slots => slots && Object.fromEntries(
    ['candidates', 'proposed', 'assigned'].map(name => {
      const all = [...slots.values()]
      const found = all.flatMap(slot => slot[name].map(file => slot.expected.includes(file)))
      return [name, { matches: found.filter(Boolean).length, total: found.length }]
    })))
  return { id, photos, quality, stages: { before: stagesByRun[0], after: stagesByRun[1] },
    distractors: { total: forbidden.size, before: distractors[0], after: distractors[1] } }
}

const visits = cases.map(inspect)
const rows = visits.flatMap(visit => visit.photos)
const checks = visits.flatMap(visit => visit.quality)
function summarize(key) {
  const inspected = visits.filter(v => v.quality.length)
  const stageCounts = visits.map(v => v.stages[key])
  const stages = stageCounts.every(Boolean) ? Object.fromEntries(Object.keys(stageCounts[0]).map(name => {
    const sum = column => stageCounts.reduce((total, counts) => total + counts[name][column], 0)
    return [name, { matches: sum('matches'), total: sum('total') }]
  })) : null
  return {
    ...placementRates(rows, key),
    distractors: visits.reduce((n, v) => n + v.distractors.total, 0),
    distractorsAssigned: visits.reduce((n, v) => n + v.distractors[key].length, 0),
    distractorsConfirmed: visits.flatMap(v => v.distractors[key]).filter(file => file.confirmed).length,
    qualityOptions: qualityOutcomes(visits, key),
    qualityMatches: checks.filter(q => q[key]?.length === 0).length, qualityChecks: checks.length,
    qualityUnanswered: checks.filter(q => q[key] == null).length,
    qualityVisits: inspected.length,
    qualityVisitsMatched: inspected.filter(v => v.quality.every(q => q[key]?.length === 0)).length,
    stages,
  }
}
console.log(JSON.stringify({
  before: summarize('before'), after: summarize('after'),
  pairedChanges: pairedChanges(visits),
  recovered: rows.filter(r => r.expected && !r.before && r.after).length,
  lost: rows.filter(r => r.expected && r.before && !r.after).length,
  visits,
}, null, 2))
