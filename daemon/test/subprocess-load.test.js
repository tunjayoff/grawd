import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { after, before, beforeEach, describe, test } from 'node:test';
import { addConversation, createDatabase, resetAgy, startDaemon, waitFor } from './helpers/harness.js';

const { TERMINALS_DIR } = await import('../src/config.js');
const { getGitSummary } = await import('../src/system.js');
const { listConversations } = await import('../src/store.js');
const { TerminalBridge } = await import('../src/terminal-bridge.js');
const { AcpManager } = await import('../src/acp-manager.js');
const { AcpWorker } = await import('../src/acp-worker.js');

/** Puts a wrapper in front of a command that logs each call before running the real one. */
function countCalls(name) {
  const real = execFileSync('sh', ['-c', `command -v ${name}`], { encoding: 'utf8' }).trim();
  const dir = fs.mkdtempSync(path.join(home, 'shim-'));
  const log = path.join(dir, 'log');
  fs.writeFileSync(log, '');
  fs.writeFileSync(path.join(dir, name), `#!/bin/sh\necho "$*" >> '${log}'\nexec '${real}' "$@"\n`, { mode: 0o755 });
  const { PATH } = process.env;
  process.env.PATH = `${dir}${path.delimiter}${PATH}`;
  return { calls: () => fs.readFileSync(log, 'utf8').split('\n').filter(Boolean), restore: () => { process.env.PATH = PATH; } };
}

describe('git summary', () => {
  const git = (cwd, ...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.invalid', ...args], { cwd, stdio: 'pipe' });
  const createRepo = (name) => {
    const repo = path.join(home, name);
    fs.mkdirSync(repo);
    git(repo, 'init', '-b', 'main');
    fs.writeFileSync(path.join(repo, 'a b.txt'), '1\n');
    git(repo, 'add', '.');
    git(repo, 'commit', '-m', 'init');
    return repo;
  };

  test('one git status answers simultaneous callers and later ones from memory', async () => {
    const repo = createRepo('repo');
    fs.writeFileSync(path.join(repo, 'a b.txt'), '2\n');
    fs.writeFileSync(path.join(repo, 'yeni.txt'), '');
    const shim = countCalls('git');
    try {
      const results = await Promise.all(Array.from({ length: 8 }, () => getGitSummary(repo)));
      await getGitSummary(repo);
      // The other call reads which filters and hooks have to be switched off
      assert.equal(shim.calls().length, 2);
      for (const result of results) {
        assert.deepEqual(result, {
          isRepo: true, branch: 'main', dirty: true, changedCount: 2,
          files: [{ status: 'M', path: 'a b.txt' }, { status: '??', path: 'yeni.txt' }],
        });
      }
    } finally {
      shim.restore();
    }
  });

  test('an outdated summary is returned at once and renewed, unless a fresh or very old one is involved', async (t) => {
    const repo = createRepo('stale');
    const realNow = Date.now.bind(Date);
    let skew = 0;
    t.mock.method(Date, 'now', () => realNow() + skew);
    assert.equal((await getGitSummary(repo)).changedCount, 0);
    fs.writeFileSync(path.join(repo, 'b.txt'), '');
    skew += 10_000;
    assert.equal((await getGitSummary(repo)).changedCount, 0, 'stale but immediate');
    await waitFor(async () => (await getGitSummary(repo)).changedCount === 1, 'the renewed summary');
    fs.writeFileSync(path.join(repo, 'c.txt'), '');
    skew += 10_000;
    assert.equal((await getGitSummary(repo, { fresh: true })).changedCount, 2);
    fs.writeFileSync(path.join(repo, 'd.txt'), '');
    skew += 120_000;
    assert.equal((await getGitSummary(repo)).changedCount, 3, 'too old to show');
  });

  test('a detached HEAD, a rename and a conflict are recognized', async () => {
    const repo = createRepo('states');
    git(repo, 'mv', 'a b.txt', 'c d.txt');
    assert.deepEqual((await getGitSummary(repo)).files, [{ status: 'R', path: 'c d.txt' }]);
    git(repo, 'commit', '-m', 'renamed');
    git(repo, 'checkout', '-b', 'other', 'HEAD~1');
    fs.writeFileSync(path.join(repo, 'x.txt'), 'other\n');
    git(repo, 'add', '.');
    git(repo, 'commit', '-m', 'x');
    git(repo, 'checkout', '--detach', 'main');
    fs.writeFileSync(path.join(repo, 'x.txt'), 'main\n');
    git(repo, 'add', '.');
    git(repo, 'commit', '-m', 'y');
    assert.throws(() => git(repo, 'merge', 'other'));
    const summary = await getGitSummary(fs.realpathSync(repo) + path.sep); // another cache key
    assert.equal(summary.branch, 'HEAD');
    assert.ok(summary.files.some((f) => f.status === 'AA' && f.path === 'x.txt'), JSON.stringify(summary.files));
  });

  test('a folder without a repository is reported as such', async () => {
    const dir = fs.mkdtempSync('/tmp/grawd-norepo-');
    try {
      assert.deepEqual(await getGitSummary(dir), { isRepo: false });
    } finally {
      fs.rmdirSync(dir);
    }
  });
});

test('unresponsive terminals are waited for together', async () => {
  fs.mkdirSync(TERMINALS_DIR, { recursive: true });
  const sockets = new Set();
  // Socket names must be live process ids
  const servers = await Promise.all([process.pid, process.ppid, 1].map((pid) => new Promise((resolve) => {
    const server = net.createServer((conn) => { sockets.add(conn); });
    server.listen(path.join(TERMINALS_DIR, `${pid}.sock`), () => resolve(server));
  })));
  try {
    const startedAt = performance.now();
    assert.deepEqual(await new TerminalBridge().listSyncedTerminals(), []);
    const elapsed = performance.now() - startedAt;
    assert.equal(sockets.size, 3);
    assert.ok(elapsed < 2900, `one timeout, not three: ${elapsed} ms`);
  } finally {
    for (const conn of sockets) conn.destroy();
    for (const server of servers) server.close();
  }
});

describe('daemon', () => {
  let daemon;
  before(async () => {
    createDatabase();
    resetAgy();
  });
  after(() => daemon?.close());

  test('refreshing the status renews the usage but not the model list', async () => {
    const shim = countCalls('agy');
    try {
      daemon = await startDaemon();
      await waitFor(async () => {
        const { models, usage } = (await daemon.get('/api/status')).body;
        return models.length === 2 && usage.items.length > 0;
      }, 'the queries made at startup');
      const count = (command) => shim.calls().filter((c) => c === command).length;
      const before = { models: count('models'), usage: count('usage') };
      const { body } = await daemon.get('/api/status?refresh=1');
      assert.equal(body.usage.items[0].remainingPercent, 80);
      assert.equal(count('usage'), before.usage + 1);
      assert.equal(count('models'), before.models);
    } finally {
      shim.restore();
    }
  });

  test('a search starts at two characters', () => {
    addConversation({ title: 'Zebra' });
    addConversation({ title: 'Ayı' });
    const titles = (query) => listConversations({ query }).map((s) => s.title).sort();
    assert.deepEqual(titles('z'), ['Ayı', 'Zebra'], 'one character does not filter yet');
    assert.deepEqual(titles('ze'), ['Zebra']);
    assert.deepEqual(titles('zx'), []);
  });

  test('pages far into the list are complete', () => {
    const cwd = path.join(home, 'many');
    const ids = Array.from({ length: 600 }, () => addConversation({ cwd })).reverse();
    const page = (offset) => listConversations({ workspace: cwd, limit: 200, offset }).map((s) => s.id);
    assert.deepEqual([...page(0), ...page(200), ...page(400), ...page(600)], ids);
  });
});

describe('agent streams', () => {
  let events;
  let acp;
  beforeEach(() => {
    resetAgy();
    events = [];
    acp = new AcpManager((e) => events.push(e));
  });
  const done = (type) => waitFor(() => events.find((e) => e.type === type), type);

  test('tokens are sent in batches, complete and before the end of the turn', async () => {
    try {
      await acp.sendPrompt('conv', { cwd: home, text: 'TOKENS' });
      const { finalText } = await done('turn_completed');
      const deltas = events.filter((e) => e.type === 'stream_text');
      assert.equal(deltas.map((e) => e.delta).join(''), finalText);
      assert.match(finalText, /^0 1 2 .*199 echo:TOKENS$/);
      assert.ok(deltas.length < 50, `${deltas.length} events for 201 tokens`);
      assert.equal(events.at(-1).type, 'turn_completed');
    } finally {
      acp.closeAll();
    }
  });

  test('a snapshot never misses or repeats streamed text', async () => {
    try {
      await acp.sendPrompt('conv', { cwd: home, text: 'TOKENS SLOW' });
      await waitFor(() => {
        const text = acp.getSessionState('conv').streaming?.text;
        const sent = events.filter((e) => e.type === 'stream_text').map((e) => e.delta).join('');
        assert.equal(sent, text, 'whatever the snapshot shows has been sent already');
        return text.endsWith('199 ');
      }, 'all tokens');
    } finally {
      acp.closeAll();
    }
  });

  test('an agent that stops reading fails its requests instead of blocking them forever', async () => {
    const deaf = path.join(home, 'deaf-agy');
    fs.writeFileSync(deaf, '#!/bin/sh\nexec 0<&-\nexec sleep 60\n', { mode: 0o755 });
    process.env.GRAWD_AGY_BIN = deaf;
    let exits = 0;
    try {
      const worker = new AcpWorker({ cwd: home, onExit: () => { exits++; } });
      let failure = null;
      worker.request('session/prompt', {}, 0).catch((err) => { failure = err; });
      await waitFor(() => {
        worker.notify('session/cancel'); // The broken pipe only shows when something is written
        return failure;
      }, 'the failed request');
      assert.match(failure.message, /stopped unexpectedly/);
      assert.equal(exits, 1);
    } finally {
      delete process.env.GRAWD_AGY_BIN;
    }
  });
});
