import fs from 'node:fs';
import { pipeline } from 'node:stream/promises';

const UNSATISFIABLE = Symbol('unsatisfiable range');

/**
 * Supports the three single-range forms of RFC 9110. Returns null for a header to ignore: the whole file is
 * the prescribed answer to anything malformed, including a range that ends before it starts.
 */
export function parseRange(header, size) {
  const match = size > 0 ? String(header || '').match(/^bytes=\s*(\d*)-(\d*)\s*$/i) : null;
  if (!match || (!match[1] && !match[2])) return null;
  const [, first, last] = match;
  if (first && last && Number(last) < Number(first)) return null;
  const start = first ? Number(first) : Math.max(0, size - Number(last));
  const end = first && last ? Math.min(Number(last), size - 1) : size - 1;
  return start >= size ? UNSATISFIABLE : { start, end };
}

/** Opens the file before committing to a status, so an unreadable file still gets a proper error response. */
export async function sendFile(req, res, { resolvedPath, mimeType }) {
  const handle = await fs.promises.open(resolvedPath, 'r');
  try {
    const { size } = await handle.stat();
    // Without a validator to compare, `If-Range` can never match, which means: send everything
    const range = req.headers['if-range'] ? null : parseRange(req.headers.range, size);
    if (range === UNSATISFIABLE) {
      res.writeHead(416, { 'Content-Range': `bytes */${size}` });
      res.end();
      return;
    }
    const { start, end } = range || { start: 0, end: size - 1 };
    res.writeHead(range ? 206 : 200, {
      'Content-Type': mimeType,
      'Content-Length': end - start + 1,
      'Accept-Ranges': 'bytes',
      ...(range && { 'Content-Range': `bytes ${start}-${end}/${size}` }),
    });
    if (req.method === 'HEAD' || size === 0) {
      res.end();
      return;
    }
    await pipeline(handle.createReadStream({ start, end, autoClose: false }), res);
  } finally {
    await handle.close();
  }
}
