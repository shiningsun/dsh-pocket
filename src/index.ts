import { randomUUID } from 'node:crypto'
import { constants } from 'node:fs'
import { copyFile, mkdir, readFile, writeFile } from 'node:fs/promises'
import { homedir } from 'node:os'
import { join } from 'node:path'
import z from '@deepseek-ai/schemastery'
import { resolveConfig, type ConfigInput } from './config.ts'
import type { HostContext } from './dsh.ts'
import { Hub } from './hub.ts'
import { buildServer, type Tailnet } from './server.ts'
import { cachedWhois, isTailscaleIp } from './tailnet.ts'

export const name = 'dsh-pocket'
/** The volatile fields are the ones the settings page edits; they change without a restart. */
export const Config = z.object({
  allowedLogin: z.string().default('').volatile(),
  publicHost: z.string().default('').volatile(),
  publicPort: z.number().step(1).min(1).max(65_535).volatile(),
  maxUploadBytes: z.number().step(1).min(1_048_576).max(209_715_200).default(209_715_200).volatile(),
})

export const inject = ['sessionController', 'workspaceRegistry', 'permissionPresets', 'commands', 'fileUploads', 'llm', 'agentDefaultModel']

/** A random identity, so the app can tell when a URL reaches a different Host. */
export async function loadHostId(directory: string, previous?: string): Promise<string> {
  const file = join(directory, 'host.json')
  await mkdir(directory, { recursive: true })
  if (previous) {
    try {
      await copyFile(join(previous, 'host.json'), file, constants.COPYFILE_EXCL)
    } catch (error) {
      if (!['ENOENT', 'EEXIST'].includes((error as NodeJS.ErrnoException).code ?? '')) throw error
    }
  }
  try {
    await writeFile(file, JSON.stringify({ hostId: randomUUID() }), { flag: 'wx' })
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== 'EEXIST') throw error
  }
  return JSON.parse(await readFile(file, 'utf8')).hostId
}

// Cordis reads the return value of `apply` as an effect, so it must return nothing.
export async function apply(ctx: HostContext, input: ConfigInput): Promise<void> {
  await start(ctx, input)
}

export async function start(ctx: HostContext, input: ConfigInput, tailnet: Partial<Tailnet> = {}) {
  const config = resolveConfig(input)
  const home = process.env.DSH_HOME ?? join(homedir(), '.dsh')
  const directory = config.stateDir ?? join(home, 'dsh-pocket')
  // Before the rename the ID lived in another folder; a new one would look like a different computer to the phone.
  const hostId = await loadHostId(directory, config.stateDir ? undefined : join(home, 'android-' + 'companion'))
  const lifetime = new AbortController()
  const hub = new Hub()
  const { server, close } = buildServer(
    { ctx, config, hub, hostId, lifetime: lifetime.signal },
    { isTailscaleIp, whois: cachedWhois(), pollMs: 2000, ...tailnet },
  )

  ctx.effect(() => async () => {
    lifetime.abort()
    await close()
  })
  hub.attach(ctx, lifetime.signal)
  // Awaited so a busy port fails activation.
  await new Promise<void>((resolve, reject) => {
    server.once('error', reject)
    server.listen(config.port, config.host, () => {
      server.off('error', reject)
      resolve()
    })
  })
  ctx.logger?.info(`dsh pocket listening on http://${config.host}:${config.port}`)
  return server
}
