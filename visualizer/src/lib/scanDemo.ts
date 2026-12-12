import type { ReconstructionJob } from './reconstruction'

// The exporter injects base64 after bundling so the minifier never has to
// parse hundreds of MB of input. Release the large strings after decoding.
const data = document.getElementById('scan-data')
if (!data?.textContent) throw new Error('Das eingebettete Modell fehlt.')
const { job, files } = JSON.parse(data.textContent) as {
  job: ReconstructionJob
  files: Record<string, string>
}
data.remove()
data.textContent = ''

function asset(name: string, type: string) {
  const encoded = files[name]
  if (!encoded) return undefined
  delete files[name]
  // Multiple of four so the base64 chunks are independently decodable.
  const chunks: BlobPart[] = []
  const size = 1024 * 1024
  for (let start = 0; start < encoded.length; start += size) {
    const binary = atob(encoded.slice(start, start + size))
    const bytes = new Uint8Array(binary.length)
    for (let i = 0; i < bytes.length; i++) bytes[i] = binary.charCodeAt(i)
    chunks.push(bytes)
  }
  return URL.createObjectURL(new Blob(chunks, { type }))
}

// Omit the log and raw archive. Never fall back to learned positions for
// measurement, even when embedding a damaged or incomplete export.
const surfaceUrl = asset('surface', 'application/octet-stream')
if (!surfaceUrl) throw new Error('Die LiDAR-Messpunkte fehlen.')
const demo: ReconstructionJob = {
  ...job,
  artifacts: {
    splatFormat: 'spz',
    splatUrl: asset('spz', 'application/octet-stream'),
    sceneUrl: asset('scene', 'application/json'),
    planUrl: asset('plan', 'application/json'),
    sourceUrl: asset('video', 'video/mp4'),
    previewUrl: asset('preview', 'image/png'),
    referenceUrl: asset('reference', 'image/jpeg'),
    surfaceUrl,
  },
}

export default demo
