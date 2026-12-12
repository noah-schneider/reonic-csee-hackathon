import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { gunzipSync } from 'node:zlib'
import { parsePlan, worldToPlan, type Vec3 } from './geometry.ts'

const fixture = (name: string) => readFileSync(new URL(`../../fixtures/haus-27/${name}`, import.meta.url))
const job = JSON.parse(fixture('job.json').toString())
const scene = JSON.parse(fixture('scene.json').toString())

test('Haus 27 ships a complete SPZ and the matching compressed walkthrough video', () => {
  // A truncated file or an LFS pointer must not silently ship in the offline build.
  const spz = gunzipSync(fixture('model.spz'))
  assert.equal(spz.toString('ascii', 0, 4), 'NGSP')
  assert.equal(spz.readUInt32LE(4), 3)
  assert.equal(spz.readUInt32LE(8), job.metrics.splatCount)
  assert.equal(scene.metrics.splatCount, job.metrics.splatCount)
  const video = fixture('source.mp4')
  assert.equal(video.length, job.source.bytes)
  assert.equal(createHash('sha256').update(video).digest('hex'), job.source.sha256)
})

test('Haus 27 keeps the metric floor plan aligned with the 3D camera path', () => {
  const plan = parsePlan(JSON.parse(fixture('plan.json').toString()))
  assert.equal(plan.metersPerUnit, 1)
  assert.equal(scene.metersPerUnit, plan.metersPerUnit)
  assert.equal(scene.cameras.length, job.metrics.cameraCount)
  assert.equal(plan.cameras.length, scene.cameras.length)
  for (const { position, index } of plan.cameras) {
    const [x, y] = worldToPlan(plan, scene.cameras[index].position as Vec3)
    assert.ok(Math.hypot(x - position[0], y - position[1]) < 0.001)
  }
  assert.equal(plan.rooms?.length, 2)
  for (const room of plan.rooms ?? []) {
    assert.ok(room.cameraIndex != null && scene.cameras[room.cameraIndex])
  }
})
