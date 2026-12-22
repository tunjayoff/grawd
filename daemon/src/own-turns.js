import fs from 'node:fs';
import path from 'node:path';

const MAX_REMEMBERED = 256;

/**
 * Sessions whose latest turn was started by this daemon. agy marks a session as running in its database and cannot
 * take that back when it is killed, so only the daemon knows that such a turn has ended. Turns in progress and those
 * that broke off are kept on disk, because the daemon itself may be what was killed.
 */
export class OwnTurns {
  #filePath;
  #inProgress = new Set();
  #orphans = new Set(); // Turns whose agent or daemon was killed
  #sessions = new Set(); // Oldest first

  constructor(filePath) {
    this.#filePath = filePath;
    try {
      for (const id of JSON.parse(fs.readFileSync(filePath, 'utf8'))) if (typeof id === 'string') this.#orphans.add(id);
    } catch {
      // Nothing was in progress
    }
    for (const id of this.#orphans) this.#sessions.add(id);
  }

  has(sessionId) {
    return this.#sessions.has(sessionId);
  }

  started(sessionId) {
    this.#sessions.delete(sessionId);
    this.#sessions.add(sessionId);
    if (this.#sessions.size > MAX_REMEMBERED) {
      const [oldest] = this.#sessions;
      this.#sessions.delete(oldest);
      this.#orphans.delete(oldest);
    }
    this.#orphans.delete(sessionId);
    this.#inProgress.add(sessionId);
    this.#save();
  }

  /** agy reported the end of the turn, so its database is right again. */
  ended(sessionId) {
    if (this.#inProgress.delete(sessionId)) this.#save();
  }

  /** The agent is gone in the middle of the turn. */
  broken(sessionId) {
    if (!this.#inProgress.delete(sessionId)) return;
    this.#orphans.add(sessionId);
    this.#save();
  }

  /** Somebody else, such as a terminal, runs this session now. */
  forget(sessionId) {
    if (!this.#sessions.delete(sessionId)) return;
    this.#orphans.delete(sessionId);
    this.#inProgress.delete(sessionId);
    this.#save();
  }

  /** Orphans stay on disk as well, until the session runs again. */
  #save() {
    const ids = [...this.#sessions].filter((id) => this.#inProgress.has(id) || this.#orphans.has(id));
    try {
      fs.mkdirSync(path.dirname(this.#filePath), { recursive: true, mode: 0o700 });
      fs.writeFileSync(this.#filePath, JSON.stringify(ids), { mode: 0o600 });
    } catch {
      // The session shows as running for longer after a crash, nothing worse
    }
  }
}
