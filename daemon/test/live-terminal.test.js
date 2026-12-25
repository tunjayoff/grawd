import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import test, { after } from 'node:test';
import { fileURLToPath } from 'node:url';
import { waitFor } from './helpers/harness.js';

const { TerminalBridge } = await import('../src/terminal-bridge.js');

const BRIDGE = fileURLToPath(new URL('../../scripts/grawd-bridge.py', import.meta.url));
const FAKE_AGY = fileURLToPath(new URL('./fixtures/fake-agy.py', import.meta.url));
const SOCK_DIR = path.join(home, '.config', 'grawd', 'terminals');
const children = new Set();

after(() => {
  for (const child of children) child.kill('SIGKILL');
});

function start(command, args) {
  const child = spawn(command, args, { cwd: home, stdio: ['pipe', 'pipe', 'inherit'] });
  child.output = '';
  child.stdout.on('data', (d) => { child.output += d; });
  child.exited = new Promise((resolve) => child.once('close', (code) => {
    children.delete(child);
    resolve(code);
  }));
  children.add(child);
  return child;
}

async function startBridged(bridge) {
  const id = crypto.randomUUID();
  const inputLog = path.join(home, `${id}.log`);
  const child = start('python3', [BRIDGE, FAKE_AGY, id, inputLog]);
  const term = await waitFor(async () => {
    const t = await bridge.findTerminalForSession(id);
    return t?.state === 'synced' && t;
  }, 'the bridged terminal');
  const readInput = () => fs.readFileSync(inputLog, 'utf8');
  return { id, child, term, readInput };
}

test('a bridged terminal reports its conversation and receives long prompts intact', async () => {
  const bridge = new TerminalBridge();
  const { id, child, term, readInput } = await startBridged(bridge);
  assert.equal(term.cwd, home);
  assert.ok(Buffer.byteLength(path.join(SOCK_DIR, '99999.sock')) <= 90, 'leaves room for the /private prefix on macOS');

  // Far beyond both the macOS tty input queue (1 KiB) and its Unix socket buffer (8 KiB)
  const prompt = Array.from({ length: 4000 }, (_, i) => `satır${i}`).join(' ');
  assert.equal((await bridge.injectPrompt(id, prompt)).ok, true);
  const expected = `\x1b[200~${prompt}\x1b[201~\r`;
  await waitFor(() => readInput().length >= expected.length, 'the whole prompt', 10_000);
  assert.equal(readInput(), expected);

  await bridge.sendRawKeys(id, 'quit');
  assert.equal(await child.exited, 7);
  assert.ok(child.output.endsWith('bye'));
  assert.deepEqual(fs.readdirSync(SOCK_DIR), []);
});

test('a prompt that ends in a mention closes the list of files before Enter', async () => {
  const bridge = new TerminalBridge();
  const { id, child, readInput } = await startBridged(bridge);
  let typed = '';
  for (const [text, pasted] of [['see @src/ü.txt', 'see @src/ü.txt '], ['@a', '@a '], ['see @a now', 'see @a now'], ['me@a.com', 'me@a.com']]) {
    assert.equal((await bridge.injectPrompt(id, text)).ok, true);
    typed += `\x1b[200~${pasted}\x1b[201~\r`;
    await waitFor(() => readInput() === typed, JSON.stringify(pasted));
  }
  await bridge.sendRawKeys(id, 'quit');
  await child.exited;
});

test('a malformed bridge request is rejected instead of being acknowledged', async () => {
  const bridge = new TerminalBridge();
  const { id, child, term } = await startBridged(bridge);
  const reply = await new Promise((resolve, reject) => {
    const client = net.createConnection({ path: term.sockPath }, () => client.write('{"action":"inject_pro\n'));
    client.once('data', (d) => resolve(JSON.parse(d.toString('utf8'))));
    client.once('error', reject);
  });
  assert.equal(reply.ok, false);
  await bridge.sendRawKeys(id, 'quit');
  await child.exited;
});

test('Escape is sent in the form that agy has asked for', async () => {
  for (const [screen, escape] of [['', '\x1b'], ['\x1b[>5u', '\x1b[27u'], ['\x1b[>5u\x1b[<1u', '\x1b']]) {
    const id = crypto.randomUUID();
    const inputLog = path.join(home, `${id}.log`);
    const child = start('python3', [BRIDGE, FAKE_AGY, id, inputLog, `${screen}ready`]);
    const bridge = new TerminalBridge();
    const term = await waitFor(async () => {
      const t = await bridge.findTerminalForSession(id);
      return t?.screen?.[0] === 'ready' && t;
    }, 'the terminal');
    assert.equal((await bridge.cancelTurn(id)).ok, true);
    await bridge.sendRawKeysToSocket(term.sockPath, '\x1b[A');
    await waitFor(() => fs.readFileSync(inputLog, 'utf8') === `${escape}\x1b[A`, `Escape as ${JSON.stringify(escape)}`);
    await bridge.sendRawKeys(id, 'quit');
    await child.exited;
  }
});

test('half a surrogate pair does not end the terminal', async () => {
  const bridge = new TerminalBridge();
  const { id, child, readInput } = await startBridged(bridge);
  assert.equal((await bridge.injectPrompt(id, 'a\ud83db')).ok, true);
  assert.equal((await bridge.sendRawKeys(id, '\ud83d')).ok, true);
  await waitFor(() => readInput() === '\x1b[200~a?b\x1b[201~\r?', 'the readable part');
  await bridge.sendRawKeys(id, 'quit');
  assert.equal(await child.exited, 7);
});

const BOX = `${'─'.repeat(60)}\r\n>\r\n${'─'.repeat(60)}\r\n`;
const TAKEN = {
  'an approval': 'Run this command?\r\n> 1. Yes, run command\r\n  2. No, cancel\r\n  ↑/↓ Navigate\r\n',
  'a panel': `${BOX}Rewind Conversation\r\n> (current)\r\nKeyboard: ↑/↓ Navigate  enter Select  esc Cancel\r\n`,
  'an editor': `${BOX}\x1b[?1049h\x1b[2J\x1b[H{}\r\n~\r\n~\r\n`,
};
for (const [name, screen] of Object.entries(TAKEN)) test(`the bridge itself refuses a prompt while ${name} is on screen`, async () => {
  const id = crypto.randomUUID();
  const inputLog = path.join(home, `${id}.log`);
  const child = start('python3', [BRIDGE, FAKE_AGY, id, inputLog, screen]);
  const term = await waitFor(async () => {
    const t = await new TerminalBridge().findTerminalForSession(id);
    return t?.approvalOpen && t;
  }, name);
  const reply = await new Promise((resolve, reject) => {
    const client = net.createConnection({ path: term.sockPath }, () => client.write('{"action":"inject_prompt","text":"hi"}\n'));
    client.once('data', (d) => resolve(JSON.parse(d.toString('utf8'))));
    client.once('error', reject);
  });
  assert.deepEqual([reply.ok, reply.error], [false, 'approval_open']);
  assert.equal(fs.readFileSync(inputLog, 'utf8'), '');
  await new TerminalBridge().sendRawKeys(id, 'quit');
  await child.exited;
});

test('closeTerminal stops the session and sockets of dead processes are cleaned up', async () => {
  const bridge = new TerminalBridge();
  const { id, child, term } = await startBridged(bridge);
  assert.deepEqual(await bridge.closeTerminal(id), { ok: true, pid: term.pid });
  assert.equal(await child.exited, 128 + os.constants.signals.SIGTERM);

  const stale = path.join(SOCK_DIR, `${term.pid}.sock`);
  fs.writeFileSync(stale, '');
  assert.deepEqual(await bridge.listSyncedTerminals(), []);
  assert.equal(fs.existsSync(stale), false);
});

test('a terminal started without the bridge is reported as unbridged', async () => {
  const id = crypto.randomUUID();
  const child = start(FAKE_AGY, [id, path.join(home, `${id}.log`)]);
  const lockFile = path.join(home, '.gemini', 'antigravity-cli', 'presence', `${id}.lock`);
  await waitFor(() => fs.existsSync(lockFile), 'the presence lock');
  const term = await waitFor(() => new TerminalBridge().findTerminalForSession(id), 'the unbridged terminal');
  assert.equal(term.state, 'unbridged');
  assert.equal(term.pid, child.pid);
  assert.equal(term.cwd, home);
  child.stdin.end();
  await child.exited;
});

test('agy still starts when the bridge cannot open its socket', async () => {
  const id = crypto.randomUUID();
  const inputLog = path.join(home, `${id}.log`);
  // Too long for a Unix socket address on any platform
  const longHome = path.join(home, 'x'.repeat(120));
  fs.mkdirSync(longHome);
  const child = spawn('python3', [BRIDGE, FAKE_AGY, id, inputLog], {
    env: { ...process.env, HOME: longHome }, stdio: ['pipe', 'pipe', 'pipe'],
  });
  children.add(child);
  let stdout = '';
  let stderr = '';
  child.stdout.on('data', (d) => { stdout += d; });
  child.stderr.on('data', (d) => { stderr += d; });
  const exited = new Promise((resolve) => child.once('close', resolve));
  child.stdin.write('quit');
  assert.equal(await exited, 7);
  children.delete(child);
  assert.ok(stdout.endsWith('bye'));
  assert.match(stderr, /live terminal sync is unavailable/);
});

test('a conversation is only reported as closed after a complete scan', async () => {
  const results = [];
  const seen = [];
  const bridge = new TerminalBridge({
    scanLocks: async (options) => { seen.push(options); return results.shift(); },
  });
  const lock = { pid: process.pid, cwd: home, cmdline: 'agy' };

  results.push({ locks: new Map(), complete: false });
  assert.deepEqual(await bridge.findTerminalForSession('conv', { fresh: true }), { state: 'unknown' });
  // The scan before this one is recent, yet a fresh lookup must not reuse it
  results.push({ locks: new Map([['conv', lock]]), complete: true });
  assert.equal((await bridge.findTerminalForSession('conv', { fresh: true })).state, 'unbridged');
  results.push({ locks: new Map([['conv', lock]]), complete: false });
  assert.equal((await bridge.findTerminalForSession('conv', { fresh: true })).state, 'unbridged');
  results.push({ locks: new Map(), complete: true });
  assert.equal(await bridge.findTerminalForSession('conv', { fresh: true }), null);
  assert.deepEqual(seen, Array(4).fill({ fresh: true, syncedPids: [] }));
});
