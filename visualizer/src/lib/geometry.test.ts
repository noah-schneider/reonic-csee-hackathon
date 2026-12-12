import assert from 'node:assert/strict'
import { test } from 'node:test'
import { calibrationFromDistance, distance3, exportPlanSvg, formatDistance, getPlanBounds, parsePlan, parseStoredGeometry, planScaleBar, planToWorld, snapPlanPoint, worldToPlan, type PlanData, type SavedMeasurement } from './geometry.ts'

const plan: PlanData = {
  version: 1, origin: [10, 20, 30], axisX: [0, 0, 1], axisY: [1, 0, 0], up: [0, 1, 0],
  metersPerUnit: null, scaleSource: null, walls: [{ a: [0, 0], b: [4, 0], confidence: .9 }],
  points: [[0, 0], [4, 0], [0, 3]], cameras: [{ position: [1, 1], direction: [0, 1], index: 7 }], warnings: ['Unvollständige Aufnahme.'],
}
const close = (a: number[], b: number[]) => a.forEach((value, i) => assert.ok(Math.abs(value - b[i]) < 1e-10, `${a} does not match ${b}`))

test('floor-plan coordinates round-trip through translated, rotated and non-unit scene frames', () => {
  close(planToWorld(plan, [2, 3], 5), [13, 25, 32])
  close(worldToPlan(plan, [13, 25, 32]), [2, 3])
  const skew: PlanData = { ...plan, axisX: [2, 0, 0], axisY: [1, 3, 0], up: [.2, .4, 2] }
  close(worldToPlan(skew, planToWorld(skew, [-4, 7], 6)), [-4, 7])
})

test('known reference sets metric scale without changing the reconstructed geometry', () => {
  const start = planToWorld(plan, [0, 0]), end = planToWorld(plan, [4, 0])
  const calibration = calibrationFromDistance(start, end, 2.5, 'plan')
  assert.equal(calibration.metersPerUnit, .625)
  assert.equal(formatDistance(distance3(start, end), null), '4,00 SE')
  assert.equal(formatDistance(distance3(start, end), calibration.metersPerUnit), '2,50 m')
  for (const invalid of [0, -1, NaN, Infinity]) assert.throws(() => calibrationFromDistance(start, end, invalid, 'model'))
  assert.throws(() => calibrationFromDistance(start, start, 1, 'model'))
})

test('invalid plans and singular coordinate frames are rejected instead of displayed', () => {
  assert.equal(parsePlan(plan).cameras[0].index, 7)
  assert.throws(() => parsePlan({ ...plan, axisY: plan.axisX }))
  assert.throws(() => parsePlan({ ...plan, points: [[Infinity, 0]] }))
  assert.throws(() => parsePlan({ ...plan, cameras: [{ position: [1, 2], direction: [0, 1], index: -1 }] }))
  assert.equal(parsePlan({ ...plan, metersPerUnit: -2 }).metersPerUnit, null)
  assert.deepEqual(getPlanBounds({ ...plan, points: [], walls: [], cameras: [] }), { minX: -1, minY: -1, maxX: 1, maxY: 1, width: 2, height: 2 })
})

test('snapping selects only nearby inferred geometry and prioritizes actual segment endpoints', () => {
  assert.deepEqual(snapPlanPoint(plan, [.04, .02], .08), { point: [0, 0], kind: 'endpoint' })
  assert.deepEqual(snapPlanPoint(plan, [2, .04], .08), { point: [2, 0], kind: 'edge' })
  assert.equal(snapPlanPoint(plan, [2, .1], .08), null)
  assert.equal(snapPlanPoint(plan, [5, 0], .08), null)
  assert.equal(snapPlanPoint(plan, [0, 0], 0), null)
})

test('per-job stored geometry survives serialization and ignores malformed local records', () => {
  const measurement: SavedMeasurement = { id: 'm1', start: [1, 2, 3], end: [4, 6, 3], label: 'Maß 1', source: 'model', createdAt: '2026-12-12T12:00:00Z' }
  const calibration = calibrationFromDistance(measurement.start, measurement.end, 10, 'model')
  const restored = parseStoredGeometry(JSON.stringify({ version: 1, measurements: [measurement], calibration }))
  assert.deepEqual(restored.measurements, [measurement])
  assert.equal(restored.calibration?.metersPerUnit, 2)
  assert.deepEqual(parseStoredGeometry('{broken'), { version: 1, measurements: [], calibration: null })
  assert.equal(parseStoredGeometry(JSON.stringify({ version: 1, measurements: [{ ...measurement, start: [0, null, 0] }], calibration: { metersPerUnit: -1 } })).measurements.length, 0)
})

test('SVG export preserves real segments, scale, dimensions, and escaped source text', () => {
  const measurement: SavedMeasurement = { id: 'm1', start: planToWorld(plan, [0, 0]), end: planToWorld(plan, [4, 0]), label: 'Maß <1>', source: 'plan', createdAt: '2026-12-12' }
  const svg = exportPlanSvg(plan, { title: '<script> & "Haus"', measurements: [measurement], metersPerUnit: .5, manualCalibration: true })
  assert.match(svg, /xmlns="http:\/\/www.w3.org\/2000\/svg"/)
  assert.match(svg, /&lt;script&gt; &amp; &quot;Haus&quot;/)
  assert.doesNotMatch(svg, /<script>/)
  assert.match(svg, /Maß &lt;1&gt; · 2,00 m/)
  assert.match(svg, /manuell eingegebener Referenzlänge/)
  assert.match(svg, /Kein maßhaltiger Bau- oder Aufmaßplan/)
  const uncalibrated = exportPlanSvg(plan, { title: 'Haus', measurements: [measurement], metersPerUnit: null, manualCalibration: false })
  assert.match(uncalibrated, /Nicht kalibriert/)
  assert.match(uncalibrated, /4,00 SE/)
  const provided = exportPlanSvg({ ...plan, scaleSource: 'Kameratracking' }, { title: 'Haus', measurements: [], metersPerUnit: 1, manualCalibration: false })
  assert.match(provided, /Kameratracking/)
  assert.doesNotMatch(provided, /manuell eingegebener/)
})

test('room spans and floor areas scale together and the SVG excludes the approach path', () => {
  const scene: PlanData = { ...plan, rooms: [{ id: '1', min: [0, 0], max: [4, 3], cameraIndex: 7 }] }
  const exportRoom = (data: PlanData, metersPerUnit: number | null) =>
    exportPlanSvg(data, { title: 'Haus', measurements: [], metersPerUnit, manualCalibration: true })
  const svg = exportRoom(scene, .5)
  assert.deepEqual(snapPlanPoint(scene, [3.97, 3.02], .08), { point: [4, 3], kind: 'corner' })
  assert.match(svg, /≈ 2,00 m/)
  assert.match(svg, /≈ 1,50 m/)
  assert.match(svg, /2,00 × 1,50 m/)
  assert.match(svg, /3,00 m²/)
  assert.doesNotMatch(exportRoom(scene, null), /m²/)
  assert.equal(svg, exportRoom({ ...scene, cameras: [{ index: 7, position: [10, 100], direction: [0, -1] }] }, .5))
})

test('scale bar length uses the same world and metric units as measured dimensions', () => {
  const scaled: PlanData = { ...plan, axisX: [0, 0, 2] }
  const metric = planScaleBar(scaled, 4, .5)
  assert.equal(metric.label, '2 m')
  assert.equal(metric.length, 2)
  const sceneUnits = planScaleBar(scaled, 4, null)
  assert.equal(sceneUnits.label, '5 SE')
  assert.equal(sceneUnits.length, 2.5)
})
