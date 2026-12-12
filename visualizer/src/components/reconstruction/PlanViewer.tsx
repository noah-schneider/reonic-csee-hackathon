import { useCallback, useEffect, useId, useLayoutEffect, useMemo, useRef, useState, type PointerEvent as ReactPointerEvent } from 'react'
import { Camera, Focus, Hand, House, Minus, Plus, Ruler } from 'lucide-react'
import { distance3, formatDistance, getPlanBounds, planScaleBar, planToWorld, roomDimensionLines, roomDimensions, snapPlanPoint, worldToPlan, type PlanData, type SavedMeasurement, type Vec2, type Vec3 } from '@/lib/geometry'

type ViewBox = { x: number; y: number; width: number; height: number }
function fittedView(plan: PlanData, measurements: SavedMeasurement[], focusRooms = false): ViewBox {
  const roomsOnly = focusRooms && Boolean(plan.rooms?.length)
  const bounds = roomsOnly
    ? getPlanBounds({ ...plan, cameras: [], points: [], walls: [] }, measurements)
    : getPlanBounds(plan, measurements)
  const pad = Math.max(bounds.width, bounds.height) * (roomsOnly ? .22 : .1)
  return { x: bounds.minX - pad, y: -bounds.maxY - pad, width: bounds.width + 2 * pad, height: bounds.height + 2 * pad }
}

export default function PlanViewer({ plan, lidar, measurements, points, selectionSource, metersPerUnit, measurementMode, activeCamera, onPoint, onSegment, onCamera, onMeasurementModeChange }: {
  plan: PlanData
  lidar?: boolean
  measurements: SavedMeasurement[]
  points: Vec3[]
  selectionSource: 'plan' | 'model'
  metersPerUnit: number | null
  measurementMode: boolean
  activeCamera?: number
  onPoint: (point: Vec2) => void
  onSegment: (start: Vec2, end: Vec2) => void
  onCamera: (index: number) => void
  onMeasurementModeChange: (active: boolean) => void
}) {
  const svgRef = useRef<SVGSVGElement>(null)
  const [view, setView] = useState<ViewBox>(() => fittedView(plan, measurements, true))
  const [showCameras, setShowCameras] = useState(!plan.rooms?.length)
  const [showPoints, setShowPoints] = useState(!plan.rooms?.length || Boolean(lidar))
  const [viewport, setViewport] = useState({ width: 800, height: 520 })
  useLayoutEffect(() => {
    const svg = svgRef.current
    if (!svg) return
    const resize = new ResizeObserver(([entry]) => {
      const { width, height } = entry.contentRect
      if (width && height) setViewport({ width, height })
    })
    resize.observe(svg)
    return () => resize.disconnect()
  }, [])
  const [showOptions, setShowOptions] = useState(false)
  const [snapping, setSnapping] = useState(true)
  const [wallLengths, setWallLengths] = useState(false)
  const [lastSnap, setLastSnap] = useState<string>()
  const viewRef = useRef(view)
  useLayoutEffect(() => { viewRef.current = view }, [view])
  const pointer = useRef<{ id: number; x: number; y: number; view: ViewBox; unit: number; moved: boolean } | null>(null)
  const patternId = `plan-grid-${useId().replace(/:/g, '')}`
  const extent = useMemo(() => Math.max(getPlanBounds(plan).width, getPlanBounds(plan).height), [plan])
  const pointPath = useMemo(() => {
    const stride = Math.max(1, Math.ceil(plan.points.length / 16000))
    return plan.points.filter((_, index) => index % stride === 0).map(([x, y]) => `M${x} ${-y}h${extent * .00001}`).join(' ')
  }, [plan, extent])
  const unitsPerPixel = Math.max(view.width / viewport.width, view.height / viewport.height)
  const grid = planScaleBar(plan, view.width / 9, metersPerUnit).length
  const scaleBar = planScaleBar(plan, view.width * .15, metersPerUnit)
  const visibleCameras = useMemo(() => {
    if (!showCameras || measurementMode) return []
    const chosen = plan.cameras.filter((camera) => camera.index === activeCamera)
    for (const camera of plan.cameras) {
      const [x, y] = camera.position
      if (!chosen.some(({ position }) => Math.hypot(x - position[0], y - position[1]) < 24 * unitsPerPixel)) {
        chosen.push(camera)
      }
    }
    return chosen
  }, [plan, activeCamera, showCameras, measurementMode, unitsPerPixel])
  const roomLabels = useMemo(() => {
    if (measurementMode) return []
    const segments = [...measurements.map((item) => [worldToPlan(plan, item.start), worldToPlan(plan, item.end)]), ...(points.length === 2 ? [[worldToPlan(plan, points[0]), worldToPlan(plan, points[1])]] : [])]
    return (plan.rooms || []).map((room, index) => ({ room, index })).filter(({ room }) => {
      const x = (room.min[0] + room.max[0]) / 2, y = (room.min[1] + room.max[1]) / 2
      const halfWidth = Math.min(unitsPerPixel * 73, (room.max[0] - room.min[0]) * .44)
      const halfHeight = unitsPerPixel * 34
      if (room.max[0] - room.min[0] < halfWidth * 2.2 || room.max[1] - room.min[1] < halfHeight * 2.2) return false
      if (visibleCameras.some((camera) => Math.abs(camera.position[0] - x) < halfWidth && Math.abs(camera.position[1] - y) < halfHeight)) return false
      return !segments.some(([a, b]) => Math.max(a[0], b[0]) >= x - halfWidth && Math.min(a[0], b[0]) <= x + halfWidth && Math.max(a[1], b[1]) >= y - halfHeight && Math.min(a[1], b[1]) <= y + halfHeight)
    })
  }, [plan, measurements, points, visibleCameras, measurementMode, unitsPerPixel])
  const worldPoint = (clientX: number, clientY: number) => {
    const matrix = svgRef.current?.getScreenCTM()
    if (!matrix) return undefined
    return new DOMPoint(clientX, clientY).matrixTransform(matrix.inverse())
  }
  const zoom = useCallback((factor: number, anchor?: { x: number; y: number }) => setView((current) => {
    const width = Math.max(extent * .015, Math.min(extent * 12, current.width * factor))
    const ratio = width / current.width
    const center = anchor || { x: current.x + current.width / 2, y: current.y + current.height / 2 }
    return { x: center.x + (current.x - center.x) * ratio, y: center.y + (current.y - center.y) * ratio, width, height: current.height * ratio }
  }), [extent])
  useEffect(() => {
    const svg = svgRef.current
    if (!svg) return
    const wheel = (event: WheelEvent) => {
      event.preventDefault()
      const matrix = svg.getScreenCTM()
      if (!matrix) return
      const anchor = new DOMPoint(event.clientX, event.clientY).matrixTransform(matrix.inverse())
      zoom(Math.exp(Math.max(-.35, Math.min(.35, event.deltaY * .0015))), anchor)
    }
    svg.addEventListener('wheel', wheel, { passive: false })
    return () => svg.removeEventListener('wheel', wheel)
  }, [zoom])
  const pointerDown = (event: ReactPointerEvent<SVGSVGElement>) => {
    if (event.button !== 0 && event.button !== 1) return
    if (showOptions) setShowOptions(false)
    const matrix = event.currentTarget.getScreenCTM()
    if (!matrix) return
    pointer.current = { id: event.pointerId, x: event.clientX, y: event.clientY, view: viewRef.current, unit: 1 / matrix.a, moved: false }
    event.currentTarget.setPointerCapture(event.pointerId)
  }
  const pointerMove = (event: ReactPointerEvent<SVGSVGElement>) => {
    const drag = pointer.current
    if (!drag || drag.id !== event.pointerId) return
    const dx = event.clientX - drag.x, dy = event.clientY - drag.y
    if (Math.hypot(dx, dy) > 4) drag.moved = true
    if (drag.moved) setView({ ...drag.view, x: drag.view.x - dx * drag.unit, y: drag.view.y - dy * drag.unit })
  }
  const pointerUp = (event: ReactPointerEvent<SVGSVGElement>) => {
    const drag = pointer.current
    pointer.current = null
    if (!drag || drag.id !== event.pointerId || drag.moved || !measurementMode) return
    const point = worldPoint(event.clientX, event.clientY)
    if (point) {
      const position: Vec2 = [point.x, -point.y]
      const matrix = svgRef.current?.getScreenCTM()
      const snapped = snapping && matrix ? snapPlanPoint(plan, position, 8 / Math.abs(matrix.a)) : null
      onPoint(snapped?.point || position)
      setLastSnap(snapped?.kind === 'corner' ? 'An geschätzter Raumecke eingerastet' : snapped ? snapped.kind === 'endpoint' ? 'Punkt am Kantenende eingerastet' : 'Punkt auf Kante eingerastet' : 'Freier Punkt in der Grundrissebene')
    }
  }
  const renderMeasurement = (start: Vec3, end: Vec3, label: string, key: string, draft = false) => {
    const a = worldToPlan(plan, start), b = worldToPlan(plan, end)
    return <g key={key} className={draft ? 'plan-measurement draft' : 'plan-measurement'} pointerEvents="none">
      <line x1={a[0]} y1={-a[1]} x2={b[0]} y2={-b[1]} strokeWidth={unitsPerPixel * 2} strokeDasharray={draft ? `${unitsPerPixel * 6} ${unitsPerPixel * 3}` : undefined} />
      {[a, b].map(([x, y], i) => <circle key={i} cx={x} cy={-y} r={unitsPerPixel * 4} strokeWidth={unitsPerPixel * 2} />)}
      <text x={(a[0] + b[0]) / 2} y={-(a[1] + b[1]) / 2 - unitsPerPixel * 9} fontSize={unitsPerPixel * 12} strokeWidth={unitsPerPixel * 4} textAnchor="middle">{label}</text>
    </g>
  }
  return <div className={`plan-viewer ${measurementMode ? 'is-measuring' : ''}`}>
    <svg ref={svgRef} className="plan-svg" viewBox={`${view.x} ${view.y} ${view.width} ${view.height}`} aria-label="Aus der Rekonstruktion abgeleiteter Grundriss mit Kamerapositionen" onPointerDown={pointerDown} onPointerMove={pointerMove} onPointerUp={pointerUp} onPointerCancel={() => { pointer.current = null }}>
      <defs><pattern id={patternId} width={grid} height={grid} patternUnits="userSpaceOnUse"><path d={`M ${grid} 0 L 0 0 0 ${grid}`} fill="none" stroke="#e9edf4" strokeWidth={unitsPerPixel * .8} /></pattern></defs>
      <rect x={view.x} y={view.y} width={view.width} height={view.height} fill={`url(#${patternId})`} />
      <g pointerEvents="none">{plan.rooms?.map((room, i) => <rect key={room.id} x={room.min[0]} y={-room.max[1]} width={room.max[0] - room.min[0]} height={room.max[1] - room.min[1]} fill={i % 2 ? '#e5f4f3' : '#e5eefe'} fillOpacity=".82" stroke="#7692bf" strokeWidth={unitsPerPixel * 1.5} strokeDasharray={`${unitsPerPixel * 5} ${unitsPerPixel * 5}`} />)}</g>
      {showPoints && <path d={pointPath} fill="none" stroke="#8298b6" strokeOpacity=".74" strokeWidth={unitsPerPixel * 1.8} strokeLinecap="round" pointerEvents="none" />}
      <g fill="none" strokeLinecap="round" pointerEvents={measurementMode ? 'none' : undefined}>{plan.walls.map((wall, index) => {
        const label = formatDistance(distance3(planToWorld(plan, wall.a), planToWorld(plan, wall.b)), metersPerUnit)
        return <g key={index} className={!measurementMode ? 'plan-wall-selectable' : ''} role={!measurementMode ? 'button' : undefined} tabIndex={!measurementMode ? 0 : undefined} aria-label={`Abgeleitete Kante ${index + 1} als Strecke auswählen: ${label}`} onPointerDown={(event) => { if (!measurementMode) event.stopPropagation() }} onClick={() => { if (!measurementMode) onSegment(wall.a, wall.b) }} onKeyDown={(event) => { if (!measurementMode && (event.key === 'Enter' || event.key === ' ')) { event.preventDefault(); onSegment(wall.a, wall.b) } }}>
          <title>{`Abgeleitete Kante ${index + 1} · ${label} · zum Auswählen anklicken`}</title>
          <line x1={wall.a[0]} y1={-wall.a[1]} x2={wall.b[0]} y2={-wall.b[1]} stroke="transparent" strokeWidth={unitsPerPixel * 12} />
          <line x1={wall.a[0]} y1={-wall.a[1]} x2={wall.b[0]} y2={-wall.b[1]} stroke={wall.confidence < .6 ? '#7e91b5' : '#17316f'} strokeWidth={unitsPerPixel * (wall.confidence < .6 ? 2 : 3.2)} strokeDasharray={wall.confidence < .6 ? `${unitsPerPixel * 6} ${unitsPerPixel * 5}` : undefined} pointerEvents="none" />
          {wallLengths && Math.hypot(wall.a[0] - wall.b[0], wall.a[1] - wall.b[1]) > unitsPerPixel * 45 && <text className="plan-wall-length" x={(wall.a[0] + wall.b[0]) / 2} y={-(wall.a[1] + wall.b[1]) / 2 - unitsPerPixel * 7} fontSize={unitsPerPixel * 10} textAnchor="middle" strokeWidth={unitsPerPixel * 3} pointerEvents="none">{label}</text>}
        </g>
      })}</g>
      {!showCameras && !wallLengths && <g pointerEvents="none">{roomDimensionLines(plan, metersPerUnit, unitsPerPixel).map((line, i) =>
        <g transform={line.transform} key={i}>
          <path d={line.path} stroke="#7586a1" strokeWidth={unitsPerPixel} fill="none" />
          <text x={line.offset} y={-unitsPerPixel * 7} textAnchor="middle" fill="#415879" fontSize={unitsPerPixel * 12} fontWeight="500" stroke="#fbfcfe" strokeWidth={unitsPerPixel * 3} paintOrder="stroke">{line.label}</text>
        </g>)}</g>}
      <g pointerEvents="none" className="plan-room-labels">{roomLabels.map(({ room, index }) => {
        const x = (room.min[0] + room.max[0]) / 2, y = -(room.min[1] + room.max[1]) / 2
        const metrics = roomDimensions(plan, room, metersPerUnit)
        const unit = Math.min(unitsPerPixel, (room.max[0] - room.min[0]) / 158)
        return <g key={room.id} textAnchor="middle" className="plan-room-link" role="button" tabIndex={0}
          aria-label={`Raum ${index + 1} im Modell ansehen`}
          onPointerDown={(event) => event.stopPropagation()} onClick={() => onCamera(room.cameraIndex)}
          onKeyDown={(event) => { if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); onCamera(room.cameraIndex) } }}>
          <rect x={x - unit * 73} y={y - unit * 34} width={unit * 146} height={unit * 68} rx={unit * 10} fill="#ffffff" fillOpacity=".95" strokeWidth={unit} />
          <text x={x} y={y - unit * 13} fontSize={unit * 14} fill="#071b71" fontWeight="600">Raum {index + 1}</text>
          <text x={x} y={y + unit * 5} fontSize={unit * 12}>{metrics.spans}</text>
          <text x={x} y={y + unit * 22} fontSize={unit * 11}>Rechteck · {metrics.surface}</text>
        </g>
      })}</g>
      {measurements.map((item) => renderMeasurement(item.start, item.end, `${item.label} · ${formatDistance(distance3(item.start, item.end), metersPerUnit)}${item.source === 'model' ? ' (3D)' : ''}`, item.id))}
      {points.length === 2 && renderMeasurement(points[0], points[1], `${formatDistance(distance3(points[0], points[1]), metersPerUnit)}${selectionSource === 'model' ? ' (3D)' : ''}`, 'draft', true)}
      {points.length === 1 && <g pointerEvents="none">{(() => { const [x, y] = worldToPlan(plan, points[0]); return <circle cx={x} cy={-y} r={unitsPerPixel * 5} fill="#1c71ef" stroke="#fff" strokeWidth={unitsPerPixel * 2} /> })()}</g>}
      {!measurementMode && visibleCameras.map((camera) => {
        const [x, y] = camera.position
        const angle = Math.atan2(-camera.direction[1], camera.direction[0]) * 180 / Math.PI
        return <g key={camera.index} className={`plan-camera ${activeCamera === camera.index ? 'active' : ''}`} transform={`translate(${x} ${-y})`} role="button" tabIndex={0} aria-label={`Aufnahmeposition ${camera.index + 1} in 3D öffnen`} onPointerDown={(event) => event.stopPropagation()} onClick={(event) => { event.stopPropagation(); onCamera(camera.index) }} onKeyDown={(event) => { if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); onCamera(camera.index) } }}>
          <title>{`Aufnahmeposition ${camera.index + 1} – in 3D öffnen`}</title>
          <circle r={unitsPerPixel * 7} strokeWidth={unitsPerPixel * 1.5} />
          <path d={`M ${unitsPerPixel * 3} ${-unitsPerPixel * 3} L ${unitsPerPixel * 8} 0 L ${unitsPerPixel * 3} ${unitsPerPixel * 3}`} transform={`rotate(${angle})`} fill="none" strokeWidth={unitsPerPixel * 1.5} />
        </g>
      })}
      <g transform={`translate(${view.x + view.width / 2 - (viewport.width / 2 - 22) * unitsPerPixel} ${view.y + view.height / 2 + (viewport.height / 2 - 40) * unitsPerPixel})`} pointerEvents="none" className="plan-svg-scale">
        <path d={`M 0 ${-unitsPerPixel * 4} V ${unitsPerPixel * 4} M 0 0 H ${scaleBar.length} M ${scaleBar.length} ${-unitsPerPixel * 4} V ${unitsPerPixel * 4}`} fill="none" stroke="#52525b" strokeWidth={unitsPerPixel * 1.5} />
        <text x={scaleBar.length / 2} y={-unitsPerPixel * 9} fontSize={unitsPerPixel * 12} textAnchor="middle">{scaleBar.label}</text>
        <text x={0} y={unitsPerPixel * 19} fontSize={unitsPerPixel * 10}>{metersPerUnit ? 'Kalibriert' : 'Nicht kalibriert'}</text>
      </g>
    </svg>
    <div className="plan-topline"><span><LayersIcon />Rekonstruierte Draufsicht</span><span>{visibleCameras.length > 0 && visibleCameras.length < plan.cameras.length ? `${visibleCameras.length} / ` : ''}{plan.cameras.length} Kamerapositionen</span></div>
    <div className="plan-options">
      <button type="button" className="plan-layers" aria-expanded={showOptions} onClick={() => setShowOptions(current => !current)}><LayersIcon />Ebenen</button>
      <div className={showOptions ? 'plan-options-list is-open' : 'plan-options-list'}><label><input type="checkbox" checked={snapping} onChange={(event) => setSnapping(event.target.checked)} />An Kanten einrasten</label><label><input type="checkbox" checked={wallLengths} onChange={(event) => setWallLengths(event.target.checked)} />Kantenlängen anzeigen</label><label><input type="checkbox" checked={showPoints} onChange={(event) => setShowPoints(event.target.checked)} />Punktwolke anzeigen</label>
      <label><input type="checkbox" disabled={measurementMode} checked={showCameras && !measurementMode} onChange={(event) => setShowCameras(event.target.checked)} />Kameras anzeigen</label>
      </div>
      {measurementMode && lastSnap && <small role="status">{lastSnap}</small>}
    </div>
    <div className="plan-zoom-controls"><button type="button" aria-label="Grundriss vergrößern" onClick={() => zoom(.75)}><Plus size={16} /></button><button type="button" aria-label="Grundriss verkleinern" onClick={() => zoom(1.33)}><Minus size={16} /></button><button type="button" aria-label="Gesamten Grundriss einpassen" title="Gesamten Grundriss einpassen" onClick={() => setView(fittedView(plan, measurements))}><Focus size={16} /></button>{Boolean(plan.rooms?.length) && <button type="button" aria-label="Räume einpassen" title="Räume einpassen" onClick={() => setView(fittedView(plan, measurements, true))}><House size={16} /></button>}</div>
    <div className="plan-toolbar"><button type="button" className={!measurementMode ? 'selected' : ''} aria-pressed={!measurementMode} onClick={() => onMeasurementModeChange(false)}><Hand size={16} />Erkunden</button><button type="button" className={measurementMode ? 'selected' : ''} aria-pressed={measurementMode} onClick={() => onMeasurementModeChange(true)}><Ruler size={16} />Strecke messen</button></div>
    <p className="plan-help">{measurementMode ? 'Zwei Punkte wählen · Ziehen verschiebt die Ansicht · Planmaße sind horizontale Projektionen' : 'Raum oder Kamera in 3D öffnen · Kante auswählen · Ziehen zum Verschieben · Mausrad zum Zoomen'}</p>
  </div>
}

function LayersIcon() { return <Camera size={14} /> }
