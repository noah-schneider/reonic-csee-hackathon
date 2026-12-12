// The visualizer only receives counts, template IDs, and links. Keep visit material local.
import assert from 'node:assert/strict'
import { join } from 'node:path'
import { draft, pilot } from './visit-dataset.mjs'

import { read } from '../checks/exports.mjs'
import { auditRun, reviewVisits } from '../analysis.mjs'

export function snapshot(baseline, dir) {
  assert(baseline && dir, 'Expected full baseline and verified pilot directories')
  const load = name => read(join(dir, name + '.json'))
  const suite = draft('standard')
  const verified = load('verified')
  const pins = load('pins')
  const queue = load('queue')
  const exp = load('experiment')
  const local = auditRun(baseline)
  assert.deepEqual(local.cases.map(c => c.id).sort(), suite.map(i => i.input.fixtureRef).sort())
  assert.deepEqual(Object.keys(verified).sort(), pilot)
  assert.deepEqual(load('draft'), draft())
  assert.equal(pins.datasetId, exp.datasetId)
  const visits = JSON.parse(reviewVisits(dir))
  assert.deepEqual(visits.map(v => v.id).sort(), pilot)
  return {
    baseline: {
      scored: local.cases.length, total: suite.length, matched: local.summary.substantive.matched,
      applicable: local.summary.substantive.total, passedKeys: local.totals.passedKeys, keys: local.totals.keys,
      conflicts: local.totals.detectedConflicts, expected: local.totals.expectedConflicts,
      splits: ['development','comparison'].map(split => {
        const rows = local.cases.filter(c => suite.some(i => i.input.fixtureRef === c.id && i.metadata.split === split))
        const sum = key => rows.reduce((total,row) => total + (row.stats.substantive?.[key] ?? 0), 0)
        return { split, visits: rows.length, matched:sum('matched'), applicable:sum('total') }
      }),
    },
    pilot: {
      project: pins.origin + '/project/' + pins.projectId, dataset: pins.datasetId,
      name:exp.name, queue:queue.id, date:load('start').started.slice(0,10),
      visits: visits.map(v => {
        const result = verified[v.id]
        assert.equal(result.traceId,load(v.id+'.scored').traceId)
        assert(queue.status[v.id])
        const stages = Object.values(result.stages)
        return { ...v, trace:result.traceId, scores:result.scores, split:pins.items[v.id].split, review:queue.status[v.id],
          hits:stages.reduce((n,s)=>n+s.hits,0), calls:stages.reduce((n,s)=>n+s.calls,0) }
      })
    }
  }
}
