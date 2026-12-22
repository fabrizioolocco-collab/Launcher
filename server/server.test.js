import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fromDate, toDate } from './todos.js'

const PASSWORD = 'a-long-test-password'
const CALLBACK = 'https://claude.ai/api/mcp/auth_callback'
const dir = mkdtempSync(join(tmpdir(), 'todo-'))
let child, url, access, refresh

async function start(env = {}) {
  child = spawn(process.execPath, ['index.js'], { cwd: import.meta.dirname, env: { PATH: process.env.PATH, PORT: '0', DATA_DIR: dir, PASSWORD, ...env } })
  child.stderr.pipe(process.stderr)
  const port = await new Promise(done => child.stdout.on('data', d => { const m = /Listening on (\d+)/.exec(d); if (m) done(m[1]) }))
  url = `http://127.0.0.1:${port}`
}
const stop = () => new Promise(done => { child.on('exit', done); child.kill('SIGKILL') })
before(() => start())
after(stop)

const form = (path, fields) => fetch(url + path, { method: 'POST', redirect: 'manual', body: new URLSearchParams(fields) })
const rpc = async (method, params, token = access) => {
  const r = await fetch(url + '/mcp', { method: 'POST', headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params }) })
  return r.json()
}
const call = async (name, args = {}) => {
  const { result } = await rpc('tools/call', { name, arguments: args })
  const text = result.content[0].text
  return result.isError ? { error: text } : JSON.parse(text)
}
const phone = (body, password = PASSWORD) => fetch(url + '/sync', { method: 'POST', headers: { Authorization: `Bearer ${password}` }, body: JSON.stringify(body) })
const day = fromDate('2030-05-10')
const snapshot = { tz: 'Europe/Rome', categories: [{ id: 1, n: 'Casa', c: 0 }], done: [], todos: [
  { id: 7, t: 'Bollette', c: 1, d: day, h: -1, a: 0, r: 3, e: 1, u: 1, dn: 0 },
  { id: 8, t: 'Libro', c: 0, d: 0, h: -1, a: 0, r: 0, e: 1, u: 1, dn: 0 },
  { id: 9, t: 'Vecchio', c: 0, d: 0, h: -1, a: 0, r: 0, e: 1, u: 1, dn: 5 },
] }

test('dates', () => {
  assert.equal(fromDate('1970-01-01'), 2440588)
  assert.equal(toDate(day), '2030-05-10')
  assert.throws(() => fromDate('2030-02-30'))
})

test('closed without a sign-in, and it says where to sign in', async () => {
  const r = await fetch(url + '/mcp', { method: 'POST', body: '{}' })
  assert.equal(r.status, 401)
  const meta = await (await fetch(/resource_metadata="(.+)"/.exec(r.headers.get('www-authenticate'))[1])).json()
  assert.equal(meta.resource, url + '/mcp')
  const as = await (await fetch(meta.authorization_servers[0] + '/.well-known/oauth-authorization-server')).json()
  assert.deepEqual(as.code_challenge_methods_supported, ['S256'])
})

test('sign-in', async () => {
  const evil = await fetch(url + '/register', { method: 'POST', body: JSON.stringify({ redirect_uris: ['https://evil.example/cb'] }) })
  assert.equal(evil.status, 400)
  const { client_id } = await (await fetch(url + '/register', { method: 'POST', body: JSON.stringify({ redirect_uris: [CALLBACK] }) })).json()
  const verifier = 'v'.repeat(50)
  const ask = { client_id, redirect_uri: CALLBACK, response_type: 'code', code_challenge_method: 'S256', code_challenge: createHash('sha256').update(verifier).digest('base64url'), state: '"><script>' }
  const shown = await fetch(url + '/authorize?' + new URLSearchParams(ask))
  assert.equal(shown.status, 200)
  assert.ok(!(await shown.text()).includes('<script>'))
  assert.equal((await fetch(url + '/authorize?' + new URLSearchParams({ ...ask, redirect_uri: 'https://evil.example' }))).status, 400)
  assert.equal((await form('/authorize', { ...ask, password: 'wrong' })).status, 401)
  const go = async () => {
    const r = await form('/authorize', { ...ask, password: PASSWORD })
    assert.equal(r.status, 303)
    const to = new URL(r.headers.get('location'))
    assert.equal(to.origin + to.pathname, CALLBACK)
    assert.equal(to.searchParams.get('state'), ask.state)
    return to.searchParams.get('code')
  }
  const grant = { grant_type: 'authorization_code', client_id, redirect_uri: CALLBACK }
  assert.equal((await form('/token', { ...grant, code: await go(), code_verifier: 'other' })).status, 400)
  const code = await go()
  const t = await (await form('/token', { ...grant, code, code_verifier: verifier })).json()
  assert.equal((await form('/token', { ...grant, code, code_verifier: verifier })).status, 400)
  refresh = t.refresh_token
  access = (await (await form('/token', { grant_type: 'refresh_token', refresh_token: refresh })).json()).access_token
  assert.ok(access)
  assert.ok((await rpc('ping', {}, refresh)).error)
})

test('protocol', async () => {
  assert.equal((await rpc('initialize', { protocolVersion: '2025-06-18' })).result.protocolVersion, '2025-06-18')
  assert.equal((await rpc('tools/list')).result.tools.length, 5)
  assert.equal((await rpc('nope')).error.code, -32601)
  const note = await fetch(url + '/mcp', { method: 'POST', headers: { Authorization: `Bearer ${access}` }, body: JSON.stringify({ jsonrpc: '2.0', method: 'notifications/initialized' }) })
  assert.equal(note.status, 202)
  assert.equal((await fetch(url + '/mcp', { headers: { Authorization: `Bearer ${access}` } })).status, 405)
})

test('phone and Claude', async () => {
  assert.equal((await phone(snapshot, 'wrong')).status, 401)
  assert.equal((await phone({})).status, 400)
  const first = await (await phone({ ...snapshot, epoch: '', ack: 0 })).json()
  assert.deepEqual(first.ops, [])
  assert.deepEqual((await call('list_todos')).todos.map(t => t.title), ['Bollette', 'Libro'])

  const { created } = await call('create_todo', { title: 'Piscina', date: '2030-05-09', time: '13:00', category: 'casa' })
  assert.deepEqual({ ...created, id: '' }, { id: '', title: 'Piscina', category: 'Casa', date: '2030-05-09', time: '13:00', alert: 'alarm', waiting_for_phone: true })
  await call('update_todo', { id: created.id, time: '14:30' })
  assert.match((await call('update_todo', { id: '8', alert: 'alarm' })).error, /needs a date/)
  assert.match((await call('create_todo', { title: 'x', category: 'Boh' })).error, /Casa/)
  assert.match((await call('create_todo', { title: 'x', date: 'domani' })).error, /YYYY/)
  assert.match((await call('create_todo', { title: 'x', __proto__x: 1 })).error, /Unknown/)
  await call('complete_todo', { id: '7' })
  await call('delete_todo', { id: '8' })
  assert.deepEqual((await call('list_todos')).todos.map(t => [t.title, t.time]), [['Piscina', '14:30']])
  assert.match((await call('complete_todo', { id: '7' })).error, /no open todo/)
  assert.equal((await call('list_todos', { include_done: true })).done[0].title, 'Bollette')

  // A restart loses nothing: neither what waits for the phone nor the sign-in
  await stop(); await start()
  const { epoch, ops } = await (await phone({ ...snapshot, epoch: first.epoch, ack: 0 })).json()
  assert.deepEqual(ops.map(o => o.op), ['create', 'update', 'complete', 'delete'])
  assert.equal(ops[2].d, day)
  assert.ok(Number.isSafeInteger(ops[0].id))
  const applied = { ...snapshot, todos: [{ id: ops[0].id, ...ops[0].f, ...ops[1].f }], epoch, ack: ops[3].seq }
  // Another server's count doesn't drop anything
  assert.equal((await (await phone({ ...applied, epoch: 'other' })).json()).ops.length, 4)
  assert.equal((await (await phone(applied)).json()).ops.length, 0)
  const list = await call('list_todos')
  assert.deepEqual(list.todos.map(t => [t.title, t.waiting_for_phone]), [['Piscina', undefined]])
})

test('a new password signs out', async () => {
  await stop(); await start({ PASSWORD: PASSWORD + '2' })
  assert.equal((await rpc('ping')).error, 'invalid_token')
  await stop(); await start({ PASSWORD: 'short' })
  assert.equal((await phone(snapshot, 'short')).status, 503)
  assert.match(await (await fetch(url)).text(), /più corta/)
})
