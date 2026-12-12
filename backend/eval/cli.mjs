import { execFileSync } from 'node:child_process'
import { writeFileSync } from 'node:fs'
import { join } from 'node:path'

const help = `Usage: node eval/cli.mjs COMMAND [ARGS]

Offline
  audit RUN [SUITE]                Validate fills, sources and scores
  photos BEFORE AFTER              Compare placements and quality
  review RUN                       List visits requiring review
  report RUN [--before DIR ...]    Write full-suite reports into RUN
  holdout BEFORE AFTER [--views]   Compare frozen visits or matched device views
  holdout --prepare-views DIR      Assemble matched visits in a new directory
  summarize STUDY_DIR              Summarize a paired model study
  snapshot BASELINE PILOT          Refresh the visualizer from verified exports
  test                             Run local evaluation tests

Experiments
  study LABEL VARIANT ...          Run a Docker model study
  probe LABEL                      Run a study with masked observations
  langfuse ACTION RUN [SELECTION] [SUITE]
                                   draft (offline), publish, run, verify or queue`

const [command, ...args] = process.argv.slice(2)
const json = data => JSON.stringify(data, null, 2) + '\n'
const arity = (min, max = min) => {
  if (args.length < min || args.length > max) {
    console.error(help)
    process.exit(2)
  }
}

if (!command || command === '--help' || command === '-h') {
  console.log(help)
  process.exit(0)
}

// Only load the TypeScript checklist rules when a command actually runs.
const { auditRun, comparePhotos, analyze, reviewVisits } = await import('./analysis.mjs')
switch (command) {
  case 'audit':
    arity(1, 2)
    process.stdout.write(json(auditRun(...args)))
    break
  case 'photos':
    arity(2)
    process.stdout.write(json(comparePhotos(...args)))
    break
  case 'review':
    arity(1)
    process.stdout.write(reviewVisits(...args))
    break
  case 'holdout':
    arity(2, 3)
    if (args.length === 3 && (args[2] !== '--views' || args[0] === '--prepare-views')) {
      throw new Error('Expected holdout BEFORE AFTER --views')
    }
    analyze(command, args)
    break
  case 'summarize':
  case 'probe':
  case 'report':
  case 'study':
    if (command === 'summarize' || command === 'probe') arity(1)
    analyze(command, args)
    break
  case 'langfuse': {
    arity(2, 4)
    const { experiment } = await import('./langfuse/experiment.mjs')
    await experiment(...args)
    break
  }
  case 'snapshot': {
    arity(2)
    const { snapshot } = await import('./langfuse/snapshot.mjs')
    const file = new URL('../../visualizer/src/evaluation.json', import.meta.url)
    writeFileSync(file, json(snapshot(...args)))
    break
  }
  case 'test':
    arity(0)
    execFileSync(process.execPath, ['--test', join(import.meta.dirname, '*/*.test.mjs')], { stdio: 'inherit' })
    analyze('test', [])
    break
  default:
    console.error(help)
    process.exitCode = 2
}
