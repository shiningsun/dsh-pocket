const defaults = {
    host: '127.0.0.1',
    port: 41887,
    maxRequestBodyBytes: 262_144,
    maxPromptChars: 32_768,
    maxSseClients: 16,
    maxQueuedBytesPerClient: 1_048_576,
    sseHeartbeatMs: 15_000,
    maxUploadBytes: 209_715_200,
};
/** Live settings stay live: each read of the result sees the current value. */
export function resolveConfig(input = {}) {
    const config = { allowedLogin: '', publicHost: '', ...defaults };
    for (const [key, value] of Object.entries(input)) {
        if (value === undefined)
            continue;
        const live = typeof value?.get === 'function' ? value : undefined;
        const fallback = config[key];
        Object.defineProperty(config, key, live
            ? { enumerable: true, get: () => live.get() ?? fallback }
            : { enumerable: true, writable: true, value });
    }
    const fail = (message) => { throw new Error(`android companion config: ${message}`); };
    // Blank is allowed, so the settings page can appear: every request is refused until both are set.
    for (const key of ['allowedLogin', 'publicHost']) {
        if (typeof config[key] !== 'string')
            fail(`${key} must be text`);
    }
    const { publicPort } = config;
    if (publicPort !== undefined && !(Number.isInteger(publicPort) && publicPort > 0 && publicPort <= 65_535))
        fail('publicPort is out of range');
    if (config.host !== '127.0.0.1')
        fail('host must be 127.0.0.1');
    if (!Number.isInteger(config.port) || config.port < 0 || config.port > 65_535)
        fail('port is out of range');
    for (const key of ['maxRequestBodyBytes', 'maxPromptChars', 'maxSseClients', 'maxQueuedBytesPerClient', 'sseHeartbeatMs', 'maxUploadBytes']) {
        if (!Number.isInteger(config[key]) || config[key] <= 0)
            fail(`${key} must be a positive integer`);
    }
    return config;
}
