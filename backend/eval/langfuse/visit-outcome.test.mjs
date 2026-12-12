import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

// Execute the same function body that Langfuse's TypeScript runtime receives.
const source = readFileSync(new URL('./visit-outcome.ts', import.meta.url), 'utf8')
const { evaluate } = await import('data:text/javascript,' + encodeURIComponent(stripTypeScriptTypes(source) + '\nexport { evaluate }'))
function scores(output) {
  return evaluate({observation:{output}}).scores.map(s => [s.name, s.dataType, s.value])
}

test('published review load includes conflicts and never charges a current draft as stale', () => {
  const completion = {needsHumanItems: 2, conflictItems: 1, missingItems: 20}
  assert.deepEqual(scores({completion, verificationValid:false, draftCalls:2}), [
    ['visit_superseded','BOOLEAN',false], ['review_fields','NUMERIC',3], ['verification_valid','NUMERIC',0]
  ])
})

test('only replaced runs with measured calls have a stale-call count, including zero', () => {
  const old = {status:'superseded'}
  const replaced = ['visit_superseded','BOOLEAN',true]
  assert.deepEqual(scores(old), [replaced])
  for (const draftCalls of [0,2]) {
    assert.deepEqual(scores(JSON.stringify({...old,draftCalls})), [replaced,['stale_draft_calls','NUMERIC',draftCalls]])
  }
})

test('failed or malformed runs cannot earn a validation pass', () => {
  assert.deepEqual(scores({error:'upstream'}), [['visit_superseded','BOOLEAN',false]])
  assert.throws(() => scores({}), /Unknown visit outcome/)
  assert.throws(() => scores({verificationValid:true, completion:{}}), /Missing visit review counts/)
})
