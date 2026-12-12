import assert from 'node:assert/strict'
import { test } from 'node:test'
import { Group, PerspectiveCamera, Quaternion, Vector3 } from 'three'
import type { SplatMesh } from '@sparkjsdev/spark'
import { chooseStableSurface, formatMeasureDistance, visibleDepth, pickSplatSurface } from './splatMeasurement.ts'

test('projection excludes off-screen centers near the eye and picks a thin visible frame', () => {
  const camera = new PerspectiveCamera(90, 1, .001, 50)
  camera.position.set(1, 0, 0)
  const objects = [
    { center: new Vector3(1.05, 0, -.002), scales: new Vector3(.1, .1, .1) },
    { center: new Vector3(1, 0, -6), scales: new Vector3(3, 3, .1) },
    { center: new Vector3(1, 0, -2), scales: new Vector3(.1, .2, .0001) },
  ]
  const extSplats = {
    numSplats: objects.length,
    getSplat: (i: number) => ({ ...objects[i], quaternion: new Quaternion(), opacity: 1 }),
    forEachSplat: (visit: (i: number, c: Vector3, s: Vector3) => void) =>
      objects.forEach(({ center, scales }, i) => visit(i, center, scales)),
  }
  const mesh = Object.assign(new Group(), { extSplats }) as unknown as SplatMesh
  const canvas = { width: 800, height: 800, getBoundingClientRect: () => ({ left: 5, top: 50, width: 400, height: 400 }) } as HTMLCanvasElement
  assert.deepEqual(pickSplatSurface(mesh, camera, canvas, 205, 250), [1, 0, -2])
  assert.equal(pickSplatSurface(mesh, camera, canvas, 255, 250)?.[2], -6)
})

test('visibility follows front-to-back compositing on a thin door frame', () => {
  const layer = (depth: number, alpha: number) => ({ depth, alpha })
  assert.equal(visibleDepth([layer(11, 1), layer(5, .86), layer(1, .06)], .001), 5)
  assert.equal(visibleDepth([layer(11, 1), layer(5, .48)], .001), null)
  assert.equal(visibleDepth([layer(2, .08), layer(2.01, .13)], .001), null)
  assert.equal(visibleDepth([layer(3, .35), layer(3.01, .5), layer(9, .8)], .001), 3.01)
})

const hit = (distance: number) => ({ distance, point: new Vector3(0, 0, distance) })
const wall = () => [hit(10), hit(10.02), hit(10.04), hit(10.07)]
const support = () => [wall(), wall(), wall(), wall()]

test('one opaque hit per ray is sufficient with consistent neighbors', () => {
  const center = hit(4)
  assert.equal(chooseStableSurface([center], [[hit(4.01)], [hit(4)], [hit(4.02)], []], 0.001), center)
  assert.equal(chooseStableSurface([center], [[hit(4.01)], [], [hit(4)], []], 0.001), null)
})

test('surface picking ignores an isolated front floater and returns an existing center-ray point', () => {
  const center = [hit(1), ...wall(), hit(30)]
  const selected = chooseStableSurface(center, support(), 0.001)
  assert.ok(selected)
  assert.ok(center.includes(selected), 'must not synthesize or average a depth')
  assert.ok(selected.distance >= 10 && selected.distance <= 10.07)
})

test('surface picking rejects an ambiguous foreground edge instead of selecting the wall behind it', () => {
  assert.equal(chooseStableSurface([hit(2), hit(2.001), ...wall()], support(), 0.001), null)
})

test('surface picking requires neighboring-ray consensus and rejects empty space', () => {
  assert.equal(chooseStableSurface(wall(), [wall(), wall(), [hit(30)], []], 0.001), null)
  assert.equal(chooseStableSurface([], support(), 0.001), null)
  assert.equal(chooseStableSurface([hit(1), hit(2), hit(3)], support(), 0.001), null)
})

test('surface picking uses the first supported layer rather than a denser background', () => {
  const near = [hit(4), hit(4.01), hit(4.02)]
  const rays = Array.from({ length: 4 }, () => [...near, ...wall()])
  assert.ok(chooseStableSurface([...wall(), ...near], rays, 0.001)!.distance < 5)
})

test('dimensions use 3D Euclidean distance and require a positive calibration for meters', () => {
  assert.equal(formatMeasureDistance([0, 0, 0], [3, 0, 4], 0.5), '2,50 m')
  assert.equal(formatMeasureDistance([0, 0, 0], [3, 0, 4]), '5 SE')
  assert.equal(formatMeasureDistance([0, 0, 0], [3, 0, 4], -1), '5 SE')
})
