import fs from 'node:fs';
import path from 'node:path';
import { BoundedMap } from './bounded-map.js';
import { AGY_CONVERSATIONS_DIR } from './config.js';
import { readOrigin, readStepCount, readUserSteps } from './conversation-db.js';
import { isDatabaseBusy } from './errors.js';

const MAX_ANCESTORS = 8;

/** The database that agy keeps for one conversation, and its write-ahead log. */
export function conversationFiles(conversationId) {
  const dbPath = path.join(AGY_CONVERSATIONS_DIR, `${conversationId}.db`);
  const [db, log] = [dbPath, `${dbPath}-wal`].map((filePath) => fs.statSync(filePath, { throwIfNoEntry: false }));
  return { dbPath, db, log };
}

function askDatabase(conversationId, read) {
  const { dbPath, db, log } = conversationFiles(conversationId);
  if (!db) return null;
  try {
    return read(dbPath, { isInUse: Boolean(log) });
  } catch {
    return null; // Being written, or not a database yet
  }
}

/** The steps that agy's own database has of a conversation right now, or null when it cannot tell. */
export const countSteps = (conversationId) => askDatabase(conversationId, readStepCount);

/** The indexes of the steps that the user has written, according to agy's own database; null when it cannot tell. */
export const listUserSteps = (conversationId) => askDatabase(conversationId, readUserSteps);

const origins = new BoundedMap(64); // conversationId -> { signature, origin }

function originOf(conversationId) {
  if (!conversationId) return null;
  const { dbPath, db, log } = conversationFiles(conversationId);
  if (!db) return null;
  const known = origins.get(conversationId);
  const signature = [db, log].map((file) => (file ? `${file.ino}:${file.size}:${file.mtimeMs}` : '')).join('|');
  if (known?.signature === signature) return known.origin;
  let origin = null;
  try {
    origin = readOrigin(dbPath, { isInUse: Boolean(log) });
  } catch (err) {
    if (isDatabaseBusy(err)) return known?.origin ?? null; // Asked again with the next look at the conversation
  }
  origins.set(conversationId, { signature, origin });
  return origin;
}

/**
 * The transcripts that a conversation is made of: its own, then that of the conversation it was forked from, and so on. A
 * fork's own transcript begins with its first new message. Of the others, only the steps up to `lastStep` belong to it,
 * and only as they were at the time `asOf`: a conversation can be rewound after it was forked, and then uses the same
 * step numbers again. `conversationId` is '' for a parent that agy names in a way that is not understood here.
 */
export function readLineage(conversationId) {
  const lineage = [{ conversationId, tag: '', isInherited: false, lastStep: Infinity, asOf: Infinity }];
  const seen = new Set([conversationId]);
  let child = conversationId;
  let origin = originOf(conversationId);
  let references = origin?.references ?? [];
  let lastStep = (origin?.stepCount ?? Infinity) - 1;
  let asOf = Infinity;
  while (lineage.length <= MAX_ANCESTORS) {
    // The last one that is not a rewind of the child. Those before it are the rewinds and forks of the parent
    const forkedAt = references.findLastIndex((reference) => reference.conversationId !== child);
    const parent = references[forkedAt]?.conversationId;
    if (parent === undefined || seen.has(parent)) break;
    seen.add(parent);
    lastStep = Math.min(lastStep, ...references.slice(forkedAt).map((reference) => reference.lastStep));
    asOf = Math.min(asOf, origin?.createdAt ?? Infinity);
    lineage.push({ conversationId: parent, tag: `.${parent.slice(0, 8)}`, isInherited: true, lastStep, asOf });
    child = parent;
    origin = originOf(parent);
    references = forkedAt > 0 ? references.slice(0, forkedAt) : origin?.references ?? [];
  }
  return lineage;
}

export function forgetLineage(conversationId) {
  origins.delete(conversationId);
}
