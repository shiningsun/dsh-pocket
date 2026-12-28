import { createServer } from 'node:http'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { mkdtemp, rm, writeFile } from 'node:fs/promises'
import { request as httpRequest } from 'node:http'
import type { AddressInfo } from 'node:net'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { after, before, test } from 'node:test'
import { resolveConfig } from '../src/config.ts'
import { checkLogin, checkOrigin } from '../src/identity.ts'
import { isTailscaleIp } from '../src/tailnet.ts'
import { redact } from '../src/errors.ts'
import { decodeHeader } from '../src/identity.ts'
import { loadHostId, start } from '../src/index.ts'
import { projectEvent } from '../src/projection.ts'

const HOST = 'desk.example.ts.net:8443'
const LOGIN = 'owner@example.com'
const listeners = new Map<string, Function[]>()
const disposers: Function[] = []
const prompts: any[] = []
let followAborted = false

const event = (type: string, seq: number, data: any, surfaceOp?: unknown) => ({ type, seq, time: 0, data, surfaceOp })
const userEvent = event('user/message', 1, { id: 'm1', content: [{ type: 'text', text: 'hi' }], source: { kind: 'user' } }, 'append')

const creations: any[] = []
const commands: string[] = []
const speech = { enabled: true }
const uploads: { kind: string; name?: string; bytes: number }[] = []
async function stored(request: any, kind: string) {
  let bytes = 0
  try { for await (const chunk of request.data) bytes += chunk.length } catch (error) { throw Object.assign(new Error('wrapped'), { code: 'gateway/internal' }) }
  uploads.push({ kind, name: request.name, bytes })
  return { receiptId: randomUUID() }
}

const ctx = {
  workspaceRegistry: { archivedSessionIds: ['old'], list: () => [{ id: 'w1', title: 'Work', path: '/work', sessionIds: ['a'] }] },
  agentDefaultModel: { currentSelection: () => ({ provider: 'p', model: 'm1' }) },
  llm: {
    listProviders: () => [{ id: 'p', name: 'P' }, { id: 'x', name: 'X' }],
    listModels: async (provider: string) => {
      if (provider === 'x') throw new Error('http://secret')
      return [{ id: 'm1', name: 'M1' }]
    },
    resolveModelInfo: async () => ({ reasoning: { efforts: [{ id: 'high', name: 'High' }] } }),
  },
  sessionController: {
    list: async () => ({ items: [
      { sessionId: 'a', updatedAt: 0, running: false, blank: false, projections: { values: { title: 'A' } } },
      { sessionId: 'child', updatedAt: 0, running: false, blank: false, origin: 'subagent' },
    ] }),
    events: async () => ({ records: [{ event: userEvent }], hasMore: false, cursor: 1 }),
    async *follow(request: any, signal: AbortSignal) {
      if (request.address.sessionId === 'missing') throw Object.assign(new Error('secret path'), { code: 'session/not-found' })
      yield { type: 'snapshot' as const, records: [{ event: userEvent }], hasMore: false, cursor: 1 }
      yield { type: 'assistant-stream' as const, frame: { type: 'chunk' as const, attemptId: 't', index: 0, chunk: { type: 'text-delta', text: 'yo' } } }
      await new Promise(resolve => signal.addEventListener('abort', resolve, { once: true }))
      followAborted = true
    },
    selectModel: async (request: any) => {
      if (request.model === 'nope') throw Object.assign(new Error('x'), { code: 'session/model-unavailable' })
      return { selected: { provider: request.provider, model: request.model } }
    },
    projections: async ({ sessionId }: any) => sessionId === 'missing' ? null
      : { values: { modelSelection: { next: null }, permissions: { currentValue: 'read-only' } } },
    resolveAgent: async (id: string) => ({ agent: { id, session: { id } } }),
    create: async (request: any) => {
      if (request.workspaceId === 'gone') throw Object.assign(new Error('x'), { code: 'workspace/not-found' })
      creations.push(request)
      return { sessionId: request.sessionId }
    },
    prompt: async (request: any) => { prompts.push(request); return { accepted: true as const } },
  },
  permissionPresets: { catalog: () => ({ options: [{ value: 'read-only', name: 'Read Only' }, { value: 'workspace-write', name: 'Workspace Write' }] }) },
  get: (name: string) => name === 'speechToText' && speech.enabled ? {
    snapshot: () => ({ selection: { providerId: 'local' }, providers: [{ id: 'local', preparation: { phase: 'standby' } }] }),
    resolve: (request: any) => request,
    transcribe: async (spec: any) => ({ text: `heard ${spec.audio.length} bytes` }),
  } : undefined,
  fileUploads: {
    uploadStream: async (request: any) => stored(request, 'file'),
    uploadImageStream: async (request: any) => stored(request, request.mediaType),
  },
  commands: { execute: async (_agent: unknown, line: string) => { commands.push(line); return { result: { kind: 'success' } } } },
  on(name: string, listener: Function, options?: { prepend?: boolean }) {
    const list = listeners.get(name) ?? []
    if (options?.prepend) list.unshift(listener)
    else list.push(listener)
    listeners.set(name, list)
  },
  effect(callback: () => Function) { disposers.push(callback()) },
}

let port = 0
let stateDir = ''

before(async () => {
  stateDir = await mkdtemp(join(tmpdir(), 'companion-'))
  const server = await start(ctx, { allowedLogin: LOGIN, publicHost: HOST, port: 0, stateDir, maxUploadBytes: 1000 })
  port = (server.address() as AddressInfo).port
})

after(async () => {
  for (const dispose of disposers) await dispose()
  await rm(stateDir, { recursive: true, force: true })
})

const identity = { host: HOST, 'tailscale-user-login': LOGIN }

function call(path: string, options: { method?: string; headers?: Record<string, string>; body?: unknown } = {}) {
  return new Promise<{ status: number; body: any }>((resolve, reject) => {
    const request = httpRequest({
      port, path, method: options.method ?? 'GET',
      headers: { ...(options.headers ?? identity), ...(options.body === undefined ? {} : { 'content-type': 'application/json' }) },
    }, (response) => {
      let text = ''
      response.on('data', chunk => { text += chunk })
      response.on('end', () => resolve({ status: response.statusCode!, body: JSON.parse(text) }))
    })
    request.on('error', reject)
    request.end(options.body === undefined ? undefined : JSON.stringify(options.body))
  })
}

/** Open an SSE stream and wait for named events. */
function stream(path: string) {
  let text = ''
  let wake = () => {}
  const request = httpRequest({ port, path, headers: identity })
  request.on('response', response => response.on('data', (chunk) => { text += chunk; wake() }))
  request.on('error', () => {})
  request.end()
  return {
    async until(name: string): Promise<any> {
      for (;;) {
        const match = new RegExp(`event: ${name}\\ndata: (.*)\\n`).exec(text)
        if (match) { text = text.slice(match.index + match[0].length); return JSON.parse(match[1]!) }
        await new Promise<void>(resolve => { wake = resolve })
      }
    },
    close: () => request.destroy(),
  }
}

test('config requires a login and a published host', () => {
  assert.equal(resolveConfig({}).allowedLogin, '')
  assert.throws(() => resolveConfig({ allowedLogin: LOGIN, publicHost: HOST, host: '0.0.0.0' }), /127/)
})

test('caller checks', async () => {
  assert.equal((await call('/health', { headers: { host: HOST } })).status, 200)
  assert.equal((await call('/v1/me', { headers: { host: HOST } })).status, 401)
  assert.equal((await call('/v1/me', { headers: { ...identity, 'tailscale-user-login': 'x@example.com' } })).status, 403)
  assert.equal((await call('/v1/me', { headers: { ...identity, host: 'evil.example' } })).status, 403)
  assert.equal((await call('/health', { headers: { ...identity, origin: 'https://evil.example' } })).status, 403)
  assert.equal((await call('/v1/me')).body.login, LOGIN)
  assert.equal(decodeHeader('=?utf-8?q?Ferris_B=C3=BCller?='), 'Ferris Büller')
})

test('list hides subagents and history is projected', async () => {
  const list = await call('/v1/sessions')
  assert.deepEqual(list.body.items.map((item: any) => [item.sessionId, item.title]), [['a', 'A']])
  const history = await call('/v1/sessions/a/history')
  assert.equal(history.body.items[0].text, 'hi')
  assert.equal((await call('/v1/sessions/a/history?beforeSeq=-1')).status, 400)
})

test('projection drops system, synthetic and replacement records', () => {
  assert.equal(projectEvent(event('system/message', 1, {}), redact), undefined)
  assert.equal(projectEvent(event('request/header', 1, { header: {} }), redact), undefined)
  assert.equal(projectEvent(event('user/message', 1, { content: [{ type: 'text', text: 'x' }], source: { kind: 'user-approval' } }), redact), undefined)
  assert.equal(projectEvent({ ...userEvent, surfaceOp: { op: 'replace' } }, redact), undefined)
  assert.equal(redact('key sk-abcdefgh12345 at C:\\Users\\bob\\x'), 'key [redacted] at C:\\Users\\[user]\\x')
})

test('prompt validation and admission', async () => {
  const requestId = randomUUID()
  const post = (id: string, body: unknown) => call(`/v1/sessions/${id}/prompts`, { method: 'POST', body })
  assert.equal((await post('a', { requestId: 'no', text: 'x' })).status, 400)
  assert.equal((await post('a', { requestId, text: '  ' })).status, 400)
  assert.equal((await post('a', { requestId, text: 'x'.repeat(32_769) })).status, 413)
  assert.equal((await post('old', { requestId, text: 'x' })).body.error.code, 'session-archived')
  assert.equal((await post('a', { requestId, text: '漢'.repeat(32_768) })).status, 202)
  assert.equal(prompts.at(-1).requestId, requestId)
})

test('session stream sends reset and deltas and aborts the follow on close', async () => {
  const missing = await call('/v1/sessions/missing/stream')
  assert.equal(missing.status, 404)
  assert.doesNotMatch(JSON.stringify(missing.body), /secret/)
  const sse = stream('/v1/sessions/a/stream')
  assert.equal((await sse.until('reset')).items[0].text, 'hi')
  assert.equal((await sse.until('assistant-delta')).textDelta, 'yo')
  sse.close()
  while (!followAborted) await new Promise(resolve => setTimeout(resolve, 5))
})

const agent = { id: 'a', session: { id: 'a', header: {}, snapshotEvents: () => [event('tool/call', 2, { callId: 'c', arguments: 'npm publish' })] } }
const ask = (next: () => Promise<string>, signal?: AbortSignal) =>
  listeners.get('approval/request')![0]!({ agent, toolName: 'bash', callId: 'c', signal }, next) as Promise<string>
const never = () => new Promise<string>(() => {})

test('phone answers an approval', async () => {
  const sse = stream('/v1/events')
  await sse.until('attention')
  const outcome = ask(async () => 'unavailable')
  const approval = await sse.until('approval-requested')
  assert.equal(approval.detail, 'npm publish')
  const decide = (decision: string) => call(`/v1/approvals/${approval.approvalId}/decision`, { method: 'POST', body: { decision } })
  assert.equal((await decide('allow-once')).body.outcome, 'allowed-once')
  assert.equal(await outcome, 'allowed-once')
  assert.equal((await decide('allow-once')).status, 200)
  assert.equal((await decide('reject')).body.error.code, 'approval-resolved')
  sse.close()
})

test('desktop or cancellation settles an approval', async () => {
  const sse = stream('/v1/events')
  await sse.until('attention')
  assert.equal(await ask(async () => 'rejected'), 'rejected')
  assert.equal((await sse.until('approval-resolved')).outcome, 'rejected')
  const abort = new AbortController()
  const outcome = ask(never, abort.signal)
  await sse.until('approval-requested')
  abort.abort()
  assert.equal(await outcome, 'cancelled')
  sse.close()
})

test('a failed turn is reported with a redacted message', async () => {
  const sse = stream('/v1/events')
  await sse.until('attention')
  listeners.get('session/event')![0]!({ id: 'a' }, event('turn/end', 3, { reason: { kind: 'error', error: { message: 'bad token=abc123' } } }))
  assert.deepEqual(await sse.until('session-status'), { sessionId: 'a', state: 'failed', errorMessage: 'bad token=[redacted]' })
  sse.close()
})

test('creates a Session in a known workspace only', async () => {
  assert.deepEqual((await call('/v1/workspaces')).body.items, [{ workspaceId: 'w1', title: 'Work', path: '/work', sessionIds: ['a'] }])
  const requestId = randomUUID()
  const created = await call('/v1/sessions', { method: 'POST', body: { requestId, workspaceId: 'w1', cwd: '/etc' } })
  assert.equal(created.status, 201)
  assert.equal(created.body.sessionId, `session-${requestId}`)
  assert.deepEqual(creations.at(-1), { sessionId: `session-${requestId}`, workspaceId: 'w1' })
  assert.equal((await call('/v1/sessions', { method: 'POST', body: { requestId, workspaceId: 'gone' } })).status, 404)
  assert.equal((await call('/v1/sessions', { method: 'POST', body: {} })).status, 400)
})

test('reads and changes the model and permission of a Session', async () => {
  const models = await call('/v1/models')
  assert.deepEqual(models.body.groups, [{ provider: 'p', name: 'P', models: [{ model: 'm1', name: 'M1', efforts: [{ id: 'high', name: 'High' }] }] }])
  assert.ok(!JSON.stringify(models.body).includes('secret'))
  assert.deepEqual((await call('/v1/sessions/a/settings')).body, { model: { provider: 'p', model: 'm1' }, permission: 'read-only' })
  assert.equal((await call('/v1/sessions/missing/settings')).status, 404)
  const post = (path: string, body: unknown) => call(path, { method: 'POST', body })
  assert.equal((await post('/v1/sessions/a/model', { provider: 'p', model: 'm1' })).status, 200)
  assert.equal((await post('/v1/sessions/a/model', { provider: 'p', model: 'nope' })).body.error.code, 'model-unavailable')
  assert.equal((await post('/v1/sessions/a/permission', { preset: 'workspace-write' })).status, 200)
  assert.equal((await post('/v1/sessions/a/permission', { preset: 'x\n/other' })).status, 400)
  assert.equal((await post('/v1/sessions/old/permission', { preset: 'read-only' })).status, 409)
  assert.deepEqual(commands, ['/permission workspace-write'])
})

test('streams attachments and sends them with a prompt', async () => {
  const send = (query: string, body: Buffer, headers: Record<string, string>) => new Promise<{ status: number; body: any }>((resolve, reject) => {
    const request = httpRequest({ port, method: 'POST', path: `/v1/sessions/a/uploads?${query}`, headers: { ...identity, ...headers } }, (response) => {
      let text = ''
      response.on('data', chunk => { text += chunk })
      response.on('end', () => resolve({ status: response.statusCode!, body: JSON.parse(text) }))
    })
    request.on('error', reject)
    request.end(body)
  })
  const file = await send('name=a%20b.bin', Buffer.alloc(10), { 'content-type': 'application/octet-stream' })
  assert.equal(file.status, 201)
  assert.equal((await send('kind=image', Buffer.alloc(5), { 'content-type': 'image/png' })).status, 201)
  assert.equal((await send('kind=image', Buffer.alloc(5), { 'content-type': 'image/heic' })).status, 400)
  assert.equal((await send('', Buffer.alloc(1001), {})).status, 413)
  assert.equal((await send('', Buffer.alloc(1001), { 'transfer-encoding': 'chunked' })).body.error.code, 'upload-too-large')
  assert.deepEqual(uploads, [{ kind: 'file', name: 'a b.bin', bytes: 10 }, { kind: 'image/png', name: undefined, bytes: 5 }])

  const sent = await call('/v1/sessions/a/prompts', { method: 'POST', body: { requestId: randomUUID(), text: '', attachments: [file.body.receiptId] } })
  assert.equal(sent.status, 202)
  assert.deepEqual(prompts.at(-1).content, [{ type: 'file', receiptId: file.body.receiptId }])
})

test('transcribes a recording with the desktop recognizer when it is enabled', async () => {
  const send = (body: Buffer) => new Promise<{ status: number; body: any }>((resolve, reject) => {
    const request = httpRequest({ port, method: 'POST', path: '/v1/transcriptions', headers: { ...identity, 'content-type': 'audio/wav' } }, (response) => {
      let text = ''
      response.on('data', chunk => { text += chunk })
      response.on('end', () => resolve({ status: response.statusCode!, body: JSON.parse(text) }))
    })
    request.on('error', reject)
    request.end(body)
  })
  const wav = Buffer.alloc(100)
  wav.write('RIFF', 0)
  wav.write('WAVE', 8)
  assert.equal((await call('/v1/speech')).body.available, true)
  assert.deepEqual((await send(wav)).body, { text: 'heard 100 bytes' })
  assert.equal((await send(Buffer.alloc(100))).status, 400)
  assert.equal((await send(Buffer.alloc(120 * 32_000 + 45))).status, 413)
  speech.enabled = false
  assert.equal((await call('/v1/speech')).body.available, false)
  assert.equal((await send(wav)).body.error.code, 'speech-unavailable')
})

test('refuses everyone while blank, and follows settings changed while running', () => {
  const login = { value: undefined as string | undefined, get() { return this.value } }
  const host = { value: undefined as string | undefined, get() { return this.value } }
  const config = resolveConfig({ allowedLogin: login, publicHost: host })
  const headers = { host: HOST, 'tailscale-user-login': LOGIN }
  assert.throws(() => checkOrigin({ ...headers, host: '' }, config))
  assert.throws(() => checkLogin(headers, config))
  host.value = `https://${HOST}/`
  login.value = LOGIN
  checkOrigin(headers, config)
  assert.equal(checkLogin(headers, config), LOGIN)
  login.value = 'someone-else@example.com'
  assert.throws(() => checkLogin(headers, config))
})

test('matches the Serve port from its own setting, the address, or 8443', () => {
  const allows = (input: object, host: string) => {
    try {
      checkOrigin({ host }, resolveConfig(input))
      return true
    } catch {
      return false
    }
  }
  assert.ok(allows({ publicHost: 'pc.ts.net' }, 'pc.ts.net:8443'))
  assert.ok(allows({ publicHost: 'pc.ts.net:9000' }, 'pc.ts.net:9000'))
  assert.ok(allows({ publicHost: 'pc.ts.net:9000', publicPort: 10000 }, 'pc.ts.net:10000'))
  assert.ok(allows({ publicHost: 'pc.ts.net', publicPort: 443 }, 'pc.ts.net'))
  assert.ok(!allows({ publicHost: 'pc.ts.net', publicPort: 443 }, 'pc.ts.net:8443'))
  assert.ok(!allows({ publicHost: '' }, ''))
})

test('listens on a Tailscale IP, believing Tailscale and not the caller about who it is', async () => {
  const taken = createServer()
  await new Promise<void>(resolve => taken.listen(0, '127.0.0.1', resolve))
  const free = (taken.address() as AddressInfo).port
  await new Promise(resolve => taken.close(resolve))
  const address = { value: '127.0.0.1', get() { return this.value } }
  let owner: string | undefined = LOGIN
  await start(ctx, { allowedLogin: LOGIN, publicHost: address, publicPort: free, port: 0, stateDir }, {
    isTailscaleIp: host => host === '127.0.0.1',
    whois: async () => owner,
    pollMs: 20,
  })
  const me = async (claimed: string) => {
    await new Promise(resolve => setTimeout(resolve, 100))
    const response = await fetch(`http://127.0.0.1:${free}/v1/me`, { headers: { 'tailscale-user-login': claimed } })
    return response.status
  }
  assert.equal(await me('someone-else@example.com'), 200)
  owner = 'someone-else@example.com'
  assert.equal(await me(LOGIN), 403)
  owner = undefined
  assert.equal(await me(LOGIN), 401)
  // A name instead of an IP closes the listener again.
  address.value = 'pc.ts.net'
  await assert.rejects(() => me(LOGIN))
})

test('only the Tailscale range counts as a Tailscale IP', () => {
  assert.ok(isTailscaleIp('100.64.0.1') && isTailscaleIp('100.127.255.254'))
  for (const other of ['100.63.0.1', '100.128.0.1', '192.168.1.5', '127.0.0.1', '0.0.0.0', '100.64.0.256', 'pc.ts.net']) assert.ok(!isTailscaleIp(other), other)
})


test('the host ID carries over from the folder used before the rename', async () => {
  const root = await mkdtemp(join(tmpdir(), 'pocket-'))
  const previous = join(root, 'previous')
  const fresh = await loadHostId(join(root, 'none'), join(root, 'missing'))
  assert.ok(fresh)
  await loadHostId(previous)
  await writeFile(join(previous, 'host.json'), JSON.stringify({ hostId: 'paired' }))
  assert.equal(await loadHostId(join(root, 'next'), previous), 'paired')
  // Once copied, the new folder is the one that counts.
  await writeFile(join(previous, 'host.json'), JSON.stringify({ hostId: 'changed' }))
  assert.equal(await loadHostId(join(root, 'next'), previous), 'paired')
  await rm(root, { recursive: true, force: true })
})
