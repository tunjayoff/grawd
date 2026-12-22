import crypto from 'node:crypto';
import fs from 'node:fs';
import { CONFIG_PATH, generateToken, persistToken, readStoredConfig } from './config.js';

const CONFIG_POLL_MS = 1000;

function secretsEqual(candidate, expected) {
  const a = crypto.createHash('sha256').update(candidate, 'utf8').digest();
  const b = crypto.createHash('sha256').update(expected, 'utf8').digest();
  return crypto.timingSafeEqual(a, b);
}

function parseBearer(headerValue) {
  const match = typeof headerValue === 'string' ? headerValue.match(/^Bearer\s+(\S+)$/) : null;
  return match ? match[1] : '';
}

/**
 * Holds the bearer token and rotates it in two phases: the old token keeps working until the new one is
 * used for the first time, so a phone that never receives the response is not locked out.
 */
export class CredentialStore {
  #token;
  #pendingToken = null;
  #persist;
  #onRevoked;

  constructor(token, { onRevoked = () => {}, persist = persistToken } = {}) {
    this.#token = token;
    this.#onRevoked = onRevoked;
    this.#persist = persist;
  }

  verify(authorizationHeader) {
    const candidate = parseBearer(authorizationHeader);
    if (!candidate) return false;
    if (secretsEqual(candidate, this.#token)) return true;
    if (!this.#pendingToken || !secretsEqual(candidate, this.#pendingToken)) return false;
    this.#persist(this.#pendingToken);
    this.#replace(this.#pendingToken);
    return true;
  }

  beginRotation() {
    this.#pendingToken = generateToken();
    return this.#pendingToken;
  }

  #replace(token) {
    this.#token = token;
    this.#pendingToken = null;
    this.#onRevoked();
  }

  /** Applies `--rotate-token` runs from another process without a daemon restart. */
  followConfigFile() {
    const listener = () => {
      try {
        const token = readStoredConfig()?.token;
        if (token && token !== this.#token) this.#replace(token);
      } catch (err) {
        console.error(`[grawd-daemon] could not reload credentials: ${err.message}`);
      }
    };
    fs.watchFile(CONFIG_PATH, { interval: CONFIG_POLL_MS, persistent: false }, listener);
    return () => fs.unwatchFile(CONFIG_PATH, listener);
  }
}
