import assert from 'node:assert/strict'
import { test } from 'node:test'
import { Vector3 } from 'three'
import { pickMeasuredPoint, readSurface } from './lidarMeasurement.ts'

const floor = (z: number) => [
  .001, 0, z, .02, 0, z + .004, -.02, 0, z - .004, 0, -.02, z, 0, .02, z + .007,
]

test('a visual pick snaps to a measured centroid in world coordinates', () => {
  const values = new Float32Array(floor(-2))
  const points = readSurface(values.buffer)
  assert.deepEqual(pickMeasuredPoint(points, new Vector3(0, 0, 1), [0, 0, -2.02]), [values[0], 0, -2])
})

test('no estimated measurement in a hole, behind a foreground layer, or at a depth edge', () => {
  for (const data of [
    [], [0, 0, -2], floor(-3), floor(2),
    [...floor(-1), ...floor(-2)],
    [...floor(-1.94), ...floor(-2.06)],
  ]) {
    assert.equal(pickMeasuredPoint(new Float32Array(data), new Vector3(), [0, 0, -2]), null)
  }
})

test('the first supported surface wins and a sparse background is ignored', () => {
  const points = new Float32Array([...floor(-2), ...floor(-4)])
  assert.equal(pickMeasuredPoint(points, new Vector3(), [0, 0, -2])?.[2], -2)
  assert.equal(pickMeasuredPoint(points, new Vector3(), [0, 0, 0]), null)
})

test('rejects incomplete or non-finite scan data', () => {
  assert.throws(() => readSurface(new ArrayBuffer(0)))
  assert.throws(() => readSurface(new ArrayBuffer(13)))
  assert.throws(() => readSurface(new Float32Array([0, Number.NaN, 1]).buffer))
})
