import { execFile } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { promisify } from 'node:util';
import { AGY_PRESENCE_DIR } from './config.js';
import { isPidAlive } from './platform.js';

const execFileAsync = promisify(execFile);

const PRESENCE_MARKER = '/antigravity-cli/presence/';
const TOOL_TIMEOUT_MS = 5000;
// lsof walks every process of the user, so on macOS its result is shared between nearby polls
const LSOF_CACHE_TTL_MS = 2500;

function conversationIdFromLock(target) {
  if (!target.includes(PRESENCE_MARKER) || !target.endsWith('.lock')) return '';
  return path.basename(target).slice(0, -5);
}

const PRINT_FLAGS = new Set(['p', 'print', 'prompt']);
const PROMPT_FLAGS = new Set(['i', 'prompt-interactive']);
// Flags whose value is a separate argument. One missing here only makes a run look interactive, the safe side.
const VALUE_FLAGS = new Set([
  'add-dir', 'agent', 'conversation', 'effort', 'hub-port', 'input-format', 'json-schema', 'log-file', 'mode',
  'model', 'output-format', 'print-timeout', 'project', 'r', 'resume', 'settings',
]);

// Reads the arguments the way agy does: flags come first, then the subcommand. Prompt text is never inspected.
function isInteractiveArgs(args, { exact }) {
  for (let i = 0; i < args.length; i++) {
    const flag = args[i].match(/^--?([^-=][^=]*)(=)?/);
    // Without argument boundaries, a later "acp" may just as well belong to a flag value with spaces
    if (!flag) return !(args[i] === 'acp' && (exact || i === 0));
    if (PRINT_FLAGS.has(flag[1])) return false;
    if (PROMPT_FLAGS.has(flag[1])) return true;
    if (VALUE_FLAGS.has(flag[1]) && !flag[2]) i++;
  }
  return true;
}

/**
 * False for our own `agy acp` workers and non-interactive `-p` runs. Takes the argument vector, or the
 * space-joined command line where the system offers nothing better (`ps` on macOS).
 */
export function isInteractiveAgy(command) {
  if (Array.isArray(command)) {
    // argv[0] is the interpreter when agy is a script
    const script = path.basename(command[0] || '') !== 'agy' && path.basename(command[1] || '') === 'agy';
    return isInteractiveArgs(command.slice(script ? 2 : 1), { exact: true });
  }
  // The path of the executable may contain spaces as well
  const args = command.replace(/^(?:agy|.*?\/agy|\S+)(?=\s|$)/, '').trim();
  return isInteractiveArgs(args ? args.split(/\s+/) : [], { exact: false });
}

/** Splits a Windows command line the way the C runtime does: quotes group, a backslash escapes a quote. */
export function splitWindowsCommandLine(cmdline) {
  return (cmdline.match(/(?:\\"|[^\s"]|"(?:\\"|[^"])*(?:"|$))+/g) || [])
    .map((arg) => arg.replace(/(\\?)"/g, (_, escaped) => (escaped ? '"' : '')));
}

function listProcfsPids() {
  return fs.readdirSync('/proc').filter((name) => /^\d+$/.test(name)).map(Number);
}

/**
 * PIDs holding a flock() according to the text of /proc/locks, or null when it cannot be relied on: some
 * sandboxes serve an empty file, and an owner outside our PID namespace is listed as 0.
 */
export function parseFlockHolders(text) {
  const pids = new Set();
  // A line with "->" is a process still waiting for the lock above it
  for (const [, owner] of text.matchAll(/^\d+:\s+FLOCK\s+\S+\s+\S+\s+(-?\d+)\s/gm)) {
    const pid = Number(owner);
    if (pid <= 0) return null;
    pids.add(pid);
  }
  return pids.size > 0 ? pids : null;
}

function readFlockHolders(locksPath) {
  try {
    return parseFlockHolders(fs.readFileSync(locksPath, 'utf8'));
  } catch {
    return null;
  }
}

/**
 * agy holds its presence lock with flock(), so polls only look into the few processes the kernel lists as
 * holders instead of every open file on the machine. A `fresh` scan decides whether a second agy may write
 * to a conversation; that one, and any without a usable list, still checks every process.
 */
export function scanLinux({ fresh = false, locksPath = '/proc/locks' } = {}) {
  return scanWithProcfs((!fresh && readFlockHolders(locksPath)) || listProcfsPids());
}

export function scanWithProcfs(pids = listProcfsPids()) {
  const locks = new Map();
  for (const pid of pids) {
    const fdDir = `/proc/${pid}/fd`;
    let fds;
    try {
      fds = fs.readdirSync(fdDir);
    } catch {
      continue;
    }
    for (const fd of fds) {
      let target;
      try {
        target = fs.readlinkSync(`${fdDir}/${fd}`);
      } catch {
        continue;
      }
      const convId = conversationIdFromLock(target);
      if (!convId) continue;
      let argv = [];
      let cwd = '';
      try {
        argv = fs.readFileSync(`/proc/${pid}/cmdline`, 'utf8').replace(/\0$/, '').split('\0');
        cwd = fs.readlinkSync(`/proc/${pid}/cwd`);
      } catch {
        // Ignore racing exit
      }
      if (isInteractiveAgy(argv)) locks.set(convId, { pid, cwd, cmdline: argv.join(' ').trim() });
    }
  }
  return locks;
}

const LSOF_ESCAPES = { b: '\b', f: '\f', n: '\n', r: '\r', t: '\t', '\\': '\\' };

// Outside a UTF-8 locale (the launchd default) lsof prints non-ASCII path bytes as \xNN
export function decodeLsofName(raw) {
  if (!raw.includes('\\')) return raw;
  const parts = [];
  let last = 0;
  for (const m of raw.matchAll(/\\(?:x([0-9a-f]{2})|([bfnrt\\]))/g)) {
    parts.push(Buffer.from(raw.slice(last, m.index), 'utf8'));
    parts.push(m[1] ? Buffer.from(m[1], 'hex') : Buffer.from(LSOF_ESCAPES[m[2]]));
    last = m.index + m[0].length;
  }
  parts.push(Buffer.from(raw.slice(last), 'utf8'));
  return Buffer.concat(parts).toString('utf8');
}

// `lsof -F pn` emits one field per line: p<pid> starts a process, n<name> is an open file of it
export function parseLsofNames(stdout) {
  const out = [];
  let pid = 0;
  for (const line of stdout.split('\n')) {
    if (line[0] === 'p') pid = Number(line.slice(1));
    else if (line[0] === 'n' && pid) out.push({ pid, name: decodeLsofName(line.slice(1)) });
  }
  return out;
}

export function parsePsCommands(stdout) {
  const out = new Map();
  for (const line of stdout.split('\n')) {
    const m = line.match(/^\s*(\d+)\s+(.*)$/);
    if (m) out.set(Number(m[1]), m[2].trim());
  }
  return out;
}

async function runTool(file, args, timeout) {
  try {
    const { stdout } = await execFileAsync(file, args, {
      timeout,
      maxBuffer: 8 * 1024 * 1024,
      env: { ...process.env, LC_ALL: 'en_US.UTF-8' },
    });
    return stdout;
  } catch (err) {
    // Both tools exit 1 when some requested file or PID had no match, yet still print the rest
    if (err?.code === 1) return err.stdout || '';
    throw err;
  }
}

async function listOpenPresenceFiles(presenceDir, lsof, timeoutMs) {
  let dirFd;
  try {
    dirFd = fs.openSync(presenceDir, 'r');
  } catch (err) {
    if (err?.code === 'ENOENT') return []; // agy has never run here
    throw err;
  }
  try {
    const open = parseLsofNames(await runTool(lsof, [
      '-nP', '-w', '-a', '-u', String(process.getuid()), '-F', 'pn', '+d', presenceDir,
    ], timeoutMs));
    // "Nothing is open" and "lsof failed" look identical: exit 1 without output. We hold the directory
    // open ourselves, so a scan that does not even list us has not told us anything.
    if (!open.some(({ pid }) => pid === process.pid)) throw new Error('lsof returned no usable result');
    return open;
  } finally {
    fs.closeSync(dirFd);
  }
}

// macOS has no /proc: ask the system lsof/ps instead (absolute paths, both ship with the OS).
// Throws when the tools could not give a reliable answer.
export async function scanWithLsof(
  presenceDir = AGY_PRESENCE_DIR,
  { lsof = '/usr/sbin/lsof', ps = '/bin/ps', timeoutMs = TOOL_TIMEOUT_MS } = {},
) {
  const locks = new Map();
  const held = (await listOpenPresenceFiles(presenceDir, lsof, timeoutMs))
    .map(({ pid, name }) => ({ pid, convId: conversationIdFromLock(name) }))
    .filter((h) => h.convId);
  if (held.length === 0) return locks;

  const pids = [...new Set(held.map((h) => h.pid))].join(',');
  const [psOut, cwdOut] = await Promise.all([
    runTool(ps, ['-ww', '-o', 'pid=,command=', '-p', pids], timeoutMs),
    runTool(lsof, ['-nP', '-w', '-a', '-p', pids, '-d', 'cwd', '-F', 'pn'], timeoutMs),
  ]);
  const commands = parsePsCommands(psOut);
  const cwds = new Map(parseLsofNames(cwdOut).map(({ pid, name }) => [pid, name]));
  for (const { pid, convId } of held) {
    // No command line (ps raced with an exit): keep the lock, the liveness check drops it if the process is gone
    const cmdline = commands.get(pid) || '';
    if (isInteractiveAgy(cmdline)) locks.set(convId, { pid, cwd: cwds.get(pid) || '', cmdline });
  }
  return locks;
}

let nativeModule;

/** The Win32 lookups of `windows/native.js`; rejects when `scripts\\install-daemon.ps1` has not installed them. */
export function loadWindowsNative() {
  nativeModule ??= import('../../windows/native.js').catch((err) => {
    throw new Error(`run scripts\\install-daemon.ps1 again (${err.message.split('\n')[0]})`, { cause: err });
  });
  return nativeModule;
}

/** Bridges report their own conversation, so the lock files only matter while other terminals are open. */
export async function scanWithWindowsNative(native, syncedPids, presenceDir = AGY_PRESENCE_DIR) {
  const locks = new Map();
  const processes = native.listProcesses();
  if (processes.length === 0) throw new Error('the process list is not available');
  const synced = new Set(syncedPids.flatMap((pid) => [...native.listProcessTree(pid, processes)]));
  const candidates = new Map();
  for (const { pid, name } of processes) {
    if (name.toLowerCase() !== 'agy.exe' || synced.has(pid)) continue;
    // Another user's process or one that just exited has no readable command line
    const cmdline = native.getProcessCommandLine(pid);
    if (cmdline && isInteractiveAgy(splitWindowsCommandLine(cmdline))) candidates.set(pid, cmdline);
  }
  if (candidates.size === 0) return locks;
  for (const { conversationId, pids } of await native.listHeldLocks(presenceDir)) {
    const pid = pids.find((p) => candidates.has(p));
    if (pid) locks.set(conversationId, { pid, cwd: '', cmdline: candidates.get(pid) });
  }
  return locks;
}

/**
 * Wraps a scan so that polls within `ttlMs` share a result and failures are reported instead of hidden.
 * After a failed scan the last known locks are returned with `complete: false`: a conversation missing
 * from them may still be open in a terminal.
 */
export function createLockScanner(scan, ttlMs = 0) {
  let last = { locks: new Map(), complete: false };
  let scannedAt = 0;
  let reportedError = '';

  return async function scanLocks({ fresh = false, syncedPids = [] } = {}) {
    let result = last;
    if (fresh || Date.now() - scannedAt >= ttlMs) {
      try {
        result = { locks: await scan(syncedPids, { fresh }), complete: true };
        reportedError = '';
      } catch (err) {
        // Polls repeat every second or so; one line per problem is enough
        const message = err?.message || String(err);
        if (message !== reportedError) console.error(`[grawd-daemon] terminal scan failed: ${message}`);
        reportedError = message;
        result = { locks: last.locks, complete: false };
      }
      last = result;
      scannedAt = Date.now();
    }
    return {
      locks: new Map([...result.locks].filter(([, lock]) => isPidAlive(lock.pid))),
      complete: result.complete,
    };
  };
}

/**
 * Conversations currently open in an interactive agy process:
 * { locks: conversationId -> { pid, cwd, cmdline }, complete }
 */
export const scanPresenceLocks = {
  darwin: () => createLockScanner(() => scanWithLsof(), LSOF_CACHE_TTL_MS),
  win32: () => createLockScanner(async (syncedPids) => scanWithWindowsNative(await loadWindowsNative(), syncedPids)),
}[process.platform]?.() ?? createLockScanner((_, { fresh }) => scanLinux({ fresh }));
