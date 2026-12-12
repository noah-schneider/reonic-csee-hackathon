// Both audits validate the exact saved checklist against the visualizer before counting.
import assert from 'node:assert/strict'
import { readFileSync, readdirSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { hiddenElements, validateFill } from '../../../visualizer/src/lib/checklist.ts'

export const root = resolve(import.meta.dirname, '../../..')
export const read = file => JSON.parse(readFileSync(file, 'utf8'))
export const template = read(join(root, 'datasets/checklist/checklist.example.en.json'))
export const fields = template.blocks.flatMap(b => b.segments.flatMap(s => s.items))

export function casesIn(dir) {
  const cases = readdirSync(dir).filter(f => /^case-\d+\.scored\.json$/.test(f)).map(f => f.split('.')[0]).sort()
  assert.ok(cases.length, 'No exported cases')
  return cases
}

export function load(dir, id) {
  const report = read(join(dir, id + '.scored.json'))
  assert.equal(report.caseId, id)
  assert.ok(!report.error && report.verification.valid, id + ' failed verification')
  const fill = read(join(dir, id + '.filled.json'))
  assert.deepEqual(validateFill(template, fill).issues, [], id + ' failed visualizer validation')
  return { fill, report, hidden: hiddenElements(template, fill) }
}
