import fs from 'node:fs';
import path from 'node:path';

/**
 * The permission mode that the phone has chosen for each session. An agent only knows its mode while it is running, and
 * without this record a session would be opened again in the default mode, which can ask for less.
 */
export class SessionModes {
  #filePath;
  #modes = new Map(); // conversationId -> modeId

  constructor(filePath) {
    this.#filePath = filePath;
    try {
      for (const [id, modeId] of Object.entries(JSON.parse(fs.readFileSync(filePath, 'utf8')))) {
        if (typeof modeId === 'string' && modeId) this.#modes.set(id, modeId);
      }
    } catch {
      // No mode has been chosen yet
    }
  }

  /** The mode, or ''. */
  get(conversationId) {
    return this.#modes.get(conversationId) ?? '';
  }

  set(conversationId, modeId) {
    if (!modeId || this.#modes.get(conversationId) === modeId) return;
    this.#modes.set(conversationId, modeId);
    this.#save();
  }

  delete(conversationId) {
    if (this.#modes.delete(conversationId)) this.#save();
  }

  /** What cannot be saved still holds until the daemon ends. */
  #save() {
    const tmpPath = `${this.#filePath}.${process.pid}.tmp`;
    try {
      fs.mkdirSync(path.dirname(this.#filePath), { recursive: true, mode: 0o700 });
      fs.writeFileSync(tmpPath, `${JSON.stringify(Object.fromEntries(this.#modes), null, 2)}\n`, { mode: 0o600 });
      fs.renameSync(tmpPath, this.#filePath);
    } catch (err) {
      console.error(`[grawd-daemon] the modes of the sessions could not be saved: ${err.message}`);
    }
  }
}
