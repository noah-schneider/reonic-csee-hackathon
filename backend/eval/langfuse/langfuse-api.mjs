import assert from 'node:assert/strict'
import { isDeepStrictEqual } from 'node:util'

// Use the public API from the launcher. No project key is needed in the visualizer.
export function api() {
  const { LANGFUSE_BASE_URL = 'https://cloud.langfuse.com', LANGFUSE_PUBLIC_KEY, LANGFUSE_SECRET_KEY } = process.env
  assert(LANGFUSE_PUBLIC_KEY && LANGFUSE_SECRET_KEY, 'Set Langfuse project keys')
  const origin = new URL(LANGFUSE_BASE_URL)
  assert(origin.protocol === 'https:' || ['localhost','127.0.0.1'].includes(origin.hostname))
  const authorization = 'Basic ' + Buffer.from(LANGFUSE_PUBLIC_KEY + ':' + LANGFUSE_SECRET_KEY).toString('base64')
  async function request(path, body, query = {}) {
    const url = new URL('/api/public/' + path, origin)
    url.search = new URLSearchParams(query)
    const result = await fetch(url, { method: body ? 'POST' : 'GET', redirect: 'error',
      headers: { authorization, 'content-type': 'application/json' },
      body: body && JSON.stringify(body), signal: AbortSignal.timeout(30000) })
    if (!result.ok) throw Error(path + ' HTTP ' + result.status)
    return result.json()
  }
  async function list(path, query = {}) {
    const rows = []
    let page = {}
    for (;;) {
      const { data, meta } = await request(path, null, { limit: 50, ...query, ...page })
      rows.push(...data)
      if (meta?.cursor || meta?.nextCursor) page = { cursor: meta.cursor ?? meta.nextCursor }
      else if (meta?.page < meta?.totalPages) page = { page: meta.page + 1 }
      else return rows
    }
  }
  return { origin: origin.origin, list, post: request, get: path => request(path) }
}

export async function publish(client, items) {
  const name = items[0].datasetName
  const datasets = await client.list('v2/datasets')
  const existing = datasets.find(d => d.name === name)
  const dataset = existing ?? await client.post('v2/datasets', { name, description: 'Synthetic visits. References stay separate from inference.' })
  const hosted = existing ? await client.list('dataset-items', { datasetName: name }) : []
  const byId = new Map(hosted.map(item => [item.id, item]))
  const pinned = {}
  for (const local of items) {
    const remote = byId.get(local.id) ?? await client.post('dataset-items', local)
    assert.equal(remote.id, local.id)
    assert.equal(remote.datasetId, dataset.id)
    assert.equal(remote.status, 'ACTIVE')
    for (const key of ['input','metadata','expectedOutput']) {
      assert(isDeepStrictEqual(remote[key], local[key]), local.input.fixtureRef + ' differs from the pinned version. Review before updating.')
    }
    const version = remote.version ?? remote.updatedAt
    assert(version && Number.isFinite(Date.parse(version)), 'Missing item version')
    pinned[local.input.fixtureRef] = { id: remote.id, version, split: local.metadata.split, sha256: local.input.sha256 }
  }
  return { datasetId: dataset.id, items: pinned }
}

export async function reviewQueue(client, visits, verified) {
  const name = 'Site visits · evidence review'
  const configName = 'visit_evidence_review'
  const labels = ['supported', 'partial', 'unsupported', 'uncertain', 'reference_issue']
  const configs = await client.list('score-configs')
  const config = configs.find(row => row.name === configName && !row.isArchived) ??
    await client.post('score-configs', {
      name: configName, dataType:'CATEGORICAL',
      categories: labels.map((label, value) => ({label, value})),
      description:'Inspect original local sources first. Rate the most serious issue and record field IDs in the comment.'
    })
  assert.equal(config.dataType, 'CATEGORICAL')
  assert.deepEqual(config.categories.map(c => c.label), labels)
  const queues = await client.list('annotation-queues')
  const queue = queues.find(row => row.name === name) ?? await client.post('annotation-queues', {
    name, scoreConfigIds:[config.id],
    description:'Use the case ID to inspect local sources first. Check disputed fields, high warnings and one matched answer. Note field IDs and warning coverage (covered, partial, notes only or absent). Omit personal data.'
  })
  assert(queue.scoreConfigIds.includes(config.id))
  const path = 'annotation-queues/' + queue.id + '/items'
  const existing = await client.list(path)
  for (const visit of visits) {
    const objectId = verified[visit.id].traceId
    if (!existing.some(row => row.objectId === objectId)) {
      await client.post(path, { objectId, objectType: 'TRACE' })
    }
  }
  const rows = await client.list(path)
  const status = {}
  for (const visit of visits) {
    const found = rows.filter(row => row.objectId === verified[visit.id].traceId)
    assert.equal(found.length, 1, 'Expected one queue entry for ' + visit.id)
    status[visit.id] = found[0].status
  }
  return { id:queue.id, status }
}
