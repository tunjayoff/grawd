import { BoundedMap } from './bounded-map.js';

const MAX_SESSIONS = 16;

/**
 * Numbers the successive states of each session, and describes a change as the messages that differ.
 * A state is `{ messages, ...fields }`; every message has a unique `id`.
 */
export class SessionRevisions {
  #latest = new BoundedMap(MAX_SESSIONS); // sessionId -> { rev, fields, messages: Map<id, json> }
  #lastRev = 0;

  /** Returns `{ rev, delta }`; `delta` is null when nothing changed or there is nothing to compare with. */
  commit(sessionId, { messages, ...fields }) {
    const previous = this.#latest.get(sessionId);
    const next = {
      fields: JSON.stringify(fields),
      messages: new Map(messages.map((message) => [message.id, JSON.stringify(message)])),
    };
    if (!previous) {
      next.rev = this.#nextRev();
      this.#latest.set(sessionId, next);
      return { rev: next.rev, delta: null };
    }
    const upserts = messages.filter((message) => previous.messages.get(message.id) !== next.messages.get(message.id));
    const removedIds = [...previous.messages.keys()].filter((id) => !next.messages.has(id));
    if (upserts.length === 0 && removedIds.length === 0 && previous.fields === next.fields) {
      return { rev: previous.rev, delta: null };
    }
    next.rev = this.#nextRev();
    this.#latest.set(sessionId, next);
    return {
      rev: next.rev,
      delta: {
        baseRev: previous.rev,
        rev: next.rev,
        payload: { sessionId, rev: next.rev, upserts, removedIds, messageOrder: [...next.messages.keys()], ...fields },
      },
    };
  }

  forget(sessionId) {
    this.#latest.delete(sessionId);
  }

  /**
   * Never repeats, not even across restarts: a phone may come back with a number from the previous daemon.
   * Seconds rather than milliseconds, so it fits a 32-bit integer.
   */
  #nextRev() {
    this.#lastRev = Math.max(this.#lastRev + 1, Math.floor(Date.now() / 1000));
    return this.#lastRev;
  }
}
