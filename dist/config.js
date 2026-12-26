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
export function resolveConfig(input = {}) {
    const config = { ...defaults, ...input };
    const fail = (message) => { throw new Error(`android companion config: ${message}`); };
    for (const key of ['allowedLogin', 'publicHost']) {
        if (typeof config[key] !== 'string' || config[key].trim() === '')
            fail(`${key} is required`);
    }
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
