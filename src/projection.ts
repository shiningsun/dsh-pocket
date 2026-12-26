/** Pure mapping from DSH records to mobile DTOs. Nothing is forwarded by default. */
import type { SessionSummary, WireEvent } from './dsh.ts'

const MAX_TEXT = 32_768
const MAX_PREVIEW = 2_000

export type Item = { seq: number; createdAt: string } & (
  | { kind: 'user-message'; messageId: string; requestId?: string; text: string; truncated: boolean; attachments?: AttachmentInfo[] }
  | { kind: 'assistant-message'; messageId: string; text: string; truncated: boolean; state: 'complete' | 'interrupted' }
  | { kind: 'tool-call'; callId: string; toolName: string; detail: string; truncated: boolean }
  | { kind: 'tool-result'; callId: string; isError: boolean; errorText?: string }
  | { kind: 'status'; state: 'failed' | 'aborted'; errorMessage?: string }
)

export interface AttachmentInfo { type: 'image' | 'file'; name?: string }

/** Names only: storage identities stay on the desktop. */
function attachmentsOf(content: unknown): AttachmentInfo[] {
  if (!Array.isArray(content)) return []
  return content.filter(part => part?.type === 'image' || part?.type === 'file').map(part => ({
    type: part.type,
    ...(typeof part.attachment?.name === 'string' ? { name: part.attachment.name } : {}),
  }))
}

export function cap(text: string, max: number): { text: string; truncated: boolean } {
  return text.length > max ? { text: text.slice(0, max), truncated: true } : { text, truncated: false }
}

function textOf(content: unknown): string {
  if (!Array.isArray(content)) return ''
  return content.filter(part => part?.type === 'text' && typeof part.text === 'string').map(part => part.text).join('\n')
}

export function projectEvent(event: WireEvent, redact: (message: string) => string): Item | undefined {
  // Replacements (compaction and the like) rewrite model context, not what the user saw.
  if (event.surfaceOp !== undefined && event.surfaceOp !== 'append') return undefined
  const { seq, data } = event
  const base = { seq, createdAt: new Date(event.time).toISOString() }
  switch (event.type) {
    case 'user/message': {
      if (data?.source?.kind !== 'user') return undefined
      const text = textOf(data.content)
      const attachments = attachmentsOf(data.content)
      if (text === '' && attachments.length === 0) return undefined
      return {
        ...base, kind: 'user-message', messageId: String(data.id), requestId: data.source.rpcId, ...cap(text, MAX_TEXT),
        ...(attachments.length === 0 ? {} : { attachments }),
      }
    }
    case 'assistant/message': {
      const text = textOf(data?.message?.content)
      if (text === '') return undefined
      return { ...base, kind: 'assistant-message', messageId: String(data.message.id), state: data.interrupted ? 'interrupted' : 'complete', ...cap(text, MAX_TEXT) }
    }
    case 'tool/call': {
      const detail = cap(String(data?.arguments ?? ''), MAX_PREVIEW)
      return { ...base, kind: 'tool-call', callId: String(data.callId), toolName: String(data.name), detail: detail.text, truncated: detail.truncated }
    }
    case 'tool/result': {
      const message = data?.message
      const isError = Boolean(message?.isError || data?.error)
      return {
        ...base, kind: 'tool-result', callId: String(message?.toolCallId), isError,
        ...(isError ? { errorText: redact(textOf(message?.content)) } : {}),
      }
    }
    case 'turn/end': {
      const reason = data?.reason
      if (reason?.kind === 'error') return { ...base, kind: 'status', state: 'failed', errorMessage: redact(String(reason.error?.message ?? 'The Agent failed.')) }
      if (reason?.kind === 'aborted') return { ...base, kind: 'status', state: 'aborted' }
      return undefined
    }
    default:
      return undefined
  }
}

export function projectRecords(records: readonly { event: WireEvent }[], redact: (message: string) => string): Item[] {
  return records.flatMap(record => projectEvent(record.event, redact) ?? [])
}

export function projectSummary(summary: SessionSummary, archived: readonly string[]) {
  const title = summary.projections?.values?.title
  return {
    sessionId: summary.sessionId,
    ...(typeof title === 'string' ? { title } : {}),
    ...(summary.cwd === undefined ? {} : { cwd: summary.cwd }),
    updatedAt: new Date(summary.updatedAt).toISOString(),
    running: summary.running,
    archived: archived.includes(summary.sessionId),
  }
}
