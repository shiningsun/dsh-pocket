export class ApiError extends Error {
  status: number
  code: string
  retryable: boolean
  constructor(status: number, code: string, message: string, retryable = false) {
    super(message)
    this.status = status
    this.code = code
    this.retryable = retryable
  }
}

const remote: Record<string, [number, string, string, boolean?]> = {
  'workspace/not-found': [404, 'workspace-not-found', 'That workspace is no longer available.'],
  'session/model-unavailable': [409, 'model-unavailable', 'That model is not available.'],
  'session/not-found': [404, 'session-not-found', 'The requested Session is not available.'],
  'session/invalid-time-zone': [400, 'invalid-time-zone', 'The time zone is not valid.'],
  'gateway/bad-request': [400, 'validation-failed', 'DSH rejected the request.'],
  'session/agent-busy': [409, 'agent-busy', 'The Agent did not accept the prompt.'],
  'session/writer-held': [503, 'dsh-unavailable', 'The Session is in use elsewhere.', true],
  'gateway/cancelled': [503, 'dsh-unavailable', 'The request was cancelled.', true],
}

/** Map any thrown value to the public vocabulary without leaking DSH messages. */
export function toApiError(error: unknown): ApiError {
  if (error instanceof ApiError) return error
  const reason = (error as { details?: { reason?: unknown } } | null)?.details?.reason
  if ((error as { code?: unknown } | null)?.code === 'session/attachment-invalid') {
    if (reason === 'MODEL_DOES_NOT_SUPPORT_IMAGES') {
      return new ApiError(400, 'image-not-supported', 'This model cannot see images. Switch model, or attach the picture through Files.')
    }
    if (reason === 'FILE_NOT_STAGED') return new ApiError(409, 'upload-expired', 'The upload is no longer available. Send it again.')
    if (reason === 'IMAGE_TOO_LARGE' || reason === 'IMAGE_DIMENSION_TOO_LARGE' || reason === 'IMAGE_PIXELS_TOO_LARGE') {
      return new ApiError(413, 'upload-too-large', 'That picture is too large. Attach it through Files instead.')
    }
    return new ApiError(400, 'attachment-invalid', 'DSH did not accept the attachment.')
  }
  const code = (error as { code?: unknown } | null)?.code
  const known = typeof code === 'string' ? remote[code] : undefined
  if (known !== undefined) return new ApiError(...known)
  return new ApiError(500, 'internal-error', 'The companion could not complete the request.', true)
}

/** Strip likely secrets and home paths from an Agent failure message and cap it. */
export function redact(message: string): string {
  return message
    .replace(/\b(sk|pk|ghp|gho|xox[abp])[-_][A-Za-z0-9_-]{8,}/g, '[redacted]')
    .replace(/\bBearer\s+\S+/gi, 'Bearer [redacted]')
    .replace(/\b(api[_-]?key|token|password|secret)(["']?\s*[=:]\s*["']?)[^\s"',&]+/gi, '$1$2[redacted]')
    .replace(/([A-Za-z]:[\\/]Users[\\/]|\/home\/|\/Users\/)[^\\/\s"']+/g, '$1[user]')
    .slice(0, 500)
}
