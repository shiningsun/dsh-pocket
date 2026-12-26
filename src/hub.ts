/** Host-wide attention state: pending approvals, waiting questions and Session status. */
import { randomUUID } from 'node:crypto'
import type { Agent, HostContext, WireEvent } from './dsh.ts'
import { ApiError, redact } from './errors.ts'
import { cap } from './projection.ts'

export type Outcome = 'allowed-once' | 'rejected' | 'cancelled' | 'unavailable'
export type State = 'idle' | 'running' | 'awaiting-approval' | 'awaiting-question' | 'failed'

export interface Approval {
  approvalId: string
  sessionId: string
  parentSessionId?: string
  toolName: string
  callId?: string
  reason?: string
  detail?: string
  detailTruncated: boolean
  requestedAt: string
}

export interface SessionStatus { sessionId: string; state: State; errorMessage?: string }

type Listener = (event: string, data: any) => void

const RESOLVED_LIMIT = 200

export class Hub {
  private readonly listeners = new Set<Listener>()
  private readonly pending = new Map<string, { approval: Approval; decide: (outcome: Outcome) => void }>()
  private readonly resolved = new Map<string, Outcome>()
  private readonly running = new Set<string>()
  private readonly failed = new Map<string, string>()
  private readonly questions = new Map<string, number>()

  subscribe(listener: Listener): () => void {
    this.listeners.add(listener)
    return () => { this.listeners.delete(listener) }
  }

  private emit(event: string, data: unknown): void {
    for (const listener of this.listeners) listener(event, data)
  }

  status(sessionId: string): SessionStatus {
    if ([...this.pending.values()].some(entry => entry.approval.sessionId === sessionId)) return { sessionId, state: 'awaiting-approval' }
    if (this.questions.has(sessionId)) return { sessionId, state: 'awaiting-question' }
    const errorMessage = this.failed.get(sessionId)
    if (errorMessage !== undefined) return { sessionId, state: 'failed', errorMessage }
    return { sessionId, state: this.running.has(sessionId) ? 'running' : 'idle' }
  }

  private changed(sessionId: string): void {
    this.emit('session-status', this.status(sessionId))
  }

  attention() {
    const approvals = [...this.pending.values()].map(entry => entry.approval)
    const ids = new Set([...this.running, ...this.failed.keys(), ...this.questions.keys(), ...approvals.map(a => a.sessionId)])
    return { approvals, sessions: [...ids].map(id => this.status(id)) }
  }

  decide(approvalId: string, outcome: 'allowed-once' | 'rejected'): Outcome {
    const settled = this.resolved.get(approvalId)
    if (settled !== undefined) {
      if (settled === outcome) return settled
      throw new ApiError(409, 'approval-resolved', 'This request was already settled.')
    }
    const entry = this.pending.get(approvalId)
    if (entry === undefined) throw new ApiError(404, 'approval-not-found', 'This request is no longer available.')
    entry.decide(outcome)
    return outcome
  }

  attach(ctx: HostContext, lifetime: AbortSignal): void {
    ctx.on('agent/status', ({ agent, status }: { agent: Agent; status: string }) => {
      if (status === 'running') this.running.add(agent.session.id)
      else this.running.delete(agent.session.id)
      this.changed(agent.session.id)
    })
    ctx.on('session/event', (session: { id: string }, event: WireEvent) => {
      if (event.type === 'turn/start') this.failed.delete(session.id)
      else if (event.type === 'turn/end' && event.data?.reason?.kind === 'error') {
        this.failed.set(session.id, redact(String(event.data.reason.error?.message ?? 'The Agent failed.')))
      } else return
      this.changed(session.id)
    })
    ctx.on('agent/error', ({ agent, error }: { agent: Agent; error: unknown }) => {
      this.failed.set(agent.session.id, redact(error instanceof Error ? error.message : String(error)))
      this.changed(agent.session.id)
    })
    ctx.on('user-questions/request', async (request: { agent?: Agent }, next: () => Promise<unknown>) => {
      const sessionId = request.agent?.session.id
      if (sessionId === undefined) return next()
      this.questions.set(sessionId, (this.questions.get(sessionId) ?? 0) + 1)
      this.changed(sessionId)
      try {
        return await next()
      } finally {
        const left = (this.questions.get(sessionId) ?? 1) - 1
        if (left > 0) this.questions.set(sessionId, left)
        else this.questions.delete(sessionId)
        this.changed(sessionId)
      }
    }, { prepend: true })
    // Prepended so the phone sees the request before the desktop forwarder claims it.
    ctx.on('approval/request', (request: ApprovalRequest, next: () => Promise<Outcome>) =>
      this.ask(request, next, lifetime), { prepend: true })
  }

  /** Offer the request to phone and desktop together; the first real answer wins. */
  private async ask(request: ApprovalRequest, next: () => Promise<Outcome>, lifetime: AbortSignal): Promise<Outcome> {
    if (lifetime.aborted || request.signal?.aborted) return next()
    const approval = describe(request)
    const answer = Promise.withResolvers<Outcome>()
    this.pending.set(approval.approvalId, { approval, decide: answer.resolve })
    this.emit('approval-requested', approval)
    this.changed(approval.sessionId)

    const signal = request.signal === undefined ? lifetime : AbortSignal.any([request.signal, lifetime])
    const onAbort = () => answer.resolve('cancelled')
    signal.addEventListener('abort', onAbort, { once: true })
    next().then(
      (outcome) => {
        // With no desktop answerer, keep waiting only if a phone is listening.
        if (outcome !== 'unavailable' || this.listeners.size === 0) answer.resolve(outcome)
      },
      () => { if (this.listeners.size === 0) answer.resolve('unavailable') },
    )
    const outcome = await answer.promise
    signal.removeEventListener('abort', onAbort)

    // Settled before anything else can run, so a second decision cannot be accepted.
    this.pending.delete(approval.approvalId)
    this.resolved.set(approval.approvalId, outcome)
    if (this.resolved.size > RESOLVED_LIMIT) this.resolved.delete(this.resolved.keys().next().value!)
    this.emit('approval-resolved', { approvalId: approval.approvalId, sessionId: approval.sessionId, outcome })
    this.changed(approval.sessionId)
    return outcome
  }
}

interface ApprovalRequest {
  agent: Agent
  toolName: string
  callId?: string
  reason?: string
  signal?: AbortSignal
}

function describe(request: ApprovalRequest): Approval {
  const { session } = request.agent
  // The request carries no arguments, so find the tool call it refers to.
  const call = request.callId === undefined ? undefined
    : session.snapshotEvents().findLast(event => event.type === 'tool/call' && event.data.callId === request.callId)
  const detail = call === undefined ? undefined : cap(String(call.data.arguments), 16_000)
  return {
    approvalId: randomUUID(),
    sessionId: session.id,
    ...(session.header.parentSession === undefined ? {} : { parentSessionId: session.header.parentSession }),
    toolName: request.toolName,
    ...(request.callId === undefined ? {} : { callId: request.callId }),
    ...(request.reason === undefined ? {} : { reason: request.reason }),
    ...(detail === undefined ? {} : { detail: detail.text }),
    detailTruncated: detail?.truncated ?? false,
    requestedAt: new Date().toISOString(),
  }
}
