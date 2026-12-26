/** The subset of DSH `0.2.2-rc.5` this plugin relies on. All DSH shapes live here. */

export interface WireEvent {
  type: string
  seq: number
  time: number
  data: any
  surfaceOp?: unknown
}

export type FollowFrame =
  | { type: 'snapshot'; records: { event: WireEvent }[]; hasMore: boolean; cursor: number; assistantStream?: { activeAttempt?: { attemptId: string } } }
  | { type: 'event'; event: WireEvent }
  | { type: 'assistant-stream'; frame: { type: 'start' | 'chunk' | 'end'; attemptId: string; index?: number; chunk?: any } }

export interface SessionSummary {
  sessionId: string
  updatedAt: number
  running: boolean
  blank: boolean
  origin?: string
  cwd?: string
  projections?: { values?: { title?: string | null } }
}

export interface SessionController {
  list(request: object, signal: AbortSignal): Promise<{ items: SessionSummary[] }>
  events(request: object, signal: AbortSignal): Promise<{ records: { event: WireEvent }[]; hasMore: boolean; cursor: number }>
  follow(request: object, signal: AbortSignal): AsyncIterable<FollowFrame>
  prompt(request: object, signal: AbortSignal): Promise<{ accepted: true }>
  create(request: { sessionId: string; workspaceId?: string }): Promise<{ sessionId: string }>
}

export interface Agent {
  id: string
  session: {
    id: string
    header: { parentSession?: string }
    snapshotEvents(): readonly WireEvent[]
  }
}

export interface HostContext {
  sessionController: SessionController
  workspaceRegistry: {
    archivedSessionIds: readonly string[]
    list(): readonly { id: string; path: string; title: string }[]
  }
  logger?: { info(message: string): void; warn(message: string): void }
  on(name: string, listener: (...args: any[]) => any, options?: { prepend?: boolean }): unknown
  effect(callback: () => () => unknown): unknown
}
