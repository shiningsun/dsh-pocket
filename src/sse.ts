import type { ServerResponse } from 'node:http'
import type { Config } from './config.ts'

/** One SSE response with a bounded socket buffer. */
export class SseStream {
  private readonly response: ServerResponse
  private readonly maxQueuedBytes: number
  private readonly timer: NodeJS.Timeout
  private readonly abort = new AbortController()

  constructor(response: ServerResponse, config: Config, allowed: () => boolean) {
    this.response = response
    this.maxQueuedBytes = config.maxQueuedBytesPerClient
    response.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store' })
    response.flushHeaders()
    this.timer = setInterval(() => {
      if (!allowed()) return void response.destroy()
      this.write(`: heartbeat ${new Date().toISOString()}\n\n`)
    }, config.sseHeartbeatMs)
    response.on('close', () => this.close())
    response.on('error', () => this.close())
  }

  get signal(): AbortSignal { return this.abort.signal }

  /** Ephemeral frames are dropped for a slow reader; a durable one ends the stream so it reopens. */
  send(event: string, data: unknown, options: { id?: number; ephemeral?: boolean } = {}): void {
    if (options.ephemeral && this.response.writableLength > this.maxQueuedBytes / 2) return
    const id = options.id === undefined ? '' : `id: ${options.id}\n`
    this.write(`${id}event: ${event}\ndata: ${JSON.stringify(data)}\n\n`)
  }

  private write(chunk: string): void {
    if (this.abort.signal.aborted) return
    // Checked before writing, so one large snapshot on an idle socket still goes through.
    if (this.response.writableLength > this.maxQueuedBytes) {
      this.response.destroy()
      this.close()
      return
    }
    this.response.write(chunk)
  }

  close(): void {
    if (this.abort.signal.aborted) return
    clearInterval(this.timer)
    this.abort.abort()
    this.response.end()
  }
}
