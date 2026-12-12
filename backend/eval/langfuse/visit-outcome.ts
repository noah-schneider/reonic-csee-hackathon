// Langfuse TypeScript code evaluator. Match only site-visit-checklist roots tagged visit.
function evaluate(ctx: EvaluationContext): EvaluationResult {
  const raw = ctx.observation.output
  const visit = typeof raw === 'string' ? JSON.parse(raw) : raw
  const superseded = visit?.status === 'superseded'
  const published = typeof visit?.verificationValid === 'boolean' && visit?.completion != null
  if (!superseded && !published && !visit?.error) throw Error('Unknown visit outcome')

  const scores: EvaluationResult['scores'] = [
    { name: 'visit_superseded', dataType: 'BOOLEAN', value: superseded,
      comment: superseded ? 'New evidence replaced this run.' : published ? 'Checklist published.' : 'Run failed.' }
  ]
  if (superseded && Number.isSafeInteger(visit.draftCalls) && visit.draftCalls >= 0) {
    scores.push({ name: 'stale_draft_calls', dataType: 'NUMERIC', value: visit.draftCalls,
      comment: 'Uncached block writes and completions in a replaced run. In-flight requests can still be billed.' })
  }
  if (published && !superseded) {
    const { needsHumanItems, conflictItems } = visit.completion
    if (![needsHumanItems, conflictItems].every(n => Number.isSafeInteger(n) && n >= 0)) {
      throw Error('Missing visit review counts')
    }
    scores.push({ name: 'review_fields', dataType: 'NUMERIC', value: needsHumanItems + conflictItems,
      comment: 'Items needing review plus conflicts. A review request can be the correct outcome.' })
    scores.push({ name: 'verification_valid', dataType: 'NUMERIC', value: Number(visit.verificationValid),
      comment: 'Checklist validation only. A valid answer can still be factually wrong.' })
  }
  return { scores }
}
