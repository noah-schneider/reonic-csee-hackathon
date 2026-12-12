export type Vec2 = [number, number]
export type Vec3 = [number, number, number]
export interface InferredRoom { id: string; min: Vec2; max: Vec2; cameraIndex: number }
export interface PlanData {
  version: 1
  origin: Vec3
  axisX: Vec3
  axisY: Vec3
  up: Vec3
  metersPerUnit: number | null
  scaleSource: string | null
  walls: Array<{ a: Vec2; b: Vec2; confidence: number }>
  points: Vec2[]
  cameras: Array<{ position: Vec2; direction: Vec2; index: number }>
  warnings: string[]
  rooms?: InferredRoom[]
}
export interface SavedMeasurement {
  id: string
  start: Vec3
  end: Vec3
  label: string
  source: 'plan' | 'model'
  createdAt: string
}
export interface MetricCalibration {
  metersPerUnit: number
  knownMeters: number
  start: Vec3
  end: Vec3
  source: 'plan' | 'model'
  createdAt: string
}
export interface StoredGeometry {
  version: 1
  measurements: SavedMeasurement[]
  calibration: MetricCalibration | null
}
export interface PlanBounds { minX: number; minY: number; maxX: number; maxY: number; width: number; height: number }

const finite = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value)
export const isVec3 = (value: unknown): value is Vec3 => Array.isArray(value) && value.length === 3 && value.every(finite)
const isVec2 = (value: unknown): value is Vec2 => Array.isArray(value) && value.length === 2 && value.every(finite)
const cross = (a: Vec3, b: Vec3): Vec3 => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]]
const dot = (a: Vec3, b: Vec3) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
export const distance3 = (a: Vec3, b: Vec3) => Math.hypot(a[0] - b[0], a[1] - b[1], a[2] - b[2])
export const validScale = (value: unknown): value is number => finite(value) && value > 0

export function parsePlan(value: unknown): PlanData {
  if (!value || typeof value !== 'object') throw new Error('Ungültige Grundrissdaten.')
  const data = value as Record<string, unknown>
  if (data.version !== 1 || !isVec3(data.origin) || !isVec3(data.axisX) || !isVec3(data.axisY) || !isVec3(data.up)) throw new Error('Das Koordinatensystem des Grundrisses ist unvollständig.')
  if (Math.abs(dot(data.axisX, cross(data.axisY, data.up))) < 1e-8) throw new Error('Die Grundrissebene ist nicht eindeutig definiert.')
  if (!Array.isArray(data.points) || !Array.isArray(data.walls) || !Array.isArray(data.cameras)) throw new Error('Die Grundrissgeometrie ist unvollständig.')
  if (!data.points.every(isVec2)) throw new Error('Der Grundriss enthält ungültige Punkte.')
  const walls = data.walls.map((wall: unknown) => {
    if (!wall || typeof wall !== 'object') throw new Error('Ungültige Wandkante.')
    const item = wall as Record<string, unknown>
    if (!isVec2(item.a) || !isVec2(item.b) || !finite(item.confidence)) throw new Error('Ungültige Wandkante.')
    return { a: item.a, b: item.b, confidence: Math.max(0, Math.min(1, item.confidence)) }
  })
  const cameras = data.cameras.map((camera: unknown) => {
    if (!camera || typeof camera !== 'object') throw new Error('Ungültige Aufnahmeposition.')
    const item = camera as Record<string, unknown>
    if (!isVec2(item.position) || !isVec2(item.direction) || !Number.isInteger(item.index) || (item.index as number) < 0) throw new Error('Ungültige Aufnahmeposition.')
    return { position: item.position, direction: item.direction, index: item.index as number }
  })
  const rooms = Array.isArray(data.rooms) ? data.rooms.map((room: unknown): InferredRoom => {
    if (!room || typeof room !== 'object') throw new Error('Ungültiger abgeleiteter Raumbereich.')
    const item = room as Record<string, unknown>
    if (typeof item.id !== 'string' || !isVec2(item.min) || !isVec2(item.max) || item.max[0] <= item.min[0] || item.max[1] <= item.min[1] || !Number.isInteger(item.cameraIndex) || (item.cameraIndex as number) < 0) throw new Error('Ungültiger abgeleiteter Raumbereich.')
    return { id: item.id, min: item.min, max: item.max, cameraIndex: item.cameraIndex as number }
  }) : undefined
  return {
    version: 1, origin: data.origin, axisX: data.axisX, axisY: data.axisY, up: data.up,
    metersPerUnit: validScale(data.metersPerUnit) ? data.metersPerUnit : null,
    scaleSource: typeof data.scaleSource === 'string' ? data.scaleSource : null,
    walls, points: data.points, cameras, rooms,
    warnings: Array.isArray(data.warnings) ? data.warnings.filter((item): item is string => typeof item === 'string') : [],
  }
}

export function planToWorld(plan: PlanData, point: Vec2, height = 0): Vec3 {
  return plan.origin.map((origin, i) => origin + plan.axisX[i] * point[0] + plan.axisY[i] * point[1] + plan.up[i] * height) as Vec3
}

export function worldToPlan(plan: PlanData, point: Vec3): Vec2 {
  const relative = point.map((value, i) => value - plan.origin[i]) as Vec3
  const determinant = dot(plan.axisX, cross(plan.axisY, plan.up))
  if (Math.abs(determinant) < 1e-8) throw new Error('Ungültige Grundrissebene.')
  return [dot(relative, cross(plan.axisY, plan.up)) / determinant, dot(relative, cross(plan.up, plan.axisX)) / determinant]
}

export function calibrationFromDistance(start: Vec3, end: Vec3, knownMeters: number, source: 'plan' | 'model'): MetricCalibration {
  const units = distance3(start, end)
  if (!validScale(knownMeters) || units < 1e-8) throw new Error('Wähle zwei unterschiedliche Punkte und gib eine positive bekannte Länge ein.')
  const scale = knownMeters / units
  if (!validScale(scale)) throw new Error('Aus diesen Werten konnte kein Maßstab berechnet werden.')
  return { metersPerUnit: scale, knownMeters, start, end, source, createdAt: new Date().toISOString() }
}

export function formatDistance(units: number, metersPerUnit: number | null | undefined) {
  const metric = validScale(metersPerUnit)
  const amount = units * (metric ? metersPerUnit : 1)
  return `${amount.toLocaleString('de-DE', { minimumFractionDigits: 2, maximumFractionDigits: metric ? 2 : 3 })} ${metric ? 'm' : 'SE'}`
}

export function getPlanBounds(plan: PlanData, measurements: SavedMeasurement[] = []): PlanBounds {
  const points: Vec2[] = [...plan.points, ...plan.walls.flatMap((wall) => [wall.a, wall.b]), ...plan.cameras.map((camera) => camera.position), ...(plan.rooms || []).flatMap((room) => [room.min, room.max]), ...measurements.flatMap((measurement) => [worldToPlan(plan, measurement.start), worldToPlan(plan, measurement.end)])]
  if (!points.length) return { minX: -1, minY: -1, maxX: 1, maxY: 1, width: 2, height: 2 }
  let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity
  for (const [x, y] of points) { minX = Math.min(minX, x); maxX = Math.max(maxX, x); minY = Math.min(minY, y); maxY = Math.max(maxY, y) }
  if (maxX - minX < 1e-6) { minX -= .5; maxX += .5 }
  if (maxY - minY < 1e-6) { minY -= .5; maxY += .5 }
  return { minX, minY, maxX, maxY, width: maxX - minX, height: maxY - minY }
}

export function roomDimensions(plan: PlanData, room: InferredRoom, metersPerUnit: number | null | undefined) {
  const du = room.max[0] - room.min[0], dv = room.max[1] - room.min[1]
  const factor = validScale(metersPerUnit) ? metersPerUnit : 1
  const width = du * Math.hypot(...plan.axisX) * factor
  const height = dv * Math.hypot(...plan.axisY) * factor
  const area = du * dv * Math.hypot(...cross(plan.axisX, plan.axisY)) * factor ** 2
  const format = (value: number) => value.toLocaleString('de-DE', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
  const unit = validScale(metersPerUnit) ? 'm' : 'SE'
  return { width, height, area, spans: `ca. ${format(width)} × ${format(height)} ${unit}`, surface: `ca. ${format(area)} ${unit}²` }
}

export function planScaleBar(plan: PlanData, targetPlanLength: number, metersPerUnit: number | null | undefined) {
  const factor = Math.hypot(...plan.axisX) * (validScale(metersPerUnit) ? metersPerUnit : 1)
  const target = Math.max(targetPlanLength * factor, 1e-12)
  const power = 10 ** Math.floor(Math.log10(target))
  const first = target / power
  const nice = (first >= 5 ? 5 : first >= 2 ? 2 : 1) * power
  return { length: nice / factor, label: `${nice.toLocaleString('de-DE', { maximumFractionDigits: 6 })} ${validScale(metersPerUnit) ? 'm' : 'SE'}` }
}

/** Draw the outer clear spans in SVG coordinates, away from the interiors. */
export function roomDimensionLines(plan: PlanData, metersPerUnit: number | null | undefined, unit: number) {
  const rooms = plan.rooms ?? []
  const top = Math.max(...rooms.map((room) => room.max[1]))
  const right = Math.max(...rooms.map((room) => room.max[0]))
  const lines: { transform: string; path: string; label: string; offset: number }[] = []
  for (const room of rooms) {
    for (const vertical of [false, true]) {
      const axis = vertical ? 1 : 0
      if (room.max[1 - axis] !== (vertical ? right : top)) continue
      const length = room.max[axis] - room.min[axis]
      if (length < unit * 76) continue
      const distance = length * Math.hypot(...(vertical ? plan.axisY : plan.axisX))
      const label = '≈ ' + formatDistance(distance, metersPerUnit)
      const transform = vertical
        ? `translate(${right + unit * 30} ${-room.max[1]}) rotate(90)`
        : `translate(${room.min[0]} ${-top - unit * 30})`
      const path = `M0 0 H${length} M0 ${-5 * unit} V${24 * unit} M${length} ${-5 * unit} V${24 * unit}`
      lines.push({ transform, path, label, offset: length / 2 })
    }
  }
  return lines
}

export function snapPlanPoint(plan: PlanData, point: Vec2, tolerance: number): { point: Vec2; kind: 'endpoint' | 'edge' | 'corner' } | null {
  if (!finite(tolerance) || tolerance <= 0) return null
  let endpoint: Vec2 | undefined
  let endpointDistance = tolerance
  for (const wall of plan.walls) for (const candidate of [wall.a, wall.b]) {
    const distance = Math.hypot(candidate[0] - point[0], candidate[1] - point[1])
    if (distance <= endpointDistance) { endpoint = candidate; endpointDistance = distance }
  }
  let corner: Vec2 | undefined
  for (const room of plan.rooms ?? []) {
    for (const x of [room.min[0], room.max[0]]) for (const y of [room.min[1], room.max[1]]) {
      const distance = Math.hypot(x - point[0], y - point[1])
      if (distance < endpointDistance) { corner = [x, y]; endpointDistance = distance }
    }
  }
  if (corner) return { point: corner, kind: 'corner' }
  if (endpoint) return { point: [...endpoint], kind: 'endpoint' }
  let closest: Vec2 | undefined
  let closestDistance = tolerance
  for (const wall of plan.walls) {
    const dx = wall.b[0] - wall.a[0], dy = wall.b[1] - wall.a[1]
    const squared = dx * dx + dy * dy
    if (squared < 1e-16) continue
    const t = Math.max(0, Math.min(1, ((point[0] - wall.a[0]) * dx + (point[1] - wall.a[1]) * dy) / squared))
    const candidate: Vec2 = [wall.a[0] + t * dx, wall.a[1] + t * dy]
    const distance = Math.hypot(candidate[0] - point[0], candidate[1] - point[1])
    if (distance <= closestDistance) { closest = candidate; closestDistance = distance }
  }
  return closest ? { point: closest, kind: 'edge' } : null
}

export function parseStoredGeometry(raw: string | null): StoredGeometry {
  const empty: StoredGeometry = { version: 1, measurements: [], calibration: null }
  if (!raw) return empty
  try {
    const value = JSON.parse(raw) as StoredGeometry
    if (value.version !== 1 || !Array.isArray(value.measurements)) return empty
    const measurements = value.measurements.filter((item) => item && typeof item.id === 'string' && typeof item.label === 'string' && isVec3(item.start) && isVec3(item.end) && distance3(item.start, item.end) > 1e-8 && ['model', 'plan'].includes(item.source) && typeof item.createdAt === 'string').slice(0, 200)
    const calibration = value.calibration
    const validCalibration = calibration && validScale(calibration.metersPerUnit) && validScale(calibration.knownMeters) && isVec3(calibration.start) && isVec3(calibration.end) && distance3(calibration.start, calibration.end) > 1e-8 && ['model', 'plan'].includes(calibration.source)
    return { version: 1, measurements, calibration: validCalibration ? calibration : null }
  } catch { return empty }
}

const escapeXml = (value: string) => value.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&apos;')

export function exportPlanSvg(plan: PlanData, options: { title: string; measurements: SavedMeasurement[]; metersPerUnit: number | null; manualCalibration: boolean }) {
  // The export omits the camera track, which can extend far beyond the rooms.
  const bounds = getPlanBounds({ ...plan, cameras: [] }, options.measurements)
  const size = Math.max(bounds.width, bounds.height)
  const pad = size * .08
  const header = size * .11
  const footer = size * .13
  const left = bounds.minX - pad, top = -bounds.maxY - pad - header
  const width = bounds.width + 2 * pad, height = bounds.height + 2 * pad + header + footer
  const font = size * .016
  const stroke = size * .002
  const scale = planScaleBar(plan, bounds.width * .2, options.metersPerUnit)
  const scaleText = validScale(options.metersPerUnit) ? options.manualCalibration ? 'Maßstab aus manuell eingegebener Referenzlänge.' : `${plan.scaleSource || 'Maßstab aus bereitgestellter Kalibrierung'}.` : 'Nicht kalibriert. SE sind Szeneneinheiten ohne metrischen Maßstab.'
  const elements = [
    `<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="${Math.round(height / width * 1200)}" viewBox="${left} ${top} ${width} ${height}">`,
    `<title>${escapeXml(options.title)} – Rekonstruierter Grundriss</title>`,
    '<desc>Aus der 3D-Rekonstruktion abgeleitete Draufsicht. Punkte zeigen rekonstruierte Geometrie, Linien automatisch abgeleitete Kanten. Lücken und nicht erfasste Bereiche sind nicht verifiziert. Kein Aufmaßplan.</desc>',
    `<rect x="${left}" y="${top}" width="${width}" height="${height}" fill="#ffffff"/>`,
    ...(plan.rooms || []).map((room) => `<rect x="${room.min[0]}" y="${-room.max[1]}" width="${room.max[0] - room.min[0]}" height="${room.max[1] - room.min[1]}" fill="#eef3fc" fill-opacity=".6" stroke="#9bacc9" stroke-width="${stroke * .6}" stroke-dasharray="${stroke * 4} ${stroke * 4}"/>`),
    `<g font-family="Arial,sans-serif" fill="#1b1d20"><text x="${bounds.minX}" y="${top + font * 2}" font-size="${font * 1.6}" font-weight="600">${escapeXml(options.title)}</text><text x="${bounds.minX}" y="${top + font * 3.8}" font-size="${font}">${escapeXml(scaleText)}</text></g>`,
    '<g fill="#aeb9ca" opacity=".32">',
    ...plan.points.map(([x, y]) => `<circle cx="${x}" cy="${-y}" r="${stroke * .55}"/>`), '</g>',
    '<g fill="none" stroke="#071b71" stroke-linecap="round">',
    ...plan.walls.map((wall) => `<line x1="${wall.a[0]}" y1="${-wall.a[1]}" x2="${wall.b[0]}" y2="${-wall.b[1]}" stroke-width="${stroke * 1.8}"${wall.confidence < .6 ? ` stroke-dasharray="${stroke * 4} ${stroke * 3}" opacity=".55"` : ''}/>`), '</g>',
  ]
  for (const [index, room] of (plan.rooms || []).entries()) {
    const metrics = roomDimensions(plan, room, options.metersPerUnit)
    const centerX = (room.min[0] + room.max[0]) / 2, centerY = -(room.min[1] + room.max[1]) / 2
    elements.push(`<g font-family="Arial,sans-serif" text-anchor="middle" fill="#53698f" stroke="#ffffff" stroke-width="${stroke * 2}" paint-order="stroke"><text x="${centerX}" y="${centerY - font * 1.3}" font-size="${font * 1.15}" font-weight="600">Raum ${index + 1}</text><text x="${centerX}" y="${centerY + font * .3}" font-size="${font * .85}">${escapeXml(metrics.spans)}</text><text x="${centerX}" y="${centerY + font * 1.7}" font-size="${font * .85}">Rechteck · ${escapeXml(metrics.surface)}</text></g>`)
  }
  for (const line of roomDimensionLines(plan, options.metersPerUnit, font / 12)) {
    elements.push(`<g transform="${line.transform}"><path d="${line.path}" fill="none" stroke="#607493" stroke-width="${stroke * .7}"/><text x="${line.offset}" y="${-font * .5}" text-anchor="middle" font-family="Arial,sans-serif" font-size="${font}" fill="#405778" stroke="#fff" stroke-width="${stroke * 2}" paint-order="stroke">${escapeXml(line.label)}</text></g>`)
  }
  for (const measurement of options.measurements) {
    const a = worldToPlan(plan, measurement.start), b = worldToPlan(plan, measurement.end)
    const label = `${measurement.label} · ${formatDistance(distance3(measurement.start, measurement.end), options.metersPerUnit)}${measurement.source === 'model' ? ' (3D)' : ''}`
    elements.push(`<g stroke="#1c71ef" fill="#1c71ef"><line x1="${a[0]}" y1="${-a[1]}" x2="${b[0]}" y2="${-b[1]}" stroke-width="${stroke}"/><circle cx="${a[0]}" cy="${-a[1]}" r="${stroke * 1.7}"/><circle cx="${b[0]}" cy="${-b[1]}" r="${stroke * 1.7}"/><text x="${(a[0] + b[0]) / 2}" y="${-(a[1] + b[1]) / 2 - font * .6}" font-family="Arial,sans-serif" font-size="${font}" text-anchor="middle" stroke="#ffffff" stroke-width="${stroke * 2}" paint-order="stroke">${escapeXml(label)}</text></g>`)
  }
  const y = -bounds.minY + pad + font
  elements.push(`<g stroke="#1b1d20" fill="none" stroke-width="${stroke}"><path d="M ${bounds.minX} ${y - font * .4} v ${font * .8} M ${bounds.minX} ${y} h ${scale.length} M ${bounds.minX + scale.length} ${y - font * .4} v ${font * .8}"/></g><g font-family="Arial,sans-serif" font-size="${font}" fill="#52525b"><text x="${bounds.minX + scale.length / 2}" y="${y - font}" text-anchor="middle">${escapeXml(scale.label)}</text><text x="${bounds.minX}" y="${y + font * 2.4}">Punkte: rekonstruierte Geometrie · Linien: abgeleitete Kanten · Gestrichelt: unsicher</text><text x="${bounds.minX}" y="${y + font * 3.8}">Lücken sind nicht verifiziert. Kein maßhaltiger Bau- oder Aufmaßplan.</text>${plan.rooms?.length ? `<text x="${bounds.minX}" y="${y + font * 5.2}">Raumbereiche sind angenäherte Rechtecke einschließlich möglicher Öffnungen, keine verifizierten Nutzflächen.</text>` : ''}</g></svg>`)
  return elements.join('\n')
}
