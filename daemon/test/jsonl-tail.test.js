import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { test } from 'node:test';

const { JsonlTail } = await import('../src/jsonl-reader.js');

const parse = (text, offset) => {
  try {
    return { ...JSON.parse(text), offset };
  } catch {
    return null;
  }
};
const open = (file, limits = {}) => new JsonlTail(file, { parse, maxBytes: 300, maxLines: 8, ...limits });
const line = (n, size = 0) => `${JSON.stringify({ n, ş: 'ğ'.repeat(size) })}\n`;

test('growing step by step always equals reading the file from scratch', () => {
  const file = path.join(home, 'grow.jsonl');
  const tail = open(file);
  assert.deepEqual(tail.refresh(), [], 'missing file');
  let seed = 7;
  const random = (n) => { seed = (seed * 48271) % 2147483647; return seed % n; };
  let backlog = Buffer.alloc(0);
  for (let i = 0; i < 400; i++) {
    backlog = Buffer.concat([backlog, Buffer.from(random(9) === 0 ? 'not json\n\n' : line(i, random(12)))]);
    const cut = random(backlog.length + 1); // often in the middle of a line or of a character
    fs.appendFileSync(file, backlog.subarray(0, cut));
    backlog = backlog.subarray(cut);
    const seen = tail.refresh();
    assert.deepEqual(seen, open(file).refresh(), `after ${i} appends`);
    assert.ok(seen.length <= 8);
  }
});

test('parses each line once and reads only what was appended', () => {
  const file = path.join(home, 'once.jsonl');
  fs.writeFileSync(file, Array.from({ length: 50 }, (_, i) => line(i, 500)).join(''));
  let parsed = 0;
  const tail = new JsonlTail(file, { parse: (t, o) => { parsed++; return parse(t, o); }, maxBytes: 1e6, maxLines: 100 });
  const before = tail.refresh();
  assert.equal(parsed, 50);
  fs.appendFileSync(file, line(50));
  const { readSync } = fs;
  let bytes = 0;
  fs.readSync = (...args) => { const n = readSync(...args); bytes += n; return n; };
  try {
    assert.equal(tail.refresh().length, 51);
    assert.equal(tail.refresh()[0], before[0], 'the same parsed object');
  } finally {
    fs.readSync = readSync;
  }
  assert.equal(parsed, 51);
  assert.ok(bytes < 200, `read ${bytes} bytes`);
});

test('notices a file that was truncated, replaced or rewritten', () => {
  const file = path.join(home, 'rewrite.jsonl');
  const ns = (tail) => tail.refresh().map((v) => v.n);
  const tail = open(file);
  fs.writeFileSync(file, line(1) + line(2));
  assert.deepEqual(ns(tail), [1, 2]);
  fs.writeFileSync(file, line(3));
  assert.deepEqual(ns(tail), [3], 'shorter');
  fs.writeFileSync(file, line(4) + line(5) + line(6));
  assert.deepEqual(ns(tail), [4, 5, 6], 'longer, in place');
  fs.writeFileSync(`${file}.new`, line(4) + line(5) + line(7) + line(8));
  fs.renameSync(`${file}.new`, file);
  assert.deepEqual(ns(tail), [4, 5, 7, 8], 'another file');
  fs.rmSync(file);
  assert.deepEqual(ns(tail), []);
});
