import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { after, before, describe, test } from 'node:test';
import { createLockScanner, parseFlockHolders, scanLinux } from '../src/process-info.js';

test('only processes that hold a flock are listed', () => {
  assert.deepEqual(parseFlockHolders([
    '1: POSIX  ADVISORY  WRITE 11 00:3c:421136 1073741824 1073742335',
    '2: FLOCK  ADVISORY  WRITE 22 00:25:100574416 0 EOF',
    '2: -> FLOCK  ADVISORY  WRITE 33 00:25:100574416 0 EOF',
    '3: FLOCK  ADVISORY  READ 44 08:02:99172 0 EOF',
    '4: OFDLCK ADVISORY  WRITE -1 00:25:7 0 EOF',
    '5: FLOCK  ADVISORY  WRITE 22 00:25:8 0 EOF',
    '',
  ].join('\n')), new Set([22, 44]));
});

test('a list that hides an owner, or is empty, is not relied on', () => {
  assert.equal(parseFlockHolders(''), null);
  assert.equal(parseFlockHolders('1: POSIX  ADVISORY  WRITE 11 00:3c:1 0 EOF\n'), null);
  assert.equal(parseFlockHolders('1: FLOCK  ADVISORY  WRITE 22 00:25:1 0 EOF\n2: FLOCK  ADVISORY  WRITE 0 00:25:2 0 EOF\n'), null);
});

describe('scanLinux', { skip: process.platform !== 'linux' && 'needs /proc' }, () => {
  const locked = `locked-${process.pid}`;
  const unlocked = `unlocked-${process.pid}`;
  const children = [];
  let root;

  before(async () => {
    root = fs.mkdtempSync(path.join(os.tmpdir(), 'grawd-locks-'));
    const presence = path.join(root, 'antigravity-cli', 'presence');
    fs.mkdirSync(presence, { recursive: true });
    const hold = 'import fcntl,sys\nf=open(sys.argv[2],"w")\nif sys.argv[1]=="1": fcntl.flock(f,fcntl.LOCK_EX)\nprint("ready",flush=True)\nsys.stdin.read()';
    for (const [id, lock] of [[locked, '1'], [unlocked, '0']]) {
      const child = spawn('python3', ['-c', hold, lock, path.join(presence, `${id}.lock`)], { argv0: 'agy', cwd: root });
      children.push(child);
      await new Promise((resolve) => { child.stdout.once('data', resolve); });
    }
  });
  after(() => {
    for (const child of children) child.kill('SIGKILL');
    fs.rmSync(root, { recursive: true, force: true });
  });
  const found = (options) => [...scanLinux(options).keys()].filter((id) => [locked, unlocked].includes(id)).sort();

  test('a poll finds the holder without looking at other processes', () => {
    const { readdirSync } = fs;
    const visited = [];
    fs.readdirSync = (dir, ...rest) => {
      visited.push(String(dir));
      return readdirSync(dir, ...rest);
    };
    try {
      assert.deepEqual(found(), [locked]);
    } finally {
      fs.readdirSync = readdirSync;
    }
    assert.ok(visited.includes(`/proc/${children[0].pid}/fd`));
    assert.ok(!visited.includes('/proc'), 'no walk over all processes');
    assert.ok(!visited.includes(`/proc/${children[1].pid}/fd`));
    assert.equal(scanLinux().get(locked).cwd, fs.realpathSync(root));
  });

  test('an unusable lock list and a fresh scan check every process', () => {
    const empty = path.join(root, 'empty');
    fs.writeFileSync(empty, '');
    for (const options of [{ locksPath: empty }, { locksPath: path.join(root, 'missing') }, { fresh: true }]) {
      assert.deepEqual(found(options), [locked, unlocked], JSON.stringify(options));
    }
  });

  test('the scanner passes the request for a fresh scan on', async () => {
    const seen = [];
    const scan = createLockScanner((_, { fresh }) => { seen.push(fresh); return new Map(); });
    await scan();
    await scan({ fresh: true });
    assert.deepEqual(seen, [false, true]);
  });
});
