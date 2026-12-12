import { lazy, Suspense, useEffect, useRef, useState, type FormEvent } from 'react'
import { ArrowDownToLine, Box, Check, ChevronDown, Info, Layers3, LoaderCircle, RefreshCw, RotateCcw, Ruler, Save, Trash2, TriangleAlert, X } from 'lucide-react'
import type { ReconstructionJob } from '@/lib/reconstruction'
import { calibrationFromDistance, distance3, exportPlanSvg, formatDistance, parsePlan, parseStoredGeometry, planToWorld, roomDimensions, validScale, type PlanData, type SavedMeasurement, type StoredGeometry, type Vec2, type Vec3 } from '@/lib/geometry'
import PlanViewer from './PlanViewer'

const SplatViewer = lazy(() => import('./SplatViewer'))
const storageKey = (jobId: string) => `reonic:geometry:v1:${jobId}`
function readStored(jobId: string) {
  try { return parseStoredGeometry(localStorage.getItem(storageKey(jobId))) }
  catch { return parseStoredGeometry(null) }
}

export default function PlanWorkspace({ job }: { job: ReconstructionJob }) {
  const [tab, selectTab] = useState<'model' | 'plan'>(() =>
    new URLSearchParams(location.search).get('view') === 'plan' ? 'plan' : 'model')
  useEffect(() => {
    if (location.protocol === 'file:') return
    const url = new URL(location.href)
    url.searchParams.set('job', job.id)
    if (tab === 'plan') url.searchParams.set('view', 'plan')
    else url.searchParams.delete('view')
    history.replaceState(history.state, '', url)
  }, [tab, job.id])
  // A direct floor-plan link does not need to fetch a 200 MB PLY or allocate WebGL.
  const [modelOpened, setModelOpened] = useState(tab === 'model')
  const setTab = (next: 'model' | 'plan') => {
    if (next === 'model') setModelOpened(true)
    selectTab(next)
  }
  const [stored, setStored] = useState<StoredGeometry>(() => readStored(job.id))
  const [storageError, setStorageError] = useState(false)
  const [plan, setPlan] = useState<PlanData>()
  const [planError, setPlanError] = useState<string>()
  const [planLoading, setPlanLoading] = useState(Boolean(job.artifacts?.planUrl))
  const [retry, setRetry] = useState(0)
  const [measurementMode, setMeasurementMode] = useState(false)
  const [selection, setSelection] = useState<{ points: Vec3[]; source: 'plan' | 'model' }>({ points: [], source: 'model' })
  const [knownLength, setKnownLength] = useState('')
  const [calibrationError, setCalibrationError] = useState<string>()
  const [calibrationOpen, setCalibrationOpen] = useState(false)
  const [cameraRequest, setCameraRequest] = useState<{ index: number; requestId: number }>()
  const workspace = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (cameraRequest) workspace.current?.scrollIntoView({ block: 'start' })
  }, [cameraRequest])
  const [activeCamera, setActiveCamera] = useState<number>()
  const [notice, setNotice] = useState<string>()
  const [downloadError, setDownloadError] = useState<string>()
  const noticeTimer = useRef<ReturnType<typeof setTimeout> | null>(null)
  const planUrl = job.artifacts?.planUrl
  const metersPerUnit = stored.calibration?.metersPerUnit ?? (validScale(plan?.metersPerUnit) ? plan.metersPerUnit : null)
  const distance = selection.points.length === 2 ? distance3(selection.points[0], selection.points[1]) : null

  useEffect(() => {
    if (!planUrl) return
    const abort = new AbortController()
    let timer: ReturnType<typeof setTimeout>
    const load = async () => {
      if (!abort.signal.aborted) setPlanLoading(true)
      try {
        const response = await fetch(planUrl, { signal: AbortSignal.any([abort.signal, AbortSignal.timeout(15000)]) })
        if (!response.ok) throw new Error(response.status === 404 ? 'Der Grundriss wird noch vorbereitet.' : `Grundriss nicht erreichbar (HTTP ${response.status}).`)
        const data = parsePlan(await response.json())
        if (!abort.signal.aborted) { setPlan(data); setPlanError(undefined) }
      } catch (reason) {
        if (!abort.signal.aborted) { setPlanError(reason instanceof Error ? reason.message : 'Der Grundriss konnte nicht geladen werden.'); timer = setTimeout(() => void load(), 8000) }
      } finally { if (!abort.signal.aborted) setPlanLoading(false) }
    }
    void load()
    return () => { abort.abort(); clearTimeout(timer) }
  }, [planUrl, retry, job.updatedAt])
  useEffect(() => () => { if (noticeTimer.current) clearTimeout(noticeTimer.current) }, [])

  const persist = (next: StoredGeometry) => {
    setStored(next)
    try { localStorage.setItem(storageKey(job.id), JSON.stringify(next)); setStorageError(false) }
    catch { setStorageError(true) }
  }
  const announce = (message: string) => {
    setNotice(message)
    if (noticeTimer.current) clearTimeout(noticeTimer.current)
    noticeTimer.current = setTimeout(() => setNotice(undefined), 4500)
  }
  const addPoint = (point: Vec3, source: 'plan' | 'model') => {
    setSelection((current) => ({ source, points: current.source === source && current.points.length === 1 ? [current.points[0], point] : [point] }))
    setCalibrationError(undefined)
    setNotice(undefined)
  }
  const clearSelection = () => { setSelection({ points: [], source: tab === 'plan' ? 'plan' : 'model' }); setCalibrationError(undefined); setKnownLength('') }
  const selectCamera = (index: number) => {
    setCameraRequest((current) => ({ index, requestId: (current?.requestId ?? 0) + 1 }))
    setActiveCamera(index)
    setTab('model')
    setMeasurementMode(false)
  }
  const saveMeasurement = () => {
    if (selection.points.length !== 2 || !distance || distance < 1e-8) return
    if (stored.measurements.length >= 200) { announce('Es sind bereits 200 Strecken gespeichert. Entferne eine Strecke, bevor du weitere speicherst.'); return }
    const serial = Math.max(0, ...stored.measurements.map((item) => Number(item.label.match(/^Maß (\d+)$/)?.[1]) || 0)) + 1
    const measurement: SavedMeasurement = { id: crypto.randomUUID(), start: selection.points[0], end: selection.points[1], label: `Maß ${serial}`, source: selection.source, createdAt: new Date().toISOString() }
    persist({ ...stored, measurements: [...stored.measurements, measurement] })
    clearSelection()
    announce(`${measurement.label} gespeichert.`)
  }
  const calibrate = (event: FormEvent) => {
    event.preventDefault()
    if (selection.points.length !== 2) { setCalibrationError('Wähle zuerst zwei Punkte mit einer bekannten realen Entfernung.'); return }
    const knownMeters = Number(knownLength.trim().replace(',', '.'))
    try {
      const calibration = calibrationFromDistance(selection.points[0], selection.points[1], knownMeters, selection.source)
      persist({ ...stored, calibration })
      setCalibrationError(undefined)
      setCalibrationOpen(false)
      announce('Manueller Maßstab gespeichert. Alle Strecken werden jetzt in Metern angezeigt.')
    } catch (reason) { setCalibrationError(reason instanceof Error ? reason.message : 'Die Referenzlänge ist ungültig.') }
  }
  const download = () => {
    if (!plan) return
    try {
      const included = [...stored.measurements]
      if (selection.points.length === 2 && !included.some((item) => distance3(item.start, selection.points[0]) < 1e-8 && distance3(item.end, selection.points[1]) < 1e-8)) included.push({ id: 'selection', start: selection.points[0], end: selection.points[1], label: 'Auswahl', source: selection.source, createdAt: new Date().toISOString() })
      const svg = exportPlanSvg(plan, { title: job.title, measurements: included, metersPerUnit, manualCalibration: Boolean(stored.calibration) })
      const url = URL.createObjectURL(new Blob([svg], { type: 'image/svg+xml;charset=utf-8' }))
      const link = document.createElement('a')
      link.href = url
      link.download = `${job.title.replace(/[^\p{L}\p{N}\-_. ]/gu, '').trim() || 'Aufnahme'}-grundriss.svg`
      link.click()
      setTimeout(() => URL.revokeObjectURL(url), 10000)
      setDownloadError(undefined)
    } catch { setDownloadError('Der Grundriss konnte nicht exportiert werden. Bitte versuche es erneut.') }
  }

  return <div className="plan-workspace" ref={workspace}>
    <div className="scene-view-switcher"><div role="tablist" aria-label="Ansicht der Rekonstruktion"><button type="button" role="tab" id={`model-tab-${job.id}`} aria-controls={`model-panel-${job.id}`} aria-selected={tab === 'model'} className={tab === 'model' ? 'selected' : ''} onClick={() => setTab('model')}><Box size={16} />3D-Ansicht</button><button type="button" role="tab" id={`plan-tab-${job.id}`} aria-controls={`plan-panel-${job.id}`} aria-selected={tab === 'plan'} className={tab === 'plan' ? 'selected' : ''} onClick={() => setTab('plan')}><Layers3 size={16} />Grundriss{!plan && planLoading && <LoaderCircle size={12} className="spin" />}</button></div><button type="button" className="plan-export-button" onClick={download} disabled={!plan}><ArrowDownToLine size={14} />SVG exportieren</button></div>
    <div id={`model-panel-${job.id}`} role="tabpanel" aria-labelledby={`model-tab-${job.id}`} hidden={tab !== 'model'}>
      {modelOpened && job.artifacts?.splatUrl && <Suspense fallback={<div className="viewer-placeholder"><LoaderCircle size={26} className="spin" /><p>3D-Viewer wird geladen …</p></div>}><SplatViewer lidar={job.source?.tracking === 'lidar'} url={job.artifacts.splatUrl} fileName={`model.${job.artifacts.splatFormat ?? 'ply'}`} sceneUrl={job.artifacts.sceneUrl} surfaceUrl={job.artifacts.surfaceUrl} view={job.view} visible={tab === 'model'} measurementMode={measurementMode} measurementPoints={selection.points} onMeasurePoint={(point) => addPoint(point, 'model')} onMeasurementModeChange={setMeasurementMode} metersPerUnit={metersPerUnit} measurements={stored.measurements} cameraRequest={cameraRequest} onCameraChange={setActiveCamera} /></Suspense>}
    </div>
    <div id={`plan-panel-${job.id}`} role="tabpanel" aria-labelledby={`plan-tab-${job.id}`} hidden={tab !== 'plan'}>
      {plan ? <PlanViewer plan={plan} lidar={job.source?.tracking === 'lidar'} measurements={stored.measurements} points={selection.points} selectionSource={selection.source} metersPerUnit={metersPerUnit} measurementMode={measurementMode} activeCamera={activeCamera} onPoint={(point: Vec2) => addPoint(planToWorld(plan, point), 'plan')} onSegment={(start, end) => { setSelection({ source: 'plan', points: [planToWorld(plan, start), planToWorld(plan, end)] }); setCalibrationError(undefined) }} onCamera={selectCamera} onMeasurementModeChange={setMeasurementMode} /> : <div className="plan-empty"><Layers3 size={32} /><h3>{planLoading ? 'Grundriss wird geladen' : planError ? 'Grundriss noch nicht verfügbar' : 'Noch kein Grundriss vorhanden'}</h3><p>{planError || 'Sobald die automatisch abgeleiteten Grundrissdaten vorliegen, erscheinen sie hier. Die 3D-Ansicht bleibt verfügbar.'}</p>{planUrl && <button className="secondary-button" type="button" onClick={() => setRetry((value) => value + 1)}><RefreshCw size={14} />Erneut laden</button>}</div>}
    </div>
    {tab === 'plan' && Boolean(plan?.rooms?.length) && <section className="inferred-rooms"><div className="inferred-rooms-heading"><h3>Abgeleitete Raumbereiche</h3><span>Vorläufige Rechteckgrenzen</span></div><div className="room-card-grid">{plan?.rooms?.map((room, index) => {
      const metrics = roomDimensions(plan, room, metersPerUnit)
      return <button type="button" className="room-card" key={room.id} onClick={() => selectCamera(room.cameraIndex)} aria-label={`Raum ${index + 1}, ${metrics.surface}, in 3D öffnen`}><span><Layers3 size={15} />Raum {index + 1}</span><strong>{metrics.spans}</strong><small>Rechteck · {metrics.surface}</small><em>In 3D öffnen <ChevronDown size={12} /></em></button>
    })}</div><p><Info size={14} />Die Rechtecke werden aus beobachteten Kanten abgeleitet und können Öffnungen einschließen. Sie beschreiben keine verifizierten Nutzflächen.</p></section>}
    {tab === 'plan' && <div className="plan-evidence"><div className="plan-legend"><span><i className="legend-dots" />Rekonstruierte Punkte</span><span><i className="legend-wall" />Abgeleitete Kante</span><span><i className="legend-uncertain" />Unsichere Kante</span></div><p><Info size={14} />Eine Projektion der erfassten Geometrie, kein verifizierter Bauplan. Lücken sind offen; Möbel, Fassaden und verschiedene Ebenen können sich überlagern.</p>{plan?.warnings.length ? <details><summary>Hinweise zur Ableitung<ChevronDown size={13} /></summary><ul>{plan.warnings.map((warning, index) => <li key={index}>{warning}</li>)}</ul></details> : null}</div>}
    <section className="measurement-panel" aria-label="Strecken und Maßstab">
      <div className="measurement-heading"><div><Ruler size={18} /><h3>Strecken & Maßstab</h3></div><span className={`scale-badge ${metersPerUnit ? 'calibrated' : ''}`}>{metersPerUnit ? stored.calibration ? 'Manuell kalibriert' : 'Kalibriert' : 'Nicht kalibriert'}</span></div>
      <div className="measurement-current"><div className="measurement-value"><span>{selection.points.length === 0 ? 'Zwei Punkte wählen' : selection.points.length === 1 ? 'Zweiten Punkt wählen' : selection.source === 'plan' ? 'Strecke in der Grundrissebene' : 'Räumliche 3D-Strecke'}</span><strong>{distance == null ? '—' : formatDistance(distance, metersPerUnit)}</strong></div><div className="measurement-actions"><button className={measurementMode ? 'secondary-button active' : 'secondary-button'} type="button" onClick={() => setMeasurementMode(!measurementMode)} aria-pressed={measurementMode}><Ruler size={15} />{measurementMode ? 'Messen aktiv' : 'Strecke messen'}</button><button className="secondary-button" type="button" onClick={saveMeasurement} disabled={distance == null || distance < 1e-8}><Save size={14} />Speichern</button><button className="icon-button" type="button" onClick={clearSelection} disabled={!selection.points.length} aria-label="Ausgewählte Messpunkte löschen"><X size={16} /></button></div></div>
      <p className="measurement-guidance">{measurementMode ? tab === 'model' ? 'Klicke zwei sichtbare Oberflächen an. Unsichere Treffer werden verworfen. Ein dritter Punkt beginnt eine neue Strecke.' : 'Klicke zwei Punkte im Grundriss an. Die Strecke liegt in der abgeleiteten Ebene; Höhenunterschiede werden nicht gemessen.' : 'Messpunkte bleiben mit dem Modell verbunden. Gespeicherte Strecken und dein Maßstab bleiben für diese Aufnahme in diesem Browser erhalten.'}</p>
      <div className="calibration-strip"><div><Info size={15} /><p>{metersPerUnit ? stored.calibration ? `Referenz: ${stored.calibration.knownMeters.toLocaleString('de-DE', { maximumFractionDigits: 4 })} m, manuell eingegeben. Der Maßstab macht die Rekonstruktion nicht zu einem verlässlichen Aufmaß.` : `${plan?.scaleSource || 'Maßstab aus den bereitgestellten Szenendaten'}. Geometrie und Abdeckung vor Ort prüfen.` : 'SE sind Szeneneinheiten. Für Meterangaben brauchst du eine bekannte, vor Ort gemessene Referenzlänge.'}</p></div><button type="button" onClick={() => setCalibrationOpen(!calibrationOpen)}>{metersPerUnit ? 'Maßstab bearbeiten' : 'Mit Referenz kalibrieren'}<ChevronDown size={14} /></button></div>
      {calibrationOpen && <form className="calibration-form" onSubmit={calibrate}><div><label htmlFor={`known-length-${job.id}`}>Reale Länge der ausgewählten Strecke</label><p>Nutze eine möglichst lange, eindeutig erkennbare Referenz. Bei Grundrisspunkten muss die Referenz horizontal in der Planebene liegen.</p></div><div className="calibration-entry"><div className="length-input"><input id={`known-length-${job.id}`} type="text" inputMode="decimal" value={knownLength} onChange={(event) => setKnownLength(event.target.value)} placeholder="z. B. 3,50" autoComplete="off" /><span>m</span></div><button type="submit" className="primary-button" disabled={distance == null || distance < 1e-8}>Maßstab übernehmen</button>{stored.calibration && <button type="button" className="text-button" onClick={() => { persist({ ...stored, calibration: null }); setCalibrationError(undefined); announce('Manuelle Kalibrierung entfernt.') }}><RotateCcw size={13} />Zurücksetzen</button>}</div>{calibrationError && <p className="inline-error" role="alert">{calibrationError}</p>}</form>}
      {stored.measurements.length > 0 && <div className="saved-measurements"><div className="saved-measurements-heading"><span>Gespeicherte Strecken <strong>{stored.measurements.length}</strong></span><button type="button" onClick={() => { persist({ ...stored, measurements: [] }); announce('Gespeicherte Strecken entfernt.') }}>Alle entfernen</button></div>{stored.measurements.map((item) => <div key={item.id} className="saved-measurement"><button type="button" className="saved-measurement-select" onClick={() => { setSelection({ points: [item.start, item.end], source: item.source }); setTab(item.source === 'plan' && plan ? 'plan' : 'model') }}><span>{item.label}</span><small>{item.source === 'plan' ? 'Grundrissebene' : '3D-Strecke'}</small><strong>{formatDistance(distance3(item.start, item.end), metersPerUnit)}</strong></button><button type="button" className="icon-button" aria-label={`${item.label} entfernen`} onClick={() => persist({ ...stored, measurements: stored.measurements.filter((other) => other.id !== item.id) })}><Trash2 size={14} /></button></div>)}</div>}
      {notice && <p className="measurement-notice" role="status"><Check size={14} />{notice}</p>}
      {storageError && <p className="inline-error" role="alert"><TriangleAlert size={14} />Der Browser konnte die Messungen nicht dauerhaft speichern. Sie gelten nur für diese Sitzung.</p>}
      {downloadError && <p className="inline-error" role="alert">{downloadError}</p>}
    </section>
    <div className="scene-footnote"><Info size={15} /><span>Visuelle Rekonstruktion · {metersPerUnit ? stored.calibration ? 'Manuellen Maßstab und Geometrie vor Ort prüfen' : 'Maßstab und Geometrie vor Ort prüfen' : 'Kein kalibrierter Maßstab'} · Verdeckte Bereiche sind nicht verifiziert.</span></div>
  </div>
}
