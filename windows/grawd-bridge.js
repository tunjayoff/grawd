#!/usr/bin/env node
/**
 * Transparent ConPTY wrapper for interactive `agy` sessions on Windows; the counterpart of
 * scripts/grawd-bridge.py. The terminal stays fully native while grawd-daemon can read the active
 * conversation ID and inject prompts or keys through a named pipe.
 *
 * Named pipes live in a machine-wide namespace, so the pipe name is random and every request must carry
 * a token. Both are published only in ~/.config/grawd/terminals/<pid>.json inside the user profile.
 */
import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { AGY_PRESENCE_DIR, TERMINALS_DIR } from '../daemon/src/config.js';
import { Screen } from './screen.js';
import { closeMention, extractQueued, isKeyboardTaken, showsLines } from './tui-queue.js';

const PASTE_START = '\x1b[200~';
const PASTE_END = '\x1b[201~';
const FOCUS_ENABLE = '\x1b[?1004h';
const FOCUS_DISABLE = '\x1b[?1004l';
const FOCUS_IN = '\x1b[I';
const FOCUS_OUT = '\x1b[O';
const ALT_SCREEN_ENABLE = '\x1b[?1049h';
const ALT_SCREEN_DISABLE = '\x1b[?1049l';
// Modes agy or ConPTY may leave behind when the child is killed: win32-input, focus, paste, mouse, cursor
const TERMINAL_RESET = '\x1b[?9001l\x1b[?1004l\x1b[?2004l\x1b[?1000l\x1b[?1002l\x1b[?1003l\x1b[?1006l\x1b[?25h';
// 2: long requests. 3: reports the screen, and types keys only while the expected lines are on it.
// 4: compares these lines together with the cursor of a list if they are to be "exact", and reports the width
const PROTOCOL_VERSION = 4;
const MAX_REQUEST_CHARS = 8 * 1024 * 1024 + 1024; // the limit of terminal-bridge.js plus the token
const FORCE_KILL_AFTER_MS = 2500;
const LOCK_SCAN_INTERVAL_MS = 1000;

const sleep = (ms) => new Promise((resolve) => { setTimeout(resolve, ms); });

/** Runs agy without the bridge, so a broken bridge never keeps the user from working. */
function runDirect(agyBin, args) {
  const child = spawn(agyBin, args, { stdio: 'inherit' });
  process.on('SIGINT', () => {}); // Ctrl+C belongs to agy, which shares this console
  child.on('error', (err) => {
    process.stderr.write(`agy: ${err.message}\n`);
    process.exit(127);
  });
  child.on('exit', (code) => process.exit(code ?? 1));
}

// An escape sequence inside the text could end the paste and turn the remainder into live keystrokes
const bracketedPaste = (text) => PASTE_START + text.replaceAll('\x1b', '') + PASTE_END;

/**
 * Node writes "\n" to a console as "\r\n". agy relies on a bare line feed that keeps the column, so it is replaced with
 * the escape sequence for exactly that.
 */
function keepColumns() {
  let last = '';
  return (data) => {
    const text = data.replace(/\n/g, (_, i) => ((i > 0 ? data[i - 1] : last) === '\r' ? '\n' : '\x1bD'));
    last = data.at(-1) ?? last;
    return text;
  };
}

async function runBridged(agyBin, args, pty, native) {
  const { stdin, stdout } = process;
  const screen = new Screen(stdout.rows || 40, stdout.columns || 120);
  const child = pty.spawn(agyBin, args, {
    name: process.env.TERM || 'xterm-256color',
    cols: screen.cols,
    rows: screen.rows,
    cwd: process.cwd(),
    env: process.env,
    // The bundled ConPTY behaves the same on every Windows 10/11 build and passes agy's VT output through
    useConptyDll: true,
  });

  let childWantsFocus = false;
  let childInAltScreen = false;
  let focused = true;
  let lastReadAt = Date.now();
  let conversationId = '';
  let lastLockScanAt = 0;
  let closing = false;

  // Ordered writes: keystrokes typed on the PC must not land in the middle of a multi-part paste
  let writes = Promise.resolve();
  function send(data, settleMs = 0) {
    writes = writes.then(async () => {
      try {
        // With that protocol, a bare escape character is only the beginning of a key, and agy waits for the rest
        child.write(data === '\x1b' && screen.reportsKeys ? '\x1b[27u' : data);
      } catch {
        return; // The child just exited
      }
      if (settleMs > 0) await sleep(settleMs);
    });
  }

  const toConsole = keepColumns();
  let lastOutputAt = 0;
  // In the middle of a redraw the screen looks as if the queue were empty
  async function redrawn() {
    for (let i = 0; i < 10 && Date.now() - lastOutputAt < 20; i++) await sleep(20);
  }

  child.onData((data) => {
    screen.feed(data);
    lastOutputAt = Date.now();
    if (data.includes(FOCUS_ENABLE)) childWantsFocus = true;
    if (data.includes(FOCUS_DISABLE)) childWantsFocus = false;
    const altOn = data.lastIndexOf(ALT_SCREEN_ENABLE);
    const altOff = data.lastIndexOf(ALT_SCREEN_DISABLE);
    if (altOn !== altOff) childInAltScreen = altOn > altOff;
    stdout.write(toConsole(data));
  });

  stdin.setRawMode(true);
  native.enableVirtualTerminalInput();
  stdin.setEncoding('utf8');
  stdin.on('data', (input) => {
    const inPos = input.lastIndexOf(FOCUS_IN);
    const outPos = input.lastIndexOf(FOCUS_OUT);
    if (inPos >= 0) lastReadAt = Date.now();
    if (inPos > outPos) focused = true;
    else if (outPos >= 0) focused = false;
    const typed = input.replaceAll(FOCUS_IN, '').replaceAll(FOCUS_OUT, '');
    if (typed) {
      focused = true;
      lastReadAt = Date.now();
    }
    const forwarded = childWantsFocus ? input : typed;
    if (forwarded) send(forwarded);
  });
  stdout.write(FOCUS_ENABLE);
  stdout.on('resize', () => {
    try {
      child.resize(stdout.columns, stdout.rows);
      screen.resize(stdout.rows, stdout.columns);
    } catch {
      // The child exited while the window was being resized
    }
  });

  async function currentConversationId() {
    if (conversationId && await native.isLockHeld(path.join(AGY_PRESENCE_DIR, `${conversationId}.lock`))) return conversationId;
    if (Date.now() - lastLockScanAt < LOCK_SCAN_INTERVAL_MS) return '';
    lastLockScanAt = Date.now();
    try {
      const held = await native.listHeldLocks(AGY_PRESENCE_DIR);
      const tree = native.listProcessTree(child.pid);
      conversationId = held.find((lock) => lock.pids.some((pid) => tree.has(pid)))?.conversationId || '';
    } catch {
      conversationId = ''; // Never worth ending the user's terminal for
    }
    return conversationId;
  }

  function closeChild() {
    if (closing) return;
    closing = true;
    child.kill(); // Closes the pseudoconsole and ends agy
    // node-pty may never report the exit of a console it closed itself, so do not rely on that alone
    setTimeout(() => {
      native.killProcessTree(child.pid);
      finish(1);
    }, FORCE_KILL_AFTER_MS);
  }

  /** Every image path needs its own paste for the TUI to attach it natively. */
  function attach(filePaths) {
    for (const filePath of filePaths) send(bracketedPaste(filePath), 160);
  }

  const readAttachments = (req) => (Array.isArray(req.attachments) ? req.attachments : []).map((p) => String(p).trim()).filter(Boolean);

  function injectPrompt(text, attachments) {
    attach(attachments);
    if (text) send(bracketedPaste(closeMention(text)), 100);
    send('\r');
  }

  async function handleRequest(req) {
    const currentId = await currentConversationId();
    await redrawn();
    const response = {
      ok: true,
      protocol: PROTOCOL_VERSION,
      pid: child.pid,
      cwd: process.cwd(),
      conversationId: currentId,
      args,
      queuedMessages: extractQueued(screen.lines()),
      approvalOpen: isKeyboardTaken(screen),
      screen: screen.lines(),
      cols: screen.cols,
      focused,
      lastReadAt,
    };
    const action = req.action || 'info';
    if (action === 'inject_prompt') {
      if (response.approvalOpen) return { ...response, ok: false, error: 'approval_open' };
      const text = String(req.text || '').trim();
      const attachments = readAttachments(req);
      if (!text && attachments.length === 0) return { ...response, ok: false, error: 'Empty prompt' };
      injectPrompt(text, attachments);
      return { ...response, injected: true };
    }
    if (action === 'stage_attachments') {
      // Without Enter: what is attached waits in the input box until somebody sends a message
      if (response.approvalOpen) return { ...response, ok: false, error: 'approval_open' };
      const attachments = readAttachments(req);
      if (attachments.length === 0) return { ...response, ok: false, error: 'No attachments' };
      attach(attachments);
      return { ...response, staged: true };
    }
    if (action === 'cancel') {
      send('\x1b');
      return { ...response, cancelled: true };
    }
    if (action === 'send_keys') {
      // A key pressed here may be on its way to agy and not on the screen yet
      const isTouched = (req.lastReadAt ?? lastReadAt) !== lastReadAt;
      if (isTouched || !showsLines(response.screen, Array.isArray(req.expect) ? req.expect : [], req.exact === true)) {
        return { ...response, ok: false, error: 'screen_changed' };
      }
      const keys = String(req.keys || '');
      if (keys) send(keys);
    } else if (action === 'close') {
      setImmediate(closeChild);
    }
    return response;
  }

  const token = crypto.randomBytes(32).toString('hex');
  const pipe = `\\\\.\\pipe\\grawd-bridge-${crypto.randomBytes(16).toString('hex')}`;
  const registration = path.join(TERMINALS_DIR, `${child.pid}.json`);

  const server = net.createServer((conn) => {
    let buf = '';
    conn.setEncoding('utf8');
    conn.setTimeout(2000, () => conn.destroy());
    conn.on('error', () => {});
    conn.on('data', async (chunk) => {
      buf += chunk;
      if (!chunk.includes('\n')) {
        if (buf.length > MAX_REQUEST_CHARS) conn.destroy();
        return;
      }
      conn.removeAllListeners('data');
      let req;
      try {
        req = JSON.parse(buf.slice(0, buf.indexOf('\n')));
      } catch {
        req = null;
      }
      if (req?.token !== token) {
        conn.destroy();
        return;
      }
      conn.end(`${JSON.stringify(await handleRequest(req))}\n`);
    });
  });
  // Live sync is optional: without the pipe the terminal itself keeps working
  server.on('error', () => {});
  server.listen(pipe, () => {
    fs.mkdirSync(TERMINALS_DIR, { recursive: true });
    fs.writeFileSync(registration, JSON.stringify({ pid: child.pid, pipe, token }));
  });

  function finish(exitCode) {
    fs.rmSync(registration, { force: true });
    try {
      stdout.write((childInAltScreen ? ALT_SCREEN_DISABLE : '') + TERMINAL_RESET);
      stdin.setRawMode(false);
    } catch {
      // The console window is already gone
    }
    process.exit(exitCode);
  }

  for (const signal of ['SIGHUP', 'SIGBREAK', 'SIGTERM']) process.on(signal, closeChild);
  child.onExit(({ exitCode }) => finish(exitCode));
}

const [agyBin, ...args] = process.argv.slice(2);
if (!agyBin) {
  process.stderr.write('Usage: grawd-bridge.js <agy.exe> [args...]\n');
  process.exit(2);
}

if (!process.stdin.isTTY || !process.stdout.isTTY) {
  runDirect(agyBin, args);
} else {
  let modules = null;
  try {
    modules = await Promise.all([import('node-pty'), import('./native.js')]);
  } catch (err) {
    process.stderr.write(`grawd: live sync is off, run scripts\\install-daemon.ps1 again (${err.message.split('\n')[0]})\n`);
  }
  if (modules) await runBridged(agyBin, args, modules[0].default ?? modules[0], modules[1]);
  else runDirect(agyBin, args);
}
