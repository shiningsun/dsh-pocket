import { ApiError } from './errors.js';
/** Decode RFC 2047 encoded-words, which Serve may use for non-ASCII values. */
export function decodeHeader(value) {
    return value
        .replace(/\?=\s+=\?/g, '?==?')
        .replace(/=\?utf-8\?([qb])\?([^?]*)\?=/gi, (_, encoding, text) => {
        if (encoding.toLowerCase() === 'b')
            return Buffer.from(text, 'base64').toString('utf8');
        const bytes = text.replace(/_/g, ' ').replace(/=([0-9A-F]{2})/gi, (_m, hex) => String.fromCharCode(parseInt(hex, 16)));
        return Buffer.from(bytes, 'latin1').toString('utf8');
    });
}
/** The configured address and port. The name is '' while no address is set. */
export function publishedAddress(config) {
    const address = config.publicHost.trim().toLowerCase().replace(/^https?:\/\//, '').replace(/\/+$/, '');
    const [, name = '', written] = /^(.*?)(?::(\d+))?$/.exec(address);
    return { name, port: Number(config.publicPort ?? written ?? 8443) };
}
/** Reject anything that is not a native request addressed to the published host. */
export function checkOrigin(headers, config) {
    // A browser-style Host header leaves out the HTTPS default port.
    const sent = (headers.host ?? '').toLowerCase();
    const { name, port } = publishedAddress(config);
    const expected = name === '' ? '' : `${name}:${port}`;
    if (expected === '' || headers.origin !== undefined || (/:\d+$/.test(sent) ? sent : `${sent}:443`) !== expected) {
        throw new ApiError(403, 'operation-forbidden', 'This request is not permitted.');
    }
}
export function checkLogin(headers, config) {
    const raw = headers['tailscale-user-login'];
    if (typeof raw !== 'string' || raw === '') {
        throw new ApiError(401, 'identity-missing', 'No Tailscale user identity was supplied.');
    }
    const login = decodeHeader(raw);
    if (login.toLowerCase() !== config.allowedLogin.trim().toLowerCase()) {
        throw new ApiError(403, 'account-not-allowed', 'This Tailscale account is not allowed.');
    }
    return login;
}
