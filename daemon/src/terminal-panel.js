import { HttpError } from './errors.js';
import { isBusy } from './terminal-config.js';
import { squash } from './terminal-screen.js';

/**
 * Keys for a panel of agy that is open in a terminal. Some of them act at once on the row that is selected, so each one is
 * only typed while the screen, including the cursor, is exactly what was read a moment ago. That takes bridge protocol 4.
 */

export const UP = '\x1b[A';
export const DOWN = '\x1b[B';
export const ENTER = '\r';
export const ESCAPE = '\x1b';
const POLL_MS = 40;
const PATIENCE_MS = 5000;
const TRIES = 6; // Clocks on the screen tick, and then it is not what it was

/** Whether the terminal shows this text, which it cuts off at the end if it is long. */
export function isShownAs(shown, text) {
  const [a, b] = [squash(shown), squash(text)];
  if (!a || a === b) return a !== '';
  const beginning = a.replace(/(?:\.\.\.|…)$/, '');
  return beginning !== '' && beginning !== a && b.startsWith(beginning);
}

export function terminalPanel({ sockPath, bridge, sleep }) {
  const readLines = async () => (await bridge.readScreen(sockPath))?.lines ?? [];

  /** What `read` makes of the screen once it is something, or null after a while. */
  async function waitFor(read, patienceMs = PATIENCE_MS) {
    for (const end = Date.now() + patienceMs; ;) {
      const found = read(await readLines());
      if (found) return found;
      if (Date.now() > end) return null;
      await sleep(POLL_MS);
    }
  }

  /**
   * Types the keys if `find` accepts what is on the screen; it returns the lines that have to be there as they are. With
   * `lastReadAt`, somebody at the PC who has pressed a key since then prevents it as well.
   */
  async function press(keys, find, { lastReadAt } = {}) {
    for (let i = 0; i < TRIES; i++) {
      const expect = find(await readLines());
      if (!expect) throw isBusy();
      const sent = await bridge.sendRawKeysToSocket(sockPath, keys, { expect, exact: true, lastReadAt }).catch(() => ({ ok: false }));
      if (sent.ok) return;
      if (sent.reason !== 'screen_changed') {
        throw new HttpError(502, 'The terminal did not respond; check it on the PC.', { code: 'terminal_no_response' });
      }
    }
    throw isBusy();
  }

  return { readLines, waitFor, press };
}
