import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { before, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { addConversation, appendSteps, createDatabase, setRunning, transcriptPath, waitFor } from './helpers/harness.js';

const store = await import('../src/store.js');
const { JsonlFollower, isLineStart, readLinesBefore } = await import('../src/jsonl-reader.js');
const { getGitDiff, getGitSummary, parseGitStatus } = await import('../src/system.js');

before(createDatabase);

const userStep = (i, text = `message ${i}`) => ({
  step_index: i, type: 'USER_INPUT', source: 'USER_EXPLICIT', content: `<USER_REQUEST>${text}</USER_REQUEST>`,
});
const replyStep = (i, extra = {}) => ({ step_index: i, type: 'PLANNER_RESPONSE', content: `reply ${i}`, ...extra });

describe('session list', () => {
  test('filters by workspace before applying the page size', () => {
    const wanted = path.join(home, 'wanted çalışma');
    const ids = Array.from({ length: 3 }, () => addConversation({ cwd: wanted }));
    for (let i = 0; i < 70; i++) addConversation({ cwd: path.join(home, 'noise') });
    const page = (limit, offset) => store.listConversations({ workspace: wanted, limit, offset }).map((s) => s.id);
    assert.deepEqual(page(60, 0), ids.toReversed());
    assert.deepEqual([...page(2, 0), ...page(2, 2)], ids.toReversed(), 'pages are complete and do not overlap');
  });
});

describe('transcript', () => {
  test('message ids stay the same while the visible window moves and after a rewind', () => {
    const id = crypto.randomUUID();
    const steps = Array.from({ length: 300 }, (_, i) => (i % 2 ? replyStep(i) : userStep(i)));
    appendSteps(id, steps);
    const idsByText = () => new Map(store.readTranscriptMessages(id).map((m) => [m.text, m.id]));
    const earlier = idsByText();
    appendSteps(id, [userStep(300), replyStep(299, { content: 'after rewind' }), userStep(301)]);
    const later = idsByText();
    let compared = 0;
    for (const [text, messageId] of later) {
      if (!earlier.has(text)) continue;
      assert.equal(messageId, earlier.get(text));
      compared++;
    }
    assert.ok(compared > 200);
    assert.equal(new Set(later.values()).size, later.size, 'ids are unique although step 299 occurs twice');
  });

  test('a line that is still being written is picked up once complete', () => {
    const file = path.join(home, 'partial.jsonl');
    const line = JSON.stringify({ text: 'şğü €' }) + '\n';
    const bytes = Buffer.from(line);
    fs.writeFileSync(file, bytes.subarray(0, 12)); // Cuts a multi-byte character in half
    const follower = new JsonlFollower(file);
    const seen = [];
    const read = () => follower.readNewLines({ onLine: (l) => seen.push(l), onRestart: () => seen.push('restart') });
    read();
    assert.deepEqual(seen.splice(0), ['restart'], 'the first read starts from scratch');
    fs.appendFileSync(file, bytes.subarray(12));
    read();
    read();
    assert.deepEqual(seen.map((l) => JSON.parse(l).text), ['şğü €']);
    fs.writeFileSync(file, '{}\n');
    read();
    assert.deepEqual(seen.slice(1), ['restart', '{}']);
  });

  test('the tail starts at a line boundary with true offsets', () => {
    const file = path.join(home, 'tail.jsonl');
    fs.writeFileSync(file, 'aaaa\nbbbb\ncccc\n');
    const offsets = (end, limits) => readLinesBefore(file, end, limits).map((l) => l.offset);
    const { size } = fs.statSync(file);
    assert.deepEqual(readLinesBefore(file, size, { maxBytes: 7 }), [{ offset: 10, text: 'cccc' }]);
    assert.deepEqual(offsets(size, { maxBytes: 99 }), [0, 5, 10]);
    assert.deepEqual(offsets(size, { maxBytes: 99, maxLines: 2 }), [5, 10]);
    assert.deepEqual(offsets(10, { maxBytes: 5 }), [5], 'a line that starts exactly at the window');
    assert.deepEqual(offsets(10, { maxBytes: 1 }), [5], 'a line larger than the window');
    assert.deepEqual(offsets(0, { maxBytes: 5 }), []);
    assert.deepEqual([0, 5, 6, 10, size].map((at) => isLineStart(file, at)), [true, true, false, true, false]);
  });

  test('background tasks are tracked incrementally', () => {
    const id = crypto.randomUUID();
    const task = `${id}/task-1`;
    appendSteps(id, [
      { step_index: 1, type: 'PLANNER_RESPONSE', tool_calls: [{ name: 'run_command', args: { CommandLine: '"npm test"' } }] },
      { step_index: 2, type: 'GENERIC', source: 'MODEL', content: `Tool is running as a background task with task id: ${task}` },
    ]);
    assert.deepEqual(store.listBackgroundTasks(id).map((t) => [t.command, t.status]), [['npm test', 'running']]);
    appendSteps(id, [
      { step_index: 3, type: 'SYSTEM_MESSAGE', content: `Task id "${task}" finished with result: Command exited with code 2` },
    ]);
    assert.deepEqual(store.listBackgroundTasks(id).map((t) => [t.status, t.exitCode]), [['failed', 2]]);
  });

  test('refreshing a large transcript does not read it again', () => {
    const id = crypto.randomUUID();
    const filler = 'x'.repeat(100_000);
    appendSteps(id, Array.from({ length: 480 }, (_, i) => replyStep(i, { content: filler }))); // 48 MB
    store.listBackgroundTasks(id);
    const readSync = fs.readSync;
    let bytes = 0;
    fs.readSync = (...args) => {
      const n = readSync(...args);
      bytes += n;
      return n;
    };
    try {
      appendSteps(id, [replyStep(480)]);
      store.listBackgroundTasks(id);
    } finally {
      fs.readSync = readSync;
    }
    assert.ok(bytes < 10_000, `read ${bytes} bytes`);
    fs.rmSync(transcriptPath(id));
  });
});

describe('transcript watcher', () => {
  test('announces a turn end once and stops watching what nobody needs', async () => {
    const id = addConversation({ running: true });
    appendSteps(id, [userStep(1), replyStep(2)]);
    const ends = [];
    const watcher = new store.TranscriptWatcher({
      onUpdate: async () => {}, onTurnEnd: (_, info) => ends.push(info.finalText), intervalMs: 20,
    });
    watcher.watch(id);
    await sleep(80);
    watcher.prune(0);
    assert.ok(watcher.isWatching(id), 'a running turn keeps its watch');
    setRunning(id, false);
    await waitFor(() => ends.length > 0, 'turn end');
    await sleep(80);
    assert.deepEqual(ends, ['reply 2']);
    watcher.prune(60_000);
    assert.ok(watcher.isWatching(id));
    watcher.prune(-1);
    assert.equal(watcher.isWatching(id), false);
    watcher.closeAll();
  });

  test('a turn that ended without a reply does not repeat an earlier one', async () => {
    const id = addConversation({ running: true });
    appendSteps(id, [userStep(1), replyStep(2), userStep(3)]);
    const ends = [];
    const watcher = new store.TranscriptWatcher({
      onUpdate: async () => {}, onTurnEnd: (_, info) => ends.push(info.finalText), intervalMs: 20,
    });
    watcher.watch(id);
    await sleep(80);
    setRunning(id, false);
    await waitFor(() => ends.length > 0, 'turn end');
    watcher.closeAll();
    assert.deepEqual(ends, ['']);
  });

  test('a failing consumer does not stop later updates', async () => {
    const id = addConversation();
    let calls = 0;
    const { error } = console;
    console.error = () => {};
    const watcher = new store.TranscriptWatcher({
      onUpdate: async () => {
        calls++;
        throw new Error('boom');
      },
      intervalMs: 20,
    });
    try {
      watcher.watch(id);
      await sleep(50);
      appendSteps(id, [userStep(1)]);
      await waitFor(() => calls === 1, 'first update');
      appendSteps(id, [userStep(2)]);
      await waitFor(() => calls === 2, 'second update');
    } finally {
      watcher.closeAll();
      console.error = error;
    }
  });
});

describe('git', () => {
  const repo = path.join(home, 'repo');
  const git = (...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.invalid', ...args], {
    cwd: repo, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'],
  });
  const write = (name, text) => {
    fs.mkdirSync(path.dirname(path.join(repo, name)), { recursive: true });
    fs.writeFileSync(path.join(repo, name), text);
  };

  before(() => {
    fs.mkdirSync(repo);
    git('init', '-b', 'main');
  });

  test('shows staged work before the first commit', async () => {
    write('ilk.txt', 'first\n');
    git('add', '.');
    assert.match((await getGitDiff(repo)).diff, /\+first/);
    assert.equal((await getGitSummary(repo)).branch, 'main');
    git('commit', '-m', 'init');
  });

  test('lists and diffs names with Turkish letters, spaces and wildcards', async () => {
    const names = ['çalışma günlüğü.txt', 'sub/ığdır.txt', '[a].txt', 'a.txt'];
    names.forEach((n) => write(n, 'old\n'));
    git('add', '.');
    git('commit', '-m', 'names');
    names.forEach((n) => write(n, `new ${n}\n`));
    git('add', names[0]);

    const sub = path.join(repo, 'sub'); // A session may run in a subfolder of the repository
    const summary = await getGitSummary(sub);
    assert.deepEqual(summary.files.map((f) => f.path).sort(), [...names].sort());
    for (const name of names) {
      const { diff } = await getGitDiff(sub, name);
      assert.match(diff, /^diff --git/);
      assert.equal(diff.split('diff --git').length - 1, 1, `only ${name}`);
      assert.ok(diff.includes(`+new ${name}`), name);
    }
  });

  test('includes staged and unstaged changes and truncates instead of going blank', async () => {
    write('a.txt', 'staged\n');
    git('add', 'a.txt');
    write('a.txt', 'staged\nunstaged\n');
    const { diff } = await getGitDiff(repo, 'a.txt');
    assert.match(diff, /\+staged\n\+unstaged/);
    write('ığü.txt', 'x\n');
    git('add', 'ığü.txt');
    assert.match((await getGitDiff(repo)).diff, /^\+\+\+ b\/ığü\.txt$/m);
    write('a.txt', 'line\n'.repeat(600_000));
    const big = (await getGitDiff(repo, 'a.txt')).diff;
    assert.match(big, /^diff --git/);
    assert.match(big, /truncated\)$/);
  });

  describe('never runs a command that the repository configures', () => {
    const ran = path.join(home, 'ran');
    const command = `touch '${ran}'; cat`;
    // Every case starts from a repository in which plain git does run the command
    const cases = {
      'a file system monitor': (own) => own('config', 'core.fsmonitor', `sh -c "${command}" #`),
      'a filter from an included file': (own, dir) => {
        fs.writeFileSync(path.join(dir, '.git', 'more'), `[filter "Own.\\"x"]\n\tclean = ${command.replace(';', '&&')}\n\trequired\n`);
        own('config', 'include.path', 'more');
        fs.writeFileSync(path.join(dir, '.git', 'info', 'attributes'), '* filter=Own."x\n');
      },
      'a filter from the worktree settings': (own, dir) => {
        own('config', 'extensions.worktreeConfig', 'true');
        own('config', '--worktree', 'filter.w.clean', command);
        fs.writeFileSync(path.join(dir, '.git', 'info', 'attributes'), '* filter=w\n');
      },
      'a filter whose name cannot be overridden': (own, dir) => {
        own('config', 'filter.a=b.clean', command);
        fs.writeFileSync(path.join(dir, '.git', 'info', 'attributes'), '* filter=a=b\n');
      },
      'a hook': (own, dir) => {
        // git writes its index, and then calls the hook, once the diff turns out to be nothing but new timestamps
        fs.writeFileSync(path.join(dir, 'file.txt'), 'old\n');
        fs.writeFileSync(path.join(dir, '.git', 'hooks', 'post-index-change'), `#!/bin/sh\ntouch '${ran}'\n`, { mode: 0o755 });
        own('config', 'hook.x.event', 'post-index-change');
        own('config', 'hook.x.command', `touch '${ran}'`);
      },
      'a filter of a submodule': (own, dir) => {
        own('-c', 'protocol.file.allow=always', 'submodule', 'add', repo, 'module');
        own('commit', '-m', 'module');
        own('-C', 'module', 'config', 'filter.m.clean', command);
        fs.writeFileSync(path.join(dir, '.git', 'modules', 'module', 'info', 'attributes'), '* filter=m\n');
        fs.writeFileSync(path.join(dir, 'module', 'ilk.txt'), 'FIRST\n'); // As long as before, so git has to compare the text
        own('config', 'diff.submodule', 'diff');
      },
      'the transport of a partial clone': (own, dir) => {
        const blob = own('rev-parse', 'HEAD:file.txt').trim();
        fs.rmSync(path.join(dir, '.git', 'objects', blob.slice(0, 2), blob.slice(2)), { force: true });
        for (const [key, value] of [['promisor', 'true'], ['url', repo], ['uploadpack', `touch '${ran}' #`]]) {
          own('config', `remote.origin.${key}`, value);
        }
        own('config', 'extensions.partialClone', 'origin');
      },
    };
    for (const [name, configure] of Object.entries(cases)) {
      test(name, async () => {
        const dir = fs.mkdtempSync(path.join(home, 'hostile-'));
        const own = (...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.invalid', ...args], {
          cwd: dir, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'],
        });
        own('init');
        fs.writeFileSync(path.join(dir, 'file.txt'), 'old\n');
        fs.writeFileSync(path.join(dir, 'same.txt'), 'same\n');
        own('add', '.');
        own('commit', '-m', 'init');
        fs.writeFileSync(path.join(dir, 'file.txt'), 'new content\n');
        configure(own, dir);
        const touchFiles = (seconds) => { // git compares whole seconds
          const later = new Date(Date.now() + seconds * 1000);
          for (const file of ['file.txt', 'same.txt']) fs.utimesSync(path.join(dir, file), later, later);
          fs.rmSync(ran, { force: true });
        };

        touchFiles(5);
        for (const args of [['status'], ['diff', 'HEAD']]) spawnSync('git', args, { cwd: dir });
        assert.ok(fs.existsSync(ran), 'plain git runs it');
        touchFiles(10);
        await getGitSummary(dir);
        await getGitDiff(dir);
        assert.equal(fs.existsSync(ran), false);
      });
    }
  });

  test('keeps the filters the user configured, even if the repository redefines them', async () => {
    fs.writeFileSync(path.join(home, '.gitconfig'), '[filter "mine"]\n\tclean = tr a-z A-Z\n\trequired = true\n');
    try {
      git('config', 'filter.mine.clean', 'cat');
      write('.gitattributes', 'filtered.txt filter=mine\n');
      write('filtered.txt', 'upper\n');
      git('add', '.gitattributes', 'filtered.txt');
      write('filtered.txt', 'changed\n');
      assert.match((await getGitDiff(repo, 'filtered.txt')).diff, /\+CHANGED/);
    } finally {
      fs.rmSync(path.join(home, '.gitconfig'));
    }
  });

  test('a rename is one entry under its new name', () => {
    const meta = 'N... 100644 100644 100644 aaaa bbbb';
    assert.deepEqual(parseGitStatus(`2 R. ${meta} R100 yeni ad.txt\0eski.txt\0? x\0`).files, [
      { status: 'R', path: 'yeni ad.txt' },
      { status: '??', path: 'x' },
    ]);
  });
});
