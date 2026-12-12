import { useState } from 'react'
import { ArrowUpRight, ChevronRight } from 'lucide-react'
import type { Progress } from './lib/checklist'
import snapshot from './evaluation.json'

const { baseline, pilot } = snapshot
const visits = pilot.visits
const scores = visits.reduce((n, v) => n + v.scores, 0)
const pending = visits.filter(v => v.review === 'PENDING').length
const link = 'inline-flex items-center gap-1 text-[#071B71] underline decoration-[#374BE6]/40 underline-offset-4 hover:decoration-current dark:text-blue-300'
const counts = (n: number) => n.toLocaleString('en-US')

function LangfuseLink({ path, label }: { path: string; label: string }) {
  return <a className={link} href={pilot.project + '/' + path} target="_blank" rel="noreferrer">
    {label}<ArrowUpRight aria-hidden size={14} />
  </a>
}

export function Evaluation({ progress, onField }: { progress: Progress; onField: (id: string) => void }) {
  const [selected, select] = useState(visits[0].id)
  const visit = visits.find(v => v.id === selected)!
  const fields = [...new Set([...visit.disputes, ...visit.filled, visit.sample].filter(Boolean))]
  const split = baseline.splits.map(s => s.visits + ' ' + s.split).join(' · ')
  return (
    <section aria-label="Evaluation results" className="border-y py-4 tabular-nums">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h2 className="text-base font-semibold">Verified Docker run</h2>
        <span className="text-xs text-muted-foreground">{split}</span>
      </div>
      <dl className="mt-3 grid grid-cols-2 gap-3 sm:grid-cols-4">
        {([
          ['Visits scored', baseline.scored, baseline.total],
          ['Applicable answers matched', baseline.matched, baseline.applicable],
          ['Key checks passed', baseline.passedKeys, baseline.keys],
          ['Conflicts detected', baseline.conflicts, baseline.expected],
        ] as const).map(([label, n, total]) => (
          <div key={label} className="flex flex-col-reverse">
            <dt className="text-xs text-muted-foreground">{label}</dt>
            <dd className="text-xl font-semibold tracking-tight text-[#071B71] dark:text-blue-200">
              {counts(n)}<span className="ml-1 text-base font-normal text-muted-foreground">/ {counts(total)}</span>
            </dd>
          </div>
        ))}
      </dl>
      <details className="mt-3 text-xs">
        <summary className="w-fit cursor-pointer font-medium">Applicable answers by group</summary>
        {baseline.splits.map(s => (
          <div key={s.split} className="mt-2 grid grid-cols-[7rem_1fr_5rem] items-center gap-2">
            <span className="capitalize">{s.split}</span>
            <div className="h-2 overflow-hidden rounded-sm bg-muted" aria-hidden>
              <div className="h-full bg-[#374BE6] dark:bg-blue-400" style={{ width: (100 * s.matched / s.applicable) + '%' }} />
            </div>
            <span className="text-right">{s.matched} / {s.applicable}</span>
          </div>
        ))}
      </details>
      <details className="group mt-4 scroll-mt-48 rounded-md bg-muted/60" open={location.hash === '#pilot'} id="pilot">
        <summary className="flex cursor-pointer list-none flex-wrap items-center gap-x-3 gap-y-1 rounded-md p-3 hover:bg-muted focus-visible:outline-2">
          <ChevronRight className="group-open:rotate-90" size={16} aria-hidden />
          <span className="font-medium">Langfuse pilot</span>
          <span className="text-muted-foreground">{visits.length} selected visits · {visits.length} traces · {scores} scores verified</span>
          <span className="text-amber-800 sm:ml-auto dark:text-amber-300">{pending} awaiting review</span>
        </summary>
        <div className="space-y-3 border-t p-3">
          <div className="flex flex-wrap justify-between gap-2">
            <p className="text-xs text-muted-foreground">Snapshot from {pilot.date} · This subset leaves the full-run scores unchanged.</p>
            <div className="flex flex-wrap gap-4">
              <LangfuseLink path={'sessions/' + pilot.name} label="Run" />
              <LangfuseLink path={'annotation-queues/' + pilot.queue} label="Review queue" />
            </div>
          </div>
          <div className="flex flex-wrap gap-1" role="group" aria-label="Select pilot visit">
            {visits.map(v => (
              <button type="button" key={v.id} aria-pressed={selected === v.id} aria-label={'Visit ' + v.id.slice(5)}
                className="min-h-11 min-w-11 cursor-pointer rounded border bg-background px-2 font-medium hover:border-[#1C71EF] aria-pressed:border-[#071B71] aria-pressed:bg-[#071B71] aria-pressed:text-white"
                onClick={() => select(v.id)}>{v.id.slice(5)}</button>
            ))}
          </div>
          <div aria-live="polite">
            <div className="flex flex-wrap items-baseline justify-between gap-2">
              <h3 className="font-semibold">Visit {visit.id.slice(5)} · {visit.split}</h3>
              <LangfuseLink path={'traces/' + visit.trace} label="Open trace" />
            </div>
            <p className="mt-1">{visit.matched}/{visit.applicable} applicable answers matched · {visit.uncovered.length} high-priority warnings without credit · {visit.extraPhotos} extra confirmed photos</p>
            <p className="mt-1 text-xs text-muted-foreground">
              {visit.expected > 0 && <>{visit.detected}/{visit.expected} reference conflicts detected · {visit.resolved} supported resolutions · </>}
              {visit.targets > 0 && <>{visit.ocr}/{visit.targets} OCR targets matched · </>}
              {visit.falsePass} incorrect photo approvals · {visit.falseAlarm} false alarms · {visit.hits} cache hits · {visit.calls} live inference calls
            </p>
            <p className="mt-3 font-medium">Fields to review</p>
            <p className="text-xs text-muted-foreground">Each link jumps to the checklist field. Load {visit.id}.filled.json to see the visit’s answers and citations.</p>
            <ul className="mt-1 divide-y">
              {fields.map(id => (
                <li key={id} className="grid gap-1 py-2 sm:grid-cols-[10rem_1fr]">
                  <span className="text-muted-foreground">{id === visit.sample ? 'Matched sample' : visit.disputes.includes(id) ? 'Disputed answer' : 'Filled mismatch'}</span>
                  <button type="button" className={link + ' cursor-pointer text-left'} onClick={() => onField(id)}>
                    {progress.items[id]?.label ?? id}
                  </button>
                </li>
              ))}
            </ul>
          </div>
        </div>
      </details>
    </section>
  )
}
