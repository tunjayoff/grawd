import assert from 'node:assert/strict';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { Screen } from '../../windows/screen.js';

const PASTE_START = '\x1b[200~';
const PASTE_END = '\x1b[201~';
// ConPTY asks the terminal what it is and waits 3 s for the answer every real terminal gives
const DEVICE_QUERY = '\x1b[c';
const DEVICE_REPLY = '\x1b[?61;6;7;22;23;24;28;32;42c';

async function waitFor(check, what, timeoutMs = 10_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const result = await check();
    if (result) return result;
    await new Promise((r) => setTimeout(r, 50));
  }
  throw new Error(`Timed out waiting for ${what}`);
}

test('Windows terminal bridge', { skip: process.platform !== 'win32' && 'needs ConPTY', timeout: 60_000 }, async (t) => {
  // Everything below derives its paths from the home folder, so point that at a scratch directory
  const home = fs.mkdtempSync(path.join(os.tmpdir(), 'grawd test ü-'));
  process.env.USERPROFILE = home;
  const presenceDir = path.join(home, '.gemini', 'antigravity-cli', 'presence');
  fs.mkdirSync(presenceDir, { recursive: true });

  const { TerminalBridge } = await import('../src/terminal-bridge.js');
  const { TERMINALS_DIR } = await import('../src/config.js');
  const { default: pty } = await import('../../windows/node_modules/node-pty/lib/index.js');
  const bridge = new TerminalBridge();
  const script = (rel) => path.resolve(import.meta.dirname, rel);
  const running = [];
  // The daemon looks for processes called agy.exe
  const agyExe = path.join(home, 'agy.exe');
  fs.copyFileSync(process.execPath, agyExe);
  // agy keeps the lock file of every conversation it ever opened
  for (let i = 0; i < 1000; i++) fs.writeFileSync(path.join(presenceDir, `old-${i}.lock`), '');

  /** Opens a terminal running fake-agy, through the bridge or directly, as a user would. */
  function openTerminal(conversationId, { bridged = true, flags = [] } = {}) {
    const recordFile = path.join(home, `${conversationId}.jsonl`);
    fs.writeFileSync(recordFile, '');
    const agy = [script('fake-agy.js'), path.join(presenceDir, `${conversationId}.lock`), recordFile, ...flags];
    const args = bridged ? [script('../../windows/grawd-bridge.js'), agyExe, ...agy] : agy;
    const terminal = pty.spawn(bridged ? process.execPath : agyExe, args, { cols: 100, rows: 30, cwd: home, useConptyDll: true });
    const state = { terminal, screen: '', exitCode: null };
    terminal.onData((data) => {
      state.screen += data;
      if (data.includes(DEVICE_QUERY)) terminal.write(DEVICE_REPLY);
    });
    terminal.onExit(({ exitCode }) => { state.exitCode = exitCode; });
    running.push(state);
    const entries = () => fs.readFileSync(recordFile, 'utf8').split('\n').filter(Boolean).map((l) => JSON.parse(l));
    state.input = () => entries().map((e) => e.input ?? '').join('');
    state.sizes = () => entries().filter((e) => e.size).map((e) => e.size.join('x'));
    return state;
  }

  t.after(() => {
    for (const { terminal, exitCode } of running) if (exitCode === null) terminal.kill();
    setTimeout(() => {
      fs.rmSync(home, { recursive: true, force: true, maxRetries: 5 });
      process.exit(); // node-pty keeps its worker threads alive
    }, 500);
  });

  const id = 'aaaaaaaa-0000-4000-8000-000000000001';
  const main = openTerminal(id, { flags: ['--mode', 'plan'] });

  await t.test('the session is discovered with its conversation', async () => {
    const term = await waitFor(() => bridge.findTerminalForSession(id), 'the synced terminal');
    assert.equal(term.state, 'synced');
    assert.equal(term.mode, 'plan');
    assert.equal(term.cwd, home);
    await waitFor(() => main.screen.includes('fake agy ready'), 'output on the user terminal');
  });

  await t.test('prompts arrive as one bracketed paste followed by Enter', async () => {
    const text = 'Merhaba dünya 🚀\nsecond line with "quotes" & 100%';
    assert.equal((await bridge.injectPrompt(id, text)).ok, true);
    const received = await waitFor(() => main.input().includes(`${PASTE_END}\r`) && main.input(), 'the prompt');
    const pasted = received.slice(received.indexOf(PASTE_START) + PASTE_START.length, received.indexOf(PASTE_END));
    assert.equal(pasted.replace(/\r\n?/g, '\n'), text);
  });

  await t.test('a mention at the end is closed before Enter', async () => {
    assert.equal((await bridge.injectPrompt(id, 'see @a.txt')).ok, true);
    await waitFor(() => main.input().includes(`${PASTE_START}see @a.txt ${PASTE_END}\r`), 'the prompt');
  });

  await t.test('attachments are pasted one by one', async () => {
    const image = path.join(home, 'my photo.png');
    assert.equal((await bridge.injectPrompt(id, 'look', [image])).ok, true);
    await waitFor(() => main.input().includes(`${PASTE_START}look${PASTE_END}\r`), 'the text after the image');
    assert.ok(main.input().includes(PASTE_START + image + PASTE_END));
  });

  await t.test('attachments can be left in the input box without sending it', async () => {
    const images = ['one.png', 'two.png'].map((name) => path.join(home, name));
    const { sockPath } = await bridge.findTerminalForSession(id);
    assert.deepEqual(await bridge.stageAttachments(sockPath, images), { ok: true });
    const pasted = images.map((image) => PASTE_START + image + PASTE_END).join('');
    await waitFor(() => main.input().includes(pasted), 'both images');
    assert.equal(main.input().endsWith('\r'), false);
  });

  await t.test('control keys used by the phone reach agy', async () => {
    for (const keys of ['\x1b[A', '\x1b[B', '\x15\x7f', '\x1bm', ' ', '\r']) {
      const before = main.input().length;
      assert.equal((await bridge.sendRawKeys(id, keys)).ok, true);
      await waitFor(() => main.input().slice(before).includes(keys), JSON.stringify(keys));
    }
    const before = main.input().length;
    assert.equal((await bridge.cancelTurn(id)).ok, true);
    await waitFor(() => main.input().slice(before) === '\x1b', 'Escape');
  });

  await t.test('the local keyboard, focus and window size pass through', async () => {
    main.terminal.write('typed ş');
    await waitFor(() => main.input().includes('typed ş'), 'typed text');
    main.terminal.write('\x1b[O');
    await waitFor(async () => (await bridge.findTerminalForSession(id)).focused === false, 'focus loss');
    main.terminal.write('\x1b[I');
    await waitFor(async () => (await bridge.findTerminalForSession(id)).focused === true, 'focus');
    main.terminal.resize(90, 25);
    await waitFor(() => main.sizes().at(-1) === '90x25', 'the new size');
  });

  await t.test('queued messages are read from the screen', async () => {
    await bridge.sendRawKeys(id, 'queue');
    await waitFor(async () => (await bridge.findTerminalForSession(id)).queuedMessages[0] === 'queued message', 'the queue');
  });

  await t.test('a bare line feed keeps the column on the user terminal', async () => {
    const seen = main.screen.length;
    await bridge.sendRawKeys(id, 'stairs');
    const shown = () => {
      const screen = new Screen(25, 90);
      screen.feed(main.screen.slice(seen));
      return screen.lines().filter(Boolean).map((line) => line.trimEnd());
    };
    await waitFor(() => shown().some((line) => line.includes('two')) && shown().some((line) => line.startsWith('up')), 'the lines');
    assert.ok(shown().some((line) => line.endsWith('   two') || line === 'up two'), shown().join('\n'));
  });

  await t.test('requests without the token are ignored', async () => {
    const [file] = fs.readdirSync(TERMINALS_DIR);
    const { pipe } = JSON.parse(fs.readFileSync(path.join(TERMINALS_DIR, file), 'utf8'));
    const reply = await new Promise((resolve) => {
      let data = '';
      const client = net.createConnection({ path: pipe }, () => client.write('{"action":"send_keys","keys":"evil"}\n'));
      client.on('data', (chunk) => { data += chunk; });
      client.on('error', () => {});
      client.on('close', () => resolve(data));
    });
    assert.equal(reply, '');
    assert.ok(!main.input().includes('evil'));
  });

  await t.test('sessions opened without the bridge are reported as unbridged and can be closed', async () => {
    const other = 'aaaaaaaa-0000-4000-8000-000000000002';
    const plain = openTerminal(other, { bridged: false, flags: ['--dangerously-skip-permissions'] });
    const term = await waitFor(async () => (await bridge.getTerminalStateMap({ fresh: true })).get(other), 'the plain terminal');
    assert.equal(term.state, 'unbridged');
    assert.equal(term.mode, 'bypass');
    assert.equal((await bridge.injectPrompt(other, 'hi')).ok, false);
    assert.equal((await bridge.closeTerminal(other)).ok, true);
    await waitFor(() => plain.exitCode !== null, 'the plain terminal to exit');
  });

  await t.test('the exit code is passed on and the registration removed', async () => {
    main.terminal.write('\x04');
    await waitFor(() => main.exitCode !== null, 'the bridge to exit');
    assert.equal(main.exitCode, 7);
    assert.deepEqual(fs.readdirSync(TERMINALS_DIR), []);
    await waitFor(async () => await bridge.findTerminalForSession(id) === null, 'the session to disappear');
  });

  await t.test('a synced terminal can be closed from the phone', async () => {
    const other = 'aaaaaaaa-0000-4000-8000-000000000003';
    const synced = openTerminal(other);
    await waitFor(async () => (await bridge.findTerminalForSession(other))?.state === 'synced', 'the terminal');
    assert.equal((await bridge.closeTerminal(other)).ok, true);
    await waitFor(() => synced.exitCode !== null, 'the bridge to exit');
    assert.deepEqual(fs.readdirSync(TERMINALS_DIR), []);
  });
});
