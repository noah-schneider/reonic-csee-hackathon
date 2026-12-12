import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFileSync, readdirSync } from 'node:fs'
import { join } from 'node:path'

import { root, read } from '../checks/exports.mjs'
export const hash = data => createHash('sha256').update(data).digest('hex')
export const pilot = ['09','17','27','30','35','37','48','54'].map(n => 'case-' + n)
const development = new Set('02 05 07 08 09 16 20 25 29 30 37 38 41 43 44 46 47 50 53 54'.split(' '))
const templatePath = join(root, 'datasets/checklist/checklist.example.en.json')
const fields = new Map(read(templatePath).blocks.flatMap(b => b.segments.flatMap(s => s.items.map(i => [i.id, i]))))
const statuses = new Set(['filled', 'missing', 'needs_human', 'not_applicable', 'conflict'])

export function digestTree(dir) {
  const files = []
  function collect(path) {
    for (const entry of readdirSync(join(dir, path), { withFileTypes: true })) {
      const file = join(path, entry.name)
      assert(!entry.isSymbolicLink(), 'Fixture links are not allowed')
      if (entry.isDirectory()) collect(file)
      else if (entry.isFile()) files.push(file)
    }
  }
  collect('')
  assert(files.length)
  return hash(JSON.stringify(files.sort().map(f => [f, hash(readFileSync(join(dir, f)))])))
}

// Only choices from the pinned template may cross the export boundary.
export function safeFields(items) {
  return Object.fromEntries(Object.entries(items).map(([id, answer]) => {
    const field = fields.get(id)
    assert(field && statuses.has(answer.status), 'Unknown field or status')
    const result = { status: answer.status, evidenceCount: answer.evidence?.length ?? 0 }
    if (['Checkbox','Radio'].includes(field.type)) {
      result.optionIds = [answer.value ?? []].flat().map(value => {
        const part = field.parts.find(p => p.id === value || p.text === value)
        assert(part, 'Unknown choice')
        return part.id
      })
    }
    return [id, result]
  }))
}

export function draft(selection = 'pilot', suite = join(root, 'test-suite')) {
  const contrast = selection === 'contrast'
  assert(['pilot','standard','contrast'].includes(selection))
  const manifest = read(join(suite, 'manifest.json')).cases
  const ids = manifest.map(c => c.id)
  assert.equal(new Set(ids).size, contrast ? 16 : 55)
  assert.equal(ids.length, new Set(ids).size)
  const datasetName = 'site-visits/' + (contrast ? 'contrast' : 'standard')
  const template = hash(readFileSync(templatePath))
  const items = manifest.filter(c => selection !== 'pilot' || pilot.includes(c.id)).map(c => {
    assert(/^case-\d{2,3}$/.test(c.id))
    const dir = join(suite, 'cases', c.id)
    const input = { fixtureRef: c.id, sha256: digestTree(join(dir, 'input')) }
    const expected = read(join(dir, 'expected.json'))
    const expectedOutput = { fields: safeFields(expected.items) }
    const metadata = { caseId: c.id, split: contrast ? 'contrast' : development.has(c.id.slice(5)) ? 'development' : 'comparison',
      template, reference: hash(JSON.stringify([expected, read(join(dir, 'meta.json'))])) }
    if (contrast) {
      assert(Number.isInteger(c.pair) && Object.keys(expected.items).length === 1)
      Object.assign(metadata, { pair: c.pair, side: ids.indexOf(c.id) % 2 ? 'B' : 'A', target: Object.keys(expected.items)[0] })
    }
    return { datasetName, id: 'sv-' + hash(datasetName + '/' + c.id).slice(0, 30), input, expectedOutput, metadata }
  })
  assert.equal(items.length, selection === 'pilot' ? 8 : ids.length)
  return items
}
