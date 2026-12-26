import fs from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { pathToFileURL } from 'node:url';
import { BoundedMap } from './bounded-map.js';
import { isDatabaseBusy } from './errors.js';
import { isConversationId } from './ids.js';

const MAX_CACHED_RESULTS = 128;
// On Windows an open handle keeps the file from being replaced or deleted, so an unused one is not kept for long
const IDLE_CLOSE_MS = 60_000;
const CONVERSATION_BUSY_TIMEOUT_MS = 20;

/**
 * Read-only access to agy's conversation database over one lasting connection. Results are reused until
 * SQLite reports a commit by another process, which costs microseconds to ask.
 */
export class ConversationDb {
  #filePath;
  #idleCloseMs;
  #db = null;
  #fileId = '';
  #busyTimeoutMs = 0;
  #dataVersion = null;
  #statements = new Map(); // sql -> prepared statement
  #results = new BoundedMap(MAX_CACHED_RESULTS); // sql + parameters -> rows
  #idleTimer = null;

  constructor(filePath, { idleCloseMs = IDLE_CLOSE_MS } = {}) {
    this.#filePath = filePath;
    this.#idleCloseMs = idleCloseMs;
  }

  get isOpen() {
    return this.#db !== null;
  }

  /**
   * Returns the rows, which callers must not modify, or null when agy has not created its database yet.
   * SQLite waits synchronously, so `busyTimeoutMs` is also how long a locked database may stall the daemon.
   */
  all(sql, params, busyTimeoutMs) {
    try {
      return this.#query(sql, params, busyTimeoutMs);
    } catch (err) {
      // Someone else is writing: the connection is fine and the caller may simply ask again
      if (isDatabaseBusy(err)) throw err;
      // Anything else may be a connection that outlived its file
      this.close();
      return this.#query(sql, params, busyTimeoutMs);
    }
  }

  close() {
    clearTimeout(this.#idleTimer);
    this.#idleTimer = null;
    this.#statements.clear();
    this.#results.clear();
    this.#dataVersion = null;
    const db = this.#db;
    this.#db = null;
    db?.close();
  }

  #query(sql, params, busyTimeoutMs) {
    if (!this.#connect(busyTimeoutMs)) return null;
    const version = this.#prepare('PRAGMA data_version').get().data_version;
    if (version !== this.#dataVersion) {
      this.#results.clear();
      this.#dataVersion = version;
    }
    const key = JSON.stringify([sql, params]);
    const cached = this.#results.get(key);
    if (cached) return cached;
    const rows = this.#prepare(sql).all(...params);
    this.#results.set(key, rows);
    return rows;
  }

  #connect(busyTimeoutMs) {
    const stat = fs.statSync(this.#filePath, { bigint: true, throwIfNoEntry: false });
    const fileId = stat ? `${stat.dev}:${stat.ino}` : '';
    if (this.#db && fileId !== this.#fileId) this.close();
    if (!stat) return false;
    if (!this.#db) {
      this.#db = new DatabaseSync(this.#filePath, { readOnly: true, timeout: busyTimeoutMs });
      this.#fileId = fileId;
      this.#busyTimeoutMs = busyTimeoutMs;
    } else if (busyTimeoutMs !== this.#busyTimeoutMs) {
      this.#db.exec(`PRAGMA busy_timeout = ${Number(busyTimeoutMs)}`);
      this.#busyTimeoutMs = busyTimeoutMs;
    }
    if (this.#idleTimer) {
      this.#idleTimer.refresh();
    } else {
      this.#idleTimer = setTimeout(() => this.close(), this.#idleCloseMs);
      this.#idleTimer.unref();
    }
    return true;
  }

  #prepare(sql) {
    let statement = this.#statements.get(sql);
    if (!statement) {
      statement = this.#db.prepare(sql);
      this.#statements.set(sql, statement);
    }
    return statement;
  }
}

/**
 * Opens the database that agy keeps for one conversation, only for reading. `isInUse` tells whether there is a write-ahead
 * log: without one, SQLite would create it even for reading and leave it behind in agy's folder, unless the file is
 * declared immutable.
 */
function openForReading(filePath, isInUse) {
  const url = pathToFileURL(filePath);
  if (!isInUse) url.searchParams.set('immutable', '1');
  return new DatabaseSync(url, { readOnly: true, timeout: CONVERSATION_BUSY_TIMEOUT_MS });
}

/** How many steps a conversation has according to its own database, or null when that has none. */
export function readStepCount(filePath, { isInUse }) {
  const db = openForReading(filePath, isInUse);
  try {
    const last = db.prepare('SELECT MAX(idx) AS last FROM steps').get()?.last;
    return Number.isInteger(last) ? last + 1 : null;
  } finally {
    db.close();
  }
}

const USER_INPUT_STEP = 14;

/** The indexes of the messages of the user, in order. These are the ones that agy offers to rewind to. */
export function readUserSteps(filePath, { isInUse }) {
  const db = openForReading(filePath, isInUse);
  try {
    return db.prepare('SELECT idx FROM steps WHERE step_type = ? ORDER BY idx').all(USER_INPUT_STEP).map(({ idx }) => idx);
  } finally {
    db.close();
  }
}

/** agy's status of single steps: index -> number. */
export function readStepStatuses(filePath, indexes, { isInUse }) {
  const db = openForReading(filePath, isInUse);
  try {
    const query = db.prepare('SELECT status FROM steps WHERE idx = ?');
    return new Map(indexes.map((index) => [index, query.get(index)?.status]));
  } finally {
    db.close();
  }
}

/** The fields of a protobuf message: number -> its last value, a number or bytes. Throws when it is none. */
function readFields(bytes) {
  const fields = new Map();
  let at = 0;
  const take = (length) => {
    if (at + length > bytes.length) throw new RangeError('The message is cut off');
    at += length;
    return bytes.subarray(at - length, at);
  };
  const varint = () => {
    let value = 0;
    for (let i = 0; i < 10; i++) {
      const [byte] = take(1);
      value += (byte & 0x7f) * 128 ** i;
      if (byte < 0x80) return value;
    }
    throw new RangeError('The number is too long');
  };
  while (at < bytes.length) {
    const tag = varint();
    const [number, type] = [Math.floor(tag / 8), tag % 8];
    if (type === 0) fields.set(number, varint());
    else if (type === 1) take(8);
    else if (type === 2) fields.set(number, take(varint()));
    else if (type === 5) take(4);
    else throw new RangeError(`Unknown wire type ${type}`);
  }
  return fields;
}

const MAX_INT32 = 0x7fffffff;

/** `conversationId` is '' when agy has written something that is not understood here. */
function parseReference(data) {
  try {
    const fields = readFields(data);
    const conversationId = Buffer.from(fields.get(6)).toString('utf8');
    const lastStep = fields.get(2) ?? 0; // Protobuf leaves zeros out
    if (isConversationId(conversationId)) return { conversationId, lastStep: lastStep > MAX_INT32 ? -1 : lastStep };
  } catch {
    // Below
  }
  return { conversationId: '', lastStep: -1 };
}

/** When the conversation was created, in epoch milliseconds, or null. */
function parseCreatedAt(data) {
  try {
    const time = readFields(readFields(data).get(2));
    return time.get(1) * 1000 + Math.floor((time.get(2) ?? 0) / 1e6) || null;
  } catch {
    return null;
  }
}

/**
 * Where a conversation comes from: its number of steps, when it was created, and `references`, one for every rewind and
 * every fork that led to it, oldest first. Each names a conversation and the last step that was kept of it. That of a
 * rewind names the conversation itself; a fork also has all references of the conversation that it was made from.
 */
export function readOrigin(filePath, { isInUse }) {
  const db = openForReading(filePath, isInUse);
  const rows = (sql) => {
    try {
      return db.prepare(sql).all();
    } catch (err) {
      if (isDatabaseBusy(err)) throw err;
      return []; // Older versions of agy do not have every table
    }
  };
  try {
    const last = rows('SELECT MAX(idx) AS last FROM steps')[0]?.last;
    return {
      stepCount: Number.isInteger(last) ? last + 1 : null,
      createdAt: parseCreatedAt(rows('SELECT data FROM trajectory_metadata_blob LIMIT 1')[0]?.data),
      references: rows('SELECT data FROM parent_references ORDER BY idx').map(({ data }) => parseReference(data)),
    };
  } finally {
    db.close();
  }
}
