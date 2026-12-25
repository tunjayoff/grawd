// The database that agy keeps for one conversation, as far as Grawd reads it. Also used by the scripted agy.
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';

const USER_INPUT = 14;
const PLANNER_RESPONSE = 15;

function varint(value) {
  const bytes = [];
  for (; value >= 128; value = Math.floor(value / 128)) bytes.push((value % 128) + 128);
  return Buffer.from([...bytes, value]);
}
const number = (field, value) => Buffer.concat([varint(field * 8), varint(value)]);
const bytes = (field, value) => Buffer.concat([varint(field * 8 + 2), varint(Buffer.byteLength(value)), Buffer.from(value)]);

/** A row of `parent_references`: a rewind of the conversation itself, or a fork of another one. Like agy, it leaves zeros out. */
const encodeReference = ({ conversationId, lastStep }) => Buffer.concat([
  bytes(1, 'a2ed653f-b87f-465d-8cc1-61eea452c92f'), ...(lastStep > 0 ? [number(2, lastStep)] : []),
  number(3, 4), number(4, 15), number(5, 2), bytes(6, conversationId),
]);

const encodeMetadata = (id, createdAt) => Buffer.concat([
  bytes(1, bytes(1, 'file:///tmp')),
  bytes(2, Buffer.concat([number(1, Math.floor(createdAt / 1000)), number(2, (createdAt % 1000) * 1e6)])),
  bytes(6, id), number(25, 1),
]);

/** `references` can also contain raw bytes. `prompts` are the indexes of the steps that the user has written. */
export function writeConversation(dir, id, { stepCount, prompts = [0], references = [], createdAt = Date.now(), wal = false }) {
  fs.mkdirSync(dir, { recursive: true });
  const db = new DatabaseSync(path.join(dir, `${id}.db`));
  db.exec(`
    PRAGMA journal_mode = ${wal ? 'WAL' : 'DELETE'};
    CREATE TABLE IF NOT EXISTS steps (idx integer PRIMARY KEY, step_type integer, status integer);
    CREATE TABLE IF NOT EXISTS parent_references (idx integer PRIMARY KEY, data blob);
    CREATE TABLE IF NOT EXISTS trajectory_metadata_blob (id text PRIMARY KEY, data blob);
    DELETE FROM steps; DELETE FROM parent_references; DELETE FROM trajectory_metadata_blob;
  `);
  const addStep = db.prepare('INSERT INTO steps VALUES (?, ?, 3)');
  for (let i = 0; i < stepCount; i++) addStep.run(i, prompts.includes(i) ? USER_INPUT : PLANNER_RESPONSE);
  const addReference = db.prepare('INSERT INTO parent_references VALUES (?, ?)');
  references.forEach((reference, i) => addReference.run(i, Buffer.isBuffer(reference) ? reference : encodeReference(reference)));
  db.prepare("INSERT INTO trajectory_metadata_blob VALUES ('main', ?)").run(encodeMetadata(id, createdAt));
  db.close();
}

/**
 * What `session/fork` of agy 1.5.32 does: a step keeps the whole turn that it belongs to, and the references of the
 * parent are copied, none of them beyond that step. `lastStep` null forks everything. Returns false without such a step.
 */
export function forkConversation(dir, parentId, id, lastStep) {
  const source = new DatabaseSync(path.join(dir, `${parentId}.db`), { readOnly: true });
  const steps = source.prepare('SELECT idx, step_type FROM steps ORDER BY idx').all();
  const rows = source.prepare('SELECT data FROM parent_references ORDER BY idx').all();
  source.close();
  if (lastStep !== null && !steps.some(({ idx }) => idx === lastStep)) return false;
  const nextPrompt = steps.find(({ idx, step_type: type }) => type === USER_INPUT && idx > lastStep);
  const stepCount = lastStep === null ? steps.length : nextPrompt?.idx ?? steps.length;
  writeConversation(dir, id, {
    stepCount,
    prompts: steps.filter(({ step_type: type }) => type === USER_INPUT).map(({ idx }) => idx),
    references: [...rows.map(({ data }) => Buffer.from(data)), { conversationId: parentId, lastStep: stepCount - 1 }],
    wal: true,
  });
  return true;
}
