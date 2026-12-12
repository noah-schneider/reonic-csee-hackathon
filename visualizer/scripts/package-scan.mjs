import { readFile, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { transcodeSpz } from '@sparkjsdev/spark'
import { build } from 'vite'

const [directory, output, preview, extra] = process.argv.slice(2)
if (!directory || !output?.toLowerCase().endsWith('.html') || extra) {
  throw new Error('Usage: npm run build:scan -- JOB_DIRECTORY OUTPUT.html [PREVIEW.mp4]')
}

const read = name => readFile(path.join(directory, name))
const job = JSON.parse(await read('job.json'))
if (job.status !== 'complete' || job.source?.tracking !== 'lidar') {
  throw new Error('Choose a completed LiDAR job.')
}
const scene = JSON.parse(await read('scene.json'))
const plan = JSON.parse(await read('plan.json'))
if (scene.scale !== 'metric' || scene.metersPerUnit !== 1 || plan.metersPerUnit !== 1) {
  throw new Error('The model and floor plan must use the same metre scale.')
}
const surface = await read('surface.bin')
if (surface.length !== 12 * job.metrics?.lidarPoints || !surface.length) {
  throw new Error('The LiDAR measurement surface is incomplete.')
}
const video = await (preview ? readFile(preview) : read('capture.mp4'))
if (video.toString('ascii', 4, 8) !== 'ftyp') throw new Error('Expected MP4 video.')
const { fileBytes, clippedCount } = await transcodeSpz({
  inputs: [{ fileBytes: new Uint8Array(await read('model.ply')), pathOrUrl: 'model.ply' }],
  maxSh: 2,
  fractionalBits: 12,
})
if (clippedCount || !fileBytes?.length) throw new Error('SPZ conversion failed or clipped coordinates.')
console.log('SPZ bytes', fileBytes.length, 'clipped points', clippedCount)

const encode = data => Buffer.from(data).toString('base64')
const files = {
  spz: encode(fileBytes),
  scene: encode(JSON.stringify({ ...scene, format: 'gaussian-splat-spz' })),
  plan: encode(JSON.stringify(plan)),
  surface: encode(surface),
  video: encode(video),
}
if (job.artifacts?.previewUrl && job.artifacts?.referenceUrl) {
  files.preview = encode(await read('preview.png'))
  files.reference = encode(await read('reference.jpg'))
}
// Raw RGB-D frames, process logs and local service URLs are never embedded.
delete job.artifacts
const bundle = await build({ mode: 'scan', build: { write: false } })
if (bundle.output?.length !== 1 || bundle.output[0].fileName !== 'index.html') {
  throw new Error('Expected a self-contained HTML build.')
}
const html = bundle.output[0].source.toString()
const marker = '<body>'
if (!html.includes(marker) || !html.includes('scan-data')) throw new Error('Missing offline viewer.')
// The module is deferred until the body has been parsed. Escape markup in
// user-supplied titles and use a replacer function to keep literal $ sequences.
const json = JSON.stringify({ job, files }).replaceAll('<', '\\u003c')
const page = html.replace(marker, () => marker + '<script type="application/json" id="scan-data">' + json + '</script>')
await writeFile(output, page, { flag: 'wx' })
console.log(path.resolve(output), Buffer.byteLength(page), 'bytes')
