import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { TERMINALS_DIR } from './config.js';
import { isPidAlive, isWindows } from './platform.js';
import { loadWindowsNative, scanPresenceLocks } from './process-info.js';
import { readTerminalState } from './terminal-screen.js';

const MAX_REQUEST_BYTES = 8 * 1024 * 1024; // keep in sync with grawd-bridge.py
// Bridges started before protocol 2 read at most 64 KB per request and silently dropped anything longer
const LEGACY_BRIDGE_MAX_BYTES = 60_000;

// Unix bridges expose <pid>.sock directly. Windows bridges publish <pid>.json, which names their pipe and
// the token it expects (see windows/grawd-bridge.js).
const ENDPOINT_FILE = isWindows ? /^(\d+)\.json$/ : /^(\d+)\.sock$/;

function resolveEndpoint(endpointPath) {
  if (!isWindows) return { path: endpointPath, auth: {} };
  const { pipe, token } = JSON.parse(fs.readFileSync(endpointPath, 'utf8'));
  return { path: pipe, auth: { token } };
}

function removeEndpoint(endpointPath) {
  try {
    fs.unlinkSync(endpointPath);
  } catch {
    // Already gone
  }
}

async function querySocket(sockPath, payload, timeoutMs = 1500) {
  const endpoint = resolveEndpoint(sockPath);
  return new Promise((resolve, reject) => {
    const client = net.createConnection({ path: endpoint.path });
    client.setEncoding('utf8');
    let buf = '';
    const timer = setTimeout(() => {
      client.destroy();
      reject(new Error('Terminal bridge socket timeout'));
    }, timeoutMs);

    client.on('connect', () => {
      client.write(JSON.stringify({ ...payload, ...endpoint.auth }) + '\n');
    });
    client.on('data', (chunk) => {
      buf += chunk;
      if (buf.includes('\n')) {
        clearTimeout(timer);
        client.end();
        try {
          resolve(JSON.parse(buf.trim()));
        } catch (err) {
          reject(err);
        }
      }
    });
    client.on('error', (err) => {
      clearTimeout(timer);
      reject(err);
    });
  });
}

export function detectModeFromCmdline(cmdline = '') {
  if (!cmdline) return '';
  if (cmdline.includes('--dangerously-skip-permissions')) return 'bypass';
  const m = cmdline.match(/--mode(?:=|\s+)(auto|accept-edits|plan|default)\b/);
  return m ? m[1] : '';
}

const DIALOGS = new Set(['approval', 'question', 'panel']);
/** Bridges that were started before an update do not recognise every panel. */
const showsDialog = ({ approvalOpen, screen }) => approvalOpen || Boolean(screen && DIALOGS.has(readTerminalState(screen).kind));

const KNOWN_FOR_MS = 10_000;
const SILENT = Symbol('silent');

export class TerminalBridge {
  #stateMapCache = null;
  #stateMapCachedAt = 0;
  #stateMapInFlight = null;
  #screensAsOf = 0;
  #hasSilentTerminal = false;
  #scanLocks;

  constructor({ scanLocks = scanPresenceLocks } = {}) {
    this.#scanLocks = scanLocks;
  }

  async listSyncedTerminals() {
    if (!fs.existsSync(TERMINALS_DIR)) return [];
    const files = fs.readdirSync(TERMINALS_DIR).filter((f) => ENDPOINT_FILE.test(f));
    // Asked all at once, so one stuck terminal costs its own timeout and not everybody else's
    const terminals = await Promise.all(files.map((file) => this.#queryTerminal(file)));
    this.#hasSilentTerminal = terminals.some((term) => term === SILENT);
    return terminals.filter((term) => term && term !== SILENT);
  }

  /** Null when the terminal is gone, SILENT when it does not answer. */
  async #queryTerminal(file) {
    const sockPath = path.join(TERMINALS_DIR, file);
    const sockPid = Number(file.match(ENDPOINT_FILE)[1]);
    // Never delete a socket belonging to a live process; only clean up genuinely dead PIDs
    if (!isPidAlive(sockPid)) {
      removeEndpoint(sockPath);
      return null;
    }
    try {
      const info = await querySocket(sockPath, { action: 'info' }, 1500);
      if (!info?.ok) return null;
      return {
        sockPath,
        pid: info.pid,
        cwd: info.cwd || '',
        conversationId: info.conversationId || '',
        protocol: Number(info.protocol || 1),
        args: Array.isArray(info.args) ? info.args : [],
        queuedMessages: Array.isArray(info.queuedMessages) ? info.queuedMessages : [],
        approvalOpen: Boolean(info.approvalOpen),
        screen: Array.isArray(info.screen) ? info.screen.map(String) : null, // null: a bridge older than protocol 3
        focused: Boolean(info.focused),
        lastReadAt: Number(info.lastReadAt || 0),
      };
    } catch (err) {
      // Only unlink on ECONNREFUSED/ENOENT when the owning PID is actually dead. Windows recycles PIDs
      // quickly, but a missing pipe is proof enough there: it exists before its registration does.
      if ((isWindows || !isPidAlive(sockPid)) && (err?.code === 'ECONNREFUSED' || err?.code === 'ENOENT')) {
        removeEndpoint(sockPath);
        return null;
      }
      return SILENT;
    }
  }

  async getTerminalStateMap({ fresh = false } = {}) {
    if (fresh) return (await this.#buildStateMap(await this.listSyncedTerminals(), { fresh })).map;
    if (this.#stateMapCache && Date.now() - this.#stateMapCachedAt < 800) {
      return this.#stateMapCache;
    }
    if (!this.#stateMapInFlight) {
      const scan = this.listSyncedTerminals()
        .then((syncedList) => this.#buildStateMap(syncedList))
        .then(({ map }) => map)
        .finally(() => {
          if (this.#stateMapInFlight === scan) this.#stateMapInFlight = null;
        });
      this.#stateMapInFlight = scan;
    }
    return this.#stateMapInFlight;
  }

  /** After typing: neither the cached scan nor one that is under way knows what the screen shows now. */
  #forgetScreens() {
    this.#stateMapCache = null;
    this.#stateMapInFlight = null;
    this.#screensAsOf += 1;
  }

  /** Whether a terminal has the conversation open, or null when nobody has looked lately. Never waits. */
  isKnownOpen(conversationId) {
    if (!this.#stateMapCache || Date.now() - this.#stateMapCachedAt > KNOWN_FOR_MS) return null;
    return this.#stateMapCache.has(conversationId);
  }

  async #buildStateMap(syncedList, { fresh = false } = {}) {
    const screensAsOf = this.#screensAsOf;
    const { locks, complete } = await this.#scanLocks({ fresh, syncedPids: syncedList.map((t) => t.pid) });
    const map = new Map();

    const syncedByPid = new Map();
    for (const term of syncedList) {
      syncedByPid.set(term.pid, term);
      if (term.conversationId) {
        map.set(term.conversationId, {
          state: 'synced',
          pid: term.pid,
          cwd: term.cwd,
          sockPath: term.sockPath,
          protocol: term.protocol,
          mode: detectModeFromCmdline(term.args.join(' ')),
          queuedMessages: term.queuedMessages || [],
          approvalOpen: term.approvalOpen,
          screen: term.screen,
          focused: Boolean(term.focused),
          lastReadAt: Number(term.lastReadAt || 0),
        });
      }
    }

    for (const [convId, lock] of locks) {
      if (map.has(convId)) continue;
      const matched = syncedByPid.get(lock.pid);
      const mode = detectModeFromCmdline(lock.cmdline);
      if (matched) {
        map.set(convId, {
          state: 'synced',
          pid: lock.pid,
          cwd: lock.cwd,
          sockPath: matched.sockPath,
          protocol: matched.protocol,
          mode: mode || detectModeFromCmdline(matched.args.join(' ')),
          queuedMessages: matched.queuedMessages || [],
          approvalOpen: matched.approvalOpen,
          screen: matched.screen,
          focused: Boolean(matched.focused),
          lastReadAt: Number(matched.lastReadAt || 0),
        });
      } else {
        // On a busy PC, a bridge can be too late with its answer. Then nobody knows whether this is its session
        map.set(convId, {
          state: this.#hasSilentTerminal ? 'unknown' : 'unbridged',
          pid: lock.pid,
          cwd: lock.cwd,
          sockPath: null,
          mode,
        });
      }
    }
    if (screensAsOf === this.#screensAsOf) {
      this.#stateMapCache = map;
      this.#stateMapCachedAt = Date.now();
    }
    return { map, complete };
  }

  /**
   * Resolves to null when no terminal has the conversation open. Callers about to write to it must pass
   * `fresh`: that skips cached scans and yields `{ state: 'unknown' }` when null could not be verified.
   */
  async findTerminalForSession(conversationId, { fresh = false } = {}) {
    // Fast path: check live synced sockets directly (<1ms, avoids a full process scan!)
    const syncedList = await this.listSyncedTerminals();
    const direct = syncedList.find((t) => t.conversationId === conversationId);
    if (direct) {
      const term = {
        state: 'synced',
        pid: direct.pid,
        cwd: direct.cwd,
        sockPath: direct.sockPath,
        protocol: direct.protocol,
        mode: detectModeFromCmdline(direct.args.join(' ')),
        queuedMessages: direct.queuedMessages || [],
        approvalOpen: direct.approvalOpen,
        screen: direct.screen,
        focused: Boolean(direct.focused),
        lastReadAt: Number(direct.lastReadAt || 0),
      };
      this.#stateMapCache?.set(conversationId, term); // It may have opened since the last scan
      return term;
    }
    if (!fresh) return (await this.getTerminalStateMap()).get(conversationId) || null;
    const { map, complete } = await this.#buildStateMap(syncedList, { fresh });
    return map.get(conversationId) || (complete ? null : { state: 'unknown' });
  }

  /**
   * Never throws: a prompt the terminal did not take is reported as { ok: false, reason }, together with the `screen`
   * when that is the reason.
   */
  async injectPrompt(conversationId, text, attachments = []) {
    try {
      return await this.#injectPrompt(conversationId, text, attachments);
    } catch (err) {
      return { ok: false, state: 'synced', reason: 'unreachable', error: err?.message || String(err) };
    }
  }

  async #injectPrompt(conversationId, text, attachments) {
    const term = await this.findTerminalForSession(conversationId);
    if (!term || term.state !== 'synced' || !term.sockPath) {
      return { ok: false, state: term?.state || 'none' };
    }
    const cleanText = String(text || '').trim();
    const files = Array.isArray(attachments) ? attachments.filter(Boolean) : [];
    // agy ignores Enter while the input box is empty, also with media attached: that would stay there unsent
    if (!cleanText) {
      return { ok: false, state: 'synced', reason: 'empty' };
    }
    if (showsDialog(term)) return { ok: false, state: 'synced', reason: 'approval_open', screen: term.screen };
    const promptRequest = { action: 'inject_prompt', text: cleanText };
    // Checked before any attachment is pasted, so a refused prompt leaves nothing behind in the input box
    if (term.protocol < 2 && Buffer.byteLength(cleanText) > LEGACY_BRIDGE_MAX_BYTES) {
      return { ok: false, state: 'synced', reason: 'outdated_bridge' };
    }
    if (Buffer.byteLength(JSON.stringify(promptRequest)) + 1 > MAX_REQUEST_BYTES) {
      return { ok: false, state: 'synced', reason: 'too_large' };
    }
    // Send each image path in its own standalone bracketed paste via send_keys (compatible with already-running bridges)
    // so agy TUI detects each path as a native multimodal `media attached` item instead of literal path text.
    for (const filePath of files) {
      const pasted = await querySocket(term.sockPath, { action: 'send_keys', keys: `\x1b[200~${filePath}\x1b[201~` }, 2000);
      if (!pasted?.ok) return { ok: false, state: 'synced', reason: 'rejected' };
      await new Promise((r) => setTimeout(r, 180));
    }
    const res = await querySocket(term.sockPath, promptRequest, 2000);
    if (res?.ok) return { ok: true, state: 'synced', pid: term.pid };
    // The bridge looks again right before typing
    if (res?.error !== 'approval_open') return { ok: false, state: 'synced', reason: 'rejected' };
    return { ok: false, state: 'synced', reason: 'approval_open', screen: Array.isArray(res.screen) ? res.screen.map(String) : null };
  }

  /**
   * Attaches files to the message in the input box without sending it. Resolves to { ok: false, reason } when nothing was
   * typed, or "unreachable" when nobody knows.
   */
  async stageAttachments(sockPath, files) {
    const res = await querySocket(sockPath, { action: 'stage_attachments', attachments: files }, 2000).catch(() => null);
    this.#forgetScreens();
    if (!res) return { ok: false, reason: 'unreachable' };
    if (!res.ok) return { ok: false, reason: res.error === 'approval_open' ? 'approval_open' : 'rejected' };
    // A bridge that was started before it knew this action says "ok" to it like to any other
    return res.staged === true ? { ok: true } : { ok: false, reason: 'outdated_bridge' };
  }

  async cancelTurn(conversationId) {
    const term = await this.findTerminalForSession(conversationId);
    if (!term || term.state !== 'synced' || !term.sockPath) {
      return { ok: false };
    }
    const res = await querySocket(term.sockPath, { action: 'cancel' }, 1500);
    return { ok: Boolean(res?.ok) };
  }

  async sendRawKeys(conversationId, keys) {
    const term = await this.findTerminalForSession(conversationId);
    if (!term || term.state !== 'synced' || !term.sockPath) {
      return { ok: false };
    }
    return this.sendRawKeysToSocket(term.sockPath, keys);
  }

  /**
   * With `expect`, the bridge types the keys only while these lines are on its screen. With `exact`, the cursor of a list
   * has to be where they have it, too. Bridges older than protocol 4 ignore that without a word, so ask for it only there.
   * With `lastReadAt`, as `readScreen` has returned it, nobody may have pressed a key at the PC since: it could be on its
   * way, and not on the screen yet. The first bridges of protocol 4 do not know that yet.
   */
  async sendRawKeysToSocket(sockPath, keys, { expect, exact, lastReadAt } = {}) {
    if (!sockPath) return { ok: false };
    const res = await querySocket(sockPath, { action: 'send_keys', keys, expect, exact, lastReadAt }, 2000);
    this.#forgetScreens();
    return { ok: Boolean(res?.ok), reason: res?.error };
  }

  /** What the terminal shows right now, or null when it does not answer. */
  async readScreen(sockPath) {
    const info = await querySocket(sockPath, { action: 'info' }, 1500).catch(() => null);
    if (!info?.ok || !Array.isArray(info.screen)) return null;
    const lines = info.screen.map(String);
    const cols = Number(info.cols) || Math.max(0, ...lines.map((line) => line.length)); // Named since protocol 4
    // `lastReadAt` changes with every key that somebody at the PC presses
    return { lines, cols, approvalOpen: Boolean(info.approvalOpen), lastReadAt: Number(info.lastReadAt || 0) };
  }

  async closeTerminal(conversationId) {
    this.#stateMapCache = null;
    const term = await this.findTerminalForSession(conversationId);
    if (!term || !term.pid) {
      return { ok: false };
    }
    try {
      if (isWindows) await this.#closeOnWindows(term);
      else process.kill(term.pid, 'SIGTERM');
    } catch {
      return { ok: false };
    }
    // Wait briefly for the process to exit and release its presence lock
    const maxPolls = isWindows ? 50 : 12;
    for (let i = 0; i < maxPolls && isPidAlive(term.pid); i++) {
      await new Promise((r) => setTimeout(r, 60));
    }
    if (term.sockPath && !isPidAlive(term.pid)) removeEndpoint(term.sockPath);
    return { ok: true, pid: term.pid };
  }

  /** Windows has no SIGTERM: a bridged agy is closed through its console, any other one is ended outright. */
  async #closeOnWindows(term) {
    const viaBridge = term.sockPath
      && await querySocket(term.sockPath, { action: 'close' }, 2000).then((res) => res?.ok, () => false);
    if (!viaBridge) (await loadWindowsNative()).killProcessTree(term.pid);
  }
}
