import crypto from 'node:crypto';
import { promisify } from 'node:util';
import zlib from 'node:zlib';

const gzip = promisify(zlib.gzip);

// Below this, compressing costs more than the few packets it saves
const MIN_GZIP_BYTES = 8 * 1024;

export function acceptsGzip(header) {
  const weights = new Map(String(header || '').toLowerCase().split(',').map((item) => {
    const [coding, ...params] = item.split(';').map((part) => part.trim());
    const q = params.find((param) => param.startsWith('q='));
    return [coding, q ? Number(q.slice(2)) : 1];
  }));
  return (weights.get('gzip') ?? weights.get('*') ?? 0) > 0;
}

/** If-None-Match uses the weak comparison: `W/` does not matter. */
export function matchesETag(header, etag) {
  if (!header) return false;
  const opaque = (tag) => tag.trim().replace(/^W\//, '');
  return header.trim() === '*' || header.split(',').some((tag) => opaque(tag) === opaque(etag));
}

/** With `revalidate` the response carries an ETag, and a client that already has this body gets a bare 304. */
export async function sendJson(res, status, data, { revalidate = false } = {}) {
  const { headers } = res.req;
  const payload = Buffer.from(JSON.stringify(data));
  const canGzip = payload.length > MIN_GZIP_BYTES;
  const responseHeaders = {
    ...(canGzip && { Vary: 'Accept-Encoding' }),
  };
  if (revalidate) {
    // Weak, because the compressed and the plain body share it
    const etag = `W/"${crypto.createHash('sha1').update(payload).digest('base64url')}"`;
    Object.assign(responseHeaders, { ETag: etag, 'Cache-Control': 'private, no-cache' });
    if (matchesETag(headers['if-none-match'], etag)) {
      res.writeHead(304, responseHeaders);
      res.end();
      return;
    }
  }
  const zipped = canGzip && acceptsGzip(headers['accept-encoding']) ? await gzip(payload, { level: 1 }) : null;
  const body = zipped || payload;
  res.writeHead(status, {
    ...responseHeaders,
    'Content-Type': 'application/json; charset=utf-8',
    ...(zipped && { 'Content-Encoding': 'gzip' }),
    'Content-Length': body.length,
  });
  res.end(body);
}
