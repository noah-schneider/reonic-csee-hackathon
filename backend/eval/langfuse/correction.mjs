// Exercise a real operator correction against an isolated local API. Requires a model key on the server.
import assert from 'node:assert/strict'
import { setTimeout as delay } from 'node:timers/promises'

const port = Number(process.argv[2])
assert(Number.isInteger(port) && port > 0 && port <= 65535, 'Pass the port of an isolated local API')
const base = 'http://127.0.0.1:' + port + '/api/v1/visits'
async function api(path, method = 'GET', body) {
  const response = await fetch(base + path, { method, redirect: 'error', signal: AbortSignal.timeout(10000),
    headers: {'Content-Type': 'application/json'}, body: JSON.stringify(body) })
  assert(response.ok, method + ' ' + path + ' HTTP ' + response.status)
  return response.json()
}
const { id } = await api('', 'POST', { title: 'Rooftop PV consultation' })
const path = '/' + id
const segment = (timeSeconds, text) => ({ timeSeconds, speaker: 'Customer', text })
await api(path + '/transcript', 'PUT', { meetingName: 'Roof survey', segments: [
  segment(1, 'We only want photovoltaic panels on our roof. No heat pump. We want an eight kilowatt peak system.'),
  segment(8, 'Please put the inverter in the garage next to the garden door and keep the path clear.')
] })
const first = await api(path + '/runs', 'POST', { incremental: true })
const deadline = Date.now() + 300000
let correctedAt
for (;;) {
  assert(Date.now() < deadline, 'Timed out waiting for the checklist')
  const runs = await api(path + '/runs')
  const old = runs.find(r => r.id === first.id)
  assert(!runs.some(r => r.status === 'FAILED'), 'Pipeline failed. Check the local API log.')
  if (!correctedAt && old.status === 'RUNNING' && old.progressPercent >= 57) {
    await api(path + '/transcript?updateChecklist=true', 'POST', { segments: [
      segment(15, 'Correction. Instead of eight, we have decided on ten kilowatts peak for the PV system. Please quote ten kWp.')
    ] })
    correctedAt = Date.now()
    console.error('Correction accepted at progress', old.progressPercent, new Date(correctedAt).toISOString())
  }
  assert.notEqual(old.status, 'COMPLETED', 'Missed the drafting window. Use an empty model cache.')
  const replacement = runs.find(r => r.id !== first.id)
  if (replacement?.status === 'COMPLETED') {
    assert.equal(runs.length, 2)
    assert.equal(old.status, 'SUPERSEDED')
    assert(replacement.verification.valid)
    const result = await api(path + '/checklist/export')
    const size = result.items['6c27d96c-a094-4a04-a792-66b929c22029']
    console.log(JSON.stringify({ session: id, before: old.langfuseTraceId, replacement: replacement.langfuseTraceId,
      correctedAt: new Date(correctedAt).toISOString(), startedAt: replacement.startedAt,
      nextRunDelayMs: Date.parse(replacement.startedAt) - correctedAt,
      valid: replacement.verification.valid, sizeStatus: size?.status,
      citedCorrection: size?.evidence?.some(e => e.segment === 2) }, null, 2))
    // Exactly 10 kWp is in two ranges. Preserve the source and defer the ambiguous choice.
    assert.equal(size?.status, 'needs_human')
    assert.equal(size.value ?? null, null)
    assert(size.evidence.some(e => e.segment === 2))
    break
  }
  await delay(correctedAt ? 500 : 100)
}
