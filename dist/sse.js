/** One SSE response with a bounded socket buffer. */
export class SseStream {
    response;
    maxQueuedBytes;
    timer;
    abort = new AbortController();
    constructor(response, config, allowed) {
        this.response = response;
        this.maxQueuedBytes = config.maxQueuedBytesPerClient;
        response.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store' });
        response.flushHeaders();
        this.timer = setInterval(() => {
            if (!allowed())
                return void response.destroy();
            this.write(`: heartbeat ${new Date().toISOString()}\n\n`);
        }, config.sseHeartbeatMs);
        response.on('close', () => this.close());
        response.on('error', () => this.close());
    }
    get signal() { return this.abort.signal; }
    /** Ephemeral frames are dropped for a slow reader; a durable one ends the stream so it reopens. */
    send(event, data, options = {}) {
        if (options.ephemeral && this.response.writableLength > this.maxQueuedBytes / 2)
            return;
        const id = options.id === undefined ? '' : `id: ${options.id}\n`;
        this.write(`${id}event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
    }
    write(chunk) {
        if (this.abort.signal.aborted)
            return;
        // Checked before writing, so one large snapshot on an idle socket still goes through.
        if (this.response.writableLength > this.maxQueuedBytes) {
            this.response.destroy();
            this.close();
            return;
        }
        this.response.write(chunk);
    }
    close() {
        if (this.abort.signal.aborted)
            return;
        clearInterval(this.timer);
        this.abort.abort();
        this.response.end();
    }
}
