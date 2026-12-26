/** Dictation: the Host's own recognizer turns a phone recording into text. Nothing is stored or sent to the Agent. */
import type { IncomingMessage } from 'node:http'
import type { HostContext } from './dsh.ts'
import { ApiError, redact } from './errors.ts'

/** The recording limit of DSH's voice input, as 16 kHz mono PCM16 with its WAV header. */
export const MAX_SECONDS = 120
const MAX_BYTES = MAX_SECONDS * 32_000 + 44

const unavailable = () => new ApiError(503, 'speech-unavailable', 'Speech recognition is not ready on the desktop.')

/** Present only while the desktop's voice input is enabled, so it is looked up, not required. */
function recognizer(ctx: HostContext) {
  return ctx.get('speechToText')
}

export function speechStatus(ctx: HostContext) {
  const snapshot = recognizer(ctx)?.snapshot()
  const phase = snapshot?.providers.find(item => item.id === snapshot.selection.providerId)?.preparation.phase
  return { available: phase === 'ready' || phase === 'standby' || phase === 'waking', waking: phase === 'waking', maxSeconds: MAX_SECONDS }
}

export async function transcribe(ctx: HostContext, request: IncomingMessage, signal: AbortSignal) {
  const service = recognizer(ctx)
  if (service === undefined || !speechStatus(ctx).available) throw unavailable()
  const tooLong = new ApiError(413, 'recording-too-long', 'The recording is too long. Try a shorter recording.')
  if (Number(request.headers['content-length'] ?? 0) > MAX_BYTES) throw tooLong
  const chunks: Buffer[] = []
  let size = 0
  for await (const chunk of request) {
    size += chunk.length
    if (size > MAX_BYTES) throw tooLong
    chunks.push(chunk)
  }
  const audio = Buffer.concat(chunks)
  if (audio.length < 46 || audio.toString('ascii', 0, 4) !== 'RIFF' || audio.toString('ascii', 8, 12) !== 'WAVE') {
    throw new ApiError(400, 'validation-failed', 'The recording must be a WAV file.')
  }
  try {
    const { text } = await service.transcribe(service.resolve({ audio }), signal)
    return { text }
  } catch (error) {
    throw new ApiError(500, 'transcription-failed', `Speech recognition failed: ${redact(error instanceof Error ? error.message : String(error))}`)
  }
}
