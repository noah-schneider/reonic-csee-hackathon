import { useEffect, useRef, useState, type FormEvent } from 'react'
import { ArrowDownToLine, ArrowRight, ArrowUpRight, Box, Camera, Check, ChevronRight, CircleHelp, Clock3, Film, House, Image, Info, Layers3, LoaderCircle, Plus, RefreshCw, ScanLine, TriangleAlert, Upload, X } from 'lucide-react'
import { fetchReconstruction, formatBytes, isActiveJob, stageLabels, uploadReconstruction, type CaptureType, type ReconstructionHealth, type ReconstructionJob, type ReconstructionStage } from '@/lib/reconstruction'
import PlanWorkspace from './PlanWorkspace'

// Vite drops the dynamic import and all capture assets from normal builds.
const demo = import.meta.env.MODE === 'scan' ? (await import('@/lib/scanDemo')).default
  : import.meta.env.MODE === 'demo' ? (await import('@/lib/haus27')).default : undefined

const number = (value?: number | null, digits = 0) => value == null || !Number.isFinite(value) ? '–' : value.toLocaleString('de-DE', { maximumFractionDigits: digits })
const captureLabels = { interior: 'Innenraum', exterior: 'Außenansicht', mixed: 'Innen & außen' }
const statusLabels = { queued: 'Wartet', running: 'In Arbeit', complete: 'Bereit zur Prüfung', failed: 'Fehlgeschlagen', cancelled: 'Abgebrochen' }
const stages: ReconstructionStage[] = ['extracting_frames', 'estimating_cameras', 'training', 'exporting']

function safeExternalUrl(value?: string) {
  if (!value) return undefined
  try { const url = new URL(value); return ['http:', 'https:'].includes(url.protocol) ? url.href : undefined } catch { return undefined }
}

function Status({ job }: { job: ReconstructionJob }) {
  return <span className={`status-pill status-${job.status}`}>{job.status === 'running' ? <LoaderCircle size={12} className="spin" /> : job.status === 'complete' ? <Check size={12} /> : job.status === 'queued' ? <Clock3 size={12} /> : <TriangleAlert size={12} />}{statusLabels[job.status] || job.status}</span>
}

function CaptureGuide() {
  return <section className="capture-guide">
    <span className="eyebrow">Eine gute Aufnahme macht den Unterschied</span>
    <h3>Langsam bewegen.<br />Mehr Perspektiven erfassen.</h3>
    <div><span>01</span><p><strong>Um das Motiv herumgehen.</strong> Filme überlappende Ansichten. Bewege die Kamera durch den Raum, statt nur auf der Stelle zu schwenken.</p></div>
    <div><span>02</span><p><strong>Ruhig und gleichmäßig filmen.</strong> Vermeide Schnitte, Zoom und Bewegungsunschärfe. Halte Licht und Fokus möglichst konstant.</p></div>
    <div><span>03</span><p><strong>Verbindungen mit aufnehmen.</strong> Gehe langsam durch Türen und um Gebäudeecken. Glas, Spiegel und glatte Wände bleiben anspruchsvoll.</p></div>
  </section>
}

function UploadForm({ ready, lidarReady, onCreated }: { ready: boolean; lidarReady: boolean; onCreated: (job: ReconstructionJob) => void }) {
  const [file, setFile] = useState<File>()
  const lidar = Boolean(file && /\.zip$/i.test(file.name))
  const canStart = lidar ? lidarReady : ready
  const [title, setTitle] = useState('')
  const [captureType, setCaptureType] = useState<CaptureType>('exterior')
  const [preset, setPreset] = useState<'preview' | 'quality'>('quality')
  const [busy, setBusy] = useState(false)
  const [progress, setProgress] = useState<number | null>(null)
  const [error, setError] = useState<string>()
  const [dragging, setDragging] = useState(false)
  const [previewUrl, setPreviewUrl] = useState<string>()
  const [duration, setDuration] = useState<number>()
  const inputRef = useRef<HTMLInputElement>(null)
  const uploadAbort = useRef<AbortController | null>(null)
  useEffect(() => () => uploadAbort.current?.abort(), [])
  useEffect(() => {
    return () => { if (previewUrl) URL.revokeObjectURL(previewUrl) }
  }, [previewUrl])
  const pick = (next?: File) => {
    if (!next || busy) return
    setError(undefined)
    setFile(undefined)
    setPreviewUrl(undefined)
    setDuration(undefined)
    if (!/\.(mp4|mov|m4v|mkv|webm|avi|zip)$/i.test(next.name)) { setError('Wähle ein Video oder ein LiDAR-Paket (ZIP).'); return }
    if (next.size > 2 * 1024 ** 3) { setError('Die Aufnahme ist größer als 2 GB. Wähle eine kleinere Datei.'); return }
    if (!next.size) { setError('Die gewählte Datei ist leer.'); return }
    setFile(next)
    const isScan = /\.zip$/i.test(next.name)
    setPreviewUrl(isScan ? undefined : URL.createObjectURL(next))
    if (isScan) setCaptureType('interior')
    if (!title || title === file?.name.replace(/\.[^.]+$/, '')) setTitle(next.name.replace(/\.[^.]+$/, ''))
  }
  const submit = async (event: FormEvent) => {
    event.preventDefault()
    if (!file || busy || !canStart) return
    if (duration != null && (duration < 3 || duration > 1800)) { setError('Die Aufnahme muss zwischen 3 Sekunden und 30 Minuten lang sein.'); return }
    setBusy(true)
    setError(undefined)
    setProgress(0)
    const abort = new AbortController()
    uploadAbort.current = abort
    try { const job = await uploadReconstruction(file, title, captureType, preset, setProgress, abort.signal); if (!abort.signal.aborted) onCreated(job) }
    catch (reason) { if (!abort.signal.aborted) setError(reason instanceof Error ? reason.message : 'Die Aufnahme konnte nicht hochgeladen werden.') }
    finally { if (!abort.signal.aborted) setBusy(false) }
  }
  return <form className="upload-form" onSubmit={(event) => void submit(event)}>
    <div className="section-heading"><span className="icon-tile"><Upload size={19} /></span><div><h2>Neue Aufnahme</h2><p>Video für den Rundgang, LiDAR-Scan für Maße in Metern.</p></div></div>
    <input ref={inputRef} className="sr-only" type="file" accept=".mp4,.mov,.m4v,.mkv,.webm,.avi,.zip" aria-label="Video oder LiDAR-Paket auswählen" disabled={busy} onChange={(event) => { pick(event.target.files?.[0]); event.target.value = '' }} />
    <button className={`video-dropzone ${dragging ? 'is-dragging' : ''} ${file ? 'has-file' : ''}`} type="button" disabled={busy} onClick={() => inputRef.current?.click()} onDragOver={(event) => { event.preventDefault(); setDragging(true) }} onDragLeave={() => setDragging(false)} onDrop={(event) => { event.preventDefault(); setDragging(false); pick(event.dataTransfer.files[0]) }}>
      <span className="dropzone-icon">{lidar ? <ScanLine size={26} /> : <Film size={26} />}</span>
      <strong>{file ? file.name : 'Video oder LiDAR-Paket ablegen'}</strong>
      <span>{file ? `${formatBytes(file.size)} · Andere Datei wählen` : 'oder vom Computer auswählen'}</span>
      {!file && <small>Video, Polycam Raw oder RGB-D-ZIP · bis 2 GB</small>}
    </button>
    {lidar && <p className="form-footnote">Nimm in Polycam einen LiDAR-Scan mit aktivierter Entwickleroption auf und wähle „Raw Data“. Alternativ geht ein RGB-D-Paket mit capture.json.</p>}
    {previewUrl && <video className="upload-preview" src={previewUrl} controls preload="metadata" onLoadedMetadata={(event) => setDuration(event.currentTarget.duration)} />}
    <label className="field-label" htmlFor="reconstruction-title">Bezeichnung</label>
    <input id="reconstruction-title" className="text-input" placeholder="Zum Beispiel: Einfamilienhaus – Gartenansicht" value={title} onChange={(event) => setTitle(event.target.value)} maxLength={160} disabled={busy} />
    <fieldset disabled={busy}><legend className="field-label">Was ist in der Aufnahme zu sehen?</legend><div className="segmented-control">{(Object.keys(captureLabels) as CaptureType[]).map((value) => <button key={value} type="button" aria-pressed={captureType === value} className={captureType === value ? 'selected' : ''} onClick={() => setCaptureType(value)}>{captureLabels[value]}</button>)}</div></fieldset>
    <fieldset className="quality-field" disabled={busy}><legend className="field-label">Verarbeitung</legend><div className="preset-options">
      <label className={preset === 'preview' ? 'selected' : ''}><input type="radio" name="preset" checked={preset === 'preview'} onChange={() => setPreset('preview')} /><span><strong>Vorschau</strong><small>Für einen ersten Rundgang</small></span><Clock3 size={16} /></label>
      <label className={preset === 'quality' ? 'selected' : ''}><input type="radio" name="preset" checked={preset === 'quality'} onChange={() => setPreset('quality')} /><span><strong>Mehr Details</strong><small>Mehr Bilddaten, längere Berechnung</small></span><ScanLine size={16} /></label>
    </div></fieldset>
    {error && <p className="inline-error" role="alert"><TriangleAlert size={16} />{error}</p>}
    {busy && <div className="upload-progress" aria-live="polite"><div><span>{progress === 100 ? 'Aufnahme wird geprüft …' : 'Aufnahme wird übertragen …'}</span><strong>{progress == null ? '' : `${Math.round(progress)} %`}</strong></div><progress max={100} value={progress ?? undefined} aria-label="Upload-Fortschritt" /></div>}
    <button className="primary-button start-button" type="submit" disabled={!file || busy || !canStart}>{busy ? <LoaderCircle size={17} className="spin" /> : <Box size={17} />}{busy ? 'Aufnahme wird übernommen' : '3D-Rekonstruktion starten'}{!busy && <ArrowRight size={17} />}</button>
    <p className="form-footnote">3 Sekunden bis 30 Minuten. Die Verarbeitung läuft auf diesem Computer.</p>
  </form>
}

function ProcessingView({ job, onCancel, busy }: { job: ReconstructionJob; onCancel: () => void; busy: boolean }) {
  const labels = job.source?.tracking === 'lidar'
    ? { ...stageLabels, extracting_frames: 'Bildpaare prüfen', estimating_cameras: 'LiDAR-Flächen verbinden' }
    : stageLabels
  const current = stages.indexOf(job.stage)
  const failed = job.status === 'failed' || job.status === 'cancelled'
  const error = typeof job.error === 'string' ? job.error : job.error?.message
  return <div className={`processing-view ${failed ? 'processing-failed' : ''}`}>
    <div className="processing-icon">{failed ? <TriangleAlert size={30} /> : <ScanLine size={30} />}</div>
    <span className="eyebrow">{failed ? 'Verarbeitung beendet' : 'Deine Aufnahme wird rekonstruiert'}</span>
    <h2>{job.status === 'failed' ? 'Diese Aufnahme konnte nicht rekonstruiert werden.' : job.status === 'cancelled' ? 'Die Rekonstruktion wurde abgebrochen.' : labels[job.stage] || job.stage}</h2>
    <p>{error || job.message || 'Die Verarbeitung läuft. Diese Ansicht aktualisiert sich automatisch.'}</p>
    {!failed && <div className="stage-progress"><progress max={100} value={job.progress ?? undefined} aria-label="Verarbeitungsfortschritt" /><span>{job.progress == null ? 'In Arbeit' : `${Math.round(Math.max(0, Math.min(100, job.progress)))} %`}</span></div>}
    <ol className="stage-list">{stages.map((stage, index) => <li key={stage} className={index < current ? 'done' : index === current ? 'current' : ''}><span>{index < current ? <Check size={14} /> : index + 1}</span><strong>{labels[stage]}</strong>{index === current && !failed && <LoaderCircle size={14} className="spin" />}</li>)}</ol>
    {job.metrics?.iteration != null && <span className="training-detail">{number(job.metrics.iteration)} von {number(job.metrics.iterations)} Trainingsschritten</span>}
    {isActiveJob(job) && <button className="text-button" type="button" disabled={busy} onClick={onCancel}><X size={14} />Verarbeitung abbrechen</button>}
  </div>
}

function QualityEvidence({ job }: { job: ReconstructionJob }) {
  const m = job.metrics ?? {}
  const ratio = m.framesExtracted && m.framesRegistered != null ? Math.round((m.framesRegistered / m.framesExtracted) * 100) : null
  return <section className="quality-evidence panel">
    <div className="panel-heading"><div><span className="eyebrow">Nachvollziehbare Qualität</span><h3>Was wurde rekonstruiert?</h3></div><ScanLine size={20} /></div>
    <div className="metric-grid">
      <div><span>Zugeordnete Bilder</span><strong>{number(m.framesRegistered)}<small> / {number(m.framesExtracted)}</small></strong><p>{ratio == null ? 'Wird nach der Kameraausrichtung ermittelt.' : `${ratio} % der ausgewählten Bilder ausgerichtet.`}</p></div>
      <div><span>3D-Punkte</span><strong>{number(m.splatCount)}</strong><p>{m.splatCount == null ? 'Nach Abschluss der Rekonstruktion verfügbar.' : 'Trainierte Gauß-Splats in der 3D-Ansicht.'}</p></div>
      <div><span>Bildvergleich · PSNR</span><strong>{number(m.psnr, 2)}<small>{m.psnr != null ? ' dB' : ''}</small></strong><p>{m.psnr == null ? 'Noch keine Messung verfügbar.' : 'Gemessen an zurückgehaltenen Ansichten.'}</p></div>
      <div><span>Strukturvergleich · SSIM</span><strong>{number(m.ssim, 3)}</strong><p>{m.ssim == null ? 'Noch keine Messung verfügbar.' : 'Ähnlichkeit zur Aufnahme; 1 ist identisch.'}</p></div>
    </div>
    <details className="quality-details"><summary>Weitere Messwerte<ChevronRight size={14} /></summary><dl><div><dt>Kamerapositionen</dt><dd>{number(m.cameraCount)}</dd></div>{job.source?.tracking === 'lidar' ? <>
      <div><dt>LiDAR-Messpunkte</dt><dd>{number(m.lidarPoints)}</dd></div>
      <div><dt>Gültige Tiefenpixel</dt><dd>{number(m.depthSamples)}</dd></div>
      <div><dt>Tiefenabdeckung der Trainingsbilder</dt><dd>{number((m.depthCoverage ?? 0)*100, 1)} %</dd></div>
    </> : <><div><dt>Reprojektionsfehler</dt><dd>{number(m.meanReprojectionError, 3)} px</dd></div><div><dt>Mittlere Track-Länge</dt><dd>{number(m.meanTrackLength, 2)}</dd></div><div><dt>Geometrische Stützpunkte</dt><dd>{number(m.sparsePoints)}</dd></div></>}<div><dt>Zurückgehaltene Ansichten</dt><dd>{number(m.heldOutViews)}</dd></div><div><dt>Gerenderte Prüfbilder</dt><dd>{number(m.evaluationRenders)}</dd></div></dl></details>
    <p className="evidence-note"><Info size={15} />{demo && 'Die Werte stammen aus dem Training vor der SPZ-Komprimierung. '}Diese Werte bewerten die Bildrekonstruktion. Sie bestätigen weder vollständige Abdeckung noch maßhaltige Geometrie.</p>
  </section>
}

function ImageComparison({ job }: { job: ReconstructionJob }) {
  const [showRender, setShowRender] = useState(true)
  const [imageError, setImageError] = useState(false)
  if (!job.artifacts?.previewUrl || !job.artifacts.referenceUrl) return null
  return <section className="panel comparison-panel"><div className="panel-heading"><div><span className="eyebrow">Zurückgehaltene Perspektive</span><h3>Aufnahme und Ergebnis vergleichen</h3></div><Image size={20} /></div><div className="comparison-image">{imageError ? <p>Das Prüfbild konnte nicht geladen werden.</p> : <img src={showRender ? job.artifacts.previewUrl : job.artifacts.referenceUrl} alt={showRender ? 'Aus dem trainierten 3D-Modell gerenderte Prüfaufnahme' : 'Originales, für die Prüfung zurückgehaltenes Videobild'} onError={() => setImageError(true)} />}<span>{showRender ? '3D-Ansicht' : 'Originalbild'}</span></div><div className="comparison-controls"><button type="button" className={!showRender ? 'selected' : ''} aria-pressed={!showRender} onClick={() => { setShowRender(false); setImageError(false) }}>Originalbild</button><button type="button" className={showRender ? 'selected' : ''} aria-pressed={showRender} onClick={() => { setShowRender(true); setImageError(false) }}>3D-Ansicht</button></div><p>Gleiche Kameraposition, echtes Prüfbild. Prüfe Kanten, Oberflächen und fehlende Details.</p></section>
}

function SourcePanel({ job }: { job: ReconstructionJob }) {
  const sourceUrl = safeExternalUrl(job.source?.sourceUrl)
  const licenseUrl = safeExternalUrl(job.source?.licenseUrl)
  return <section className="panel source-panel"><div className="panel-heading"><h3>{job.source?.tracking === 'lidar' ? 'Farbbilder des Scans' : demo ? 'Video zum Rundgang' : 'Originalaufnahme'}</h3><Film size={18} /></div>{job.artifacts?.sourceUrl ? <video key={job.artifacts.sourceUrl} src={job.artifacts.sourceUrl} controls preload="metadata" /> : <p className="muted">Video noch nicht verfügbar.</p>}<strong className="source-name">{job.source?.name || job.source?.filename || job.title}</strong><p className="source-meta">{formatBytes(job.source?.bytes)}{job.source?.durationSeconds != null && <> · {Math.round(job.source.durationSeconds)} Sekunden</>}{job.captureType && <> · {captureLabels[job.captureType]}</>}</p>{job.source?.description && <p className="source-description">{job.source.description}</p>}{(sourceUrl || job.source?.author || job.source?.licenseNote || licenseUrl) && <div className="source-provenance">{job.source?.author && <span>Quelle: {job.source.author}</span>}<div>{sourceUrl && <a href={sourceUrl} target="_blank" rel="noreferrer">Originalquelle<ArrowUpRight size={12} /></a>}{licenseUrl && <a href={licenseUrl} target="_blank" rel="noreferrer">Lizenz<ArrowUpRight size={12} /></a>}</div>{job.source?.licenseNote && <p>{job.source.licenseNote}</p>}</div>}</section>
}

function Downloads({ job }: { job: ReconstructionJob }) {
  const links = [
    { url: job.artifacts?.splatUrl, name: demo && (job.source?.tracking === 'lidar' ? 'scan.spz' : 'haus-27.spz'), label: '3D-Modell', detail: `Gaussian Splat · ${job.artifacts?.splatFormat?.toUpperCase() ?? 'PLY'}`, icon: Box },
    { url: job.artifacts?.sceneUrl, name: demo && 'scene.json', label: 'Szenendaten', detail: 'Kameras & Messwerte · JSON', icon: Layers3 },
    { url: job.artifacts?.logUrl, label: 'Verarbeitungsprotokoll', detail: 'Ablauf & Fehlermeldungen · TXT', icon: Film },
  ]
  return <section className="panel download-panel"><div className="panel-heading"><h3>Dateien</h3><ArrowDownToLine size={18} /></div>{links.filter((link) => link.url).map(({ url, name, label, detail, icon: Icon }) => <a key={label} href={url} download={name ?? true}><span className="download-icon"><Icon size={18} /></span><span><strong>{label}</strong><small>{detail}</small></span><ArrowDownToLine size={15} /></a>)}{!links.some((link) => link.url) && <p className="muted">Nach der Verarbeitung verfügbar.</p>}</section>
}

export default function ReconstructionWorkspace() {
  const [jobs, setJobs] = useState<ReconstructionJob[]>(demo ? [demo] : [])
  const [selectedId, setSelectedId] = useState<string | undefined>(() => demo?.id || new URLSearchParams(location.search).get('job') || undefined)
  const [composing, setComposing] = useState(false)
  const [health, setHealth] = useState<ReconstructionHealth>()
  const [connectionError, setConnectionError] = useState<string>()
  const [healthError, setHealthError] = useState<string>()
  const [actionError, setActionError] = useState<string>()
  const [loading, setLoading] = useState(!demo)
  const [busy, setBusy] = useState(false)
  const [refreshKey, setRefreshKey] = useState(0)
  useEffect(() => {
    if (demo) return
    const abort = new AbortController()
    let timer: ReturnType<typeof setTimeout>
    const refresh = async () => {
      const requestSignal = () => AbortSignal.any([abort.signal, AbortSignal.timeout(10000)])
      await Promise.allSettled([
        fetchReconstruction<ReconstructionJob[]>('', { signal: requestSignal() }).then((next) => {
          if (abort.signal.aborted) return
          if (!Array.isArray(next)) throw new Error('Ungültige Aufnahmenliste')
          setJobs(next)
          setSelectedId((id) => id || next[0]?.id)
          setConnectionError(undefined)
          setLoading(false)
        }).catch(() => {
          if (!abort.signal.aborted) setConnectionError('Der lokale Rekonstruktionsdienst ist gerade nicht erreichbar. Deine bisherigen Ergebnisse bleiben gespeichert.')
        }),
        fetchReconstruction<ReconstructionHealth>('/health', { signal: requestSignal() }).then((next) => {
          if (!abort.signal.aborted) { setHealth(next); setHealthError(undefined) }
        }).catch(() => {
          if (!abort.signal.aborted) { setHealth(undefined); setHealthError('Der Verarbeitungsstatus konnte nicht geprüft werden. Die Verbindung wird automatisch erneut geprüft.') }
        }),
      ])
      if (abort.signal.aborted) return
      setLoading(false)
      timer = setTimeout(() => void refresh(), 2500)
    }
    void refresh()
    return () => { abort.abort(); clearTimeout(timer) }
  }, [refreshKey])
  const selected = jobs.find((job) => job.id === selectedId)
  const ready = health?.status === 'ok' && !connectionError
  const lidarReady = Boolean(!connectionError && health?.tools.ffmpeg && health.tools.trainer)
  const showUpload = composing || (!selected && !loading)
  const choose = (job: ReconstructionJob) => {
    setSelectedId(job.id)
    setComposing(false)
    setActionError(undefined)
    if (location.protocol === 'file:') return
    const url = new URL(location.href)
    if (selected?.id !== job.id) url.searchParams.delete('view')
    url.searchParams.set('job', job.id)
    history.replaceState(null, '', url)
  }
  const onCreated = (job: ReconstructionJob) => {
    setJobs((current) => [job, ...current.filter((other) => other.id !== job.id)])
    choose(job)
    setRefreshKey((key) => key + 1)
  }
  const action = async (name: 'cancel' | 'retry') => {
    if (!selected || busy) return
    setBusy(true)
    setActionError(undefined)
    try { const job = await fetchReconstruction<ReconstructionJob>(`/${encodeURIComponent(selected.id)}/${name}`, { method: 'POST' }); onCreated(job) }
    catch (reason) { setActionError(reason instanceof Error ? reason.message : 'Die Aktion konnte nicht ausgeführt werden.') }
    finally { setBusy(false) }
  }
  return <main className="reconstruction-workspace">
    <div className="workspace-intro"><h1>Gebäude in 3D erkunden</h1>{demo ? <span className="eyebrow">{demo.source?.tracking === 'lidar' ? 'Offline · LiDAR' : 'Demo · Haus 27'}</span> : <button className="primary-button" type="button" onClick={() => { setComposing(true); setActionError(undefined) }}><Plus size={17} />Neue Aufnahme</button>}</div>
    {(connectionError || healthError || (health && health.status !== 'ok')) && <div className="service-notice" role="status"><Info size={18} /><div><strong>{connectionError || healthError ? 'Lokale Verarbeitung nicht erreichbar' : 'Lokale Verarbeitung noch nicht bereit'}</strong><p>{connectionError || healthError || 'Vorhandene Aufnahmen bleiben verfügbar. Für LiDAR brauchst du FFmpeg und den GPU-Trainer. Für Videos müssen zusätzlich ffprobe und COLMAP bereit sein.'}</p>{health?.tools && <details><summary>Dienststatus</summary><span>{Object.entries(health.tools).map(([tool, available]) => `${tool}: ${available ? 'bereit' : 'fehlt'}`).join(' · ')}</span></details>}</div><button className="icon-button" type="button" aria-label="Verbindung erneut prüfen" onClick={() => setRefreshKey((key) => key + 1)}><RefreshCw size={17} /></button></div>}
    {actionError && <p className="inline-error action-error" role="alert"><TriangleAlert size={17} />{actionError}</p>}
    <div className="workspace-grid">
      <aside className="workspace-sidebar">
        <section className="panel job-list-panel"><div className="panel-heading"><h2>Deine Aufnahmen</h2><span className="count-badge">{jobs.length}</span></div>{loading && <p className="list-placeholder"><LoaderCircle className="spin" size={17} />Aufnahmen laden …</p>}{!loading && !jobs.length && <div className="empty-job-list"><Camera size={24} /><p>Noch keine Aufnahme.<br />Wähle deine erste Aufnahme.</p></div>}<div className="job-list">{jobs.map((job) => <button type="button" key={job.id} className={`job-card ${!composing && selectedId === job.id ? 'selected' : ''}`} aria-pressed={!composing && selectedId === job.id} onClick={() => choose(job)}><span className="job-icon">{job.captureType === 'interior' ? <Layers3 size={20} /> : <House size={20} />}</span><span className="job-card-body"><strong>{job.title || job.source?.name || 'Unbenannte Aufnahme'}</strong><span>{job.captureType ? captureLabels[job.captureType] : 'Videoaufnahme'} · {new Date(job.createdAt).toLocaleDateString('de-DE', { day: '2-digit', month: 'short' })}</span><Status job={job} /></span><ChevronRight size={15} /></button>)}</div></section>
        {selected && !showUpload ? <><SourcePanel job={selected} /><Downloads job={selected} /></> : <CaptureGuide />}
        <div className="local-processing-note"><span><Box size={15} />Auf deinem Computer</span><p>{demo ? 'Die Demo enthält das fertige Modell. Messungen bleiben in diesem Browser.' : 'Aufnahme, Training und Ergebnis bleiben in der lokalen Rekonstruktionsumgebung.'}</p></div>
      </aside>
      <div className="workspace-content">
        {showUpload ? <section className="panel new-capture-panel"><UploadForm ready={Boolean(ready)} lidarReady={lidarReady} onCreated={onCreated} /><div className="capture-explainer"><div className="explainer-symbol"><ScanLine size={42} /></div><span className="eyebrow">Aufnahme vor Ort</span><h2>Entdecke die Aufnahme<br />aus neuen Blickwinkeln.</h2><p>Für Maße in Metern lade einen LiDAR-Scan mit Farbbildern, Tiefen und Kamerapositionen hoch. Bei einem normalen Video brauchst du eine bekannte Referenzstrecke.</p><div><span><Camera size={16} />Raum erfassen</span><ChevronRight size={14} /><span><Box size={16} />3D erkunden</span></div><p className="capture-limitation"><CircleHelp size={17} />Nur aufgenommene Bereiche können rekonstruiert werden. Eine Außenaufnahme zeigt keine Innenräume.</p></div></section> : selected ? <>
          <section className="panel scene-panel"><div className="scene-heading"><div><span className="eyebrow">{selected.captureType ? captureLabels[selected.captureType] : 'Videoaufnahme'}{selected.source?.tracking === 'lidar' && ' · LiDAR'}</span><h2>{selected.title}</h2></div><div><Status job={selected} />{(selected.status === 'failed' || selected.status === 'cancelled') && <button className="secondary-button" type="button" disabled={busy || !(selected.source?.tracking === 'lidar' ? lidarReady : ready)} onClick={() => void action('retry')}><RefreshCw size={15} />Erneut versuchen</button>}</div></div>
            {selected.status === 'complete' && selected.artifacts?.splatUrl ? <PlanWorkspace key={selected.id} job={selected} /> : selected.status === 'complete' ? <div className="viewer-placeholder"><TriangleAlert size={26} /><p>Es wurde kein 3D-Modell zum Anzeigen bereitgestellt. Prüfe das Verarbeitungsprotokoll.</p></div> : <ProcessingView job={selected} onCancel={() => void action('cancel')} busy={busy} />}
            {selected.status !== 'complete' && <div className="scene-footnote"><Info size={15} /><span>{selected.source?.tracking === 'lidar' ? 'LiDAR · Maßstab aus Tiefendaten und Kameraspur' : selected.source?.tracking === 'metric' ? 'Maßstab aus metrischer Kameraspur' : 'Video ohne kalibrierten Maßstab'} · Verdeckte Bereiche bleiben ungeprüft.</span></div>}
          </section>
          {selected.warnings && selected.warnings.filter((warning) => !['UNCALIBRATED_SCALE', 'CAPTURED_SURFACES_ONLY'].includes(warning.code)).length > 0 && <section className="warning-panel"><h3><TriangleAlert size={18} />Vor der Verwendung prüfen</h3>{selected.warnings.filter((warning) => !['UNCALIBRATED_SCALE', 'CAPTURED_SURFACES_ONLY'].includes(warning.code)).map((warning, index) => <div key={`${warning.code}-${index}`}><p>{warning.message}</p>{warning.action && <strong>{warning.action}</strong>}</div>)}</section>}
          <QualityEvidence job={selected} />
          <ImageComparison key={selected.id} job={selected} />
          <div className="mobile-evidence"><SourcePanel job={selected} /><Downloads job={selected} /></div>
        </> : <div className="viewer-placeholder"><LoaderCircle className="spin" size={26} /><p>Arbeitsbereich laden …</p></div>}
      </div>
    </div>
  </main>
}
