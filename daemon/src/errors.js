/**
 * Error whose message is safe to show to the client together with an HTTP status. The app translates by `code`,
 * which therefore must never change; `details` carries what such a translation has to mention.
 */
export class HttpError extends Error {
  constructor(statusCode, message, { code, details, ...options } = {}) {
    super(message, options);
    this.name = 'HttpError';
    this.statusCode = statusCode;
    this.code = code;
    this.details = details;
  }
}

const SQLITE_BUSY = 5;
const SQLITE_LOCKED = 6;

/** Extended result codes such as SQLITE_BUSY_RECOVERY keep the primary code in their low byte. */
export function isDatabaseBusy(err) {
  const code = err?.errcode & 0xff;
  return code === SQLITE_BUSY || code === SQLITE_LOCKED;
}

export function toHttpError(err) {
  if (err?.statusCode) return { statusCode: err.statusCode, message: err.message, code: err.code, details: err.details };
  if (err instanceof URIError) return { statusCode: 400, message: 'Invalid URL encoding' };
  if (isDatabaseBusy(err)) {
    return { statusCode: 503, message: 'The Antigravity database is busy, try again.', code: 'database_busy' };
  }
  if (err?.code === 'EACCES' || err?.code === 'EPERM') return { statusCode: 403, message: 'Permission denied' };
  if (err?.code === 'ENOENT') return { statusCode: 404, message: 'Not found' };
  return { statusCode: 500, message: err?.message || 'Internal error' };
}
