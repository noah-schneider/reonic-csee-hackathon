export const RECONSTRUCTION_API = '/api/v1/reconstructions'

export type CaptureType = 'interior' | 'exterior' | 'mixed'
export type JobStatus = 'queued' | 'running' | 'complete' | 'failed' | 'cancelled'
export type ReconstructionStage = 'queued' | 'extracting_frames' | 'estimating_cameras' | 'training' | 'exporting' | 'complete'
export type Vector3Tuple = [number, number, number]

export interface ReconstructionJob {
  id: string
  title: string
  captureType?: CaptureType
  preset?: 'preview' | 'quality'
  status: JobStatus
  stage: ReconstructionStage
  progress: number | null
  message?: string
  createdAt: string
  updatedAt?: string
  source?: { tracking?: 'metric' | 'lidar'; device?: string; name?: string; filename?: string; bytes?: number; durationSeconds?: number; sha256?: string; sourceUrl?: string; author?: string; licenseUrl?: string; licenseNote?: string; description?: string }
  metrics?: {
    framesExtracted?: number | null
    framesRegistered?: number | null
    cameraCount?: number | null
    splatCount?: number | null
    iteration?: number | null
    iterations?: number | null
    psnr?: number | null
    ssim?: number | null
    meanReprojectionError?: number | null
    meanTrackLength?: number | null
    sparsePoints?: number | null
    lidarPoints?: number
    depthCoverage?: number
    depthViews?: number
    depthSamples?: number
    heldOutViews?: number | null
    evaluationRenders?: number | null
  }
  warnings?: Array<{ code: string; message: string; action?: string }>
  artifacts?: { splatUrl?: string; splatFormat?: 'ply' | 'spz'; sceneUrl?: string; sourceUrl?: string; previewUrl?: string; referenceUrl?: string; logUrl?: string; planUrl?: string; surfaceUrl?: string }
  view?: { position: Vector3Tuple; target: Vector3Tuple; up?: Vector3Tuple; fov?: number; aspect?: number }
  error?: { message?: string; stage?: string } | string | null
}

export interface ReconstructionHealth {
  status: 'ok' | 'unavailable'
  tools: { ffmpeg: boolean; ffprobe: boolean; colmap: boolean; trainer: boolean }
  gpu?: unknown
}

export const stageLabels: Record<ReconstructionStage, string> = {
  queued: 'Wartet auf Verarbeitung',
  extracting_frames: 'Videobilder auswählen',
  estimating_cameras: 'Kamerapositionen berechnen',
  training: '3D-Ansicht rekonstruieren',
  exporting: 'Ergebnis vorbereiten',
  complete: 'Rekonstruktion abgeschlossen',
}

export function isActiveJob(job: ReconstructionJob) {
  return job.status === 'queued' || job.status === 'running'
}

export function formatBytes(bytes?: number) {
  if (bytes == null || !Number.isFinite(bytes)) return '–'
  if (bytes >= 1024 ** 3) return `${(bytes / 1024 ** 3).toLocaleString('de-DE', { maximumFractionDigits: 1 })} GB`
  return `${(bytes / 1024 ** 2).toLocaleString('de-DE', { maximumFractionDigits: 1 })} MB`
}

export async function fetchReconstruction<T>(path = '', options?: RequestInit): Promise<T> {
  const response = await fetch(`${RECONSTRUCTION_API}${path}`, options)
  const body = await response.json().catch(() => null)
  if (!response.ok) throw new Error(body?.detail || body?.message || `Der Rekonstruktionsdienst antwortet mit HTTP ${response.status}.`)
  return body as T
}

export function uploadReconstruction(
  file: File,
  title: string,
  captureType: CaptureType,
  preset: 'preview' | 'quality',
  onProgress: (progress: number | null) => void,
  signal?: AbortSignal,
): Promise<ReconstructionJob> {
  return new Promise((resolve, reject) => {
    const request = new XMLHttpRequest()
    const form = new FormData()
    form.append('file', file)
    form.append('title', title.trim() || file.name.replace(/\.[^.]+$/, ''))
    form.append('captureType', captureType)
    form.append('preset', preset)
    request.open('POST', RECONSTRUCTION_API)
    request.responseType = 'json'
    const abort = () => request.abort()
    signal?.addEventListener('abort', abort, { once: true })
    const detach = () => signal?.removeEventListener('abort', abort)
    request.upload.onprogress = (event) => onProgress(event.lengthComputable ? (event.loaded / event.total) * 100 : null)
    request.onload = () => {
      detach()
      if (request.status >= 200 && request.status < 300 && request.response?.id) resolve(request.response)
      else reject(new Error(request.response?.detail || request.response?.message || `Die Aufnahme konnte nicht übernommen werden (HTTP ${request.status}).`))
    }
    request.onerror = () => { detach(); reject(new Error('Die Verbindung wurde unterbrochen. Prüfe, ob der Rekonstruktionsdienst läuft.')) }
    request.onabort = () => { detach(); reject(new Error('Upload abgebrochen.')) }
    if (signal?.aborted) { detach(); reject(new Error('Upload abgebrochen.')); return }
    request.send(form)
  })
}
