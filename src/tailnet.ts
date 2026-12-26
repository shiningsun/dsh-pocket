/** Reaching the desktop by its Tailscale IP, without Serve: who is calling comes from the local Tailscale daemon. */
import { execFile } from 'node:child_process'

/** Tailscale's IPv4 range, 100.64.0.0/10. */
export function isTailscaleIp(address: string): boolean {
  const parts = address.split('.').map(Number)
  return /^\d{1,3}(\.\d{1,3}){3}$/.test(address) && parts.every(part => part <= 255)
    && parts[0] === 100 && parts[1]! >= 64 && parts[1]! <= 127
}

function run(file: string, args: string[]): Promise<string> {
  return new Promise((resolve, reject) => {
    execFile(file, args, { timeout: 5000, windowsHide: true }, (error, stdout) => (error ? reject(error) : resolve(stdout)))
  })
}

const executables = process.platform === 'win32'
  ? ['tailscale', 'C:\\Program Files\\Tailscale\\tailscale.exe']
  : ['tailscale', '/Applications/Tailscale.app/Contents/MacOS/Tailscale']

/** The login of the tailnet device at `ip`, or undefined when Tailscale cannot say. */
async function ask(ip: string): Promise<string | undefined> {
  for (const file of executables) {
    try {
      const login: unknown = JSON.parse(await run(file, ['whois', '--json', ip])).UserProfile?.LoginName
      return typeof login === 'string' && login !== '' ? login : undefined
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code !== 'ENOENT') return undefined
    }
  }
  return undefined
}

/** Answers are kept briefly, so a busy phone does not start a process per request. */
export function cachedWhois(lookup = ask, ttlMs = 30_000) {
  const known = new Map<string, { at: number; login: Promise<string | undefined> }>()
  return (ip: string): Promise<string | undefined> => {
    let entry = known.get(ip)
    if (entry === undefined || Date.now() - entry.at > ttlMs) {
      entry = { at: Date.now(), login: lookup(ip) }
      known.set(ip, entry)
    }
    return entry.login
  }
}
