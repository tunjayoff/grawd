import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import {
  createLockScanner,
  decodeLsofName,
  isInteractiveAgy,
  parseLsofNames,
  parsePsCommands,
  scanWithLsof,
  scanWithProcfs,
} from '../src/process-info.js';
import { isPidAlive } from '../src/platform.js';

test('isPidAlive distinguishes live, foreign, dead, and invalid PIDs', async () => {
  assert.equal(isPidAlive(process.pid), true);
  assert.equal(isPidAlive(1), true); // owned by root: EPERM still means alive
  const child = spawn(process.execPath, ['-e', '']);
  await new Promise((resolve) => child.once('exit', resolve));
  assert.equal(isPidAlive(child.pid), false);
  // 0 and negative values address process groups, never a terminal
  for (const pid of [0, -1, null, undefined, Number.NaN]) assert.equal(isPidAlive(pid), false);
});

test('lsof names are grouped by process and unescaped', () => {
  assert.deepEqual(parseLsofNames('p12\nfcwd\nn/Users/a/x\np34\nf5\nn/Users/a/y\nf6\nn/Users/a/z\n'), [
    { pid: 12, name: '/Users/a/x' },
    { pid: 34, name: '/Users/a/y' },
    { pid: 34, name: '/Users/a/z' },
  ]);
  assert.equal(decodeLsofName('/Users/a/Masa\\xc3\\xbcst\\xc3\\xbc'), '/Users/a/Masaüstü');
  assert.equal(decodeLsofName('/Users/a/Masaüstü/\\\\x\\t'), '/Users/a/Masaüstü/\\x\t');
});

test('ps output maps PIDs to full command lines', () => {
  const out = parsePsCommands('  501 /Users/a/.local/bin/agy --mode plan\n12345 agy acp\n');
  assert.equal(out.get(501), '/Users/a/.local/bin/agy --mode plan');
  assert.equal(out.get(12345), 'agy acp');
});

const hasTools = fs.existsSync('/usr/sbin/lsof') && fs.existsSync('/bin/ps');

test('scanWithLsof finds interactive lock holders only', { skip: !hasTools && 'lsof/ps not installed' }, async () => {
  const root = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'grawd-lsof-')));
  const presence = path.join(root, 'antigravity-cli', 'presence');
  const cwd = path.join(root, 'Masaüstü');
  fs.mkdirSync(presence, { recursive: true });
  fs.mkdirSync(cwd);
  fs.writeFileSync(path.join(presence, 'stale.lock'), '');
  // Node stands in for agy: it understands `-p <code>` too, and `agy acp` runs the file of that name in cwd
  const hold = 'require("fs").openSync(process.env.LOCK, "w"); console.log("ready"); setInterval(() => {}, 1e3)';
  fs.writeFileSync(path.join(cwd, 'acp'), hold);
  // The /proc scan is system-wide: fixed ids would collide with another run of this suite
  const interactive = `interactive-${process.pid}`;
  const prompted = `prompted-${process.pid}`;
  const children = [];
  try {
    for (const [id, ...args] of [
      [interactive, '-e', hold, '--', '--mode', 'plan'],
      [prompted, '-e', hold, '--', '-i', 'debug agy acp and mkdir -p'],
      ['print', '-p', hold],
      ['worker', 'acp'],
    ]) {
      const child = spawn(process.execPath, args, {
        cwd, argv0: 'agy', env: { ...process.env, LOCK: path.join(presence, `${id}.lock`) },
      });
      children.push(child);
      await new Promise((resolve) => child.stdout.once('data', resolve));
    }
    const locks = await scanWithLsof(presence, { timeoutMs: 30_000 }); // a busy machine may exceed the default
    assert.deepEqual([...locks.keys()].sort(), [interactive, prompted]);
    if (process.platform === 'linux') {
      const own = [...scanWithProcfs()].filter(([, l]) => children.some((c) => c.pid === l.pid));
      assert.deepEqual(own.map(([id]) => id).sort(), [interactive, prompted]);
    }
    const lock = locks.get(interactive);
    assert.equal(lock.pid, children[0].pid);
    assert.equal(lock.cwd, cwd);
    assert.match(lock.cmdline, /--mode plan$/);
    assert.equal((await scanWithLsof(path.join(root, 'missing'))).size, 0);
  } finally {
    for (const child of children) child.kill('SIGKILL');
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test('only agy sessions with a terminal UI count as interactive', () => {
  for (const cmd of ['agy', 'agy -c', 'agy --prompt-interactive hi', 'agy -i hi', 'agy --print-timeout 5s', 'agy --mode plan']) {
    assert.equal(isInteractiveAgy(cmd), true, cmd);
    assert.equal(isInteractiveAgy(cmd.split(' ')), true, cmd);
  }
  for (const cmd of ['agy acp', '/bin/agy acp --x', 'agy -p hi', 'agy --print hi', 'agy --prompt=hi', 'agy --mode plan -p']) {
    assert.equal(isInteractiveAgy(cmd), false, cmd);
    assert.equal(isInteractiveAgy(cmd.split(' ')), false, cmd);
  }
});

test('text inside arguments never makes an interactive agy look non-interactive', () => {
  for (const argv of [
    ['agy', '-i', 'fix mkdir -p'],
    ['agy', '-i', 'debug agy acp'],
    ['/usr/bin/agy', '--mode', 'plan', '--prompt-interactive', 'run agy acp --print'],
    ['agy', '--prompt-interactive=why does agy -p fail'],
    ['agy', '--add-dir', '/home/a/agy acp', '-c'],
    ['agy', 'fix mkdir -p'],
  ]) {
    assert.equal(isInteractiveAgy(argv), true, argv.join(' '));
    assert.equal(isInteractiveAgy(argv.join(' ')), true, argv.join(' '));
  }
  // With argument boundaries a flag value cannot be mistaken for a flag either
  assert.equal(isInteractiveAgy(['agy', '--add-dir', '/a -p b', '-c']), true);
  assert.equal(isInteractiveAgy(['agy', '--add-dir', '/a b', '-p', 'hi']), false);
  assert.equal(isInteractiveAgy(['agy', '--mode', 'plan', 'acp']), false);
  assert.equal(isInteractiveAgy(['node', '/opt/bin/agy', 'acp']), false);
  assert.equal(isInteractiveAgy('/Users/a b/bin/agy acp --dangerously-skip-permissions'), false);
  // A process that exited meanwhile has no command line: keep its lock
  assert.equal(isInteractiveAgy(['']), true);
  assert.equal(isInteractiveAgy(''), true);
});

test('scanWithLsof fails instead of reporting no terminals when lsof gives no answer', {
  skip: !hasTools && 'lsof/ps not installed',
}, async () => {
  const root = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'grawd-lsof-')));
  const presence = path.join(root, 'antigravity-cli', 'presence');
  const brokenLsof = path.join(root, 'lsof');
  fs.mkdirSync(presence, { recursive: true });
  fs.writeFileSync(path.join(presence, 'stale.lock'), '');
  fs.writeFileSync(brokenLsof, '#!/bin/sh\nexit 1\n', { mode: 0o755 });
  try {
    assert.equal((await scanWithLsof(presence)).size, 0);
    await assert.rejects(scanWithLsof(presence, { lsof: brokenLsof }), /no usable result/);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test('a lock scanner shares recent results, rescans on demand, and reports failures', async (t) => {
  t.mock.method(console, 'error', () => {});
  const lock = { pid: process.pid, cwd: '/', cmdline: 'agy' };
  let calls = 0;
  let next = () => { throw new Error('timeout'); };
  const scan = createLockScanner(async () => { calls += 1; return next(); }, 60_000);

  assert.deepEqual(await scan(), { locks: new Map(), complete: false });
  // A failure is cached for polls, but must stay recognizable as one
  assert.equal((await scan()).complete, false);
  assert.equal(calls, 1);

  next = () => new Map([['open', lock], ['dead', { ...lock, pid: -1 }]]);
  assert.deepEqual(await scan({ fresh: true }), { locks: new Map([['open', lock]]), complete: true });
  assert.equal((await scan()).complete, true);
  assert.equal(calls, 2);

  next = () => { throw new Error('timeout'); };
  assert.deepEqual(await scan({ fresh: true }), { locks: new Map([['open', lock]]), complete: false });
});
