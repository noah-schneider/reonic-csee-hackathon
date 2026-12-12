import test from 'node:test'
import assert from 'node:assert/strict'
import { draft, pilot, safeFields } from './visit-dataset.mjs'
import { publish, reviewQueue } from './langfuse-api.mjs'
import { verifyVisit } from './verify-experiment.mjs'

const items = draft()

test('pilot selection is stable and all outputs are template IDs or counts', () => {
  assert.deepEqual(items.map(i => i.input.fixtureRef), pilot)
  assert.equal(items.filter(i => i.metadata.split === 'development').length, 4)
  assert.equal(draft('standard').length, 55)
  for (const row of items) {
    assert.deepEqual(Object.keys(row.input), ['fixtureRef','sha256'])
    assert.equal(Object.keys(row.expectedOutput.fields).length,55)
    for (const field of Object.values(row.expectedOutput.fields)) {
      for (const key of Object.keys(field)) assert(['status','optionIds','evidenceCount'].includes(key))
      for (const id of field.optionIds ?? []) assert.match(id,/^[a-f0-9-]{36}$/)
    }
  }
  const id = Object.keys(items[0].expectedOutput.fields)[0]
  assert.throws(() => safeFields({[id]:{status:'filled',value:'unknown'}}))
  assert.throws(() => safeFields({address:{status:'filled'}}))
})

test('reuse identical items and reject unexpected reference drift', async () => {
  const hosted = { ...items[0], datasetId:'dataset', version:'2026-12-12T00:00:00Z', status:'ACTIVE' }
  const client = { list: name => name === 'dataset-items' ? [hosted] : [{name:hosted.datasetName,id:'dataset'}] }
  const pins = await publish(client,[items[0]])
  assert.equal(pins.items['case-09'].version,hosted.version)
  await assert.rejects(publish(client,[{...items[0],expectedOutput:{}}]),/differs/)
})

test('a visit needs exactly one pinned root and one supported value per score', () => {
  const local = items[0]
  const exp = {id:'run',datasetId:'suite',metadata:{},items:{'case-09':{id:local.id,version:'v1'}}}
  const traceId = 'trace'
  const root = {id:'root',traceId,experimentItemId:local.id,experimentId:'run',experimentDatasetId:'suite',
    experimentItemVersion:'v1',input:local.input,output:{fields:{}},
    scores:Array.from({length:15},(_,i)=>({name:'metric'+i,source:'API',subject:{id:traceId},value:0.5}))}
  const result = {caseId:'case-09',traceId,verification:{valid:true},scores:Object.fromEntries(root.scores.map(s=>[s.name,s.value]))}
  const spans = [{id:'root',traceId,isRootObservation:true,name:'site-visit-checklist'},
    {name:'checklist-grading',metadata:{visitTrace:traceId}}]
  const check = rows => verifyVisit(exp,local,result,{items:{}},rows,spans)
  assert.equal(check([root]).scores,15)
  assert.throws(()=>check([root,root]),/exactly one/)
  assert.throws(()=>check([{...root,scores:root.scores.slice(1)}]),/score count/)
  assert.throws(()=>check([{...root,experimentItemVersion:'v2'}]))
  assert.throws(()=>check([{...root,output:{fields:{},text:'leak'}}]))
  root.scores[1].name = root.scores[0].name
  assert.throws(()=>check([root]),/exactly one/)
})

test('queue refresh keeps completed reviews and avoids duplicate items', async () => {
  const rows = []
  const client = {
    list: key => key.endsWith('/items') ? rows : [],
    post: (key,body) => {
      if (key.endsWith('/items')) rows.push({...body,status:'PENDING'})
      return {...body,id:key}
    }
  }
  const run = () => reviewQueue(client,[{id:'case-09'}],{'case-09':{traceId:'abc'}})
  await run()
  rows[0].status = 'COMPLETED'
  assert.equal((await run()).status['case-09'],'COMPLETED')
  assert.equal(rows.length,1)
})

test('both sides of a contrast pair must pass, including missing answers', async () => {
  const { groupedChecks } = await import('./verify-experiment.mjs')
  const rows = ['A','B'].map(side => ({ input:{fixtureRef:side},metadata:{split:'contrast',pair:1,target:'q',side} }))
  const audit = {cases: rows.map(row=>({id:row.input.fixtureRef,totals:{keys:1,passedKeys:1}}))}
  assert(groupedChecks(rows,audit)[1].passed)
  audit.cases[1].totals.passedKeys = 0
  assert(!groupedChecks(rows,audit)[1].passed)
  assert.throws(()=>groupedChecks(rows.slice(1),audit))
})
