import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { before, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { DatabaseSync } from 'node:sqlite';
import {
  addConversation, appendSteps, createDatabase, letSettle, setRunning, stepsDbPath, transcriptPath, waitFor, writeStepsDb,
} from './helpers/harness.js';

const { AGY_DB_PATH } = await import('../src/config.js');
const store = await import('../src/store.js');
const { JsonlFollower, isLineStart, readLinesBefore } = await import('../src/jsonl-reader.js');
const { getGitDiff, getGitSummary, parseGitStatus } = await import('../src/system.js');
const { searchWorkspaceFiles } = await import('../src/workspace-files.js');

before(createDatabase);

const userStep = (i, text = `message ${i}`) => ({
  step_index: i, type: 'USER_INPUT', source: 'USER_EXPLICIT', content: `<USER_REQUEST>${text}</USER_REQUEST>`,
});
const replyStep = (i, extra = {}) => ({ step_index: i, type: 'PLANNER_RESPONSE', content: `reply ${i}`, ...extra });

describe('session list', () => {
  test('a session without a message has no time instead of the year 1', () => {
    const id = addConversation({ title: 'Opened and closed' });
    const db = new DatabaseSync(AGY_DB_PATH);
    const set = db.prepare('UPDATE conversation_summaries SET last_modified_time = ?, last_user_input_time = ? WHERE conversation_id = ?');
    const never = '0001-01-01 00:00:00+00:00';
    const timeOf = (modified, input) => {
      set.run(modified, input, id);
      return store.getConversationMeta(id).updatedAt;
    };
    assert.equal(timeOf(never, never), '');
    assert.equal(timeOf(never, '2026-12-26 03:33:36.065+00:00'), '2026-12-26 03:33:36.065+00:00');
    assert.equal(timeOf('2026-12-25 03:33:36+00:00', never), '2026-12-25 03:33:36+00:00');
    db.close();
  });

  test('filters by workspace before applying the page size', () => {
    const wanted = path.join(home, 'wanted çalışma');
    const ids = Array.from({ length: 3 }, () => addConversation({ cwd: wanted }));
    for (let i = 0; i < 70; i++) addConversation({ cwd: path.join(home, 'noise') });
    const page = (limit, offset) => store.listConversations({ workspace: wanted, limit, offset }).map((s) => s.id);
    assert.deepEqual(page(60, 0), ids.toReversed());
    assert.deepEqual([...page(2, 0), ...page(2, 2)], ids.toReversed(), 'pages are complete and do not overlap');
  });

  test('a page tells how many sessions there are in all, and never leaves an active one out', () => {
    const cwd = path.join(home, 'counted');
    const ids = Array.from({ length: 7 }, () => addConversation({ cwd })).toReversed();
    const oldest = ids.at(-1);
    const page = (options, unarchived = [oldest]) => {
      const { sessions, counts } = store.listSessionPage({ workspace: cwd, ...options }, null, null, new Set(unarchived));
      return [sessions.map((s) => s.id), counts];
    };
    assert.deepEqual(page({ limit: 3 }), [[...ids.slice(0, 3), oldest], { all: 7, active: 1 }]);
    assert.deepEqual(page({ limit: 3, offset: 3 }), [ids.slice(3, 6), { all: 7, active: 1 }], 'further pages are only that');
    assert.deepEqual(page({ limit: 10 }, []), [ids, { all: 7, active: 0 }]);
    const newer = addConversation({ cwd });
    assert.deepEqual(page({ limit: 3 }, [])[1], { all: 8, active: 0 }, 'a new session adds to the count');
    assert.equal(page({ limit: 3 }, [])[0][0], newer);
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

  describe('background tasks', () => {
    /** A conversation whose steps are written the way agy writes them. */
    function startConversation() {
      const id = crypto.randomUUID();
      let next = 1;
      const append = (step) => appendSteps(id, [{ step_index: next++, created_at: new Date().toISOString(), ...step }]);
      const conversation = {
        id,
        taskId: (n) => `${id}/task-${n}`,
        /** Returns the step index of the first reply. agy encodes every argument as JSON. */
        call(...tools) {
          append({
            type: 'PLANNER_RESPONSE',
            tool_calls: tools.map(([name, args]) => ({
              name, args: Object.fromEntries(Object.entries(args).map(([k, v]) => [k, JSON.stringify(v)])),
            })),
          });
          return next;
        },
        reply: (content, extra) => append({ type: 'GENERIC', source: 'MODEL', content: `Created At: 2026-12-25T19:49:45+03:00\n${content}`, ...extra }),
        started: (description, { step = next, ...extra } = {}) => {
          conversation.reply([
            `Tool is running as a background task with task id: ${id}/task-${step}`,
            `Task Description: ${description}`,
            `Task logs are available at: file:///tmp/task-${step}.log`,
          ].join('\n'), { step_index: step, ...extra });
          next = Math.max(next, step + 1);
          return `${id}/task-${step}`;
        },
        schedule(args, extra) {
          conversation.call(['schedule', args]);
          const when = args.CronExpression ? `Cron: ${args.CronExpression}` : `Timer: ${args.DurationSeconds}s`;
          return conversation.started(`${when}, Prompt: ${args.Prompt}`, extra);
        },
        message: (sender, content) => append({
          type: 'SYSTEM_MESSAGE', source: 'SYSTEM',
          content: 'The following is a <SYSTEM_MESSAGE> not actually sent by the user.\n\n<SYSTEM_MESSAGE>\n'
            + `[Message] timestamp=2026-12-25T16:59:45Z sender=${sender} priority=MESSAGE_PRIORITY_HIGH content=${content}\n</SYSTEM_MESSAGE>`,
        }),
        task: (taskId) => store.listBackgroundTasks(id).find((t) => t.id === taskId),
        status: (taskId) => conversation.task(taskId)?.status,
      };
      return conversation;
    }

    test('a one-shot timer is completed once it fires', () => {
      const c = startConversation();
      const timer = c.schedule({ DurationSeconds: 600, Prompt: 'Check the build', TimerCondition: 'any' });
      assert.deepEqual(c.task(timer), {
        id: timer, shortId: 'task-2', title: 'Check the build', command: '', status: 'running', exitCode: null,
        createdAt: c.task(timer).createdAt, logPath: '/tmp/task-2.log',
      });
      c.message(timer, 'Check the build');
      assert.equal(c.status(timer), 'completed');
      c.message(c.taskId(99), 'something else');
      assert.equal(c.status(timer), 'completed', 'a later message no longer cancels it');
    });

    test('a message cancels the timers that wait for it', () => {
      const c = startConversation();
      const subagent = crypto.randomUUID();
      const timer = (condition) => c.schedule({ DurationSeconds: 600, Prompt: 'Check', ...(condition && { TimerCondition: condition }) });
      const [any, forTask, forSubagent, unconditional] = [timer('any'), timer(c.taskId(151)), timer(subagent), timer()];
      const statuses = () => [any, forTask, forSubagent, unconditional].map(c.status);
      appendSteps(c.id, [userStep(90)]);
      assert.deepEqual(statuses(), ['running', 'running', 'running', 'running'], 'the user is not a sender');
      c.message(c.taskId(15), 'Background command is still running after 120s: sleep 999');
      assert.deepEqual(statuses(), ['stopped', 'running', 'running', 'running']);
      c.message(c.taskId(151), `Task id "${c.taskId(151)}" finished with result:\nCommand exited with code 0.`);
      assert.deepEqual(statuses(), ['stopped', 'stopped', 'running', 'running']);
      c.message(subagent, 'I am done');
      assert.deepEqual(statuses(), ['stopped', 'stopped', 'stopped', 'running']);
    });

    test('a stopped timer stays stopped when its message still arrives', () => {
      const c = startConversation();
      const timer = (condition) => c.schedule({ DurationSeconds: 600, Prompt: 'Check', TimerCondition: condition });
      const [killed, cancelled] = [timer(c.taskId(98)), timer(c.taskId(99))];
      c.call(['manage_task', { Action: 'kill', TaskId: killed }]);
      c.message(c.taskId(99), 'done');
      assert.deepEqual([killed, cancelled].map(c.status), ['stopped', 'stopped']);
      for (const id of [killed, cancelled]) c.message(id, 'Check');
      assert.deepEqual([killed, cancelled].map(c.status), ['stopped', 'stopped']);
    });

    test('a timer whose step is written twice is one timer', () => {
      const c = startConversation();
      const twice = (args) => {
        const id = c.schedule({ Prompt: 'Check', ...args });
        const when = args.CronExpression ? `Cron: ${args.CronExpression}` : `Timer: ${args.DurationSeconds}s`;
        assert.equal(c.started(`${when}, Prompt: Check`, { step: Number(id.split('-').pop()) }), id);
        return id;
      };
      const waiting = twice({ DurationSeconds: 600, TimerCondition: 'any' });
      const cron = twice({ CronExpression: '*/5 * * * *', MaxIterations: 2 });
      assert.deepEqual(store.listBackgroundTasks(c.id).map((t) => [t.id, t.status]), [[cron, 'running'], [waiting, 'running']]);
      c.message(cron, 'Check');
      assert.deepEqual([waiting, cron].map(c.status), ['stopped', 'running'], 'one message is one iteration');
      c.message(cron, 'Check');
      assert.deepEqual([waiting, cron].map(c.status), ['stopped', 'completed']);
    });

    test('a timer does not outlast its duration when agy never reports back', () => {
      const c = startConversation();
      const at = (secondsAgo) => ({ created_at: new Date(Date.now() - secondsAgo * 1000).toISOString() });
      const expired = c.schedule({ DurationSeconds: 60, Prompt: 'Check' }, at(90));
      const pending = c.schedule({ DurationSeconds: 600, Prompt: 'Check' }, at(90));
      const cron = c.schedule({ CronExpression: '*/5 * * * *', Prompt: 'Check' }, at(90_000));
      assert.deepEqual([expired, pending, cron].map(c.status), ['completed', 'running', 'running']);
    });

    test('a recurring schedule runs until its last iteration or until it is killed', () => {
      const c = startConversation();
      const cron = (args) => c.schedule({ CronExpression: '*/5 * * * *', IsDaemon: false, Prompt: 'Report progress', ...args });
      const [limited, endless] = [cron({ MaxIterations: 3 }), cron()];
      assert.equal(c.task(limited).title, 'Report progress');
      const seen = [];
      for (let i = 0; i < 3; i++) {
        for (const id of [limited, endless]) c.message(id, 'Report progress');
        seen.push([limited, endless].map(c.status));
      }
      assert.deepEqual(seen, [['running', 'running'], ['running', 'running'], ['completed', 'running']]);

      c.call(['manage_task', { Action: 'status', TaskId: endless }]);
      c.reply(`Task: ${endless}\nStatus: RUNNING`);
      assert.equal(c.status(endless), 'running');
      c.call(['manage_task', { Action: 'kill', TaskId: limited }], ['manage_task', { Action: 'kill', TaskId: endless }]);
      c.reply(`Task "${limited}" is not running (status: DONE); nothing to kill.`);
      c.reply(`Task "${endless}" cancelled.`);
      assert.deepEqual([limited, endless].map(c.status), ['completed', 'stopped'], 'killing a finished task changes nothing');
    });

    test('tools called together keep their own replies', () => {
      const c = startConversation();
      const first = c.call(
        ['read_file', { Path: '/tmp/a' }],
        ['run_command', { CommandLine: 'npm test\necho done', toolSummary: 'Run the tests' }],
        ['schedule', { DurationSeconds: 240, Prompt: 'Check the tests', TimerCondition: 'any' }],
      );
      // As agy does it: a slow step is written twice, and the replies need not arrive in order
      c.reply('Step is still running', { step_index: first + 1 });
      const timer = c.started('Timer: 4m, Prompt: Check the tests', { step: first + 2 });
      const command = c.started('npm test\necho done', { step: first + 1 });
      c.reply('OK', { step_index: first });
      const summary = () => [command, timer].map((id) => [c.task(id).title, c.task(id).command, c.task(id).status]);
      assert.deepEqual(summary(), [['Run the tests', 'npm test\necho done', 'running'], ['Check the tests', '', 'running']]);

      c.message(command, 'Background command is still running after 120s: npm test');
      assert.deepEqual(summary().map((t) => t[2]), ['running', 'stopped']);
      c.message(command, `Task id "${command}" finished with result:\nDuration: 3m\nCommand exited with code 2.`);
      assert.deepEqual([c.status(command), c.task(command).exitCode], ['failed', 2]);
    });

    test('a task that was cancelled at the PC is stopped, also in the chat', () => {
      const c = startConversation();
      c.call(['run_command', { CommandLine: 'npm run dev' }]);
      const server = c.started('npm run dev', { status: 'RUNNING' });
      c.call(['run_command', { CommandLine: 'npm test' }]);
      const tests = c.started('npm test', { status: 'RUNNING' });
      const cards = () => store.readTranscriptMessages(c.id, { isRunning: true }).flatMap((m) => m.toolCalls).map((tc) => [tc.status, tc.exitCode]);
      assert.deepEqual(cards(), [['in_progress', null], ['in_progress', null]]);

      c.message(server, `Task id "${server}" was canceled with result:\nTool execution was canceled\nLog: file:///tmp/task.log`);
      assert.deepEqual([server, tests].map((id) => [c.status(id), c.task(id).exitCode]), [['stopped', null], ['running', null]]);
      assert.deepEqual(cards(), [['stopped', null], ['in_progress', null]]);
      c.message(tests, `Task id "${tests}" finished with result:\nCommand exited with code 1.`);
      assert.deepEqual([c.status(server), c.status(tests)], ['stopped', 'failed']);
      assert.deepEqual(cards(), [['stopped', null], ['failed', 1]]);
    });

    test('a task whose call is unknown is described by its reply', () => {
      const c = startConversation();
      const command = c.started('npm test\necho done');
      const timer = c.started('Timer: 1h 2m, Prompt: Check the tests');
      const cron = c.started('Cron: 0,30 * * * *, Prompt: Report progress');
      assert.deepEqual([command, timer, cron].map((id) => c.task(id).title), ['npm test', 'Check the tests', 'Report progress']);
      assert.equal(c.task(command).command, 'npm test\necho done');
      for (const id of [timer, cron]) c.message(id, 'fired');
      assert.deepEqual([command, timer, cron].map(c.status), ['running', 'completed', 'running']);
    });

    test('a server restart stops what is still running', () => {
      const c = startConversation();
      const fired = c.schedule({ DurationSeconds: 600, Prompt: 'Check' });
      c.message(fired, 'Check');
      const pending = c.schedule({ DurationSeconds: 600, Prompt: 'Check' });
      c.message('system', '[Notice] All your subagents and background tasks have been stopped due to server restart.');
      assert.deepEqual([fired, pending].map(c.status), ['completed', 'stopped']);
    });

    test('output that quotes a started task does not start one', () => {
      const c = startConversation();
      c.call(['run_command', { CommandLine: 'cat transcript.jsonl' }]);
      c.reply(`Command output:\nTool is running as a background task with task id: ${c.taskId(61)}`);
      assert.deepEqual(store.listBackgroundTasks(c.id), []);
    });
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

describe('after a rewind', () => {
  const texts = (messages) => messages.map((m) => m.text);
  const shown = (id, isRunning = false) => texts(store.readTranscriptMessages(id, { isRunning }));
  /** Everything the phone can load, the way it does that. */
  const readAll = (id) => {
    const all = store.readTranscriptMessages(id, { isRunning: false });
    for (let hasMore = store.hasEarlierMessages(id); hasMore;) {
      const page = store.readEarlierMessages(id, all[0].id);
      assert.ok(page.messages.length > 0 || !page.hasEarlierMessages, 'an empty page is the last one');
      all.unshift(...page.messages);
      hasMore = page.hasEarlierMessages;
    }
    return texts(all);
  };
  const range = (from, to) => Array.from({ length: to - from }, (_, i) => replyStep(from + i));
  const replies = (from, to) => range(from, to).map((step) => step.content);

  test('the messages that a new one replaces are gone', () => {
    const id = crypto.randomUUID();
    appendSteps(id, [userStep(0, 'a'), replyStep(1), userStep(2, 'b'), replyStep(3), userStep(4, 'c'), replyStep(5)]);
    assert.deepEqual(shown(id), ['a', 'reply 1', 'b', 'reply 3', 'c', 'reply 5']);
    appendSteps(id, [userStep(2, 'b again')]);
    assert.deepEqual(shown(id, true), ['a', 'reply 1', 'b again']);
    appendSteps(id, [replyStep(3, { content: 'new reply' })]);
    assert.deepEqual(shown(id), ['a', 'reply 1', 'b again', 'new reply']);
    appendSteps(id, [userStep(4, 'd'), replyStep(5, { content: 'e' }), userStep(4, 'd again'), userStep(1, 'nearly from the start')]);
    assert.deepEqual(shown(id), ['a', 'nearly from the start']);
  });

  test('replies that arrive late or twice are no rewind', () => {
    const id = crypto.randomUUID();
    const calls = Array.from({ length: 3 }, (_, i) => ({ name: 'run_command', args: { CommandLine: `"c${i}"` } }));
    const result = (i, content) => ({ step_index: i, type: 'GENERIC', source: 'MODEL', content });
    appendSteps(id, [
      userStep(0, 'a'), replyStep(1, { tool_calls: calls }), result(4, 'third'), result(2, 'first'), result(3, 'second'), result(2, 'first'), replyStep(5),
    ]);
    assert.deepEqual(shown(id), ['a', 'reply 1', 'reply 5']);
    assert.equal(store.readTranscriptMessages(id)[1].toolCalls.length, 3);
  });

  test('pages from before the window know of rewinds that came later', () => {
    const id = crypto.randomUUID();
    appendSteps(id, [userStep(0, 'the task'), ...range(1, 700)]);
    appendSteps(id, [userStep(300, 'back to 300'), ...range(301, 900)]);
    assert.deepEqual(readAll(id), ['the task', ...replies(1, 300), 'back to 300', ...replies(301, 900)]);
    const gone = store.readTranscriptMessages(id).at(-1);
    // Now almost nothing of what the window holds is left
    appendSteps(id, [userStep(100, 'back to 100'), replyStep(101)]);
    assert.deepEqual(shown(id), ['back to 100', 'reply 101']);
    assert.deepEqual(readAll(id), ['the task', ...replies(1, 100), 'back to 100', 'reply 101']);
    // The phone may still ask with a message that is gone by now
    assert.equal(store.readEarlierMessages(id, gone.id).messages.at(-1).text, 'reply 99');
  });

  test('steps that another agy still adds to stay', () => {
    // From a real conversation: a prompt was sent after a rewind while the old turn went on, and agy kept both
    const id = crypto.randomUUID();
    appendSteps(id, [userStep(0, 'a'), ...range(1, 200)]);
    appendSteps(id, [userStep(50, 'rewound'), replyStep(200), replyStep(51, { content: 'new 51' }), replyStep(201)]);
    assert.deepEqual(shown(id), ['a', ...replies(1, 50), ...replies(52, 200), 'rewound', 'reply 200', 'new 51', 'reply 201']);
  });

  describe('without a new message', () => {
    const conversation = (stepCount = 6) => {
      const id = addConversation();
      appendSteps(id, Array.from({ length: stepCount }, (_, i) => (i % 2 ? replyStep(i) : userStep(i))));
      writeStepsDb(id, stepCount);
      letSettle(id);
      return id;
    };
    const all = ['message 0', 'reply 1', 'message 2', 'reply 3', 'message 4', 'reply 5'];

    test('the database of the conversation tells', () => {
      const id = conversation();
      assert.deepEqual(shown(id), all);
      writeStepsDb(id, 4);
      letSettle(id, 50);
      assert.deepEqual(shown(id), all.slice(0, 4));
      assert.equal(store.hasEarlierMessages(id), false);
      writeStepsDb(id, 2);
      letSettle(id, 40);
      assert.deepEqual(shown(id), all.slice(0, 2), 'and once more, further back');

      // A task that ends meanwhile takes the next index, but does not bring anything back
      appendSteps(id, [{ step_index: 2, type: 'SYSTEM_MESSAGE', content: 'x' }]);
      assert.deepEqual(shown(id), all.slice(0, 2));
      appendSteps(id, [userStep(3, 'on we go'), replyStep(4)]);
      assert.deepEqual(shown(id), [...all.slice(0, 2), 'on we go', 'reply 4']);
      writeStepsDb(id, 5);
      letSettle(id, 30);
      assert.deepEqual(shown(id), [...all.slice(0, 2), 'on we go', 'reply 4']);
    });

    test('a database that lags behind hides nothing', () => {
      const id = conversation();
      writeStepsDb(id, 4);
      letSettle(id);
      fs.utimesSync(transcriptPath(id), new Date(), new Date());
      assert.deepEqual(shown(id), all, 'the transcript has just been written');
      letSettle(id);
      assert.deepEqual(shown(id, true), all, 'a turn is running');
      assert.deepEqual(texts(store.readTranscriptMessages(id)), all, 'or may be');
      assert.deepEqual(shown(id), all.slice(0, 4));
      writeStepsDb(id, 6);
      letSettle(id, 50);
      assert.deepEqual(shown(id), all, 'and it can catch up');
    });

    test('a rewind that goes back further than the window', () => {
      const id = addConversation();
      appendSteps(id, [userStep(0, 'a'), ...range(1, 800)]);
      writeStepsDb(id, 20);
      letSettle(id);
      assert.deepEqual(shown(id), ['a', ...replies(1, 20)]);
      assert.equal(store.hasEarlierMessages(id), false);
    });

    test('a missing, empty, broken or locked database changes nothing, and none is created', () => {
      const id = addConversation();
      appendSteps(id, [userStep(0), replyStep(1)]);
      letSettle(id);
      const kept = ['message 0', 'reply 1'];
      assert.deepEqual(shown(id), kept);
      assert.equal(fs.existsSync(stepsDbPath(id)), false);

      writeStepsDb(id, 0);
      letSettle(id, 50);
      assert.deepEqual(shown(id), kept, 'empty: agy goes on in a new conversation then');
      fs.writeFileSync(stepsDbPath(id), 'not a database');
      letSettle(id, 40);
      assert.deepEqual(shown(id), kept);
      fs.rmSync(stepsDbPath(id));

      writeStepsDb(id, 1);
      const writer = new DatabaseSync(stepsDbPath(id));
      writer.exec('PRAGMA journal_mode = DELETE; BEGIN EXCLUSIVE');
      // Where there is a log, the file is not taken for immutable, and the lock counts
      fs.writeFileSync(`${stepsDbPath(id)}-wal`, '');
      letSettle(id, 30);
      const startedAt = Date.now();
      assert.deepEqual(shown(id), kept);
      assert.ok(Date.now() - startedAt < 500);
      writer.exec('ROLLBACK');
      writer.close();
      assert.deepEqual(shown(id), kept.slice(0, 1), 'asked again although no file has changed');
    });

    test('looking leaves nothing behind in the folder of agy', () => {
      const id = conversation();
      writeStepsDb(id, 4);
      letSettle(id);
      const files = () => fs.readdirSync(path.dirname(stepsDbPath(id))).filter((name) => name.startsWith(id));
      const before = fs.readFileSync(stepsDbPath(id));
      assert.deepEqual(shown(id), all.slice(0, 4));
      assert.deepEqual(files(), [`${id}.db`]);
      assert.deepEqual(fs.readFileSync(stepsDbPath(id)), before);
    });

    test('the watcher reports it although the transcript stays the same', async () => {
      const id = conversation();
      const updates = [];
      const watcher = new store.TranscriptWatcher({ onUpdate: async (_, messages) => updates.push(texts(messages)), intervalMs: 20 });
      watcher.watch(id);
      await sleep(100);
      assert.deepEqual(updates, []);
      writeStepsDb(id, 4);
      await sleep(100);
      assert.deepEqual(updates, [], 'not before the files have settled');
      letSettle(id, 50);
      await waitFor(() => updates.length > 0, 'the update');
      await sleep(100);
      watcher.closeAll();
      assert.deepEqual(updates, [all.slice(0, 4)], 'once');
    });
  });
});

test('mentioned files read the way they were typed', () => {
  const id = crypto.randomUUID();
  const typed = {
    'look at @[src/alpha.txt] and @[docs/a b.md].': 'look at @src/alpha.txt and @docs/a b.md.',
    '@[src/]\n(@[x.js])': '@src/\n(@x.js)',
    'user@[host] and @[text](https://example.com)': 'user@[host] and @[text](https://example.com)',
    'plain @src/alpha.txt, @[] and list[0]': 'plain @src/alpha.txt, @[] and list[0]',
  };
  appendSteps(id, Object.keys(typed).map((text, i) => userStep(i, text)));
  assert.deepEqual(store.readTranscriptMessages(id).map((m) => m.text), Object.values(typed));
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
        for (const query of ['', 'file']) {
          assert.ok((await searchWorkspaceFiles(dir, query)).files.some((file) => file.path === 'file.txt'), 'still searchable');
        }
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
