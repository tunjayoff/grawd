import fs from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { pathToFileURL } from 'node:url';
import { BoundedMap } from './bounded-map.js';
import { isDatabaseBusy } from './errors.js';

const MAX_CACHED_RESULTS = 128;
// On Windows an open handle keeps the file from being replaced or deleted, so an unused one is not kept for long
const IDLE_CLOSE_MS = 60_000;
const STEP_COUNT_BUSY_TIMEOUT_MS = 20;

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
 * How many steps a conversation has according to the database that agy keeps for it, or null when that has none. Only
 * ever reads. `isInUse` tells whether there is a write-ahead log: without one, SQLite would create it even for reading
 * and leave it behind in agy's folder, unless the file is declared immutable.
 */
export function readStepCount(filePath, { isInUse }) {
  const url = pathToFileURL(filePath);
  if (!isInUse) url.searchParams.set('immutable', '1');
  const db = new DatabaseSync(url, { readOnly: true, timeout: STEP_COUNT_BUSY_TIMEOUT_MS });
  try {
    const last = db.prepare('SELECT MAX(idx) AS last FROM steps').get()?.last;
    return Number.isInteger(last) ? last + 1 : null;
  } finally {
    db.close();
  }
}
