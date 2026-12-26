import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { after, before, describe, test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { waitFor } from './helpers/harness.js';

const bridgeScript = fileURLToPath(new URL('../../scripts/grawd-bridge.py', import.meta.url));
const childScript = fileURLToPath(new URL('./fixtures/echo-child.py', import.meta.url));

describe('grawd-bridge.py', () => {
  const recordPath = path.join(home, 'typed.bin');
  const sockDir = path.join(home, '.config/grawd/terminals');
  let bridge;
  let sockPath;

  before(async () => {
    const python = ['/usr/bin/python3', '/opt/homebrew/bin/python3', '/usr/local/bin/python3'].find((p) => fs.existsSync(p));
    bridge = spawn(python, ['-B', bridgeScript, python, childScript, recordPath], { stdio: ['ignore', 'pipe', 'inherit'] });
    bridge.stdout.resume();
    sockPath = await waitFor(() => {
      const name = fs.existsSync(sockDir) && fs.readdirSync(sockDir).find((f) => f.endsWith('.sock'));
      return name && path.join(sockDir, name);
    }, 'bridge socket');
    await waitFor(() => fs.existsSync(recordPath), 'child to start');
  });
  after(() => bridge.kill('SIGKILL'));

  const exchange = (payload, { end = false } = {}) => new Promise((resolve, reject) => {
    let reply = '';
    const conn = net.connect(sockPath, () => (end ? conn.end(payload) : conn.write(payload)));
    conn.setEncoding('utf8');
    conn.on('data', (d) => { reply += d; });
    conn.on('end', () => resolve(JSON.parse(reply)));
    conn.on('error', reject);
  });
  const send = (request) => exchange(JSON.stringify(request) + '\n');
  const typed = () => fs.readFileSync(recordPath, 'utf8');
  const typedSince = () => typed().replaceAll('\0', ''); // The child goes on where it was in a file that is truncated

  test('delivers prompts beyond 64 KB completely and in order (O1)', async () => {
    const big = `${'ğ'.repeat(150_000)}END`;
    const [first, second] = [send({ action: 'inject_prompt', text: big }), send({ action: 'send_keys', keys: 'after' })];
    assert.equal((await first).ok, true);
    assert.equal((await second).ok, true);
    await waitFor(() => typed().endsWith('after'), 'all input to arrive', 15_000);
    assert.equal(typed(), `\x1b[200~${big}\x1b[201~\rafter`);
  });

  test('text cannot break out of the paste', async () => {
    fs.truncateSync(recordPath);
    await send({ action: 'inject_prompt', text: 'a\x1b[20\x1b[201~1~\rb' });
    await waitFor(() => typed().endsWith('\x1b[201~\r'), 'paste to arrive');
    assert.equal(typed().split('\x1b').length - 1, 2, 'only the bridge\'s own escape sequences');
  });

  test('attaches files without sending the message', async () => {
    fs.truncateSync(recordPath);
    const reply = await send({ action: 'stage_attachments', attachments: ['/w/a b.png', ' ', '/w/\x1b[201~\r.png'] });
    assert.deepEqual([reply.ok, reply.staged], [true, true]);
    await send({ action: 'send_keys', keys: 'after' });
    await waitFor(() => typed().endsWith('after'), 'everything to arrive');
    assert.equal(typedSince(), '\x1b[200~/w/a b.png\x1b[201~\x1b[200~/w/[201~\r.png\x1b[201~after', 'each in a paste of its own');
    const nothing = await send({ action: 'stage_attachments', attachments: [] });
    assert.deepEqual([nothing.ok, nothing.staged], [false, undefined]);
  });

  test('attaches nothing while a dialog is open', async () => {
    await send({ action: 'send_keys', keys: '\x1b[2J\x1b[H> 1. Yes\r\n  2. No\r\n  ↑/↓ Navigate · tab Amend' });
    await waitFor(async () => (await send({ action: 'info' })).approvalOpen, 'the dialog');
    fs.truncateSync(recordPath);
    const reply = await send({ action: 'stage_attachments', attachments: ['/w/a.png'] });
    assert.deepEqual([reply.ok, reply.error, reply.staged], [false, 'approval_open', undefined]);
    await send({ action: 'send_keys', keys: '\x1b[2J\x1b[H' });
    await waitFor(() => typedSince().endsWith('\x1b[H'), 'the next keys');
    assert.equal(typedSince(), '\x1b[2J\x1b[H');
  });

  test('types a key only while the cursor is where it was seen, if that is asked for', async () => {
    fs.truncateSync(recordPath);
    const { screen, cols } = await send({ action: 'info' });
    assert.equal(cols, 120);
    const keys = (extra) => send({ action: 'send_keys', keys: 'x', ...extra });
    assert.equal((await keys({ expect: ['> a'], exact: true })).error, 'screen_changed');
    assert.equal((await keys({ expect: screen, exact: true })).ok, true);
    await waitFor(() => typed().endsWith('x'), 'the one key that was expected');
  });

  test('shows a character as often as a program repeats it', async () => {
    fs.truncateSync(recordPath);
    await send({ action: 'send_keys', keys: '\x1b[2J\x1b[H=\x1b[11b a\x1b[11b\x1b[999999999C.\x1b[999999999b' });
    const { screen } = await waitFor(async () => {
      const info = await send({ action: 'info' });
      return info.screen[0]?.startsWith('=') && info;
    }, 'the echo');
    assert.match(screen[0], /^={12} a{12} +\.$/);
  });

  test('types no key once somebody at the PC has pressed one since the screen was read, if that is asked for', async () => {
    fs.truncateSync(recordPath);
    const { lastReadAt } = await send({ action: 'info' });
    assert.ok(lastReadAt > 0);
    assert.equal((await send({ action: 'send_keys', keys: 'n', lastReadAt: lastReadAt - 1 })).error, 'screen_changed');
    assert.equal((await send({ action: 'send_keys', keys: 'y', lastReadAt })).ok, true);
    await waitFor(() => typed().endsWith('y'), 'the one key that nobody was in the way of');
    assert.equal(typed().includes('n'), false);
  });

  test('reports malformed and incomplete requests instead of acting on them', async () => {
    assert.equal((await exchange('{"action": "inject_prompt", "text": "cut', { end: true })).ok, false);
    assert.equal((await exchange('[]\n')).ok, false);
    assert.equal((await exchange('{"action":"info"')).ok, false, 'never finished');
    const info = await send({ action: 'info' });
    assert.deepEqual([info.ok, info.protocol], [true, 4]);
  });
});
