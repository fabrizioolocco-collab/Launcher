// MinimaLauncher's todos for Claude: an MCP server (/mcp) with its own sign-in, and the door the
// phone syncs through (/sync). No dependencies; everything is kept in one JSON file.
import { createServer } from 'node:http'
import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { TOOLS, UserError, sync, validate } from './todos.js'

const PASSWORD = (process.env.PASSWORD ?? '').trim()
const MIN_PASSWORD = 16
const DIR = process.env.RAILWAY_VOLUME_MOUNT_PATH || process.env.DATA_DIR || './data'
const NO_VOLUME = Boolean(process.env.RAILWAY_ENVIRONMENT_ID || process.env.RAILWAY_ENVIRONMENT) && !process.env.RAILWAY_VOLUME_MOUNT_PATH
const FILE = join(DIR, 'todos.json')
const MAX_BODY = 4 * 1024 * 1024
const ACCESS_MS = 24 * 3600_000
const REFRESH_MS = 180 * 24 * 3600_000
const CODE_MS = 5 * 60_000
const PROTOCOLS = ['2025-11-25', '2025-06-18', '2025-03-26', '2024-11-05']
/** Where a sign-in may send its code: only Claude's own pages. */
const REDIRECTS = ['https://claude.ai/api/mcp/auth_callback', 'https://claude.com/api/mcp/auth_callback']

const sha = text => createHash('sha256').update(text).digest('hex')
const same = (a, b) => timingSafeEqual(Buffer.from(sha(a)), Buffer.from(sha(b)))
const ready = PASSWORD.length >= MIN_PASSWORD

// ---- what is kept

function load() {
  if (existsSync(FILE)) return JSON.parse(readFileSync(FILE, 'utf8'))
  return { epoch: randomUUID(), seq: 0, ops: [], snapshot: null, lastSync: 0, tokens: {}, password: '' }
}

function save() {
  const tmp = FILE + '.tmp'
  writeFileSync(tmp, JSON.stringify(data), { mode: 0o600 })
  renameSync(tmp, FILE)
}

mkdirSync(DIR, { recursive: true })
const data = load()
// A new password signs everyone out
if (data.password !== sha(PASSWORD)) {
  data.password = sha(PASSWORD)
  data.tokens = {}
}
save()

// ---- answers

class HttpError extends Error {
  constructor(status, body, headers = {}) {
    super(String(status))
    Object.assign(this, { status, body, headers })
  }
}

function send(res, status, body, headers = {}) {
  const html = typeof body === 'string'
  res.writeHead(status, {
    'Content-Type': html ? 'text/html; charset=utf-8' : 'application/json',
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
    ...(html ? { 'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'" } : {}),
    ...headers,
  })
  res.end(body === undefined ? '' : html ? body : JSON.stringify(body))
}

async function read(req) {
  const parts = []
  let size = 0
  for await (const part of req) {
    size += part.length
    if (size > MAX_BODY) throw new HttpError(413, { error: 'too_large' })
    parts.push(part)
  }
  return Buffer.concat(parts).toString('utf8')
}

async function readJson(req) {
  try {
    return JSON.parse(await read(req))
  } catch (e) {
    if (e instanceof HttpError) throw e
    throw new HttpError(400, { error: 'invalid_json' })
  }
}

const base = req => process.env.RAILWAY_PUBLIC_DOMAIN ? `https://${process.env.RAILWAY_PUBLIC_DOMAIN}` : `http://${req.headers.host}`
const bearer = req => /^Bearer (.+)$/i.exec(req.headers.authorization ?? '')?.[1].trim() ?? ''
const escape = text => String(text).replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`)
/** Slows down whoever tries passwords. */
const pause = () => new Promise(done => setTimeout(done, 700))

const page = body => `<!doctype html><html lang="it"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>ToDo MinimaLauncher</title>
<style>:root{color-scheme:light dark}body{font:17px/1.5 system-ui,sans-serif;max-width:24rem;margin:15vh auto;padding:0 20px}h1{font-size:1.3rem}input,button{font:inherit;box-sizing:border-box;width:100%;padding:12px;margin-top:10px;border-radius:10px;border:1px solid #888}button{cursor:pointer;font-weight:600}.bad{color:#d33}</style>${body}</html>`

function statusPage() {
  const line = (ok, good, bad) => `<p${ok ? '' : ' class="bad"'}>${ok ? '✓' : '✗'} ${ok ? good : bad}</p>`
  return page('<h1>ToDo MinimaLauncher</h1>' +
    line(true, 'Il server è acceso', '') +
    line(ready, 'Password impostata', `Manca la variabile PASSWORD, o è più corta di ${MIN_PASSWORD} caratteri`) +
    line(!NO_VOLUME, 'Spazio dati collegato', 'Manca il volume: a ogni riavvio Claude andrebbe ricollegato') +
    line(data.lastSync > 0, 'Il telefono si è collegato', 'Il telefono non si è ancora collegato'))
}

// ---- Claude's sign-in (OAuth with PKCE: the password is typed on our page, Claude never sees it)

const codes = new Map()

function checkAuthorize(p) {
  // Wrong here means the answer can't be sent anywhere safe: it is shown instead
  if (!REDIRECTS.includes(p.get('redirect_uri'))) throw new HttpError(400, page('<h1>Collegamento non valido</h1><p>La richiesta non arriva da Claude.</p>'))
  if (p.get('response_type') !== 'code' || p.get('code_challenge_method') !== 'S256' || !p.get('code_challenge'))
    throw new HttpError(400, page('<h1>Collegamento non valido</h1><p>Riprova da Claude.</p>'))
}

function loginPage(p, wrong) {
  const hidden = ['client_id', 'redirect_uri', 'response_type', 'code_challenge', 'code_challenge_method', 'state', 'scope', 'resource']
    .filter(k => p.has(k)).map(k => `<input type="hidden" name="${k}" value="${escape(p.get(k))}">`).join('')
  return page(`<h1>Collega Claude ai tuoi ToDo</h1><p>Claude potrà leggere, creare, modificare e cancellare i ToDo del telefono.</p>
<form method="post" action="/authorize">${hidden}<input type="password" name="password" placeholder="Password" autocomplete="current-password" autofocus required>
${wrong ? '<p class="bad">Password sbagliata</p>' : ''}<button>Collega</button></form>`)
}

async function authorize(req, res, url) {
  if (req.method === 'GET') {
    checkAuthorize(url.searchParams)
    return send(res, 200, loginPage(url.searchParams, false))
  }
  const p = new URLSearchParams(await read(req))
  checkAuthorize(p)
  if (!same(p.get('password') ?? '', PASSWORD)) {
    await pause()
    return send(res, 401, loginPage(p, true))
  }
  for (const [code, c] of codes) if (c.until < Date.now()) codes.delete(code)
  const code = randomBytes(32).toString('base64url')
  codes.set(code, { redirect: p.get('redirect_uri'), client: p.get('client_id') ?? '', challenge: p.get('code_challenge'), until: Date.now() + CODE_MS })
  const to = new URL(p.get('redirect_uri'))
  to.searchParams.set('code', code)
  if (p.has('state')) to.searchParams.set('state', p.get('state'))
  send(res, 303, undefined, { Location: to.href })
}

function issue(kind, ms) {
  const token = randomBytes(32).toString('base64url')
  data.tokens[sha(token)] = { kind, until: Date.now() + ms }
  return token
}

const valid = (token, kind) => {
  const t = token && data.tokens[sha(token)]
  return t && t.kind === kind && t.until > Date.now() ? t : null
}

async function token(req, res) {
  const p = new URLSearchParams(await read(req))
  const bad = error => { throw new HttpError(400, { error }) }
  for (const [k, t] of Object.entries(data.tokens)) if (t.until < Date.now()) delete data.tokens[k]
  let refresh
  if (p.get('grant_type') === 'authorization_code') {
    const code = codes.get(p.get('code') ?? '')
    codes.delete(p.get('code') ?? '')
    const challenge = createHash('sha256').update(p.get('code_verifier') ?? '').digest('base64url')
    if (!code || code.until < Date.now() || code.redirect !== p.get('redirect_uri') || code.client !== (p.get('client_id') ?? '') || code.challenge !== challenge) bad('invalid_grant')
    refresh = issue('refresh', REFRESH_MS)
  } else if (p.get('grant_type') === 'refresh_token') {
    refresh = p.get('refresh_token') ?? ''
    const t = valid(refresh, 'refresh')
    if (!t) bad('invalid_grant')
    t.until = Date.now() + REFRESH_MS
  } else bad('unsupported_grant_type')
  const access = issue('access', ACCESS_MS)
  save()
  send(res, 200, { access_token: access, token_type: 'Bearer', expires_in: ACCESS_MS / 1000, refresh_token: refresh, scope: 'todos' })
}

async function register(req, res) {
  const body = await readJson(req)
  const uris = Array.isArray(body?.redirect_uris) ? body.redirect_uris : []
  if (!uris.length || !uris.every(u => REDIRECTS.includes(u))) throw new HttpError(400, { error: 'invalid_redirect_uri' })
  // Nothing to remember: what counts is the password and where the code is sent
  send(res, 201, {
    client_id: randomUUID(), client_id_issued_at: Math.floor(Date.now() / 1000), client_name: String(body.client_name ?? 'Claude').slice(0, 100), redirect_uris: uris,
    grant_types: ['authorization_code', 'refresh_token'], response_types: ['code'], token_endpoint_auth_method: 'none',
  })
}

// ---- MCP

function answer(message) {
  const { id, method, params } = message ?? {}
  if (message?.jsonrpc !== '2.0' || typeof method !== 'string') return { jsonrpc: '2.0', id: id ?? null, error: { code: -32600, message: 'Invalid request' } }
  if (id === undefined) return null
  const result = r => ({ jsonrpc: '2.0', id, result: r })
  switch (method) {
    case 'initialize': return result({
      protocolVersion: PROTOCOLS.includes(params?.protocolVersion) ? params.protocolVersion : PROTOCOLS[0],
      capabilities: { tools: {} },
      serverInfo: { name: 'minima-todo', title: 'ToDo MinimaLauncher', version: '1.0.0' },
      instructions: 'The todos of the user\'s phone. Use these tools, not the calendar, when the user speaks of a todo, a task or a reminder. Changes reach the phone at its next sync, usually when the user opens its home screen, at the latest within about 15 minutes or a little more: say it only if it matters (e.g. an alarm due very soon).',
    })
    case 'ping': return result({})
    case 'tools/list': return result({ tools: TOOLS.map(({ run, ...tool }) => tool) })
    case 'tools/call': {
      const tool = TOOLS.find(t => t.name === params?.name)
      if (!tool) return { jsonrpc: '2.0', id, error: { code: -32602, message: `Unknown tool: ${params?.name}` } }
      try {
        const out = tool.run(data, validate(tool.inputSchema, params.arguments ?? {}))
        if (!tool.annotations.readOnlyHint) save()
        return result({ content: [{ type: 'text', text: JSON.stringify(out) }] })
      } catch (e) {
        if (!(e instanceof UserError)) throw e
        return result({ content: [{ type: 'text', text: e.message }], isError: true })
      }
    }
    default: return { jsonrpc: '2.0', id, error: { code: -32601, message: `Unknown method: ${method}` } }
  }
}

async function mcp(req, res) {
  if (!valid(bearer(req), 'access')) throw new HttpError(401, { error: 'invalid_token' }, {
    'WWW-Authenticate': `Bearer resource_metadata="${base(req)}/.well-known/oauth-protected-resource/mcp"`,
  })
  if (req.method !== 'POST') throw new HttpError(405, { error: 'method_not_allowed' }, { Allow: 'POST' })
  const body = await readJson(req)
  const answers = (Array.isArray(body) ? body : [body]).map(answer).filter(Boolean)
  if (!answers.length) return send(res, 202, undefined)
  send(res, 200, Array.isArray(body) ? answers : answers[0])
}

// ---- the phone

async function phone(req, res) {
  if (!same(bearer(req), PASSWORD)) {
    await pause()
    throw new HttpError(401, { error: 'wrong_password' })
  }
  const body = await readJson(req)
  let out
  try {
    out = sync(data, body ?? {})
  } catch (e) {
    if (e instanceof UserError) throw new HttpError(400, { error: e.message })
    throw e
  }
  save()
  send(res, 200, out)
}

// ---- the doors

async function route(req, res) {
  const url = new URL(req.url, 'http://localhost')
  const path = url.pathname.replace(/(.)\/$/, '$1')
  if (path === '/' && req.method === 'GET') return send(res, 200, statusPage())
  if (!ready) throw new HttpError(503, { error: `PASSWORD is missing or shorter than ${MIN_PASSWORD} characters` })
  if (path === '/mcp') return mcp(req, res)
  if (path === '/sync' && req.method === 'POST') return phone(req, res)
  if (path === '/authorize' && ['GET', 'POST'].includes(req.method)) return authorize(req, res, url)
  if (path === '/token' && req.method === 'POST') return token(req, res)
  if (path === '/register' && req.method === 'POST') return register(req, res)
  if (path === '/.well-known/oauth-protected-resource' || path === '/.well-known/oauth-protected-resource/mcp') return send(res, 200, {
    resource: `${base(req)}/mcp`, authorization_servers: [base(req)], bearer_methods_supported: ['header'], scopes_supported: ['todos'],
  })
  if (path === '/.well-known/oauth-authorization-server') return send(res, 200, {
    issuer: base(req), authorization_endpoint: `${base(req)}/authorize`, token_endpoint: `${base(req)}/token`, registration_endpoint: `${base(req)}/register`,
    response_types_supported: ['code'], grant_types_supported: ['authorization_code', 'refresh_token'], code_challenge_methods_supported: ['S256'],
    token_endpoint_auth_methods_supported: ['none'], scopes_supported: ['todos'],
  })
  throw new HttpError(404, { error: 'not_found' })
}

const server = createServer((req, res) => {
  route(req, res).catch(e => {
    if (!(e instanceof HttpError)) console.error(e)
    if (res.headersSent) return res.destroy()
    if (e instanceof HttpError) send(res, e.status, e.body, e.headers)
    else send(res, 500, { error: 'server_error' })
  })
})
server.listen(Number(process.env.PORT ?? 8080), () => {
  console.log(`Listening on ${server.address().port}. Password: ${ready ? 'set' : 'MISSING OR TOO SHORT'}. Data in ${DIR}${NO_VOLUME ? ' (NO VOLUME: lost at every deploy)' : ''}`)
})
process.on('SIGTERM', () => server.close(() => process.exit(0)))
