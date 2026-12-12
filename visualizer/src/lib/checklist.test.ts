import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { hiddenElements, tasksOf, validateChecklist, validateFill, validateProgress, type Checklist, type Issue } from './checklist.ts'

const read = (p: string) => JSON.parse(readFileSync(new URL(p, import.meta.url), 'utf8'))
const example: Checklist = read('../../../datasets/checklist/checklist.example.en.json')
const errors = (r: { issues: Issue[] }) => r.issues.filter((i) => i.level === 'error')

test('example checklist, sample fill and progress.json are valid', () => {
  assert.deepEqual(errors(validateChecklist(example)), [])
  assert.deepEqual(validateFill(example, read('../../fixtures/filled.example.json')).issues, [])
  assert.deepEqual(validateProgress(example, read('../../../progress.json')).issues, [])
})

test('flags broken templates', () => {
  const c = structuredClone(example)
  const [a, b] = c.blocks[0].segments[0].items.filter((it) => it.type === 'Radio')
  b.id = a.id
  a.conditionalAction = { action: 'show', condition: { type: 'partFilled', filled: true, itemId: c.blocks[1].segments[0].items[1].id, partId: 'nope' } }
  const msgs = errors(validateChecklist(c)).map((i) => i.message).join('\n')
  assert.match(msgs, /duplicate item id/)
  assert.match(msgs, /may only reference an earlier item of the same segment/)
  assert.equal(validateChecklist({ type: 'h360Offer', blocks: [{ name: 1 }] }).checklist, undefined)
})

test('conditions hide items and hidden items count as unfilled', () => {
  const c = structuredClone(example)
  const items = c.blocks[0].segments[0].items
  const [q, dep, dep2] = items.filter((it) => it.type === 'Radio') as Extract<Checklist['blocks'][0]['segments'][0]['items'][0], { type: 'Radio' }>[]
  dep.conditionalAction = { action: 'show', condition: { type: 'partFilled', filled: true, itemId: q.id, partId: q.parts[0].id } }
  dep2.conditionalAction = { action: 'hide', condition: { type: 'partFilled', filled: true, itemId: dep.id, partId: dep.parts[0].id } }
  const fill = { items: { [dep.id]: { value: dep.parts[0].id } } }
  // q unanswered → dep hidden → its answer does not count → dep2 stays visible
  const hidden = hiddenElements(c, fill)
  assert.ok(hidden.has(dep) && !hidden.has(dep2))
  assert.ok(!hiddenElements(c, { items: { ...fill.items, [q.id]: { value: q.parts[0].text } } }).has(dep))
  assert.deepEqual(tasksOf(dep, fill.items[dep.id]).map((t) => t.done), [true])
  assert.deepEqual(tasksOf(dep, { status: 'not_applicable' }).map((t) => t.done), [true])
})

test('pilot stays separate from verified coverage and links only known fields', () => {
  const { baseline, pilot } = read('../evaluation.json')
  const ids = read('../../../test-suite/manifest.json').cases.map((c: { id: string }) => c.id)
  assert.equal(baseline.scored, ids.length)
  assert.equal(baseline.total, ids.length)
  assert.equal(pilot.visits.length, 8)
  const progress = read('../../../progress.json')
  const traces = new Set<string>()
  const cases = new Set<string>()
  for (const visit of pilot.visits) {
    assert.ok(ids.includes(visit.id))
    assert.equal(visit.scores, 15)
    assert.match(visit.trace, /^[a-f0-9]{32}$/)
    traces.add(visit.trace)
    cases.add(visit.id)
    for (const key of [...visit.filled, ...visit.disputes, visit.sample].filter(Boolean)) assert.ok(progress.items[key])
  }
  assert.equal(traces.size, pilot.visits.length)
  assert.equal(cases.size, pilot.visits.length)
})
