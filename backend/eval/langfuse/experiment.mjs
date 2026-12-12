import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { mkdirSync, writeFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { execFileSync } from 'node:child_process'
import { draft, hash } from './visit-dataset.mjs'
import { groupedChecks, verify } from './verify-experiment.mjs'
import { api, publish, reviewQueue } from './langfuse-api.mjs'

import { read, root } from '../checks/exports.mjs'
import { auditRun, reviewVisits } from '../analysis.mjs'

export async function experiment(command, folder, selection = 'pilot', suitePath = join(root, 'test-suite')) {
  assert(folder, 'Expected command and run directory')
  const dir = resolve(folder)
  const suite = resolve(suitePath)
  const save = (file, data) => writeFileSync(join(dir, file), JSON.stringify(data, null, 2) + '\n', { flag: 'wx' })
  const load = file => read(join(dir, file))
  const local = () => draft(selection, suite)
  const backend = join(root, 'backend')
  const settings = {
    OPENAI_TEXT_MODEL: 'gpt-6.2-sol', OPENAI_VISION_MODEL: 'gpt-6.2-astra', OPENAI_OCR_MODEL: 'gpt-6.2-astra',
    OPENAI_CONFLICT_MODEL: 'gpt-6.2-sol', OPENAI_CONFLICT_IMAGES: 'true', OPENAI_REASONING_EFFORT: 'medium',
    OPENAI_CONFLICT_EFFORT: 'medium', OPENAI_VISION_EFFORT: 'low', OPENAI_OCR_EFFORT: 'medium',
    EVAL_GRADER_MODEL: 'gpt-5.5', EVAL_GRADER_EFFORT: 'medium', PIPELINE_CACHE_AI_RESPONSES: 'true',
    PIPELINE_MAX_VISION_CONCURRENCY: '3', PIPELINE_MAX_SYNTHESIS_CONCURRENCY: '3',
  }
  if (command === 'draft') {
    mkdirSync(dir, {recursive:true})
    save('draft.json', local())
  } else if (command === 'publish') {
    const items = local()
    assert.deepEqual(items, load('draft.json'), 'Inputs or references changed after review')
    const client = api()
    const projects = (await client.get('projects')).data
    assert.equal(projects.length, 1)
    const pins = await publish(client, items)
    save('pins.json', { ...pins, projectId: projects[0].id, origin: client.origin })
    console.log('Pinned', Object.keys(pins.items).length, 'visits in dataset', pins.datasetId)
  } else if (command === 'run') {
    const client = api()
    const pins = load('pins.json')
    assert.equal(client.origin, pins.origin)
    assert.equal((await client.get('projects')).data[0].id, pins.projectId)
    assert.deepEqual(local(), load('draft.json'), 'Fixture drift')
    const image = process.env.EVAL_IMAGE
    assert.match(image, /^sha256:[a-f0-9]{64}$/, 'Set EVAL_IMAGE to the immutable Docker image ID')
    const id = randomUUID()
    const name = 'visits-' + selection + '-' + id.slice(0, 8)
    const commit = execFileSync('git',['rev-parse','HEAD'],{ cwd:root, encoding:'utf8' }).trim()
    const config = Object.fromEntries(Object.entries(settings).map(([k,v]) => [k,process.env[k] || v]))
    if (selection === 'contrast') config.EVAL_GRADER_MODEL = 'off'
    const metadata = { commit, image, selection, fixtureRevision: hash(JSON.stringify(load('draft.json'))), ...config }
    save('experiment.json', { id, name, datasetId: pins.datasetId, metadata, items:pins.items })
    save('start.json', { started: new Date().toISOString(), selection })
    const override = join(dir,'pinned.yaml')
    writeFileSync(override, 'services:\n  eval:\n    image: "' + image + '"\n', { flag:'wx' })
    const env = { ...config, LANGFUSE_ENABLED:'true', LANGFUSE_EXPERIMENT_FILE:'/results/experiment.json',
      LANGFUSE_BASE_URL:client.origin, SPRING_FLYWAY_DEFAULT_SCHEMA:'visit_eval',
      SPRING_JPA_PROPERTIES_HIBERNATE_DEFAULT_SCHEMA:'visit_eval' }
    const args = ['compose','-f','compose.yaml','-f',override,'run','--rm','--no-deps','--pull','never',
      '-v',dir + ':/results','-v',suite + ':/workspace/test-suite:ro',
      '-e','LANGFUSE_PUBLIC_KEY','-e','LANGFUSE_SECRET_KEY',
      ...Object.entries(env).flatMap(([k,v])=>['-e',k+'='+v]),
      'eval','--output-dir=/results','--label='+name,'--cases='+Object.keys(pins.items).join(',')]
    execFileSync('docker',args,{ cwd:backend, stdio:'inherit' })
  } else if (command === 'verify') {
    const audit = auditRun(dir, suite)
    assert.deepEqual(local(),load('draft.json'),'References or inputs changed during evaluation')
    const checks = groupedChecks(load('draft.json'),audit)
    const results = await verify(api(),dir,audit)
    writeFileSync(join(dir,'groups.json'),JSON.stringify(checks,null,2))
    if (selection !== 'contrast') {
      const review = reviewVisits(dir, audit)
      writeFileSync(join(dir,'review.json'),review)
    }
    writeFileSync(join(dir,'verified.json'),JSON.stringify(results,null,2))
    console.log(Object.keys(results).length,'visits verified')
  } else if (command === 'queue') {
    const client = api()
    const pins = load('pins.json')
    assert.equal(client.origin, pins.origin)
    assert.equal((await client.get('projects')).data[0].id, pins.projectId)
    assert.equal(load('start.json').selection, 'pilot')
    const verified = load('verified.json')
    const visits = load('review.json')
    assert.deepEqual(visits.map(v=>v.id).sort(),Object.keys(verified).sort())
    for (const v of visits) assert.equal(verified[v.id].traceId,load(v.id+'.scored.json').traceId)
    const queue = await reviewQueue(client,visits,verified)
    writeFileSync(join(dir,'queue.json'),JSON.stringify(queue,null,2))
    console.log('Verified review queue',queue)
  } else throw Error('Use draft, publish, run, verify or queue')
}
