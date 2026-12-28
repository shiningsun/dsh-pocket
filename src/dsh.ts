/** The subset of DSH `0.2.2-rc.5` and `0.4.0-rc.1` this plugin relies on. All DSH shapes live here. */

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

export interface ModelSelection { provider: string; model: string; reasoningEffort?: string }

export interface LlmRegistry {
  listProviders(): readonly { id: string; name: string }[]
  listModels(providerId: string): Promise<readonly { id: string; name: string }[]>
  resolveModelInfo(providerId: string, modelId: string): Promise<{
    reasoning?: { efforts: readonly { id: string; name: string }[] }
  }>
}

export interface UploadRequest { sessionId: string; data: AsyncIterable<Uint8Array>; signal?: AbortSignal; name?: string }

export interface SpeechToText {
  snapshot(): { providers: readonly { id: string; preparation: { phase: string } }[]; selection: { providerId: string } }
  resolve(request: { audio: Uint8Array }): object
  transcribe(spec: object, signal: AbortSignal): Promise<{ text: string }>
}

export interface SessionController {
  selectModel(request: ModelSelection & { sessionId: string }): Promise<{ selected: ModelSelection }>
  projections(request: { sessionId: string }, signal: AbortSignal): Promise<{
    values: { modelSelection?: { next: ModelSelection | null }; permissions?: { currentValue: string } }
  } | null>
  resolveAgent(sessionId: string): Promise<{ agent: Agent } | { error: unknown }>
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
  llm: LlmRegistry
  agentDefaultModel: { currentSelection(): ModelSelection }
  workspaceRegistry: {
    archivedSessionIds: readonly string[]
    list(): readonly { id: string; path: string; title: string; sessionIds: readonly string[] }[]
  }
  permissionPresets: { catalog(): { options: readonly { value: string; name: string; description?: string }[] } }
  commands: {
    execute(agent: Agent, line: string, attachments: readonly never[], signal: AbortSignal): Promise<{ result: { kind: string } } | undefined>
  }
  fileUploads: {
    uploadStream(request: UploadRequest): Promise<{ receiptId: string }>
    uploadImageStream(request: UploadRequest & { mediaType: string }): Promise<{ receiptId: string }>
  }
  get(name: 'speechToText'): SpeechToText | undefined
  logger?: { info(message: string): void; warn(message: string): void }
  on(name: string, listener: (...args: any[]) => any, options?: { prepend?: boolean }): unknown
  effect(callback: () => () => unknown): unknown
}
