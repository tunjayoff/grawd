import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { afterEach, beforeEach, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';

const { ConversationDb } = await import('../src/conversation-db.js');
const { toHttpError } = await import('../src/errors.js');

const file = path.join(home, 'conv.db');
const SQL = 'SELECT name FROM items ORDER BY name';
let db;
let writer;

function create(target, ...names) {
  const created = new DatabaseSync(target);
  created.exec('PRAGMA journal_mode = WAL; CREATE TABLE items (name TEXT)');
  for (const name of names) created.prepare('INSERT INTO items VALUES (?)').run(name);
  return created;
}
const names = (timeout = 50) => db.all(SQL, [], timeout)?.map((row) => row.name);

beforeEach(() => {
  writer = create(file, 'a');
  db = new ConversationDb(file);
});
afterEach(() => {
  db.close();
  if (writer.isOpen) writer.close();
  for (const suffix of ['', '-wal', '-shm']) fs.rmSync(file + suffix, { force: true });
});

test('one connection serves every query and unchanged data comes from memory', () => {
  const first = db.all(SQL, [], 50);
  assert.equal(db.all(SQL, [], 50), first, 'the very same rows');
  writer.exec("INSERT INTO items VALUES ('b')");
  assert.deepEqual(names(), ['a', 'b'], 'a commit by another connection is seen at once');
  assert.deepEqual(db.all('SELECT name FROM items WHERE name = ?', ['b'], 50).length, 1);
  assert.deepEqual(db.all('SELECT name FROM items WHERE name = ?', ['x'], 50).length, 0);
});

test('it can only read', () => {
  assert.throws(() => db.all("INSERT INTO items VALUES ('x')", [], 50), /readonly/);
  assert.deepEqual(names(), ['a']);
});

test('a missing database is not an error and is picked up once it exists', () => {
  const later = path.join(home, 'later.db');
  const pending = new ConversationDb(later);
  assert.equal(pending.all(SQL, [], 50), null);
  assert.equal(fs.existsSync(later), false, 'and is not created');
  create(later, 'z').close();
  assert.equal(pending.all(SQL, [], 50)[0].name, 'z');
  pending.close();
});

test('a replaced database file is opened again', { skip: process.platform === 'win32' && 'open files cannot be replaced' }, () => {
  assert.deepEqual(names(), ['a']);
  writer.close();
  for (const suffix of ['', '-wal', '-shm']) fs.rmSync(file + suffix, { force: true });
  assert.equal(names(), undefined, 'deleted');
  writer = create(file, 'new');
  assert.deepEqual(names(), ['new']);
  const other = `${file}.other`;
  create(other, 'swapped').close();
  writer.close();
  for (const suffix of ['-wal', '-shm']) fs.rmSync(file + suffix, { force: true });
  fs.renameSync(other, file);
  assert.deepEqual(names(), ['swapped']);
});

test('a locked database is a temporary error and works again afterwards', () => {
  writer.exec('PRAGMA journal_mode = DELETE');
  assert.deepEqual(names(), ['a']);
  writer.exec("BEGIN EXCLUSIVE; INSERT INTO items VALUES ('b')");
  const startedAt = Date.now();
  assert.throws(() => names(20), (err) => toHttpError(err).statusCode === 503);
  assert.ok(Date.now() - startedAt < 700, 'the shorter timeout of this caller applies');
  writer.exec('COMMIT');
  assert.deepEqual(names(), ['a', 'b']);
});

test('an idle connection is closed and opened again on demand', async () => {
  db = new ConversationDb(file, { idleCloseMs: 30 });
  names();
  assert.equal(db.isOpen, true);
  while (db.isOpen) await sleep(10);
  assert.deepEqual(names(), ['a']);
});
