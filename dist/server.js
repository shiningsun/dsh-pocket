import { randomUUID } from 'node:crypto';
import { createServer } from 'node:http';
import { ApiError, redact, toApiError } from './errors.js';
import { checkLogin, checkOrigin, publishedAddress } from './identity.js';
import { projectEvent, projectRecords, projectSummary } from './projection.js';
import { modelChoices, permissionChoices, selectModel, sessionSettings, setPermission } from './settings.js';
import { speechStatus, transcribe } from './speech.js';
import { SseStream } from './sse.js';
import { upload } from './uploads.js';
export const API_VERSION = 1;
const PLUGIN_VERSION = '0.10.0';
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const PAGE = 30;
export function buildServer(deps, tailnet) {
    const streams = new Set();
    const answer = (request, response) => {
        void handle(deps, streams, request, response).catch((error) => {
            const api = toApiError(error);
            if (api.status === 500)
                deps.ctx.logger?.warn(`android companion: request failed: ${redact(String(error))}`);
            if (response.headersSent)
                return void response.destroy();
            json(response, api.status, { error: { code: api.code, message: api.message, retryable: api.retryable, requestId: randomUUID() } });
        });
    };
    const listener = (onRequest) => {
        const server = createServer(onRequest);
        // Node's five-minute default would cut off a large upload on a slow link.
        server.requestTimeout = 30 * 60_000;
        return server;
    };
    const shut = async (server) => {
        if (!server.listening)
            return;
        const closed = new Promise(resolve => server.close(() => resolve()));
        server.closeAllConnections();
        await closed;
    };
    const server = listener(answer);
    // Serve only forwards requests made to the desktop's name. When the address is a Tailscale IP,
    // listen there too. Nothing vouches for the caller's headers, so identity is replaced with what
    // Tailscale says about the source address.
    const direct = () => listener((request, response) => {
        const from = (request.socket.remoteAddress ?? '').replace(/^::ffff:/, '');
        delete request.headers['tailscale-user-login'];
        void (tailnet.isTailscaleIp(from) ? tailnet.whois(from) : Promise.resolve(undefined))
            .catch(() => undefined)
            .then((login) => {
            if (login !== undefined)
                request.headers['tailscale-user-login'] = login;
            answer(request, response);
        });
    });
    let open;
    let failed = '';
    let working = false;
    // The settings can change at any time, and Tailscale may start after DSH does.
    const follow = async () => {
        if (working)
            return;
        working = true;
        try {
            const { name, port } = publishedAddress(deps.config);
            const address = tailnet.isTailscaleIp(name) ? `${name}:${port}` : '';
            if (open !== undefined && open.address !== address) {
                for (const stream of streams)
                    stream.close();
                await shut(open.server);
                open = undefined;
            }
            if (open === undefined && address !== '' && !deps.lifetime.aborted) {
                const next = direct();
                try {
                    await new Promise((resolve, reject) => {
                        next.once('error', reject);
                        next.listen(port, name, resolve);
                    });
                    open = { address, server: next };
                    failed = '';
                    deps.ctx.logger?.info(`android companion also listening on http://${address}`);
                }
                catch (error) {
                    if (failed !== address)
                        deps.ctx.logger?.warn(`android companion: cannot listen on ${address}: ${redact(String(error))}`);
                    failed = address;
                }
            }
        }
        finally {
            working = false;
        }
    };
    const timer = setInterval(() => void follow(), tailnet.pollMs);
    void follow();
    const close = async () => {
        clearInterval(timer);
        for (const stream of streams)
            stream.close();
        if (open !== undefined)
            await shut(open.server);
        await shut(server);
    };
    return { server, close };
}
function json(response, status, body) {
    response.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' });
    response.end(JSON.stringify(body));
}
async function readJson(request, limit) {
    if (!/^application\/json\b/i.test(request.headers['content-type'] ?? '')) {
        throw new ApiError(400, 'validation-failed', 'Content-Type must be application/json.');
    }
    const chunks = [];
    let size = 0;
    for await (const chunk of request) {
        size += chunk.length;
        if (size > limit)
            throw new ApiError(413, 'body-too-large', 'The request body is too large.');
        chunks.push(chunk);
    }
    let value;
    try {
        value = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    }
    catch {
        throw new ApiError(400, 'invalid-json', 'The request body is not valid JSON.');
    }
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
        throw new ApiError(400, 'validation-failed', 'The request body must be an object.');
    }
    return value;
}
function invalid(message) {
    throw new ApiError(400, 'validation-failed', message);
}
function integer(params, name) {
    const raw = params.get(name);
    if (raw === null)
        return undefined;
    const value = Number(raw);
    if (!/^\d+$/.test(raw) || !Number.isSafeInteger(value))
        invalid(`${name} must be a non-negative integer.`);
    return value;
}
async function handle(deps, streams, request, response) {
    const { ctx, config, hub, hostId } = deps;
    const url = new URL(request.url ?? '/', 'http://companion.invalid');
    const route = `${request.method} ${url.pathname}`;
    const serverTime = new Date().toISOString();
    checkOrigin(request.headers, config);
    if (route === 'GET /health') {
        return json(response, 200, { service: 'dsh-android-companion', version: PLUGIN_VERSION, apiVersion: API_VERSION, hostId, serverTime });
    }
    const login = checkLogin(request.headers, config);
    const abort = new AbortController();
    response.on('close', () => abort.abort());
    const signal = AbortSignal.any([abort.signal, deps.lifetime]);
    if (route === 'GET /v1/me')
        return json(response, 200, { login, hostId, apiVersion: API_VERSION, serverTime });
    if (route === 'GET /v1/sessions') {
        const { items } = await ctx.sessionController.list({}, signal);
        const archived = ctx.workspaceRegistry.archivedSessionIds;
        return json(response, 200, { items: items.filter(item => item.origin !== 'subagent').map(item => projectSummary(item, archived)), serverTime });
    }
    if (route === 'GET /v1/speech')
        return json(response, 200, speechStatus(ctx));
    if (route === 'POST /v1/transcriptions')
        return json(response, 200, await transcribe(ctx, request, signal));
    if (route === 'GET /v1/models')
        return json(response, 200, await modelChoices(ctx));
    if (route === 'GET /v1/permissions')
        return json(response, 200, permissionChoices(ctx));
    if (route === 'GET /v1/workspaces') {
        const items = ctx.workspaceRegistry.list().map(({ id, title, path, sessionIds }) => ({ workspaceId: id, title, path, sessionIds }));
        return json(response, 200, { items });
    }
    if (route === 'POST /v1/sessions') {
        const { requestId, workspaceId } = await readJson(request, config.maxRequestBodyBytes);
        if (typeof requestId !== 'string' || !UUID.test(requestId))
            invalid('requestId must be a UUID.');
        // Only a known workspace can be named: the phone never supplies a directory.
        if (workspaceId !== undefined && typeof workspaceId !== 'string')
            invalid('workspaceId must be a string.');
        // Deriving the identity from the request makes a retry return the same Session.
        const created = await ctx.sessionController.create({
            sessionId: `session-${requestId.toLowerCase()}`,
            ...(workspaceId === undefined ? {} : { workspaceId }),
        });
        return json(response, 201, { sessionId: created.sessionId });
    }
    const open = () => {
        if (streams.size >= config.maxSseClients)
            throw new ApiError(429, 'rate-limited', 'Too many open streams.', true);
        // Checked again on every heartbeat: changing who is allowed ends streams already open.
        const stream = new SseStream(response, config, () => {
            try {
                checkOrigin(request.headers, config);
                checkLogin(request.headers, config);
                return true;
            }
            catch {
                return false;
            }
        });
        streams.add(stream);
        stream.signal.addEventListener('abort', () => streams.delete(stream), { once: true });
        return stream;
    };
    if (route === 'GET /v1/events') {
        const stream = open();
        stream.send('attention', hub.attention());
        const unsubscribe = hub.subscribe((event, data) => stream.send(event, data));
        stream.signal.addEventListener('abort', unsubscribe, { once: true });
        return;
    }
    const decision = /^\/v1\/approvals\/([0-9a-f-]{36})\/decision$/.exec(url.pathname);
    if (request.method === 'POST' && decision) {
        const body = await readJson(request, config.maxRequestBodyBytes);
        if (body.decision !== 'allow-once' && body.decision !== 'reject')
            invalid('decision must be allow-once or reject.');
        const approvalId = decision[1];
        const outcome = hub.decide(approvalId, body.decision === 'reject' ? 'rejected' : 'allowed-once');
        return json(response, 200, { approvalId, outcome });
    }
    const match = /^\/v1\/sessions\/([^/]+)\/(history|prompts|stream|settings|model|permission|uploads)$/.exec(url.pathname);
    if (match) {
        let sessionId;
        try {
            sessionId = decodeURIComponent(match[1]);
        }
        catch {
            invalid('The Session ID is not valid.');
        }
        if (!/^[A-Za-z0-9._:-]{1,200}$/.test(sessionId))
            invalid('The Session ID is not valid.');
        const address = { kind: 'session', sessionId };
        if (request.method === 'GET' && match[2] === 'settings') {
            return json(response, 200, await sessionSettings(ctx, sessionId, signal));
        }
        if (request.method === 'POST' && (match[2] === 'model' || match[2] === 'permission')) {
            const body = await readJson(request, config.maxRequestBodyBytes);
            if (ctx.workspaceRegistry.archivedSessionIds.includes(sessionId)) {
                throw new ApiError(409, 'session-archived', 'Restore this Session on the desktop first.');
            }
            return json(response, 200, match[2] === 'model'
                ? await selectModel(ctx, sessionId, body)
                : await setPermission(ctx, sessionId, body.preset, signal));
        }
        if (request.method === 'POST' && match[2] === 'uploads') {
            if (ctx.workspaceRegistry.archivedSessionIds.includes(sessionId)) {
                throw new ApiError(409, 'session-archived', 'Restore this Session on the desktop first.');
            }
            return json(response, 201, await upload(ctx, request, sessionId, url.searchParams, config.maxUploadBytes, signal));
        }
        if (request.method === 'GET' && match[2] === 'history') {
            const beforeSeq = integer(url.searchParams, 'beforeSeq');
            const throughSeq = integer(url.searchParams, 'throughSeq');
            const maxMessages = Math.min(Math.max(integer(url.searchParams, 'maxMessages') ?? PAGE, 1), 100);
            const page = await ctx.sessionController.events({
                address, maxMessages,
                ...(beforeSeq === undefined ? {} : { beforeSeq }),
                ...(throughSeq === undefined ? {} : { throughSeq }),
            }, signal);
            return json(response, 200, historyPage(sessionId, page));
        }
        if (request.method === 'POST' && match[2] === 'prompts') {
            const body = await readJson(request, config.maxRequestBodyBytes);
            const { requestId, text, mode = 'queue', clientTimeZone, attachments = [] } = body;
            if (typeof requestId !== 'string' || !UUID.test(requestId))
                invalid('requestId must be a UUID.');
            if (!Array.isArray(attachments) || attachments.length > 20 || !attachments.every(id => typeof id === 'string' && UUID.test(id))) {
                invalid('attachments must be a list of up to 20 upload receipts.');
            }
            if (typeof text !== 'string' || (text.trim() === '' && attachments.length === 0))
                invalid('text must not be empty.');
            if (text.length > config.maxPromptChars)
                throw new ApiError(413, 'prompt-too-large', 'The prompt is too long.');
            if (mode !== 'queue')
                invalid('Only queue mode is supported.');
            if (clientTimeZone !== undefined && typeof clientTimeZone !== 'string')
                invalid('clientTimeZone must be a string.');
            // DSH would accept this and then never run it.
            if (ctx.workspaceRegistry.archivedSessionIds.includes(sessionId)) {
                throw new ApiError(409, 'session-archived', 'Restore this Session on the desktop first.');
            }
            await ctx.sessionController.prompt({
                requestId, sessionId, mode,
                content: [
                    ...(text.trim() === '' ? [] : [{ type: 'text', text }]),
                    ...attachments.map(receiptId => ({ type: 'file', receiptId })),
                ],
                ...(clientTimeZone === undefined ? {} : { clientTimeZone }),
            }, signal);
            return json(response, 202, { accepted: true, requestId, sessionId });
        }
        if (request.method === 'GET' && match[2] === 'stream') {
            return follow(deps, open, sessionId, signal);
        }
    }
    throw new ApiError(404, 'not-found', 'No such endpoint.');
}
function historyPage(sessionId, page) {
    return {
        sessionId,
        formatVersion: 1,
        items: projectRecords(page.records, redact),
        hasMore: page.hasMore,
        // The page boundary comes from raw records: filtered items must not stall pagination.
        oldestSeq: page.records[0]?.event.seq ?? null,
        latestSeq: page.cursor,
    };
}
async function follow(deps, open, sessionId, requestSignal) {
    const abort = new AbortController();
    const signal = AbortSignal.any([requestSignal, abort.signal]);
    const iterator = deps.ctx.sessionController.follow({ address: { kind: 'session', sessionId }, maxMessages: PAGE, assistantStream: true }, signal)[Symbol.asyncIterator]();
    // Read the opening first so a missing Session is an HTTP error, not a stream.
    const first = await iterator.next();
    const stream = open();
    stream.signal.addEventListener('abort', () => abort.abort(), { once: true });
    const generation = randomUUID();
    const envelope = { schemaVersion: 1, generation, sessionId };
    stream.send('ready', { ...envelope, hostId: deps.hostId, serverTime: new Date().toISOString() });
    const unsubscribe = deps.hub.subscribe((event, data) => {
        if (event === 'session-status' && data.sessionId === sessionId)
            stream.send('status', { ...envelope, ...data });
    });
    stream.signal.addEventListener('abort', unsubscribe, { once: true });
    stream.send('status', { ...envelope, ...deps.hub.status(sessionId) });
    // An attempt already in progress at opening has lost its earlier text; skip its deltas.
    let skipAttempt;
    const forward = (frame) => {
        if (frame.type === 'snapshot') {
            skipAttempt = frame.assistantStream?.activeAttempt?.attemptId;
            stream.send('reset', { ...envelope, ...historyPage(sessionId, frame) }, { id: frame.cursor });
        }
        else if (frame.type === 'event') {
            const item = projectEvent(frame.event, redact);
            if (item)
                stream.send('durable', { ...envelope, item }, { id: item.seq });
        }
        else {
            const { type, attemptId, index, chunk } = frame.frame;
            if (attemptId === skipAttempt)
                return;
            if (type === 'chunk' && chunk?.type === 'text-delta') {
                stream.send('assistant-delta', { ...envelope, attemptId, index, textDelta: chunk.text }, { ephemeral: true });
            }
            else if (type === 'end') {
                stream.send('assistant-end', { ...envelope, attemptId });
            }
        }
    };
    try {
        for (let next = first; !next.done && !stream.signal.aborted; next = await iterator.next())
            forward(next.value);
    }
    catch (error) {
        if (!signal.aborted) {
            const api = toApiError(error);
            stream.send('stream-error', { ...envelope, code: api.code, message: api.message, retryable: api.retryable });
        }
    }
    finally {
        stream.close();
    }
}
