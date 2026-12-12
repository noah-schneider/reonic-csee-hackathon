// Each visit is an independent unit. The same inspection can appear in both trades.
export function qualityOutcomes(visits, key) {
  const totals = { correctPass: 0, correctFail: 0, falsePass: 0, falseAlarm: 0, unanswered: 0, inconsistent: 0 }
  for (const { quality } of visits) {
    const options = new Map()
    for (const check of quality) {
      for (const [label, expected] of Object.entries(check.expected)) {
        const answer = check[key] == null ? null : (check[key].includes(label) ? !expected : expected)
        const previous = options.get(label)
        if (previous && previous.expected !== expected) throw new Error('Conflicting reference ratings for ' + label)
        if (!previous) options.set(label, { expected, answers: new Set() })
        options.get(label).answers.add(answer)
      }
    }
    for (const { expected, answers } of options.values()) {
      if (answers.size > 1) totals.inconsistent++
      if (answers.has(null)) totals.unanswered++
      if (answers.has(!expected)) {
        if (expected) totals.falseAlarm++
        else totals.falsePass++
      } else if (!answers.has(null)) {
        if (expected) totals.correctPass++
        else totals.correctFail++
      }
    }
  }
  return totals
}

export function placementRates(rows, key) {
  const expected = rows.filter(r => r.expected).length
  const predicted = rows.filter(r => r[key]).length
  const hits = rows.filter(r => r.expected && r[key])
  const statusCorrect = hits.filter(r => r.expected === r[key]).length
  const confirmed = rows.filter(r => r[key] === 'filled').length
  const expectedConfirmed = rows.filter(r => r.expected === 'filled').length
  const confirmedCorrect = hits.filter(r => r.expected === 'filled' && r[key] === 'filled').length
  const ratio = (count, total) => total ? count / total : null
  return {
    expected, predicted, correct: hits.length, statusCorrect,
    missed: expected - hits.length, extra: predicted - hits.length,
    precision: ratio(hits.length, predicted), recall: ratio(hits.length, expected),
    f1: ratio(2 * hits.length, expected + predicted), statusF1: ratio(2 * statusCorrect, expected + predicted),
    confirmed, confirmedCorrect, expectedConfirmed,
    confirmedPrecision: ratio(confirmedCorrect, confirmed), confirmedRecall: ratio(confirmedCorrect, expectedConfirmed),
    reviewOnly: rows.filter(r => r[key] === 'needs_human').length,
    reviewMistakenlyFilled: rows.filter(r => r.expected === 'needs_human' && r[key] === 'filled').length,
  }
}

// Sensitivity to a single visit, not a population confidence interval.
export function pairedChanges(visits) {
  function changes(group) {
    const rows = group.flatMap(v => v.photos)
    const before = placementRates(rows, 'before')
    const after = placementRates(rows, 'after')
    return Object.fromEntries(['confirmedPrecision', 'confirmedRecall', 'f1', 'statusF1'].map(key =>
      [key, before[key] == null || after[key] == null ? null : after[key] - before[key]]))
  }
  const difference = changes(visits)
  const omitted = visits.map(visit => changes(visits.filter(v => v !== visit)))
  return Object.fromEntries(Object.entries(difference).map(([key, delta]) => {
    const sample = omitted.map(d => d[key]).filter(n => n != null)
    return [key, { delta, leaveOneOut: sample.length ? [Math.min(...sample), Math.max(...sample)] : null,
      validOmissions: sample.length }]
  }))
}
