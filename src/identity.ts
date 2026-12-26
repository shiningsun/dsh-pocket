import type { IncomingHttpHeaders } from 'node:http'
import { ApiError } from './errors.ts'
import type { Config } from './config.ts'

/** Decode RFC 2047 encoded-words, which Serve may use for non-ASCII values. */
export function decodeHeader(value: string): string {
  return value
    .replace(/\?=\s+=\?/g, '?==?')
    .replace(/=\?utf-8\?([qb])\?([^?]*)\?=/gi, (_, encoding: string, text: string) => {
      if (encoding.toLowerCase() === 'b') return Buffer.from(text, 'base64').toString('utf8')
      const bytes = text.replace(/_/g, ' ').replace(/=([0-9A-F]{2})/gi, (_m, hex: string) => String.fromCharCode(parseInt(hex, 16)))
      return Buffer.from(bytes, 'latin1').toString('utf8')
    })
}

/** Reject anything that is not a native request addressed to the published host. */
export function checkOrigin(headers: IncomingHttpHeaders, config: Config): void {
  const strip = (host: string) => host.trim().toLowerCase().replace(/^https?:\/\//, '').replace(/\/+$/, '').replace(/:443$/, '')
  if (strip(config.publicHost) === '' || headers.origin !== undefined || strip(headers.host ?? '') !== strip(config.publicHost)) {
    throw new ApiError(403, 'operation-forbidden', 'This request is not permitted.')
  }
}

export function checkLogin(headers: IncomingHttpHeaders, config: Config): string {
  const raw = headers['tailscale-user-login']
  if (typeof raw !== 'string' || raw === '') {
    throw new ApiError(401, 'identity-missing', 'No Tailscale user identity was supplied.')
  }
  const login = decodeHeader(raw)
  if (login.toLowerCase() !== config.allowedLogin.trim().toLowerCase()) {
    throw new ApiError(403, 'account-not-allowed', 'This Tailscale account is not allowed.')
  }
  return login
}
