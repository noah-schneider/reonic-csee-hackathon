import type {
  AllowedAttachmentType,
  Checklist,
  ChecklistItem,
  ChecklistItemType,
  ChecklistParentType,
  SolarComponentType,
  SolarOptionComponentDrawType,
} from '../../../docs/reference/checklist.types.ts'

export type * from '../../../docs/reference/checklist.types.ts'

export type Issue = { level: 'error' | 'warning'; where: string; message: string }

/** Pipeline output, following the suggested format in docs/site-visit-copilot-context.md §6, keyed by item id. */
export type FillStatus = 'filled' | 'missing' | 'conflict' | 'needs_human' | 'not_applicable'
export type Evidence = { type: 'photo' | 'transcript'; file?: string; segment?: number; quote?: string }
export type FilledItem = {
  // Radio: part id or text. Checkbox: array of part ids or texts. Freetext: string. Image: { [partId]: file names }
  value?: unknown
  status?: FillStatus
  confidence?: number
  evidence?: Evidence[]
  note?: string
}
export type FilledChecklist = { items: Record<string, FilledItem>; flags?: { level: string; text: string }[] }

/** progress.json at the repo root: how far along we are, 0..1. */
export type Progress = {
  areas: { name: string; confidence: number; note?: string }[]
  items: Record<string, { label?: string; confidence: number; note?: string }>
}

const PARENT_TYPES = ['h360Request', 'h360Offer', 'h360Installation', 'b360Request', 'b360Offer', 'b360Installation', 'electricalRequest', 'electricalOffer', 'electricalInstallation'] satisfies ChecklistParentType[] as string[]
const ATTACHMENT_TYPES = ['Image', 'Pdf', 'Video', 'Both', 'All'] satisfies AllowedAttachmentType[] as string[]
const SIGNERS = ['User', 'Customer', 'Other']
const COMPONENT_TYPES = ['Module', 'AccessoryToModule', 'ModuleFrameConstruction', 'Inverter', 'AccessoryToInverter', 'Microinverter', 'Optimizer', 'VirtualBattery', 'BatteryStorage', 'AccessoryToBatteryStorage', 'AllInOneEnergyStorageSystem', 'Wallbox', 'AccessoryToWallbox', 'Heatpump', 'AirHeatpump', 'WarmwaterHeatpump', 'AccessoryToHeatpump', 'HeatingStorage', 'WarmwaterStorage', 'HeatingRod', 'Radiator', 'IndoorUnitAirHeatpump', 'ServiceFee', 'InstallationFee', 'McsMountingSystem', 'HeatpumpPipe', 'Other'] satisfies SolarComponentType[] as string[]
const DRAW_TYPES = ['Chimney', 'Dormer', 'FullDormer', 'TriangleLeft', 'TriangleRight', 'Roof', 'CustomBackgroundImage', 'PanelArea', 'PanelAreaHorizontal', 'PanelAreaHorizontalTwoSided', 'Measurement', 'NoPanelArea', 'NoPanelAreaPolygon', 'Tree', 'Window', 'BackgroundImage', 'Panel', 'HeatPump', 'Parcel', 'String', 'Inverter', 'Microinverter'] satisfies SolarOptionComponentDrawType[] as string[]
const INSTALLATION_ONLY = ['PlannedLayout', 'Datasheets', 'ComponentList', 'CircuitPlan']
const FILL_STATUSES = ['filled', 'missing', 'conflict', 'needs_human', 'not_applicable']

/** Item types the pipeline fills. Signatures are given by a person on the device, display items have nothing to fill. */
export const FILLABLE: string[] = ['Radio', 'Checkbox', 'Image', 'Freetext'] satisfies ChecklistItemType[]

type FieldType = 'string' | 'boolean' | 'number' | 'array'
const ITEM_FIELDS: Record<ChecklistItemType, Record<string, FieldType>> = {
  Checkbox: { title: 'string', description: 'string', parts: 'array' },
  Radio: { title: 'string', description: 'string', required: 'boolean', isDropdown: 'boolean', parts: 'array' },
  Image: { title: 'string', description: 'string', parts: 'array' },
  Freetext: { title: 'string', description: 'string', required: 'boolean', rows: 'number', isSingleLine: 'boolean' },
  Signature: { title: 'string', description: 'string', required: 'boolean', locksSegment: 'boolean', signingPersonType: 'string' },
  Title: { title: 'string' },
  Description: { title: 'string', description: 'string' },
  PlannedLayout: { title: 'string', itemsToShow: 'array' },
  Datasheets: { title: 'string', datasheetItemsToShow: 'array', warrantyItemsToShow: 'array', instructionItemsToShow: 'array' },
  ComponentList: { title: 'string', itemsToShow: 'array' },
  CircuitPlan: { title: 'string' },
}
const PART_FIELDS: Record<string, Record<string, FieldType>> = {
  Checkbox: { id: 'string', text: 'string', required: 'boolean' },
  Radio: { id: 'string', text: 'string' },
  Image: { id: 'string', title: 'string', description: 'string', required: 'boolean', maxAttachments: 'number', allowedAttachmentType: 'string' },
}

const isObj = (v: unknown): v is Record<string, any> => typeof v === 'object' && v !== null && !Array.isArray(v)
const hasType = (v: unknown, t: FieldType) => (t === 'array' ? Array.isArray(v) : typeof v === t)

type Pos = { bi: number; si: number; ii: number; item: any }

/**
 * Checks a template against checklist.types.ts. `checklist` is only returned when the shape is sound enough to
 * render; semantic errors (bad references, enum values, duplicate ids) still return it.
 */
export function validateChecklist(raw: unknown): { issues: Issue[]; checklist?: Checklist } {
  const issues: Issue[] = []
  let renderable = true
  // shape errors (wrong field types) would crash rendering, so they block it
  const err = (where: string, message: string, shape = false) => {
    issues.push({ level: 'error', where, message })
    if (shape) renderable = false
  }
  const warn = (where: string, message: string) => issues.push({ level: 'warning', where, message })
  const fields = (o: Record<string, any>, spec: Record<string, FieldType>, where: string) => {
    let ok = true
    for (const [k, t] of Object.entries(spec)) {
      if (!hasType(o[k], t)) {
        err(where, `"${k}" must be ${t === 'array' ? 'an array' : `a ${t}`}`, true)
        ok = false
      }
    }
    return ok
  }
  const container = (o: unknown, where: string, children: string) => {
    if (!isObj(o)) {
      err(where, 'must be an object', true)
      return false
    }
    const ok = fields(o, { name: 'string', textColor: 'string', backgroundColor: 'string', [children]: 'array' }, where)
    for (const k of ['textColor', 'backgroundColor']) {
      if (typeof o[k] === 'string' && !/^#[0-9a-f]{3,8}$/i.test(o[k])) warn(where, `${k} "${o[k]}" is not a hex color`)
    }
    return ok
  }

  if (!isObj(raw)) return { issues: [{ level: 'error', where: 'checklist', message: 'must be a JSON object' }] }
  if (!PARENT_TYPES.includes(raw.type)) err('checklist', `type "${raw.type}" is not a ChecklistParentType`, typeof raw.type !== 'string')
  if (raw.name !== undefined && typeof raw.name !== 'string') err('checklist', '"name" must be a string', true)
  if (!Array.isArray(raw.blocks)) return { issues: [...issues, { level: 'error', where: 'checklist', message: '"blocks" must be an array' }] }

  const byId = new Map<string, Pos>()
  const conds: { where: string; ca: unknown; scope: 'block' | 'segment' | 'item'; at: Omit<Pos, 'item'> }[] = []

  raw.blocks.forEach((b: any, bi: number) => {
    const bw = typeof b?.name === 'string' ? b.name : `block ${bi + 1}`
    if (!container(b, bw, 'segments')) return
    if (b.conditionalAction !== undefined) conds.push({ where: bw, ca: b.conditionalAction, scope: 'block', at: { bi, si: -1, ii: -1 } })
    b.segments.forEach((s: any, si: number) => {
      const sw = `${bw} › ${typeof s?.name === 'string' ? s.name : `segment ${si + 1}`}`
      if (!container(s, sw, 'items')) return
      if (s.conditionalAction !== undefined) conds.push({ where: sw, ca: s.conditionalAction, scope: 'segment', at: { bi, si, ii: -1 } })
      s.items.forEach((it: any, ii: number) => {
        const iw = `${sw} › ${typeof it?.title === 'string' ? it.title : `item ${ii + 1}`}`
        if (!isObj(it)) return err(iw, 'must be an object', true)
        if (typeof it.id !== 'string' || !it.id) err(iw, '"id" must be a non-empty string', true)
        else if (byId.has(it.id)) err(iw, `duplicate item id ${it.id}`)
        else byId.set(it.id, { bi, si, ii, item: it })
        const spec = ITEM_FIELDS[it.type as ChecklistItemType]
        if (!spec) return err(iw, `unknown item type "${it.type}"`, true)
        if (!fields(it, spec, iw)) return
        if (it.conditionalAction !== undefined) conds.push({ where: iw, ca: it.conditionalAction, scope: 'item', at: { bi, si, ii } })
        if (INSTALLATION_ONLY.includes(it.type) && raw.type !== 'h360Installation') err(iw, `${it.type} items only occur in h360Installation checklists`)
        if (it.type === 'Signature' && !SIGNERS.includes(it.signingPersonType)) err(iw, `signingPersonType "${it.signingPersonType}" must be one of ${SIGNERS.join(', ')}`)
        if (it.type === 'Freetext' && !(Number.isInteger(it.rows) && it.rows > 0)) warn(iw, `rows should be a positive integer, got ${it.rows}`)
        for (const [k, allowed] of [['itemsToShow', it.type === 'PlannedLayout' ? DRAW_TYPES : COMPONENT_TYPES], ['datasheetItemsToShow', COMPONENT_TYPES], ['warrantyItemsToShow', COMPONENT_TYPES], ['instructionItemsToShow', COMPONENT_TYPES]] as const) {
          for (const v of it[k] ?? []) {
            if (typeof v !== 'string') err(iw, `${k} must only contain strings`, true)
            else if (!allowed.includes(v)) err(iw, `${k}: unknown value "${v}"`)
          }
        }
        const partSpec = PART_FIELDS[it.type]
        if (!partSpec) return
        if (it.parts.length === 0) warn(iw, 'has no parts')
        else if (it.type === 'Radio' && it.parts.length === 1) warn(iw, 'a single-choice question with only one option')
        const partIds = new Set<string>()
        it.parts.forEach((p: any, pi: number) => {
          const pw = `${iw} › part ${pi + 1}`
          if (!isObj(p)) return err(pw, 'must be an object', true)
          if (!fields(p, partSpec, pw)) return
          if (partIds.has(p.id)) err(pw, `duplicate part id ${p.id}`)
          partIds.add(p.id)
          if (it.type !== 'Image') return
          if (!(Number.isInteger(p.maxAttachments) && p.maxAttachments >= 1 && p.maxAttachments <= 50)) err(pw, `maxAttachments must be an integer from 1 to 50, got ${p.maxAttachments}`)
          if (!ATTACHMENT_TYPES.includes(p.allowedAttachmentType)) err(pw, `allowedAttachmentType "${p.allowedAttachmentType}" must be one of ${ATTACHMENT_TYPES.join(', ')}`)
        })
      })
    })
  })

  for (const { where, ca, scope, at } of conds) {
    if (!isObj(ca) || !isObj(ca.condition)) {
      err(where, 'conditionalAction must be { action, condition: { type, filled, itemId, partId } }', true)
      continue
    }
    const c = ca.condition
    if (!fields(c, { itemId: 'string', partId: 'string', filled: 'boolean' }, `${where} (condition)`)) continue
    if (ca.action !== 'show' && ca.action !== 'hide') err(where, `condition action "${ca.action}" must be "show" or "hide"`)
    if (c.type !== 'partFilled') err(where, `condition type "${c.type}" must be "partFilled"`)
    const ref = byId.get(c.itemId)
    if (!ref) {
      err(where, `condition references unknown item ${c.itemId}`)
      continue
    }
    // types say "A Checkbox or Radio item", but also define when an Image part counts as filled, so Image is allowed
    if (!['Checkbox', 'Radio', 'Image'].includes(ref.item.type)) err(where, `condition references a ${ref.item.type} item; must be Checkbox, Radio or Image`)
    else if (!ref.item.parts.some((p: any) => p?.id === c.partId)) err(where, `condition part ${c.partId} is not a part of "${ref.item.title}"`)
    const earlier =
      scope === 'block' ? ref.bi < at.bi
      : scope === 'segment' ? ref.bi === at.bi && ref.si < at.si
      : ref.bi === at.bi && ref.si === at.si && ref.ii < at.ii
    const rule = { block: 'an item in an earlier block', segment: 'an item in an earlier segment of the same block', item: 'an earlier item of the same segment' }[scope]
    if (!earlier) err(where, `a ${scope} condition may only reference ${rule}; "${ref.item.title}" is not`)
  }

  return { issues, checklist: renderable ? (raw as Checklist) : undefined }
}

const findPart = (item: any, v: unknown) => item.parts.find((p: any) => p.id === v || p.text === v)

/** Part ids that count as filled: checked Checkbox/Radio parts, Image parts with an upload. */
export function filledParts(item: ChecklistItem, f?: FilledItem): Set<string> {
  const v = f?.value
  if (!f || f.status === 'not_applicable') return new Set()
  if (item.type === 'Radio') return new Set(typeof v === 'string' && findPart(item, v) ? [findPart(item, v).id] : [])
  if (item.type === 'Checkbox') return new Set(Array.isArray(v) ? v.map((x) => findPart(item, x)?.id).filter(Boolean) : [])
  if (item.type === 'Image') return new Set(isObj(v) ? item.parts.filter((p) => Array.isArray(v[p.id]) && v[p.id].length > 0).map((p) => p.id) : [])
  return new Set()
}

export type Task = { label: string; required: boolean; done: boolean }

/** The tasks an item adds to its segment (types: "Every checkbox is a task of its own", Radio "is one task", ...). */
export function tasksOf(item: ChecklistItem, f?: FilledItem): Task[] {
  const na = f?.status === 'not_applicable'
  const filled = filledParts(item, f)
  switch (item.type) {
    case 'Checkbox':
      return item.parts.map((p) => ({ label: p.text, required: p.required, done: na || filled.has(p.id) }))
    case 'Image':
      return item.parts.map((p) => ({ label: p.title, required: p.required, done: na || filled.has(p.id) }))
    case 'Radio':
      return [{ label: item.title, required: item.required, done: na || filled.size > 0 }]
    case 'Freetext':
      return [{ label: item.title, required: item.required, done: na || (typeof f?.value === 'string' && f.value.trim() !== '') }]
    default:
      return [] // Signatures are left to a person; display items have nothing to fill
  }
}

/** Blocks, segments and items hidden by their conditionalAction, evaluated in display order. */
export function hiddenElements(c: Checklist, fill?: FilledChecklist): Set<object> {
  const hidden = new Set<object>()
  const items = new Map<string, ChecklistItem>()
  const visible = (ca: Checklist['blocks'][number]['conditionalAction']) => {
    if (!ca) return true
    const ref = items.get(ca.condition.itemId) // conditions only reference earlier items, so it is already registered
    const filled = !!ref && !hidden.has(ref) && filledParts(ref, fill?.items[ref.id]).has(ca.condition.partId)
    return (filled === ca.condition.filled) === (ca.action === 'show')
  }
  for (const b of c.blocks) {
    const bHidden = !visible(b.conditionalAction)
    if (bHidden) hidden.add(b)
    for (const s of b.segments) {
      const sHidden = bHidden || !visible(s.conditionalAction)
      if (sHidden) hidden.add(s)
      for (const it of s.items) {
        if (sHidden || !visible(it.conditionalAction)) hidden.add(it)
        items.set(it.id, it)
      }
    }
  }
  return hidden
}

/** Checks a pipeline output against the template it fills. */
export function validateFill(c: Checklist, raw: unknown): { issues: Issue[]; fill?: FilledChecklist } {
  if (!isObj(raw) || !isObj(raw.items)) return { issues: [{ level: 'error', where: 'filled checklist', message: 'must be an object with an "items" object keyed by item id' }] }
  const issues: Issue[] = []
  const items = new Map(c.blocks.flatMap((b) => b.segments.flatMap((s) => s.items.map((it) => [it.id, { it, where: `${b.name} › ${s.name} › ${it.title}` }] as const))))
  const valid: Record<string, FilledItem> = {}
  for (const [id, f] of Object.entries(raw.items)) {
    const known = items.get(id)
    const where = known?.where ?? `filled item ${id}`
    const err = (message: string) => issues.push({ level: 'error', where, message })
    const warn = (message: string) => issues.push({ level: 'warning', where, message })
    if (!known) { err('no item with this id in the checklist'); continue }
    if (!isObj(f)) { err('must be an object'); continue }
    const { it } = known
    const v = f.value
    if (f.status !== undefined && !FILL_STATUSES.includes(f.status)) warn(`status "${f.status}" is not one of ${FILL_STATUSES.join(', ')}`)
    if (f.confidence !== undefined && !(typeof f.confidence === 'number' && f.confidence >= 0 && f.confidence <= 1)) warn(`confidence ${f.confidence} must be a number from 0 to 1`)
    if (f.evidence !== undefined && !(Array.isArray(f.evidence) && f.evidence.every(isObj))) { err('"evidence" must be an array of objects'); continue }
    if (f.note !== undefined && typeof f.note !== 'string') { err('"note" must be a string'); continue }
    if (v !== undefined && v !== null) {
      if (it.type === 'Signature') warn('signatures are given by a person on the device, never filled by the pipeline')
      else if (!FILLABLE.includes(it.type)) warn(`${it.type} items have nothing to fill`)
      else if (it.type === 'Radio' && !(typeof v === 'string' && findPart(it, v))) { err(`value ${JSON.stringify(v)} is not an option id or text`); continue }
      else if (it.type === 'Checkbox') {
        if (!Array.isArray(v)) { err('value must be an array of option ids or texts'); continue }
        for (const x of v) if (!findPart(it, x)) err(`${JSON.stringify(x)} is not an option id or text`)
      } else if (it.type === 'Freetext' && typeof v !== 'string') { err('value must be a string'); continue }
      else if (it.type === 'Image') {
        if (!isObj(v)) { err('value must be an object of { partId: file names }'); continue }
        let ok = true
        for (const [pid, files] of Object.entries(v)) {
          const part = it.parts.find((p) => p.id === pid)
          if (!part) { err(`${pid} is not an upload slot of this item`); ok = false }
          else if (!(Array.isArray(files) && files.every((x) => typeof x === 'string'))) { err(`slot "${part.title}" must be an array of file names`); ok = false }
          else if (files.length > part.maxAttachments) err(`slot "${part.title}" takes at most ${part.maxAttachments} files, got ${files.length}`)
        }
        if (!ok) continue
      }
    }
    valid[id] = f
  }
  const flags = Array.isArray(raw.flags) ? raw.flags.filter((x: unknown) => isObj(x) && typeof x.text === 'string') : []
  return { issues, fill: { items: valid, flags } }
}

/** Checks progress.json: confidences in 0..1, item ids that exist in the checklist. */
export function validateProgress(c: Checklist, raw: unknown): { issues: Issue[]; progress: Progress } {
  const issues: Issue[] = []
  const where = 'progress.json'
  const conf = (x: unknown) => typeof x === 'number' && x >= 0 && x <= 1
  if (!isObj(raw)) return { issues: [{ level: 'error', where, message: 'must be a JSON object' }], progress: { areas: [], items: {} } }
  const ids = new Set(c.blocks.flatMap((b) => b.segments.flatMap((s) => s.items.map((it) => it.id))))
  const areas = (Array.isArray(raw.areas) ? raw.areas : []).filter((a: any, i: number) => {
    const ok = isObj(a) && typeof a.name === 'string' && conf(a.confidence)
    if (!ok) issues.push({ level: 'error', where, message: `areas[${i}] needs a "name" and a "confidence" from 0 to 1` })
    return ok
  })
  const items: Progress['items'] = {}
  for (const [id, p] of Object.entries(isObj(raw.items) ? raw.items : {})) {
    if (!ids.has(id)) issues.push({ level: 'warning', where, message: `items: ${id} (${(p as any)?.label ?? '?'}) is not in this checklist` })
    else if (!isObj(p) || !conf(p.confidence)) issues.push({ level: 'error', where, message: `items: ${id} needs a "confidence" from 0 to 1` })
    else items[id] = p as Progress['items'][string]
  }
  return { issues, progress: { areas, items } }
}

export type Tone = 'red' | 'amber' | 'green' | 'none'
export const tone = (c?: number): Tone => (c === undefined ? 'none' : c >= 0.75 ? 'green' : c >= 0.4 ? 'amber' : 'red')

/** Mean progress confidence of the fillable items; untracked items count as 0. */
export function meanConfidence(items: ChecklistItem[], progress: Progress): number | undefined {
  const fillable = items.filter((it) => FILLABLE.includes(it.type))
  if (fillable.length === 0) return undefined
  return fillable.reduce((sum, it) => sum + (progress.items[it.id]?.confidence ?? 0), 0) / fillable.length
}
