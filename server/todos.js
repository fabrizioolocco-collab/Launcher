// The todos as Claude sees them: what the phone last sent, with the changes it has not taken yet on
// top. The phone stays the one that owns the todos: every change of Claude is an operation it applies.
import { randomInt } from 'node:crypto'

const EPOCH_JULIAN_DAY = 2440588
const DAY_MS = 86400000
export const ALERTS = ['none', 'notification', 'alarm']
export const REPEATS = ['none', 'daily', 'weekly', 'monthly', 'yearly', 'weekdays', 'custom']
export const UNITS = ['day', 'week', 'month', 'year']

/** A mistake in what was asked, told to Claude in words it can act on. */
export class UserError extends Error {}

export const toDate = day => day ? new Date((day - EPOCH_JULIAN_DAY) * DAY_MS).toISOString().slice(0, 10) : null

export function fromDate(text) {
  if (text === 'none') return 0
  const ms = /^\d{4}-\d{2}-\d{2}$/.test(text) ? Date.parse(text + 'T00:00:00Z') : NaN
  if (Number.isNaN(ms) || new Date(ms).toISOString().slice(0, 10) !== text) throw new UserError(`"${text}" is not a date: use YYYY-MM-DD, or "none".`)
  return ms / DAY_MS + EPOCH_JULIAN_DAY
}

export const toTime = min => min >= 0 ? `${String(Math.floor(min / 60)).padStart(2, '0')}:${String(min % 60).padStart(2, '0')}` : null

export function fromTime(text) {
  if (text === 'none') return -1
  const m = /^([01]?\d|2[0-3]):([0-5]\d)$/.exec(text)
  if (!m) throw new UserError(`"${text}" is not a time: use HH:MM (24 hours), or "none".`)
  return Number(m[1]) * 60 + Number(m[2])
}

const pick = (list, value, name) => {
  const i = list.indexOf(value)
  if (i < 0) throw new UserError(`${name} must be one of: ${list.join(', ')}.`)
  return i
}

const zone = data => data.snapshot?.tz || process.env.TZ || 'Europe/Rome'

export function today(data) {
  const format = tz => new Intl.DateTimeFormat('en-CA', { timeZone: tz, year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date())
  try { return format(zone(data)) } catch { return format('UTC') }
}

/** The todos not done, with the waiting operations applied; `pending` marks those the phone doesn't know yet. */
export function current(data) {
  const todos = new Map((data.snapshot?.todos ?? []).filter(t => !t.dn).map(t => [String(t.id), { ...t }]))
  const completed = []
  for (const op of data.ops) {
    const id = String(op.id)
    if (op.op === 'create') todos.set(id, { id: op.id, ...op.f, pending: true })
    const t = todos.get(id)
    if (!t) continue
    if (op.op === 'update') Object.assign(t, op.f, { pending: true })
    if (op.op === 'delete') todos.delete(id)
    if (op.op === 'complete') {
      completed.push({ id: t.id, t: t.t, c: t.c, d: fromDate(today(data)), pending: true })
      // A recurring one comes back with its next date once the phone has worked it out
      todos.delete(id)
    }
  }
  return { todos: [...todos.values()], completed }
}

const categories = data => data.snapshot?.categories ?? []

function categoryId(data, name) {
  if (name === 'none') return 0
  const found = categories(data).find(c => c.n.trim().toLowerCase() === name.trim().toLowerCase())
  if (!found) throw new UserError(`There is no category "${name}". The categories are: ${categories(data).map(c => c.n).join(', ') || '(none)'}. Categories are added on the phone.`)
  return found.id
}

function show(data, t) {
  const out = { id: String(t.id), title: t.t }
  const category = categories(data).find(c => c.id === t.c)
  if (category) out.category = category.n
  if (t.d) out.date = toDate(t.d)
  if (t.h >= 0) out.time = toTime(t.h)
  if (t.a) out.alert = ALERTS[t.a]
  if (t.r) out.repeat = REPEATS[t.r] === 'custom' ? `every ${t.e} ${UNITS[t.u]}(s)` : REPEATS[t.r]
  if (t.d && out.date < today(data)) out.late = true
  if (t.pending) out.waiting_for_phone = true
  return out
}

/** The fields given by Claude, in the phone's own form. */
function fields(data, a) {
  const f = {}
  if (a.title !== undefined) {
    f.t = a.title.trim()
    if (!f.t) throw new UserError('The title is empty.')
    if (f.t.length > 500) throw new UserError('The title is longer than 500 characters.')
  }
  if (a.category !== undefined) f.c = categoryId(data, a.category)
  if (a.date !== undefined) f.d = fromDate(a.date)
  if (a.time !== undefined) f.h = fromTime(a.time)
  if (a.alert !== undefined) f.a = pick(ALERTS, a.alert, 'alert')
  if (a.repeat !== undefined) {
    f.r = pick(REPEATS, a.repeat, 'repeat')
    if (a.repeat === 'custom') {
      if (!Number.isInteger(a.repeat_every) || a.repeat_every < 1 || a.repeat_every > 999 || !a.repeat_unit)
        throw new UserError('A custom repeat needs repeat_every (1-999) and repeat_unit.')
      f.e = a.repeat_every
      f.u = pick(UNITS, a.repeat_unit, 'repeat_unit')
    }
  }
  return f
}

function check(t) {
  if (t.h >= 0 && !t.d) throw new UserError('A todo with a time needs a date.')
  if (t.a && !t.d) throw new UserError('A todo with an alert needs a date.')
}

function find(data, id) {
  const t = current(data).todos.find(t => String(t.id) === String(id))
  if (!t) throw new UserError(`There is no open todo with id ${id}. Ids come from list_todos.`)
  return t
}

function push(data, op) {
  data.ops.push({ seq: ++data.seq, at: Date.now(), ...op })
}

const text = { type: 'string' }
const id = { type: 'string', description: 'The id given by list_todos.' }
const editable = {
  title: { ...text, description: 'What there is to do, short.' },
  date: { ...text, description: 'Due date, YYYY-MM-DD. "none" for no date.' },
  time: { ...text, description: 'Due time, HH:MM in 24 hours, in the user\'s time zone. "none" for no time.' },
  category: { ...text, description: 'Name of an existing category (list_todos gives them). "none" for no category.' },
  alert: { type: 'string', enum: ALERTS, description: 'How the phone reminds at the due time (at 9:00 without a time). "alarm" rings on the full screen.' },
  repeat: { type: 'string', enum: REPEATS, description: 'weekdays = Monday to Friday. custom needs repeat_every and repeat_unit.' },
  repeat_every: { type: 'integer', minimum: 1, maximum: 999 },
  repeat_unit: { type: 'string', enum: UNITS },
}
const object = (properties, required = []) => ({ type: 'object', properties, required, additionalProperties: false })

/** What each tool does; `run` gets the data and the arguments, already checked against the schema. */
export const TOOLS = [
  {
    name: 'list_todos',
    title: 'List todos',
    description: 'The user\'s open todos on their phone, with today\'s date and the categories. Can be narrowed by dates, category or words.',
    inputSchema: object({
      from: { ...text, description: 'Only from this date, YYYY-MM-DD.' },
      to: { ...text, description: 'Only up to this date (included), YYYY-MM-DD. Late todos are kept out by from.' },
      category: { ...text, description: 'Only this category.' },
      query: { ...text, description: 'Only titles with these words.' },
      include_done: { type: 'boolean', description: 'Also the ones completed in the last 60 days.' },
    }),
    annotations: { readOnlyHint: true, openWorldHint: false },
    run(data, a) {
      const from = a.from && fromDate(a.from), to = a.to && fromDate(a.to)
      const category = a.category === undefined ? null : categoryId(data, a.category)
      const query = a.query?.trim().toLowerCase()
      const wanted = t => (!from || t.d >= from) && (!to || t.d && t.d <= to) && (category === null || t.c === category) && (!query || t.t.toLowerCase().includes(query))
      const { todos, completed } = current(data)
      const out = {
        today: today(data),
        time_zone: zone(data),
        phone_last_seen: data.lastSync ? new Date(data.lastSync).toISOString() : 'never: the phone has not connected yet, so its todos are missing here',
        categories: categories(data).map(c => c.n),
        todos: todos.filter(wanted).sort((x, y) => (x.d || Infinity) - (y.d || Infinity) || x.h - y.h).map(t => show(data, t)),
      }
      if (a.include_done) out.done = [...(data.snapshot?.done ?? []), ...completed].filter(wanted).slice(-200).reverse()
        .map(t => ({ title: t.t, done_on: toDate(t.d) }))
      return out
    },
  },
  {
    name: 'create_todo',
    title: 'Create a todo',
    description: 'Adds a todo to the user\'s phone. For things to do and reminders; an appointment with other people belongs in the calendar. With a time and no alert given, it rings as an alarm.',
    inputSchema: object(editable, ['title']),
    annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false },
    run(data, a) {
      const f = { c: 0, d: 0, h: -1, a: 0, r: 0, e: 1, u: 1, ...fields(data, a) }
      // As in the app: a time brings an alarm, unless said otherwise
      if (f.h >= 0 && a.alert === undefined) f.a = 2
      check(f)
      // Far above the ids the phone gives to its own todos
      const op = { op: 'create', id: 2 ** 52 + randomInt(2 ** 47), f }
      push(data, op)
      return { created: show(data, find(data, op.id)) }
    },
  },
  {
    name: 'update_todo',
    title: 'Change a todo',
    description: 'Changes an open todo: only the fields given.',
    inputSchema: object({ id, ...editable }, ['id']),
    annotations: { readOnlyHint: false, destructiveHint: true, idempotentHint: true, openWorldHint: false },
    run(data, a) {
      const t = find(data, a.id)
      const f = fields(data, a)
      if (!Object.keys(f).length) throw new UserError('Nothing to change was given.')
      // Without a date there is no time and no alert left
      if (f.d === 0) { f.h ??= -1; f.a ??= 0 }
      check({ ...t, ...f })
      push(data, { op: 'update', id: t.id, f })
      return { updated: show(data, find(data, t.id)) }
    },
  },
  {
    name: 'complete_todo',
    title: 'Complete a todo',
    description: 'Marks a todo as done. A recurring one moves to its next date.',
    inputSchema: object({ id }, ['id']),
    annotations: { readOnlyHint: false, destructiveHint: false, openWorldHint: false },
    run(data, a) {
      const t = find(data, a.id)
      // The date tells the phone which occurrence was meant, if it was done there too meanwhile
      push(data, { op: 'complete', id: t.id, d: t.d })
      return { completed: t.t, ...(t.r ? { note: 'It repeats: the next date shows up once the phone has synced.' } : {}) }
    },
  },
  {
    name: 'delete_todo',
    title: 'Delete a todo',
    description: 'Deletes an open todo for good, without marking it done. Only when the user asks to delete it.',
    inputSchema: object({ id }, ['id']),
    annotations: { readOnlyHint: false, destructiveHint: true, idempotentHint: true, openWorldHint: false },
    run(data, a) {
      const t = find(data, a.id)
      push(data, { op: 'delete', id: t.id })
      return { deleted: t.t }
    },
  },
]

/** The arguments against the tool's schema: names, types, required ones. */
export function validate(schema, args) {
  if (typeof args !== 'object' || args === null || Array.isArray(args)) throw new UserError('The arguments must be an object.')
  const out = {}
  for (const [key, value] of Object.entries(args)) {
    const s = Object.hasOwn(schema.properties, key) ? schema.properties[key] : null
    if (!s) throw new UserError(`Unknown argument "${key}".`)
    if (value === null) continue
    if (key === 'id' && typeof value === 'number') { out.id = String(value); continue }
    const ok = s.type === 'integer' ? Number.isInteger(value) : typeof value === s.type
    if (!ok) throw new UserError(`"${key}" must be a ${s.type}.`)
    out[key] = value
  }
  for (const key of schema.required) if (out[key] === undefined) throw new UserError(`"${key}" is missing.`)
  return out
}

/**
 * The phone's visit: it brings its todos and the last operation it applied, and takes the ones after.
 * An `epoch` that isn't ours means it was counting on other data: nothing is taken as applied.
 */
export function sync(data, body) {
  if (!Array.isArray(body.todos) || !Array.isArray(body.categories) || !Array.isArray(body.done)) throw new UserError('Bad sync request.')
  if (body.epoch === data.epoch && Number.isInteger(body.ack)) data.ops = data.ops.filter(op => op.seq > body.ack)
  data.snapshot = { tz: String(body.tz || ''), todos: body.todos, categories: body.categories, done: body.done }
  data.lastSync = Date.now()
  return { epoch: data.epoch, ops: data.ops }
}
