import { useMemo, useState, type ReactNode } from 'react'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import {
  FILLABLE,
  filledParts,
  hiddenElements,
  meanConfidence,
  tasksOf,
  tone,
  validateChecklist,
  validateFill,
  validateProgress,
  type ChecklistItem,
  type ConditionalAction,
  type FilledChecklist,
  type FilledItem,
  type Issue,
  type Progress,
  type Task,
} from '@/lib/checklist'
import { cn } from '@/lib/utils'
import exampleChecklist from '../../datasets/checklist/checklist.example.en.json'
import { Evaluation } from './Evaluation'
import progressJson from '../../progress.json'

type Loaded = { name: string; data: unknown }
type Filter = 'all' | 'work' | 'open'

const TONE_CLASS = {
  red: 'bg-red-100 text-red-900 dark:bg-red-950 dark:text-red-200',
  amber: 'bg-amber-100 text-amber-900 dark:bg-amber-950 dark:text-amber-200',
  green: 'bg-green-100 text-green-900 dark:bg-green-950 dark:text-green-200',
  none: 'bg-muted text-muted-foreground',
}

function Chip({ value, className }: { value?: number; className?: string }) {
  const t = tone(value)
  return (
    <span title={value === undefined ? 'not tracked' : `${t}: ${value}`} className={cn('inline-block w-11 shrink-0 rounded px-1 text-center font-mono text-xs leading-5 tabular-nums', TONE_CLASS[t], className)}>
      {value === undefined ? '–' : `${Math.round(value * 100)}%`}
    </span>
  )
}

const count = (tasks: Task[]) => {
  const req = tasks.filter((t) => t.required)
  return { done: req.filter((t) => t.done).length, total: req.length }
}

function PickFile({ label, onLoad }: { label: string; onLoad: (l: Loaded) => void }) {
  return (
    <Button variant="outline" size="sm" asChild className="has-focus-visible:ring-2 has-focus-visible:ring-ring">
      <label>
        {label}
        <input
          type="file"
          accept=".json,application/json"
          className="sr-only"
          onChange={async (e) => {
            const file = e.target.files?.[0]
            e.target.value = ''
            if (!file) return
            let data: unknown
            try {
              data = JSON.parse(await file.text())
            } catch (err) {
              data = { __parseError: String(err) }
            }
            onLoad({ name: file.name, data })
          }}
        />
      </label>
    </Button>
  )
}

export default function App() {
  const [source, setSource] = useState<Loaded>({ name: 'checklist.example.en.json', data: exampleChecklist })
  const [fillSource, setFillSource] = useState<Loaded>()
  const [filter, setFilter] = useState<Filter>('all')
  const [dark, setDark] = useState(() => document.documentElement.classList.contains('dark'))
  const toggleDark = () => {
    document.documentElement.classList.toggle('dark', !dark)
    try {
      localStorage.theme = dark ? 'light' : 'dark'
    } catch {}
    setDark(!dark)
  }

  const parseError = (l?: Loaded): Issue[] => {
    const e = (l?.data as { __parseError?: string } | undefined)?.__parseError
    return e ? [{ level: 'error', where: l!.name, message: `not valid JSON: ${e}` }] : []
  }
  const checked = useMemo(() => validateChecklist(source.data), [source])
  const checklist = checked.checklist
  const filled = useMemo(() => (checklist && fillSource && !parseError(fillSource).length ? validateFill(checklist, fillSource.data) : undefined), [checklist, fillSource])
  // progress.json tracks the example checklist; for other checklists its ids would all be unknown
  const isExample = source.data === exampleChecklist
  const prog = useMemo(() => (checklist ? validateProgress(checklist, progressJson) : undefined), [checklist])
  const progress: Progress = prog?.progress ?? { areas: [], items: {} }
  const fill = filled?.fill
  const hidden = useMemo(() => (checklist ? hiddenElements(checklist, fill) : new Set<object>()), [checklist, fill])

  const templateIssues = [...parseError(source), ...checked.issues]
  const fillIssues = [...parseError(fillSource), ...(filled?.issues ?? [])]
  const progressIssues = isExample ? (prog?.issues ?? []) : []

  const allItems = checklist?.blocks.flatMap((b) => b.segments.flatMap((s) => s.items)) ?? []
  const itemsById = new Map(allItems.map((it) => [it.id, it]))
  const visibleTasks = (items: ChecklistItem[]) => items.filter((it) => !hidden.has(it)).flatMap((it) => tasksOf(it, fill?.items[it.id]))
  const total = count(visibleTasks(allItems))
  const statuses = Object.values(fill?.items ?? {}).map((f) => f.status)
  const typeCounts = [...new Set(allItems.map((it) => it.type))].map((t) => `${allItems.filter((it) => it.type === t).length} ${t}`)

  const shows = (it: ChecklistItem) => {
    if (filter === 'all') return true
    if (!FILLABLE.includes(it.type)) return false
    if (filter === 'work') return tone(progress.items[it.id]?.confidence ?? 0) !== 'green'
    return !hidden.has(it) && count(tasksOf(it, fill?.items[it.id])).done < count(tasksOf(it, fill?.items[it.id])).total
  }

  const condText = (ca?: ConditionalAction) => {
    if (!ca) return null
    const ref = itemsById.get(ca.condition.itemId)
    const part = ref && 'parts' in ref ? ref.parts.find((p) => p.id === ca.condition.partId) : undefined
    const partName = part ? ('text' in part ? part.text : part.title) : ca.condition.partId
    return `${ca.action} if “${ref?.title ?? ca.condition.itemId}” → “${partName}” is ${ca.condition.filled ? '' : 'not '}filled`
  }

  return (
    <div className="mx-auto max-w-6xl px-4 pb-24 text-sm">
      <header className="sticky top-0 z-10 flex flex-wrap items-center gap-2 border-b bg-background py-3">
        <h1 className="mr-2 font-semibold">Checklist visualizer</h1>
        <span className="text-muted-foreground">
          {source.name}
          {checklist && ` · ${checklist.type}${checklist.name ? ` · ${checklist.name}` : ''}`}
          {fillSource && ` + ${fillSource.name}`}
        </span>
        <div className="ml-auto flex flex-wrap items-center gap-2">
          <ToggleGroup type="single" variant="outline" size="sm" value={filter} onValueChange={(v) => v && setFilter(v as Filter)}>
            <ToggleGroupItem value="all">All</ToggleGroupItem>
            <ToggleGroupItem value="work">Needs work</ToggleGroupItem>
            <ToggleGroupItem value="open" disabled={!fill}>
              Open tasks
            </ToggleGroupItem>
          </ToggleGroup>
          <PickFile label="Load checklist" onLoad={setSource} />
          {!isExample && (
            <Button variant="ghost" size="sm" onClick={() => setSource({ name: 'checklist.example.en.json', data: exampleChecklist })}>
              Reset
            </Button>
          )}
          <PickFile label="Load filled" onLoad={setFillSource} />
          {fillSource && (
            <Button variant="ghost" size="sm" onClick={() => setFillSource(undefined)}>
              Clear filled
            </Button>
          )}
          <Button variant="ghost" size="sm" onClick={toggleDark}>
            {dark ? 'Light' : 'Dark'}
          </Button>
        </div>
      </header>

      <dl className="grid grid-cols-[8rem_1fr] gap-x-4 gap-y-1 py-4">
        <dt className="text-muted-foreground">Template</dt>
        <dd>
          <Verdict issues={templateIssues} />
          {checklist && ` · ${checklist.blocks.length} blocks · ${checklist.blocks.reduce((n, b) => n + b.segments.length, 0)} segments · ${allItems.length} items: ${typeCounts.join(', ')}`}
        </dd>
        {fillSource && (
          <>
            <dt className="text-muted-foreground">Filled</dt>
            <dd>
              <Verdict issues={fillIssues} /> · {total.done}/{total.total} required tasks done ({total.total ? Math.round((total.done / total.total) * 100) : 100}%)
              {(['conflict', 'missing', 'needs_human', 'not_applicable'] as const).map((s) => {
                const n = statuses.filter((x) => x === s).length
                return n ? ` · ${n} ${s}` : ''
              })}
              <span className="text-muted-foreground"> · signatures are left to a person and not counted</span>
            </dd>
          </>
        )}
        {checklist && isExample && (
          <>
            <dt className="text-muted-foreground">Our progress</dt>
            <dd className="flex items-center gap-2">
              <Chip value={meanConfidence(allItems, progress)} /> mean over fillable items (untracked = 0) · edit <code>progress.json</code>
            </dd>
          </>
        )}
      </dl>

      {isExample && <Evaluation progress={progress} onField={id => {
        setFilter('all')
        requestAnimationFrame(() => {
          const field = document.getElementById('field-' + id)
          field?.focus({ preventScroll: true })
          field?.scrollIntoView({ block: 'center' })
        })
      }} />}

      <IssueList title="Template issues" issues={templateIssues} />
      <IssueList title="Filled checklist issues" issues={fillIssues} />
      <IssueList title="progress.json issues" issues={progressIssues} />

      {!!fill?.flags?.length && (
        <Section title="Flags">
          {fill.flags.map((f, i) => (
            <li key={i} className="flex gap-2">
              <Badge variant={f.level === 'high' ? 'destructive' : 'outline'}>{f.level}</Badge>
              {f.text}
            </li>
          ))}
        </Section>
      )}

      {isExample && progress.areas.length > 0 && (
        <Section title="Progress areas">
          {progress.areas.map((a) => (
            <li key={a.name} className="grid grid-cols-[3rem_1fr] items-start gap-x-2 gap-y-1 border-b py-2 sm:grid-cols-[3rem_14rem_1fr]">
              <Chip value={a.confidence} />
              <span className="font-medium">{a.name}</span>
              {a.note && <span className="col-start-2 text-muted-foreground sm:col-start-3">{a.note}</span>}
            </li>
          ))}
        </Section>
      )}

      {checklist && (
        <>
          <h2 className="mt-6 mb-1 font-semibold">Overview</h2>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Segment</TableHead>
                <TableHead className="text-right">Items</TableHead>
                {isExample && <TableHead>Progress</TableHead>}
                {fill && <TableHead className="text-right">Required done</TableHead>}
              </TableRow>
            </TableHeader>
            <TableBody>
              {checklist.blocks.flatMap((b, bi) =>
                b.segments.map((s, si) => {
                  const c = count(visibleTasks(s.items))
                  return (
                    <TableRow key={`${bi}-${si}`} className={cn(hidden.has(s) && 'opacity-50')}>
                      <TableCell>
                        <a className="hover:underline" href={`#s-${bi}-${si}`}>
                          <span className="text-muted-foreground">{b.name} › </span>
                          {s.name}
                        </a>
                        {hidden.has(s) && <span className="text-muted-foreground"> (hidden)</span>}
                      </TableCell>
                      <TableCell className="text-right tabular-nums">{s.items.filter((it) => FILLABLE.includes(it.type)).length}</TableCell>
                      {isExample && (
                        <TableCell>
                          <Chip value={meanConfidence(s.items, progress)} />
                        </TableCell>
                      )}
                      {fill && <TableCell className={cn('text-right tabular-nums', c.done < c.total && 'text-red-700 dark:text-red-400')}>{c.total ? `${c.done}/${c.total}` : '–'}</TableCell>}
                    </TableRow>
                  )
                }),
              )}
            </TableBody>
          </Table>

          {checklist.blocks.map((b, bi) => (
            <section key={bi} className={cn('mt-8', hidden.has(b) && 'opacity-50')}>
              <h2 className="flex items-center gap-2 border-b pb-1 text-base font-semibold">
                <span className="size-3 rounded-sm border" style={{ background: b.backgroundColor }} title={`background ${b.backgroundColor}, text ${b.textColor}`} />
                {b.name}
                <span className="text-xs font-normal text-muted-foreground">{condText(b.conditionalAction)}</span>
              </h2>
              {b.segments.map((s, si) => {
                const items = s.items.filter(shows)
                if (filter !== 'all' && items.length === 0) return null
                const c = count(visibleTasks(s.items))
                return (
                  <div key={si} id={`s-${bi}-${si}`} className={cn('mt-4 scroll-mt-16', hidden.has(s) && 'opacity-50')}>
                    <h3 className="flex flex-wrap items-baseline gap-2 font-medium">
                      {s.name}
                      {fill && c.total > 0 && <span className={cn('text-xs tabular-nums', c.done < c.total ? 'text-red-700 dark:text-red-400' : 'text-green-700 dark:text-green-400')}>{c.done}/{c.total} required</span>}
                      <span className="text-xs font-normal text-muted-foreground">{condText(s.conditionalAction)}</span>
                    </h3>
                    <ul className="mt-1 divide-y">
                      {items.map((it) => (
                        <ItemRow key={it.id} item={it} fill={fill} progress={isExample ? progress : undefined} hidden={hidden.has(it)} cond={condText(it.conditionalAction)} />
                      ))}
                    </ul>
                  </div>
                )
              })}
            </section>
          ))}
        </>
      )}
    </div>
  )
}

function Verdict({ issues }: { issues: Issue[] }) {
  const e = issues.filter((i) => i.level === 'error').length
  const w = issues.length - e
  if (!issues.length) return <span className="text-green-700 dark:text-green-400">valid</span>
  return <span className={e ? 'text-red-700 dark:text-red-400' : 'text-amber-700 dark:text-amber-400'}>{[e && `${e} errors`, w && `${w} warnings`].filter(Boolean).join(', ')}</span>
}

function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <>
      <h2 className="mt-6 mb-1 font-semibold">{title}</h2>
      <ul className="space-y-1">{children}</ul>
    </>
  )
}

function IssueList({ title, issues }: { title: string; issues: Issue[] }) {
  if (!issues.length) return null
  return (
    <Section title={title}>
      {[...issues]
        .sort((a, b) => (a.level === b.level ? 0 : a.level === 'error' ? -1 : 1))
        .map((i, k) => (
          <li key={k} className="flex gap-2">
            <Badge variant={i.level === 'error' ? 'destructive' : 'outline'}>{i.level}</Badge>
            <span>
              <span className="text-muted-foreground">{i.where}: </span>
              {i.message}
            </span>
          </li>
        ))}
    </Section>
  )
}

const STATUS_VARIANT: Record<string, 'destructive' | 'secondary' | 'outline'> = { conflict: 'destructive', missing: 'destructive', filled: 'secondary' }

function ItemRow({ item: it, fill, progress, hidden, cond }: { item: ChecklistItem; fill?: FilledChecklist; progress?: Progress; hidden: boolean; cond: string | null }) {
  const f: FilledItem | undefined = fill?.items[it.id]
  const fillable = FILLABLE.includes(it.type)
  const p = progress?.items[it.id]

  if (it.type === 'Title') return <li className="pt-3 pb-1 font-medium text-muted-foreground uppercase text-xs tracking-wide">{it.title}</li>
  if (it.type === 'Description')
    return (
      <li className="py-1.5 text-muted-foreground">
        {it.title && <span className="font-medium">{it.title}: </span>}
        {it.description}
      </li>
    )

  const tasks = tasksOf(it, f)
  const c = count(tasks)
  const status = f?.status ?? (fill && fillable && c.done < c.total ? 'open' : undefined)
  const on = filledParts(it, f)
  const req = 'required' in it && it.required ? <span className="text-red-700 dark:text-red-400" title="required">*</span> : null

  return (
    <li id={'field-' + it.id} tabIndex={-1} className={cn('grid focus:bg-blue-50 focus:outline-2 focus:outline-[#1C71EF] dark:focus:bg-blue-950 grid-cols-[2.75rem_5.5rem_1fr_auto] gap-x-3 py-1.5', hidden && 'opacity-50')}>
      <span>{progress && fillable && <Chip value={p?.confidence} />}</span>
      <span className="font-mono text-xs leading-5 text-muted-foreground">{it.type}</span>
      <div className="min-w-0 space-y-0.5">
        <div>
          {it.title}
          {req}
          {hidden && <span className="text-muted-foreground"> (hidden)</span>}
        </div>
        {'description' in it && it.description && <div className="text-xs text-muted-foreground">{it.description}</div>}
        {cond && <div className="text-xs text-muted-foreground italic">{cond}</div>}

        {it.type === 'Radio' && (
          <div className="flex flex-wrap gap-x-3 text-xs">
            {it.isDropdown && <span className="text-muted-foreground">[dropdown]</span>}
            {it.parts.map((part) => {
              return (
                <span key={part.id} className={cn(on.has(part.id) && 'font-semibold')}>
                  {on.has(part.id) ? '●' : '○'} {part.text}
                </span>
              )
            })}
          </div>
        )}
        {it.type === 'Checkbox' && (
          <div className="flex flex-wrap gap-x-3 text-xs">
            {it.parts.map((part) => {
              return (
                <span key={part.id} className={cn(on.has(part.id) && 'font-semibold')}>
                  {on.has(part.id) ? '☑' : '☐'} {part.text}
                  {part.required && <span className="text-red-700 dark:text-red-400">*</span>}
                </span>
              )
            })}
          </div>
        )}
        {it.type === 'Image' &&
          it.parts.map((part) => {
            const files = (f?.value as Record<string, string[]> | undefined)?.[part.id] ?? []
            return (
              <div key={part.id} className="text-xs">
                {files.length ? '▣' : '▢'} {part.title}
                {part.required && <span className="text-red-700 dark:text-red-400">*</span>}
                <span className="text-muted-foreground">
                  {' '}
                  · max {part.maxAttachments} · {part.allowedAttachmentType}
                  {part.description && ` · ${part.description}`}
                </span>
                {files.length > 0 && <span className="font-mono"> → {files.join(', ')}</span>}
              </div>
            )
          })}
        {it.type === 'Freetext' && (
          <div className="text-xs">
            <span className="text-muted-foreground">{it.isSingleLine ? '[single line]' : `[${it.rows} rows]`}</span>
            {typeof f?.value === 'string' && f.value && <span className="ml-2">“{f.value}”</span>}
          </div>
        )}
        {it.type === 'Signature' && (
          <div className="text-xs text-muted-foreground">
            signed by {it.signingPersonType}
            {it.locksSegment && ' · locks segment'}
          </div>
        )}
        {(it.type === 'PlannedLayout' || it.type === 'ComponentList') && <div className="text-xs text-muted-foreground">shows: {it.itemsToShow.join(', ') || '–'}</div>}
        {it.type === 'Datasheets' && (
          <div className="text-xs text-muted-foreground">
            datasheets: {it.datasheetItemsToShow.join(', ') || '–'} · warranties: {it.warrantyItemsToShow.join(', ') || '–'} · instructions: {it.instructionItemsToShow.join(', ') || '–'}
          </div>
        )}

        {f?.evidence?.map((e, i) => (
          <div key={i} className="text-xs text-muted-foreground">
            ↳ {e.type} {e.file && <span className="font-mono">{e.file}</span>}
            {e.segment !== undefined && `#${e.segment}`} {e.quote && `“${e.quote}”`}
          </div>
        ))}
        {f?.note && <div className="text-xs">note: {f.note}</div>}
        {p?.note && <div className="text-xs text-muted-foreground italic">progress: {p.note}</div>}
      </div>
      <div className="flex items-start gap-1">
        {f?.confidence !== undefined && <span className="font-mono text-xs leading-5 text-muted-foreground">{f.confidence}</span>}
        {status && <Badge variant={STATUS_VARIANT[status] ?? 'outline'}>{status}</Badge>}
      </div>
    </li>
  )
}
