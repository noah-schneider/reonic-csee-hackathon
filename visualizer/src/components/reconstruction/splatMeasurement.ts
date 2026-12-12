import * as THREE from 'three'
import { Line2 } from 'three/addons/lines/Line2.js'
import { LineGeometry } from 'three/addons/lines/LineGeometry.js'
import { LineMaterial } from 'three/addons/lines/LineMaterial.js'
import type { SplatMesh } from '@sparkjsdev/spark'

export type MeasurePoint = [number, number, number]
export type MeasureSegment = { id: string; start: MeasurePoint; end: MeasurePoint; label?: string }
export type SurfaceHit = { distance: number; point: THREE.Vector3 }

// Select an actual center-ray intersection, never an invented plane or averaged depth.
// Isolated front splats are skipped; a substantial but inconsistent foreground layer
// makes the pick ambiguous rather than selecting a surface behind it.
export function chooseStableSurface(center: SurfaceHit[], neighbors: SurfaceHit[][], pixelSizeAtUnit: number): SurfaceHit | null {
  const hits = center.filter((hit) => Number.isFinite(hit.distance) && hit.distance > 0).sort((a, b) => a.distance - b.distance)
  for (let first = 0; first < hits.length;) {
    const tolerance = Math.max(hits[first].distance * pixelSizeAtUnit * 6, hits[first].distance * 0.006, 1e-7)
    let end = first + 1
    while (end < hits.length && hits[end].distance - hits[first].distance <= tolerance * 2) end++
    const count = end - first
    // Opaque, well-fitted surfaces may contribute only one Gaussian per ray.
    // Require agreement across the image neighborhood, even for a single hit.
    const candidate = hits[first + Math.floor((count - 1) / 2)]
    const support = neighbors.filter((rayHits) => rayHits.some((hit) => Math.abs(hit.distance - candidate.distance) <= tolerance * 2)).length
    if (support >= 3) return candidate
    if (count >= 2 || support > 0) return null
    first = end
  }
  return null
}

type Contribution = { depth: number; alpha: number }

/** Median visible depth. Nearly transparent foreground splats and opaque
 * surfaces hidden behind a thin door frame must not decide the result.
 * Reject pixels where comparable amounts of light come from distant layers. */
export function visibleDepth(samples: Contribution[], pixelSizeAtUnit: number) {
  samples.sort((a, b) => a.depth - b.depth)
  let transmission = 1, median = 0
  for (const { depth, alpha } of samples) {
    transmission *= 1 - alpha
    if (transmission <= .5) { median = depth; break }
  }
  if (!median) return null
  let support = 0
  transmission = 1
  const tolerance = median * Math.max(.015, pixelSizeAtUnit * 10)
  for (const { depth, alpha } of samples) {
    if (Math.abs(depth - median) <= tolerance) support += transmission * alpha
    transmission *= 1 - alpha
    if (transmission < .003) break
  }
  return support >= .6 ? median : null
}

// One cheap bounding sphere per Gaussian. The viewer only loads static PLYs.
// Use the public decoder so the picker does not depend on Spark's bit layout.
const projectedBounds = new WeakMap<SplatMesh, Float32Array>()
function gaussianBounds(model: SplatMesh, source: NonNullable<SplatMesh['extSplats']>) {
  let bounds = projectedBounds.get(model)
  if (bounds) return bounds
  const result = new Float32Array(4 * source.numSplats)
  source.forEachSplat((i, center, scales) => {
    center.toArray(result, i * 4)
    result[i * 4 + 3] = 3.33 * Math.max(scales.x, scales.y, scales.z)
  })
  projectedBounds.set(model, result)
  return result
}

/** Project the same ellipses as the viewer in a tiny window around the click.
 * A ray/ellipsoid intersection alone can miss a nearly flat, opaque surface. */
function projectedSurface(model: SplatMesh, camera: THREE.PerspectiveCamera, canvas: HTMLCanvasElement, clientX: number, clientY: number) {
  const source = model.extSplats!
  const rect = canvas.getBoundingClientRect()
  const f = camera.projectionMatrix.elements[5] * canvas.height / 2
  const ratio = canvas.height / rect.height
  const px = (clientX - rect.left - rect.width / 2) * canvas.width / rect.width
  const py = (rect.height / 2 - clientY + rect.top) * ratio
  const view = new THREE.Matrix4().multiplyMatrices(camera.matrixWorldInverse, model.matrixWorld)
  const matrix = view.elements
  const stretch = view.getMaxScaleOnAxis()
  const rotation = new THREE.Matrix4(), axes = new THREE.Matrix4()
  const offsets = [[0, 0], [-2, 0], [2, 0], [0, -2], [0, 2]]
  const samples = offsets.map(() => [] as Contribution[])
  const spheres = gaussianBounds(model, source)
  for (let i = 0; i < spheres.length; i += 4) {
    const x = spheres[i], y = spheres[i + 1], z = spheres[i + 2]
    const depth = -(matrix[2]*x + matrix[6]*y + matrix[10]*z + matrix[14])
    if (depth <= camera.near || depth >= camera.far) continue
    const u = (matrix[0]*x + matrix[4]*y + matrix[8]*z + matrix[12]) / depth
    const v = (matrix[1]*x + matrix[5]*y + matrix[9]*z + matrix[13]) / depth
    // Match Spark's 1.4× frustum clip before projecting. Off-screen centers
    // near the eye can otherwise produce ellipses covering the entire image.
    if (Math.abs(u * f) > canvas.width * .7 || Math.abs(v * f) > canvas.height * .7) continue
    const dx = px - u * f, dy = py - v * f
    const factor = f / depth
    const bound = spheres[i + 3] * stretch * factor
    const padding = 2 * ratio + 2
    if (Math.abs(dx) > bound * (1 + Math.abs(u)) + padding || Math.abs(dy) > bound * (1 + Math.abs(v)) + padding) continue
    const { quaternion, scales, opacity } = source.getSplat(i / 4)
    if (opacity < 1 / 255) continue
    // Sum outer products of the projected, scaled principal axes. The 0.3
    // diagonal term matches the renderer's preBlurAmount in physical pixels.
    rotation.makeRotationFromQuaternion(quaternion).scale(scales)
    const a = axes.multiplyMatrices(view, rotation).elements
    let xx = .3, xy = 0, yy = .3
    for (let j = 0; j < 12; j += 4) {
      const sx = factor * (a[j] + u * a[j + 2]), sy = factor * (a[j+1] + v * a[j+2])
      xx += sx*sx
      xy += sx*sy
      yy += sy*sy
    }
    const det = xx*yy - xy*xy
    if (!(det > 0)) continue
    for (let k = 0; k < offsets.length; k++) {
      const rx = dx + offsets[k][0] * ratio, ry = dy + offsets[k][1] * ratio
      const d2 = (yy*rx*rx + xx*ry*ry - 2*xy*rx*ry) / det
      if (d2 > 3.33**2) continue
      const alpha = Math.min(.999, opacity * Math.exp(-d2 / 2))
      if (alpha >= 1 / 255) samples[k].push({ depth, alpha })
    }
  }
  const pitch = ratio / f
  const rays = samples.map((ray, i) => {
    const distance = visibleDepth(ray, pitch)
    if (!distance) return []
    const point = new THREE.Vector3((px + offsets[i][0] * ratio) * distance / f,
      (py + offsets[i][1] * ratio) * distance / f, -distance).applyMatrix4(camera.matrixWorld)
    return [{ distance, point }]
  })
  const hit = chooseStableSurface(rays[0], rays.slice(1), pitch)
  return hit ? hit.point.toArray() as MeasurePoint : null
}

export function pickSplatSurface(model: SplatMesh, camera: THREE.PerspectiveCamera, canvas: HTMLCanvasElement, clientX: number, clientY: number): MeasurePoint | null {
  const rect = canvas.getBoundingClientRect()
  if (!rect.width || !rect.height) return null
  camera.updateMatrixWorld(true)
  model.updateMatrixWorld(true)
  if (model.extSplats) return projectedSurface(model, camera, canvas, clientX, clientY)
  const raycaster = new THREE.Raycaster()
  raycaster.near = camera.near
  raycaster.far = camera.far
  const cast = (dx: number, dy: number) => {
    raycaster.setFromCamera(new THREE.Vector2((clientX + dx - rect.left) / rect.width * 2 - 1, 1 - (clientY + dy - rect.top) / rect.height * 2), camera)
    const hits: Array<SurfaceHit & { object: THREE.Object3D }> = []
    // Spark transforms the ray through matrixWorld and returns world-space points.
    // Its ellipsoid intersection uses splat scale, rotation and opacity.
    model.raycast(raycaster, hits)
    return hits
  }
  const center = cast(0, 0)
  const neighbors = [cast(-2, 0), cast(2, 0), cast(0, -2), cast(0, 2)]
  const selected = chooseStableSurface(center, neighbors, 2 * Math.tan(THREE.MathUtils.degToRad(camera.fov) / 2) / rect.height)
  return selected ? selected.point.toArray() as MeasurePoint : null
}

export function formatMeasureDistance(start: MeasurePoint, end: MeasurePoint, metersPerUnit?: number | null): string {
  const distance = Math.hypot(...start.map((value, index) => value - end[index]))
  if (metersPerUnit != null && Number.isFinite(metersPerUnit) && metersPerUnit > 0) {
    const meters = distance * metersPerUnit
    return `${meters.toLocaleString('de-DE', { minimumFractionDigits: 2, maximumFractionDigits: 2 })} m`
  }
  return `${distance.toLocaleString('de-DE', { maximumFractionDigits: 3 })} SE`
}

function validPoint(point: MeasurePoint) { return point.length === 3 && point.every(Number.isFinite) }

/** World-space geometry with screen-sized anchors and DOM labels, independent of PLY loading. */
export class MeasurementOverlay {
  private group = new THREE.Group()
  private materials: LineMaterial[] = []
  private markers: THREE.Sprite[] = []
  private labels: Array<{ element: HTMLDivElement; point: THREE.Vector3 }> = []
  private texture: THREE.CanvasTexture
  private markerMaterial: THREE.SpriteMaterial
  private scene: THREE.Scene
  private host: HTMLDivElement

  constructor(scene: THREE.Scene, host: HTMLDivElement) {
    this.scene = scene
    this.host = host
    const canvas = document.createElement('canvas')
    canvas.width = canvas.height = 64
    const ctx = canvas.getContext('2d')!
    ctx.beginPath(); ctx.arc(32, 32, 25, 0, Math.PI * 2)
    ctx.fillStyle = '#071b71'; ctx.fill()
    ctx.lineWidth = 6; ctx.strokeStyle = '#ffffff'; ctx.stroke()
    ctx.beginPath(); ctx.arc(32, 32, 7, 0, Math.PI * 2)
    ctx.fillStyle = '#ffffff'; ctx.fill()
    this.texture = new THREE.CanvasTexture(canvas)
    this.markerMaterial = new THREE.SpriteMaterial({ map: this.texture, depthTest: false, depthWrite: false, toneMapped: false })
    this.group.renderOrder = 1000
    scene.add(this.group)
  }

  private clear() {
    for (const child of this.group.children) if (child instanceof Line2) child.geometry.dispose()
    this.group.clear()
    this.materials.forEach((material) => material.dispose())
    this.materials = []
    this.markers = []
    this.labels.forEach(({ element }) => element.remove())
    this.labels = []
  }

  set(points: MeasurePoint[], segments: MeasureSegment[], metersPerUnit?: number | null) {
    this.clear()
    const addMarker = (point: MeasurePoint) => {
      const marker = new THREE.Sprite(this.markerMaterial)
      marker.position.fromArray(point)
      marker.renderOrder = 1002
      this.group.add(marker)
      this.markers.push(marker)
    }
    const addLabel = (point: THREE.Vector3, text: string, draft: boolean) => {
      const element = document.createElement('div')
      element.textContent = text
      Object.assign(element.style, {
        position: 'absolute', top: '0', left: '0', color: draft ? '#fff' : '#071b71',
        background: draft ? '#071b71' : '#fffffff5', border: '1px solid #ffffff99',
        borderRadius: '7px', padding: '6px 9px', fontSize: '11px', fontWeight: '600',
        lineHeight: '1.3', whiteSpace: 'nowrap', boxShadow: '0 2px 8px #00000066',
        pointerEvents: 'none', display: 'none',
      })
      this.host.appendChild(element)
      this.labels.push({ element, point })
    }
    const addSegment = (start: MeasurePoint, end: MeasurePoint, label: string | undefined, draft: boolean) => {
      if (!validPoint(start) || !validPoint(end)) return
      const material = new LineMaterial({ color: draft ? 0x66c7ff : 0xffffff, linewidth: draft ? 3 : 2, depthTest: false, depthWrite: false, transparent: true, opacity: draft ? 1 : 0.8 })
      material.toneMapped = false
      this.materials.push(material)
      const geometry = new LineGeometry().setPositions([...start, ...end])
      const line = new Line2(geometry, material)
      line.renderOrder = 1001
      this.group.add(line)
      addMarker(start); addMarker(end)
      const midpoint = new THREE.Vector3().fromArray(start).lerp(new THREE.Vector3().fromArray(end), 0.5)
      addLabel(midpoint, `${label ? `${label} · ` : ''}${formatMeasureDistance(start, end, metersPerUnit)}`, draft)
    }
    segments.forEach((segment) => addSegment(segment.start, segment.end, segment.label, false))
    const draft = points.slice(0, 2).filter(validPoint)
    if (draft.length === 2) addSegment(draft[0], draft[1], undefined, true)
    else if (draft.length === 1) addMarker(draft[0])
    draft.forEach((point, index) => addLabel(new THREE.Vector3().fromArray(point), index === 0 ? 'A' : 'B', true))
  }

  update(camera: THREE.PerspectiveCamera, width: number, height: number) {
    this.materials.forEach((material) => material.resolution.set(width, height))
    const worldPerPixelAtUnit = 2 * Math.tan(THREE.MathUtils.degToRad(camera.fov) / 2) / Math.max(height, 1)
    const forward = camera.getWorldDirection(new THREE.Vector3())
    for (const marker of this.markers) {
      const distance = marker.position.clone().sub(camera.position).dot(forward)
      marker.visible = distance > camera.near
      marker.scale.setScalar(Math.max(distance, camera.near) * worldPerPixelAtUnit * 18)
    }
    for (const { element, point } of this.labels) {
      const projected = point.clone().project(camera)
      const inFront = point.clone().sub(camera.position).dot(forward) > camera.near
      const show = inFront && projected.z >= -1 && projected.z <= 1 && Math.abs(projected.x) <= 1 && Math.abs(projected.y) <= 1
      element.style.display = show ? 'block' : 'none'
      if (show) element.style.transform = `translate(${(projected.x + 1) * width / 2}px, ${(1 - projected.y) * height / 2 - 15}px) translate(-50%, -100%)`
    }
  }

  dispose() {
    this.clear()
    this.scene.remove(this.group)
    this.markerMaterial.dispose()
    this.texture.dispose()
  }
}
