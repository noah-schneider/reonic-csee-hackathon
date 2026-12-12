import { Vector3 } from 'three'
import type { MeasurePoint } from './splatMeasurement'

/** Interleaved XYZ floats in metres. Only the worker's fused observations belong here. */
export function readSurface(buffer: ArrayBuffer) {
  if (!buffer.byteLength || buffer.byteLength % 12 || buffer.byteLength > 480_000 * 12) {
    throw new Error('Messpunktdatei hat eine ungültige Größe.')
  }
  const points = new Float32Array(buffer)
  if (!points.every(Number.isFinite)) throw new Error('Ungültiger LiDAR-Messpunkt.')
  return points
}

/** Use the rendered pick only to reject occluded layers. The returned coordinate
 * must be an observed voxel centroid with nearby support, never a learned splat. */
export function pickMeasuredPoint(points: Float32Array, origin: Vector3, visible: MeasurePoint): MeasurePoint | null {
  const dir = new Vector3(...visible).sub(origin)
  const expected = dir.length()
  if (!Number.isFinite(expected) || expected < 0.02) return null
  dir.divideScalar(expected)
  const tolerance = Math.min(0.14, 0.055 + 0.012 * expected)
  const hits: { index: number; depth: number; offset2: number }[] = []
  for (let index = 0; index < points.length; index += 3) {
    const x = points[index] - origin.x, y = points[index + 1] - origin.y, z = points[index + 2] - origin.z
    const depth = x * dir.x + y * dir.y + z * dir.z
    if (depth < .02 || depth > expected + tolerance) continue
    const offset2 = x*x + y*y + z*z - depth*depth
    if (offset2 < .05**2) hits.push({ index, depth, offset2 })
  }
  const near = hits.filter(hit => Math.abs(hit.depth - expected) < tolerance)
  if (near.length < 4) return null
  // At a thin foreground object, missing depth must not move the click onto a rear wall.
  if (hits.filter(hit => hit.depth < expected - tolerance && hit.offset2 < .022**2).length > 1) return null
  near.sort((a, b) => a.depth - b.depth)
  const median = near[Math.floor(near.length / 2)].depth
  const support = near.filter(hit => Math.abs(hit.depth - median) < .035)
  if (support.length < 4 || support.length < .65 * near.length) return null
  const best = support.reduce((a, b) =>
    a.offset2 + (a.depth-median)**2 <= b.offset2 + (b.depth-median)**2 ? a : b)
  if (best.offset2 > .025**2) return null
  return [points[best.index], points[best.index + 1], points[best.index + 2]]
}
