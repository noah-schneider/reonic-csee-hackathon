// Populate the operator API through the same endpoints used by a field client.
// Node 24. Repeat invocations check completed runs and resume incomplete uploads.
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {existsSync, readFileSync, readdirSync} from 'node:fs'
import {join, resolve} from 'node:path'
import {setTimeout as delay} from 'node:timers/promises'
import {hiddenElements, tasksOf, validateFill} from '../../visualizer/src/lib/checklist.ts'

const base = (process.env.VISIT_API_URL || 'http://127.0.0.1:8080/api/v1').replace(/\/$/, '')
const cases = process.argv.slice(2)
const appointmentsOnly = cases[0] === '--appointments-only'
if (appointmentsOnly) cases.shift()
if (appointmentsOnly && !cases.length) {
  const manifest = JSON.parse(readFileSync(resolve(import.meta.dirname, '../../test-suite/manifest.json'), 'utf8'))
  cases.push(...manifest.cases.map(c => c.id))
}
if (!cases.length) {
  cases.push('case-02', 'case-08', 'case-16', 'case-25')
  if (existsSync(resolve(import.meta.dirname, '../../test-suite/cases/case-38/meta.json'))) cases.push('case-38')
  else console.log('case-38 is unavailable in this checkout. Importing the four available visits.')
}
assert(cases.every(c => /^case-\d\d$/.test(c)) && new Set(cases).size === cases.length, 'Use distinct case-NN identifiers')
const digest = bytes => createHash('sha256').update(bytes).digest('hex')
const read = file => JSON.parse(readFileSync(file, 'utf8'))
async function api(path, method = 'GET', data) {
  const json = data && !(data instanceof FormData)
  const response = await fetch(base + '/visits' + path, {
    method, signal: AbortSignal.timeout(60000), redirect: 'error',
    headers: json ? {'Content-Type': 'application/json'} : {},
    body: json ? JSON.stringify(data) : data
  })
  if (!response.ok) throw Error(method + ' ' + path + ' HTTP ' + response.status + ' ' + (await response.text()).slice(0, 250))
  return path.endsWith('/content') ? new Uint8Array(await response.arrayBuffer()) : response.json()
}

async function ingest(id, imported) {
  const dir = resolve(import.meta.dirname, '../../test-suite/cases', id)
  const input = join(dir, 'input')
  const transcript = read(join(input, 'transcript.json'))
  const files = readdirSync(join(input, 'photos')).filter(f => /\.(jpg|jpeg|png)$/i.test(f)).sort()
  const extras = existsSync(join(input, 'extra')) ? readdirSync(join(input, 'extra')).filter(f => f.endsWith('.txt')) : []
  // Only scheduling and speaker labels are used for presentation. The pipeline
  // receives the unmodified transcript, photos and extra documents from input/.
  const {visit_date: visitDate, appointment, speakers, scope} = read(join(dir, 'meta.json'))
  if (appointmentsOnly && !appointment) return
  const customerName = speakers.find(s => /\b(homeowner|owner|landlord)\b/i.test(s.person))?.person
    .replace(/^(homeowner|owner|landlord) /i, '').split(',')[0]
  const title = transcript.meetingName
  const matching = (imported ?? await api('')).filter(v => v.visitDate === visitDate && v.title === title)
  assert(matching.length <= 1, id + ' has multiple visits with the same date and title')
  if (appointmentsOnly && !matching.length) return
  const visit = matching[0] ?? await api('', 'POST', {
    title, visitDate, customerName, address: appointment?.address,
    details: {scope, start: appointment?.start, end: appointment?.end,
      speakers: Object.fromEntries(speakers.map(s => [s.speaker, s.person]))}
  })
  const path = '/' + visit.id
  const sources = await api(path + '/sources')
  const existing = sources.find(s => s.transcript)
  if (existing) assert.deepEqual(existing.transcript, transcript, id + ' transcript changed')
  if (appointmentsOnly) {
    assert(existing, id + ' has no matching transcript')
    const current = await api(path)
    assert(current.title === title && current.visitDate === visitDate, id + ' visit changed')
    const address = current.address?.trim() ? current.address : appointment.address
    const start = current.details?.start || appointment.start
    const end = current.details?.end || appointment.end
    assert(start < end, id + ' existing time conflicts with appointment')
    if (address === current.address && start === current.details?.start && end === current.details?.end) {
      console.log(id, 'appointment already complete')
      return
    }
    const updated = await api(path, 'PUT', {
      title, visitDate, customerName: current.customerName, notes: current.notes,
      address, details: {...current.details, start, end}
    })
    assert.equal(updated.address, address)
    assert.deepEqual(updated.details, {...current.details, start, end})
    assert.equal(updated.latestRunId, current.latestRunId)
    console.log(id, 'appointment completed')
    return
  }
  if (!existing) await api(path + '/transcript', 'PUT', transcript)
  for (const filename of extras) {
    const text = readFileSync(join(input, 'extra', filename), 'utf8')
    const doc = sources.find(s => s.filename === 'extra/' + filename)
    if (doc) assert.equal(doc.text, text)
    else await api(path + '/documents', 'POST', {filename, text})
  }
  const photos = await api(path + '/photos')
  for (const filename of files) {
    const bytes = readFileSync(join(input, 'photos', filename))
    let photo = photos.find(p => p.filename === filename)
    if (!photo) {
      const body = new FormData()
      body.append('file', new Blob([bytes], {type: filename.endsWith('.png') ? 'image/png' : 'image/jpeg'}), filename)
      photo = await api(path + '/photos', 'POST', body)
    }
    assert.equal(photo.sha256, digest(bytes))
    assert.equal(digest(await api(path + '/photos/' + photo.id + '/content')), photo.sha256)
  }
  const uploaded = await api(path + '/sources')
  assert.deepEqual(uploaded.find(s => s.transcript)?.transcript, transcript)
  for (const filename of extras) {
    assert.equal(uploaded.find(s => s.filename === 'extra/' + filename)?.text, readFileSync(join(input, 'extra', filename), 'utf8'))
  }
  const runs = await api(path + '/runs')
  let run = runs.find(r => ['QUEUED', 'RUNNING'].includes(r.status)) ?? runs.find(r => r.id === visit.latestRunId)
  if (!run) run = await api(path + '/runs', 'POST', {incremental: false})
  console.log(id, visit.id, files.length, 'photos,', transcript.segments.length, 'segments,', extras.length, 'documents, run', run.id)
  const deadline = Date.now() + 30 * 60_000
  while (['QUEUED', 'RUNNING'].includes(run.status)) {
    assert(Date.now() < deadline, 'Timed out waiting for run ' + run.id)
    await delay(3500)
    const status = await api(path + '/runs/' + run.id)
    if (status.currentStage !== run.currentStage) console.log(id, status.currentStage, status.progressPercent)
    run = status
  }
  assert.equal(run.status, 'COMPLETED', run.errorMessage || 'Pipeline did not complete')
  assert.equal(run.verification.valid, true)
  assert.equal((await api(path)).latestRunId, run.id)
  const checklist = await api(path + '/checklist')
  const exported = await api(path + '/checklist/export')
  assert.deepEqual(exported.items, checklist.items)
  assert.deepEqual(exported.flags ?? [], checklist.flags ?? [])
  assert.deepEqual(validateFill(checklist.checklist, exported).issues.filter(issue => issue.level === 'error'), [])
  const hidden = hiddenElements(checklist.checklist, exported)
  const tasks = checklist.checklist.blocks.flatMap(b => b.segments.flatMap(s => s.items))
    .filter(item => !hidden.has(item)).flatMap(item => tasksOf(item, exported.items[item.id]))
    .filter(task => task.required)
  assert.equal(tasks.length, checklist.completion.totalRequiredTasks)
  assert.equal(tasks.filter(t => t.done).length, checklist.completion.doneRequiredTasks)
  const gallery = new Set(checklist.photos.map(p => p.filename))
  assert(files.every(name => gallery.has(name)))
  for (const [field, answer] of Object.entries(exported.items)) {
    if (answer.value && typeof answer.value === 'object' && !Array.isArray(answer.value)) {
      for (const file of Object.values(answer.value).flat()) assert(gallery.has(file), field + ' missing photo ' + file)
    }
    for (const source of answer.evidence ?? []) {
      if (source.type === 'photo') assert(gallery.has(source.file), field + ' unknown photo')
      else {
        const text = source.file ? uploaded.find(s => s.filename === source.file)?.text
          : transcript.segments[source.segment]?.text
        assert(source.quote?.trim() && text?.includes(source.quote), field + ' unresolved quote')
      }
    }
  }
  console.log(id, 'verified', JSON.stringify(checklist.completion))
}

// Bound concurrent model work and let the other cases finish if one fails.
const queue = [...cases]
const imported = appointmentsOnly ? await api('') : undefined
async function worker() {
  while (queue.length) {
    const id = queue.shift()
    try { await ingest(id, imported) }
    catch (error) {
      console.error(id, error.message.slice(0, 600))
      process.exitCode = 1
    }
  }
}
await Promise.all([worker(), worker()])
