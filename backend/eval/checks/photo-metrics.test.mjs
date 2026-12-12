import test from 'node:test'
import assert from 'node:assert/strict'
import { pairedChanges, placementRates, qualityOutcomes } from './photo-metrics.mjs'

test('a review request earns placement credit without confirming the view', () => {
  const rates = placementRates([
    { expected: 'filled', after: 'needs_human' },
    { expected: 'needs_human', after: 'filled' },
    { expected: 'filled', after: 'filled' },
    { expected: null, after: 'filled' },
  ], 'after')
  assert.equal(rates.correct, 3)
  assert.equal(rates.confirmedRecall, 1 / 2)
  assert.equal(rates.confirmedPrecision, 1 / 3)
  assert.equal(rates.reviewMistakenlyFilled, 1)
  assert.equal(rates.statusF1, 2 / 7)
})

test('empty samples have no estimate and dropping one influential visit exposes the change', () => {
  assert.equal(placementRates([], 'after').f1, null)
  const visits = [
    { photos: [{ expected: 'filled', before: 'filled', after: 'filled' }] },
    { photos: [{ expected: 'filled', before: null, after: 'filled' }] },
  ]
  const changes = pairedChanges(visits)
  assert.equal(changes.confirmedRecall.delta, 0.5)
  assert.deepEqual(changes.confirmedRecall.leaveOneOut, [0, 1])
  assert.equal(changes.confirmedPrecision.validOmissions, 1)
})

test('repeated checks count once per visit and a conflicting approval remains visible', () => {
  const check = { expected: { light: true, clear: false }, after: [] }
  const wrong = { ...check, after: ['clear', 'light'] }
  const visits = [{ quality: [check, check] }, { quality: [wrong, check] }, { quality: [{ ...check, after: null }] }]
  assert.deepEqual(qualityOutcomes(visits, 'after'), {
    correctPass: 1, correctFail: 1, falseAlarm: 1, falsePass: 1, inconsistent: 2, unanswered: 2,
  })
})
