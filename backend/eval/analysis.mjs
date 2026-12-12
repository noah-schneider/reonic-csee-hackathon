import { execFileSync } from 'node:child_process'
import { join } from 'node:path'
import { auditRun } from './checks/audit.mjs'
import { comparePhotos } from './checks/photos.mjs'

export { auditRun, comparePhotos }

// Python reports call the visualizer checks with the same Node installation as the CLI.
const directory = join(import.meta.dirname, 'analysis')
export function analyze(name, args, options = {}) {
  const command = name === 'test' ? ['-m', 'unittest', 'discover', '-s', directory] : [join(directory, name + '.py')]
  return execFileSync('python3', ['-B', ...command, ...args], {
    stdio: 'inherit', env: { ...process.env, EVAL_NODE: process.execPath }, ...options,
  })
}

export function reviewVisits(dir, audit = auditRun(dir)) {
  const photos = comparePhotos(dir, dir).visits
  return analyze('review', [dir], {
    stdio: ['pipe', 'pipe', 'inherit'], input: JSON.stringify({ cases: audit.cases, photos }),
  })
}
