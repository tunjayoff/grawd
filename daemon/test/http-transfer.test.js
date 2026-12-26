import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { after, before, test } from 'node:test';
import zlib from 'node:zlib';
import { addConversation, appendSteps, createDatabase, resetAgy, startDaemon, waitFor } from './helpers/harness.js';

const { acceptsGzip, matchesETag } = await import('../src/json-response.js');
const { parseRange } = await import('../src/file-response.js');

let daemon;
before(async () => {
  createDatabase();
  resetAgy();
  daemon = await startDaemon();
});
after(() => daemon.close());

const conversation = (text) => {
  const id = addConversation();
  appendSteps(id, [
    { step_index: 1, type: 'USER_INPUT', source: 'USER_EXPLICIT', content: 'hi', created_at: '2026-01-01' },
    { step_index: 2, type: 'PLANNER_RESPONSE', content: text, created_at: '2026-01-01' },
  ]);
  return id;
};
/** The shared client parses JSON itself, so the raw body is fetched as if it were not JSON. */
const rawGet = (urlPath, headers) => new Promise((resolve, reject) => {
  import('node:https').then(({ default: https }) => https.get({
    host: '127.0.0.1', port: daemon.port, path: urlPath, ca: daemon.config.tls.cert, checkServerIdentity: () => undefined,
    headers: { Authorization: `Bearer ${daemon.token}`, ...headers },
  }, (res) => {
    const chunks = [];
    res.on('data', (c) => chunks.push(c));
    res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, raw: Buffer.concat(chunks) }));
  }).on('error', reject));
});

test('large JSON is compressed for clients that accept it', async () => {
  const id = conversation('çok uzun '.repeat(5000));
  const url = `/api/sessions/${id}`;
  const plain = await rawGet(url, {});
  const zipped = await rawGet(url, { 'Accept-Encoding': 'gzip' });
  assert.equal(plain.headers['content-encoding'], undefined);
  assert.equal(zipped.headers['content-encoding'], 'gzip');
  assert.equal(zipped.headers.vary, 'Accept-Encoding');
  assert.equal(Number(zipped.headers['content-length']), zipped.raw.length);
  assert.ok(zipped.raw.length < plain.raw.length / 10);
  assert.deepEqual(JSON.parse(zlib.gunzipSync(zipped.raw)).messages, JSON.parse(plain.raw).messages);
  assert.equal((await rawGet('/healthz', { 'Accept-Encoding': 'gzip' })).headers['content-encoding'], undefined, 'too small');
});

test('Accept-Encoding weights are respected', () => {
  for (const header of ['gzip', 'br, gzip;q=0.5', 'GZIP', '*', 'deflate, *;q=0.1']) assert.equal(acceptsGzip(header), true, header);
  for (const header of [undefined, '', 'br', 'gzip;q=0', 'gzip; q=0.0, *', 'identity']) assert.equal(acceptsGzip(header), false, header);
});

test('a session is only sent again when it changed', async () => {
  const id = conversation('first');
  const url = `/api/sessions/${id}`;
  // The daemon asks agy for its version in the background, and what can be done with the session depends on it
  await waitFor(async () => (await daemon.get(url)).body.actions.fork, 'the version of agy');
  const full = await daemon.get(url);
  assert.ok(Number.isInteger(full.body.rev));
  const { etag } = full.headers;
  const again = await rawGet(url, { 'If-None-Match': etag });
  assert.deepEqual([again.status, again.raw.length, again.headers.etag], [304, 0, etag]);
  appendSteps(id, [{ step_index: 3, type: 'PLANNER_RESPONSE', content: 'second' }]);
  const changed = await daemon.get(url, { headers: { 'If-None-Match': etag } });
  assert.equal(changed.status, 200);
  assert.notEqual(changed.headers.etag, etag);
  assert.ok(changed.body.rev > full.body.rev);
  assert.equal((await daemon.post(`${url}/unarchive`)).status, 200);
  assert.equal((await rawGet(url, { 'If-None-Match': changed.headers.etag })).status, 200, 'not only the transcript counts');
});

test('If-None-Match lists and weak tags are compared', () => {
  assert.ok(matchesETag('"x", W/"abc"', 'W/"abc"'));
  assert.ok(matchesETag('"abc"', 'W/"abc"'));
  assert.ok(matchesETag('*', 'W/"abc"'));
  assert.ok(!matchesETag('"ab"', 'W/"abc"'));
  assert.ok(!matchesETag(undefined, 'W/"abc"'));
});

test('byte ranges follow RFC 9110', async () => {
  const unsatisfiable = parseRange('bytes=10-', 10);
  assert.equal(typeof unsatisfiable, 'symbol');
  for (const [header, expected] of [
    ['bytes=0-0', { start: 0, end: 0 }],
    ['bytes=2-4', { start: 2, end: 4 }],
    ['bytes=2-400', { start: 2, end: 9 }],
    ['bytes=9-', { start: 9, end: 9 }],
    ['bytes=-1', { start: 9, end: 9 }],
    ['bytes=-10', { start: 0, end: 9 }],
    ['bytes=-400', { start: 0, end: 9 }],
    ['Bytes=1-2', { start: 1, end: 2 }],
    ['bytes=-0', unsatisfiable],
    ['bytes=10-20', unsatisfiable],
    // Malformed or unsupported: ignored, which means the whole file
    ['bytes=5-3', null],
    ['bytes=-', null],
    ['bytes=1-2,4-5', null],
    ['items=1-2', null],
    ['bytes=a-b', null],
    [undefined, null],
  ]) assert.deepEqual(parseRange(header, 10), expected, String(header));

  fs.writeFileSync(path.join(home, 'media.txt'), '0123456789');
  const file = (headers) => daemon.get('/api/file?path=~/media.txt', { headers });
  const tail = await file({ Range: 'bytes=-4' });
  assert.deepEqual([tail.status, tail.raw.toString(), tail.headers['content-range']], [206, '6789', 'bytes 6-9/10']);
  const beyond = await file({ Range: 'bytes=10-' });
  assert.deepEqual([beyond.status, beyond.headers['content-range']], [416, 'bytes */10']);
  assert.deepEqual((await file({ Range: 'bytes=5-3' })).status, 200);
  assert.deepEqual((await file({ Range: 'bytes=0-1', 'If-Range': '"old"' })).raw.toString(), '0123456789');
});
