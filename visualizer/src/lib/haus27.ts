import type { ReconstructionJob } from './reconstruction'
import capture from '../../fixtures/haus-27/job.json'
import model from '../../fixtures/haus-27/model.spz?url'
import video from '../../fixtures/haus-27/source.mp4?url'
import sceneUrl from '../../fixtures/haus-27/scene.json?url'
import planUrl from '../../fixtures/haus-27/plan.json?url'
import previewUrl from '../../fixtures/haus-27/preview.png?url'
import referenceUrl from '../../fixtures/haus-27/reference.jpg?url'

// Keep the large embedded files out of DOM attributes. One URL per file
// lives for the page lifetime and is reused when switching tabs.
async function assetUrl(url: string) {
  if (!url.startsWith('data:')) return url
  const response = await fetch(url)
  return URL.createObjectURL(await response.blob())
}

const demo: ReconstructionJob = {
  ...capture,
  captureType: 'mixed',
  status: 'complete',
  stage: 'complete',
  progress: 100,
  artifacts: {
    splatFormat: 'spz',
    splatUrl: await assetUrl(model),
    sourceUrl: await assetUrl(video),
    sceneUrl: await assetUrl(sceneUrl),
    planUrl: await assetUrl(planUrl),
    previewUrl: await assetUrl(previewUrl),
    referenceUrl: await assetUrl(referenceUrl),
  },
}

export default demo
