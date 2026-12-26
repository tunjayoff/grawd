import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { after, afterEach, beforeEach, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { AgyPanels } from './helpers/agy-panels.js';
import {
  NOTES, addConversation, agyLog, appendSteps, createDatabase, leaveNote, openFakeTerminal, resetAgy, setKilled, setRunning,
  setStepStatus, setWaiting, startDaemon, transcriptPath, waitFor, writeStepsDb,
} from './helpers/harness.js';

const store = await import('../src/store.js');
const { TerminalBridge } = await import('../src/terminal-bridge.js');

createDatabase();
const daemon = await startDaemon({ terminalBridge: new TerminalBridge({ scanLocks: async () => ({ locks: new Map(), complete: true }) }) });
after(() => daemon.close());

const RUNNING = 2;
const CANCELLED = 6;
const ESCAPE = '\x1b';

/** Writes what agy writes for commands that go on in the background; returns their ids. */
function startTasks(id, tasks) {
  const all = tasks.map(({ command, startedAt = new Date(), waitedMs = 500, tool = 'run_command', args }, i) => {
    const [call, reply] = [2 * i + 1, 2 * i + 2];
    const taskId = `${id}/task-${reply}`;
    const logPath = path.join(home, `${id}-task-${reply}.log`);
    // Its birth is when agy went on without the command, which only real time can set
    if (Date.now() - startedAt < 60_000 + waitedMs) fs.writeFileSync(logPath, '');
    const created = { created_at: new Date(Math.floor(startedAt / 1000) * 1000).toISOString() };
    appendSteps(id, [
      { step_index: call, type: 'PLANNER_RESPONSE', ...created, tool_calls: [{ name: tool, args: args ?? { CommandLine: JSON.stringify(command) } }] },
      {
        step_index: reply, type: 'GENERIC', source: 'MODEL', ...created,
        content: `Created At: x\nTool is running as a background task with task id: ${taskId}\nTask Description: ${command}\nTask logs are available at: file://${logPath}`,
      },
    ]);
    return taskId;
  });
  writeStepsDb(id, 2 * tasks.length + 1);
  all.forEach((_, i) => setStepStatus(id, 2 * i + 2, RUNNING));
  return all;
}

const minutesAgo = (n) => new Date(Date.now() - n * 60_000);

let id;
let tui;
let terminal;

/**
 * A session with these tasks, the oldest first, and subagents, in a terminal that shows all of it. `atPc(keys)` is what
 * happens there right before the bridge looks whether these keys are still wanted.
 */
async function open({ tasks = [], agents = [], protocol = 4, atPc, shown = tasks, ...options } = {}) {
  id = addConversation({ cwd: home });
  const taskIds = tasks.length > 0 ? startTasks(id, tasks) : [];
  for (const agent of agents) {
    agent.id = addConversation({ parentId: agent.of?.id ?? id, agentName: 'self', title: agent.title ?? agent.role, running: agent.status !== 'done' });
    agent.status ??= 'running';
    if (agent.waitsFor) {
      setWaiting(agent.id, true);
      setWaiting(id, true);
    }
  }
  tui = new AgyPanels({
    tasks: shown.map((task) => ({ startedAt: new Date(), status: 'running', ...task })).reverse(),
    agents: [...agents].reverse(),
    onStop: (kind, item) => {
      if (tui.isSilent) return;
      if (kind === 'agent') {
        setWaiting(item.id, agents.some((agent) => agent.of === item && agent.status === 'running')); // agy lets those go on
        setTimeout(() => leaveNote(item.of?.id ?? id, NOTES.cancelled(item.id)), 50);
      } else {
        const isIt = (task) => task.command === item.command && (task.startedAt ?? item.startedAt) === item.startedAt;
        setStepStatus(id, 2 * tasks.findIndex(isIt) + 2, CANCELLED);
      }
    },
    ...options,
  });
  terminal = await openFakeTerminal(id, {
    screen: tui.screen, protocol, beforeKeys: (t, keys) => atPc?.(keys), onKeys: (t) => tui.press(t.keys.at(-1)),
  });
  // Its clocks tick between two looks
  Object.defineProperty(terminal, 'screen', { get: () => tui.screen });
  return taskIds;
}

const stop = async (kind, itemId) => {
  const { status, body } = await daemon.post(`/api/sessions/${id}/tasks-stop`, { kind, id: itemId });
  return status === 200 ? body : body.code;
};
const session = async () => (await daemon.get(`/api/sessions/${id}`)).body;
const statusOf = async (taskId) => (await session()).backgroundTasks.find((task) => task.id === taskId)?.status;
const stopped = () => [...tui.tasks, ...tui.agents].filter((item) => /cancelled|killed/.test(item.status)).map((item) => item.command ?? item.id);
const isClosed = () => assert.deepEqual([tui.panel, tui.page, tui.input, tui.stray], [null, null, '', []], 'nothing is left open or typed');
const VIA_TERMINAL = { ok: true, via: 'terminal' };

beforeEach(() => resetAgy());
afterEach(async () => {
  await terminal?.close();
  terminal = null;
  await sleep(850); // Until the terminal list is out of date
});

describe('a background task in a terminal', () => {
  test('is stopped, and nothing else', async () => {
    const [first, second, third] = await open({ tasks: [{ command: 'npm run dev' }, { command: 'npm test' }, { command: 'npm run lint' }] });
    assert.equal((await session()).actions.stopTasks, 'each');
    assert.deepEqual(await stop('task', second), VIA_TERMINAL);
    assert.deepEqual(stopped(), ['npm test']);
    assert.deepEqual(await Promise.all([first, second, third].map(statusOf)), ['running', 'stopped', 'running']);
    assert.deepEqual(terminal.keys, ['\x1b[200~/tasks\x1b[201~', '\r', '\x1b[B', 'k', ESCAPE]);
    isClosed();
    assert.equal(await stop('task', second), 'task_not_running');
    assert.equal(terminal.keys.length, 5, 'and then nothing more is typed');
  });

  test('is found by the beginning of a long command, whatever is in it', async () => {
    const long = `while true; do sleep 5; echo ${'uzun '.repeat(40)}; done`;
    const tasks = [
      { command: long }, { command: 'echo çok "uzun"  şey;\n\tsleep 603' }, { command: 'echo running  a   b' }, { command: `${long} && ls` },
    ];
    const ids = await open({ tasks: tasks.slice(0, 3) });
    assert.deepEqual(await stop('task', ids[1]), VIA_TERMINAL);
    assert.deepEqual(await stop('task', ids[2]), VIA_TERMINAL);
    assert.deepEqual(await stop('task', ids[0]), VIA_TERMINAL);
    assert.deepEqual(stopped().length, 3);
  });

  test('is told apart from an equal one by its time', async () => {
    const [older, newer] = await open({
      tasks: [{ command: 'npm run dev', startedAt: minutesAgo(30) }, { command: 'npm run dev', startedAt: new Date() }],
    });
    assert.deepEqual(await stop('task', newer), VIA_TERMINAL);
    assert.deepEqual(tui.tasks.map((task) => task.status), ['cancelled', 'running']);
    assert.deepEqual(await stop('task', older), VIA_TERMINAL);
    isClosed();
  });

  test('is left alone when two of them cannot be told apart', async () => {
    const now = new Date();
    const long = `echo ${'a'.repeat(200)}`;
    const ids = await open({ tasks: [{ command: 'sleep 9', startedAt: now }, { command: 'sleep 9', startedAt: now }, { command: `${long} 1` }, { command: `${long} 2` }] });
    for (const taskId of ids) assert.equal(await stop('task', taskId), 'stop_ambiguous');
    assert.deepEqual(stopped(), []);
    assert.equal(terminal.keys.includes('k'), false);
    isClosed();
  });

  test('is left alone when the terminal knows it from another time', async () => {
    const [taskId] = await open({ tasks: [{ command: 'sleep 9' }], shown: [{ command: 'sleep 9', startedAt: minutesAgo(90) }] });
    assert.equal(await stop('task', taskId), 'stop_ambiguous');
    assert.deepEqual(stopped(), []);
  });

  test('is found in a list that is longer than the terminal', async () => {
    const tasks = Array.from({ length: 23 }, (_, i) => ({ command: `sleep ${100 + i}` }));
    const ids = await open({ tasks, window: 6 });
    assert.deepEqual(await stop('task', ids[3]), VIA_TERMINAL);
    assert.deepEqual(stopped(), ['sleep 103']);
    isClosed();
  });

  test('is stopped while a turn is running, which goes on', async () => {
    const [taskId] = await open({ tasks: [{ command: 'npm run dev' }], isRunning: true });
    setRunning(id, true);
    assert.deepEqual(await stop('task', taskId), VIA_TERMINAL);
    assert.equal(terminal.keys.includes('CANCEL'), false);
    isClosed();
  });

  test('that has ended is not reported as stopped', async () => {
    const [gone, faster] = await open({ tasks: [{ command: 'one' }, { command: 'two' }], shown: [{ command: 'two' }] });
    assert.equal(await stop('task', gone), 'task_not_running');
    tui.onStop = () => { tui.tasks[0].status = 'completed (exit 0)'; };
    assert.equal(await stop('task', faster), 'task_not_running');
    assert.equal(await stop('task', 'unknown'), 'task_not_running');
    isClosed();
  });

  test('that does not end is not reported as stopped either', async () => {
    const [taskId] = await open({ tasks: [{ command: 'npm run dev' }] });
    tui.isStuck = true;
    assert.equal(await stop('task', taskId), 'stop_unconfirmed');
    assert.equal(await statusOf(taskId), 'running');
    isClosed();
  });

  test('a timer can only be stopped at the PC', async () => {
    const [timer] = await open({ tasks: [{ command: 'Timer: 5m, Prompt: check', tool: 'schedule', args: { DurationSeconds: '300', Prompt: '"check"' } }] });
    assert.equal(await stop('task', timer), 'stop_not_supported');
    assert.deepEqual(terminal.keys, []);
  });

  test('two are stopped one after the other', async () => {
    const ids = await open({ tasks: [{ command: 'one' }, { command: 'two' }] });
    assert.deepEqual(await Promise.all(ids.map((taskId) => stop('task', taskId))), [VIA_TERMINAL, VIA_TERMINAL]);
    assert.deepEqual(stopped(), ['two', 'one']);
    isClosed();
  });
});

describe('somebody at the PC is faster', () => {
  test('and moves the cursor: the key does not reach the row that it is on now', async () => {
    let isMoved = false;
    const [first] = await open({
      tasks: [{ command: 'important' }, { command: 'npm run dev' }],
      atPc: (keys) => {
        if (keys !== 'k' || isMoved) return;
        isMoved = true;
        tui.press('\x1b[A');
      },
    });
    assert.equal(await stop('task', first), 'terminal_busy');
    assert.ok(isMoved);
    assert.deepEqual(stopped(), []);
    isClosed();
  });

  test('and closes the panel: nothing more is typed', async () => {
    const [taskId] = await open({
      tasks: [{ command: 'npm run dev' }],
      atPc: (keys) => { if (keys === 'k') tui.panel = null; },
    });
    assert.equal(await stop('task', taskId), 'terminal_busy');
    assert.deepEqual(terminal.keys, ['\x1b[200~/tasks\x1b[201~', '\r'], 'above all no Escape, which would stop a turn');
    isClosed();
  });

  test('and is asked for approval meanwhile: that gets no key at all', async () => {
    const approval = ['Command', '─'.repeat(60), '', 'Requesting permission for:', '   rm -rf /', '', 'Run this command?', '> 1. Yes, run command', '  2. No, cancel', '', '  ↑/↓ Navigate · tab Amend', ''];
    for (const when of ['\r', 'k', ESCAPE]) {
      let count = 0;
      const [taskId] = await open({
        tasks: [{ command: 'npm run dev' }],
        atPc: (keys) => { if (keys === when && count++ === 0) tui.dialog = approval; },
      });
      const result = await stop('task', taskId);
      if (when === ESCAPE) assert.deepEqual(result, VIA_TERMINAL);
      else assert.equal(typeof result, 'string', result);
      assert.deepEqual(tui.stray, [], `before ${JSON.stringify(when)}`);
      await terminal.close();
      await sleep(850);
    }
    terminal = null;
  });
});

describe('nothing is typed', () => {
  const nothing = () => assert.deepEqual([terminal.keys, stopped()], [[], []]);

  test('into a tab whose bridge does not look where the cursor is', async () => {
    const [taskId] = await open({ tasks: [{ command: 'npm run dev' }], agents: [{ role: 'Runner' }], protocol: 3 });
    assert.equal((await session()).actions.stopTasks, 'none');
    assert.equal(await stop('task', taskId), 'terminal_tab_outdated');
    assert.equal(await stop('agent', tui.agents[0].id), 'terminal_tab_outdated');
    nothing();
  });

  test('while something else is open there', async () => {
    const [taskId] = await open({ tasks: [{ command: 'npm run dev' }] });
    tui.panel = 'tasks';
    tui.selected = 1;
    assert.equal(await stop('task', taskId), 'terminal_panel_open');
    assert.equal(tui.panel, 'tasks', 'the panel of the person at the PC stays open');
    tui.panel = null;
    tui.dialog = ['Run this command?', '> 1. Yes, run command', '  2. No, cancel', '', '  ↑/↓ Navigate · tab Amend'];
    assert.equal(await stop('task', taskId), 'terminal_approval_open');
    nothing();
  });

  test('while a subagent asks for approval', async () => {
    const [taskId] = await open({ tasks: [{ command: 'npm run dev' }], agents: [{ role: 'Runner' }] });
    const { screen } = tui;
    const strip = [' ┃ self needs approval for Bash', ` ┃ ${tui.rule}`, ' ┃ ● Bash(ls)', ' ┃', ' ┃ ctrl+k approve · alt+j manage', ''];
    Object.defineProperty(terminal, 'screen', { value: [...screen.slice(0, 2), ...strip, ...screen.slice(2)] });
    assert.equal(await stop('task', taskId), 'terminal_approval_open');
    assert.equal(await stop('agent', tui.agents[0].id), 'terminal_approval_open');
    nothing();
  });

  test('for everything at once, or for something unknown', async () => {
    await open({ tasks: [{ command: 'npm run dev' }] });
    assert.equal(await stop('all'), 'stop_not_supported');
    for (const kind of [undefined, 'process', ['task']]) assert.equal((await daemon.post(`/api/sessions/${id}/tasks-stop`, { kind })).status, 400);
    nothing();
  });

  test('that would be added to unsent text', async () => {
    const [taskId] = await open({ tasks: [{ command: 'npm run dev' }], draft: 'half a thought' });
    assert.equal(await stop('task', taskId), 'terminal_draft');
    assert.deepEqual([tui.input, tui.panel], ['half a thought', null]);
  });
});

describe('a subagent in a terminal', () => {
  test('is stopped on the page that names its id, also when others have the same name', async () => {
    const agents = [{ role: 'Runs (a) test' }, { role: 'Runs (a) test' }, { role: 'Runs (a) test' }, { role: 'Other çalışan' }];
    await open({ agents, ticksEvery: 90 });
    assert.deepEqual(await stop('agent', agents[0].id), VIA_TERMINAL);
    assert.deepEqual(stopped(), [agents[0].id]);
    assert.deepEqual(await stop('agent', agents[2].id), VIA_TERMINAL);
    assert.deepEqual(new Set(stopped()), new Set([agents[0].id, agents[2].id]));
    const seen = (await session()).subagents.filter((agent) => agent.status === 'running').map((agent) => agent.id);
    assert.deepEqual(new Set(seen), new Set([agents[1].id, agents[3].id]));
    assert.equal(terminal.keys.includes('k'), false, 'the list does not tell which one it is');
    isClosed();
  });

  test('is stopped while it only waits for its own command', async () => {
    const agents = [{ role: 'Runner', waitsFor: 'Failed tests rerun' }, { role: 'Tester', waitsFor: 'Long sleep' }];
    await open({ agents });
    const statuses = async () => Object.fromEntries((await session()).subagents.map((agent) => [agent.title, agent.status]));
    assert.deepEqual(await statuses(), { Runner: 'active', Tester: 'active' });
    assert.deepEqual(await stop('agent', agents[0].id), VIA_TERMINAL);
    assert.deepEqual(stopped(), [agents[0].id]);
    assert.deepEqual(await statuses(), { Runner: 'stopped', Tester: 'active' }, 'at once, not only with the next change');
    assert.equal(await stop('agent', agents[0].id), 'task_not_running');
    isClosed();
  });

  test('is found by its id when Grawd has another name for it', async () => {
    const agents = [{ role: 'One', title: 'Two' }, { role: 'Two', title: 'One' }, { role: `Long ${'name '.repeat(30)}` }];
    await open({ agents });
    assert.deepEqual(await stop('agent', agents[0].id), VIA_TERMINAL);
    assert.deepEqual(stopped(), [agents[0].id]);
    assert.deepEqual(await stop('agent', agents[2].id), VIA_TERMINAL);
    isClosed();
  });

  test('is found in a list that is longer than the terminal', async () => {
    const agents = Array.from({ length: 11 }, (_, i) => ({ role: `Worker ${i}` }));
    await open({ agents, window: 5 });
    assert.deepEqual(await stop('agent', agents[10].id), VIA_TERMINAL);
    assert.deepEqual(stopped(), [agents[10].id]);
    isClosed();
  });

  test('of another subagent is stopped like any other, which then goes on without it', async () => {
    const lead = { role: 'Lead' };
    const worker = { role: 'Worker', of: lead };
    const helper = { role: 'Helper', of: worker };
    await open({ agents: [lead, worker, helper] });
    const statuses = async () => Object.fromEntries((await session()).subagents.map((agent) => [agent.title, agent.status]));
    assert.deepEqual(await stop('agent', helper.id), VIA_TERMINAL);
    assert.deepEqual(stopped(), [helper.id]);
    assert.deepEqual(await statuses(), { Lead: 'running', Worker: 'running', Helper: 'stopped' });
    isClosed();
  });

  test('is stopped although one that it has started goes on', async () => {
    const lead = { role: 'Lead' };
    const worker = { role: 'Worker', of: lead };
    await open({ agents: [lead, worker] });
    assert.deepEqual(await stop('agent', lead.id), VIA_TERMINAL);
    assert.deepEqual((await session()).subagents.map((agent) => [agent.title, agent.status]), [['Lead', 'stopped'], ['Worker', 'running']]);
    assert.equal(await stop('agent', lead.id), 'task_not_running');
    assert.deepEqual(await stop('agent', worker.id), VIA_TERMINAL);
    isClosed();
  });

  test('that has ended, or is folded away, is left alone', async () => {
    const agents = [{ role: 'Runner' }, { role: 'Tester' }];
    await open({ agents });
    agents[0].status = 'done';
    assert.equal(await stop('agent', agents[0].id), 'task_not_running');
    tui.isFolded = true;
    assert.equal(await stop('agent', agents[1].id), 'stop_ambiguous');
    assert.deepEqual(stopped(), []);
    isClosed();
  });

  test('that does not end is not reported as stopped', async () => {
    const agents = [{ role: 'Runner' }];
    await open({ agents });
    tui.isSilent = true;
    assert.equal(await stop('agent', agents[0].id), 'stop_unconfirmed');
    isClosed();
  });
});

describe('an agent of the phone', () => {
  const cancels = () => agyLog('rpc').filter((entry) => entry.method === 'session/cancel');
  const says = (taskId) => appendSteps(id, [{ step_index: 90, type: 'SYSTEM_MESSAGE', source: 'SYSTEM', content: taskId }]);

  async function attach() {
    id = addConversation({ cwd: home });
    const [taskId] = startTasks(id, [{ command: 'npm run dev' }]);
    assert.equal((await daemon.post(`/api/sessions/${id}/attach`)).status, 200);
    return taskId;
  }

  test('can only stop everything at once, also between two turns', async () => {
    const taskId = await attach();
    assert.equal((await session()).actions.stopTasks, 'all');
    assert.equal(await stop('task', taskId), 'stop_not_supported');
    assert.deepEqual(cancels(), []);

    const result = stop('all');
    await waitFor(() => cancels().length === 1, 'the request to stop');
    assert.equal(await statusOf(taskId), 'running', 'until agy says so');
    says('All your subagents and background tasks have been stopped');
    assert.deepEqual(await result, { ok: true, via: 'acp' });
    assert.equal(await statusOf(taskId), 'stopped');
    assert.equal(await stop('all'), 'task_not_running');
    assert.equal(cancels().length, 1);
  });

  test('stops its turn along with them', async () => {
    const taskId = await attach();
    await daemon.post(`/api/sessions/${id}/prompt`, { text: 'SLOW' });
    await waitFor(async () => (await session()).live.running, 'the turn');
    const result = stop('all');
    await waitFor(() => cancels().length === 1, 'the request to stop');
    setStepStatus(id, 2, CANCELLED);
    assert.deepEqual(await result, { ok: true, via: 'acp' });
    const { live } = await session();
    assert.deepEqual([live.running, await statusOf(taskId)], [false, 'stopped']);
  });

  test('stops a subagent that waits for its own command', async () => {
    await attach();
    setStepStatus(id, 2, CANCELLED);
    const agent = addConversation({ parentId: id, agentName: 'self', title: 'Runner' });
    for (const waiting of [agent, id]) setWaiting(waiting, true);
    const result = stop('all');
    await waitFor(() => cancels().length === 1, 'the request to stop');
    await sleep(300);
    assert.equal((await session()).subagents[0].status, 'active', 'until agy says so');
    for (const waiting of [agent, id]) setWaiting(waiting, false);
    assert.deepEqual(await result, { ok: true, via: 'acp' });
    assert.equal(await stop('all'), 'task_not_running');
  });

  test('is not believed without proof', async () => {
    const taskId = await attach();
    assert.equal(await stop('all'), 'stop_unconfirmed');
    assert.equal(await statusOf(taskId), 'running');
  });

  test('cannot be asked when there is none', async () => {
    id = addConversation({ cwd: home });
    startTasks(id, [{ command: 'npm run dev' }]);
    assert.equal((await session()).actions.stopTasks, 'none');
    for (const kind of ['task', 'agent', 'all']) assert.equal(await stop(kind, 'x'), 'stop_not_supported');
    assert.deepEqual(agyLog('start'), [], 'none is started for that');
  });
});

describe('tasks whose agy is gone', () => {
  const statuses = (liveMap) => store.listBackgroundTasks(id, liveMap).map((task) => task.status);
  const TEN_HOURS_MS = 10 * 3600_000;

  function abandon() {
    id = addConversation({ cwd: home });
    startTasks(id, [{ command: 'npm run dev', startedAt: new Date(Date.now() - TEN_HOURS_MS) }]);
    const then = new Date(Date.now() - TEN_HOURS_MS);
    fs.utimesSync(transcriptPath(id), then, then);
    return path.join(home, `${id}-task-2.log`);
  }

  test('are not running for ever', async () => {
    abandon();
    await waitFor(async () => (await daemon.get('/api/sessions')).status === 200 && statuses()[0] === 'stopped', 'nobody to have it open');
    assert.equal((await session()).backgroundTasks[0].status, 'stopped');
  });

  test('are running as long as somebody may still run them', async () => {
    const logPath = abandon();
    await daemon.get('/api/sessions');
    assert.deepEqual(statuses(new Map([[id, { attached: true }]])), ['running'], 'a silent server of an agent that is attached');
    fs.writeFileSync(logPath, 'GET / 200\n');
    assert.deepEqual(statuses(), ['running'], 'it still writes');
    fs.rmSync(logPath);
    assert.deepEqual(statuses(), ['stopped']);

    const child = crypto.randomUUID();
    addConversation({ id: child, parentId: id });
    appendSteps(child, [{ step_index: 2, type: 'GENERIC', source: 'MODEL', content: `Tool is running as a background task with task id: ${child}/task-2\nTask Description: ls` }]);
    const then = new Date(Date.now() - TEN_HOURS_MS);
    fs.utimesSync(transcriptPath(child), then, then);
    assert.equal(store.listBackgroundTasks(child)[0].status, 'stopped');
    assert.equal(store.listBackgroundTasks(child, new Map([[id, { attached: true }]]))[0].status, 'running', 'a subagent lives with its parent');
  });

  test('are stopped as soon as the database of agy says so, before the transcript does', () => {
    id = addConversation({ cwd: home });
    startTasks(id, [{ command: 'one' }, { command: 'two' }]);
    assert.deepEqual(statuses(), ['running', 'running']);
    setStepStatus(id, 4, CANCELLED);
    assert.deepEqual(store.listBackgroundTasks(id).map((task) => [task.command, task.status]), [['two', 'stopped'], ['one', 'running']]);
  });
});

describe('how the work of a subagent ended', () => {
  const START = { step_index: 0, type: 'SYSTEM_MESSAGE', source: 'SYSTEM', content: 'do it' };
  const ANSWER = { step_index: 3, type: 'PLANNER_RESPONSE', source: 'MODEL', content: 'done' };
  const command = (child) => [
    { step_index: 1, type: 'PLANNER_RESPONSE', tool_calls: [{ name: 'run_command', args: { CommandLine: '"sleep 200"' } }] },
    { step_index: 2, type: 'GENERIC', source: 'MODEL', content: `Created At: x\nTool is running as a background task with task id: ${child}/task-2\nTask Description: sleep 200` },
  ];
  const back = (child) => ({ step_index: 4, type: 'SYSTEM_MESSAGE', source: 'SYSTEM', content: `[Message] timestamp=x sender=${child}/task-2 priority=HIGH content=Task id "${child}/task-2" finished with result:` });
  const inAMinute = () => ({ at: new Date(Date.now() + 60_000) });

  /** A subagent whose transcript has the steps that `steps` returns for its id. */
  function add(steps = () => [START, ANSWER]) {
    const child = addConversation({ parentId: id, agentName: 'self', title: 'Runner' });
    appendSteps(child, steps(child));
    return child;
  }
  const statusOfAgent = (child) => store.listSubagents(id).find((agent) => agent.id === child).status;

  beforeEach(() => { id = addConversation({ cwd: home }); });

  test('a person has stopped it, until it is sent on and gets done', () => {
    const [child, other] = [add(), add()];
    assert.equal(statusOfAgent(child), 'idle');
    leaveNote(id, NOTES.cancelled(child));
    assert.deepEqual([statusOfAgent(child), statusOfAgent(other)], ['stopped', 'idle']);
    setRunning(child, true);
    assert.equal(statusOfAgent(child), 'running');
    setRunning(child, false);
    leaveNote(id, NOTES.gone(child), inAMinute());
    assert.equal(statusOfAgent(child), 'idle');
  });

  test('notes in quick succession are all read', () => {
    const child = add();
    for (let i = 0; i < 60; i++) {
      const [note, expected] = i % 2 ? [NOTES.gone, 'idle'] : [NOTES.cancelled, 'stopped'];
      leaveNote(id, note(child), { at: new Date(Date.now() + i * 1000) });
      assert.equal(statusOfAgent(child), expected, `note ${i}`);
    }
  });

  test('only agy itself is believed', () => {
    const child = add();
    leaveNote(id, NOTES.cancelled(child), { sender: child });
    leaveNote(id, `I read: ${NOTES.cancelled(child)}`);
    assert.equal(statusOfAgent(child), 'idle');
  });

  test('the main agent has killed it, which it also does to those that are done', () => {
    const cases = [
      ['stopped', () => [START]],
      ['stopped', (child) => [START, ...command(child)]],
      ['stopped', (child) => [START, ...command(child), ANSWER]],
      ['idle', () => [START, ANSWER]],
      ['idle', (child) => [START, ...command(child), ANSWER, back(child), { ...ANSWER, step_index: 5 }]],
    ];
    for (const [expected, steps] of cases) {
      const child = add(steps);
      setKilled(child);
      assert.equal(statusOfAgent(child), expected, String(steps));
    }
  });

  test('everything was stopped at once: those that had been done before stay so', () => {
    const [finished, waiting] = [add(), add((child) => [START, ...command(child), ANSWER])];
    assert.deepEqual([statusOfAgent(finished), statusOfAgent(waiting)], ['idle', 'idle']);
    leaveNote(id, NOTES.all(), inAMinute());
    assert.deepEqual([statusOfAgent(finished), statusOfAgent(waiting)], ['idle', 'stopped']);
  });

  test('a note that is still being written is read once it is complete', () => {
    const child = add();
    leaveNote(id, NOTES.gone(child), { at: new Date(0) });
    const dir = path.join(path.dirname(transcriptPath(id)), '..', 'messages');
    const file = path.join(dir, 'half.json');
    fs.writeFileSync(file, '{"sender":"sys');
    assert.equal(statusOfAgent(child), 'idle');
    fs.writeFileSync(file, JSON.stringify({ sender: 'system', timestamp: new Date().toISOString(), content: NOTES.cancelled(child) }));
    assert.equal(statusOfAgent(child), 'stopped');
  });

  test('an agy that was killed leaves it marked as waiting, but the main agent knows better', () => {
    const child = add((it) => [START, ...command(it), ANSWER]);
    setWaiting(child, true);
    setWaiting(id, true);
    assert.equal(statusOfAgent(child), 'active');
    setWaiting(id, false); // The next agy that opens the session only corrects this one
    assert.equal(statusOfAgent(child), 'stopped');
    setRunning(id, true);
    assert.equal(statusOfAgent(child), 'active', 'in a turn, nobody can tell');
  });
});

describe('subagents that subagents have started', () => {
  const invoke = (stepIndex, child, role) => [
    { step_index: stepIndex, type: 'PLANNER_RESPONSE', tool_calls: [{ name: 'invoke_subagent', args: { TypeName: '"self"', Role: JSON.stringify(role) } }] },
    { step_index: stepIndex + 1, type: 'GENERIC', source: 'MODEL', content: `Created subagent ${child}` },
  ];
  const add = (parentId, options = {}) => addConversation({ parentId, agentName: 'self', title: '', ...options });
  const tree = (of = id) => store.listSubagents(of).map((agent) => [agent.title, agent.depth, agent.status]);

  beforeEach(() => { id = addConversation({ cwd: home }); });

  test('follow the one that they belong to, with the names that it has given them', async () => {
    const lead = add(id, { running: true });
    const worker = add(lead, { running: true });
    const helper = add(worker);
    const other = add(lead);
    appendSteps(id, invoke(1, lead, 'Deep Investigator'));
    appendSteps(lead, [...invoke(1, worker, 'Worker Level Zero'), ...invoke(3, other, 'Side Worker')]);
    appendSteps(worker, invoke(1, helper, 'Worker Level One'));

    assert.deepEqual(tree(), [
      ['Deep Investigator', 0, 'running'], ['Worker Level Zero', 1, 'running'], ['Worker Level One', 2, 'idle'], ['Side Worker', 1, 'idle'],
    ]);
    assert.deepEqual(store.listSubagents(id).map((agent) => agent.parentId), [id, lead, worker, lead]);
    assert.equal(store.listSubagents(id).filter(store.isAtWork).length, 2);
    assert.deepEqual(tree(lead), [['Worker Level Zero', 0, 'running'], ['Worker Level One', 1, 'idle'], ['Side Worker', 0, 'idle']], 'also seen from there');
    assert.deepEqual((await session()).subagents.map((agent) => [agent.id, agent.depth]), [[lead, 0], [worker, 1], [helper, 2], [other, 1]]);
  });

  test('bring the branch that they work in to the top', () => {
    const [older, newer] = [add(id, { title: 'Older' }), add(id, { title: 'Newer' })];
    assert.deepEqual(tree().map(([title]) => title), ['Newer', 'Older']);
    const worker = add(older, { title: 'Worker', running: true });
    add(newer, { title: 'Done' });
    assert.deepEqual(tree().map(([title]) => title), ['Older', 'Worker', 'Newer', 'Done']);
    setKilled(worker);
    assert.deepEqual(tree().map(([title]) => title), ['Newer', 'Done', 'Older', 'Worker']);
  });

  test('were stopped if the one that has started them was told so', () => {
    const lead = add(id);
    const worker = add(lead, { title: 'Worker' });
    const statusOfWorker = () => store.listSubagents(id).find((agent) => agent.id === worker).status;
    leaveNote(id, NOTES.cancelled(worker));
    assert.equal(statusOfWorker(), 'idle', 'agy never tells anybody else');
    leaveNote(lead, NOTES.cancelled(worker));
    assert.equal(statusOfWorker(), 'stopped');
  });

  test('do not make a stopped one look as if it were at work', () => {
    const lead = add(id, { title: 'Lead' });
    add(lead, { title: 'Worker', running: true });
    for (const waiting of [id, lead]) setWaiting(waiting, true);
    assert.deepEqual(tree()[0], ['Lead', 0, 'active']);
    leaveNote(id, NOTES.cancelled(lead));
    assert.deepEqual(tree(), [['Lead', 0, 'stopped'], ['Worker', 1, 'running']]);
    leaveNote(id, NOTES.cancelled(lead), { at: new Date(Date.now() - 10 * 60_000) });
    assert.deepEqual(tree()[0], ['Lead', 0, 'stopped'], 'the latest note counts');
  });

  test('that were stopped once and sent on since are at work', () => {
    const lead = add(id, { title: 'Lead' });
    for (const waiting of [id, lead]) setWaiting(waiting, true);
    leaveNote(id, NOTES.cancelled(lead), { at: new Date(Date.now() - 60 * 60_000) });
    assert.deepEqual(tree(), [['Lead', 0, 'active']]);
  });

  test('are left over when their agy is gone, however deep they are', () => {
    const lead = add(id, { title: 'Lead' });
    const worker = add(lead, { title: 'Worker' });
    for (const waiting of [id, lead, worker]) setWaiting(waiting, true);
    assert.deepEqual(tree(), [['Lead', 0, 'active'], ['Worker', 1, 'active']]);
    setWaiting(id, false); // The next agy that opens the session only corrects this one
    assert.deepEqual(tree(), [['Lead', 0, 'stopped'], ['Worker', 1, 'stopped']]);
  });

  test('that say nothing for long are at work as long as the session at the top is open', async () => {
    const lead = add(id);
    const worker = add(lead, { title: 'Worker', running: true });
    const asked = [];
    store.setAbandonedCheck((sessionId) => { asked.push(sessionId); return false; });
    try {
      assert.equal(tree()[1][2], 'running');
    } finally {
      store.setAbandonedCheck(() => false);
    }
    assert.deepEqual([...new Set(asked)], [id], `neither ${lead} nor ${worker} has a terminal of its own`);
  });

  test('are bounded in depth and number, and none is shown without its parent', () => {
    let parent = id;
    for (let i = 0; i < 9; i++) parent = add(parent, { title: `level ${i}` });
    assert.deepEqual(tree().map(([, depth]) => depth), [0, 1, 2, 3, 4, 5]);

    id = addConversation({ cwd: home });
    const oldest = add(id, { title: 'Oldest' });
    const worker = add(oldest, { title: 'Worker', running: true });
    for (let i = 0; i < 80; i++) add(id, { title: `done ${i}` });
    const listed = store.listSubagents(id);
    assert.equal(listed.length, 60);
    assert.deepEqual(listed.slice(0, 3).map((agent) => agent.title), ['Oldest', 'Worker', 'done 79']);
    assert.equal(listed[1].parentId, oldest);
    assert.equal(listed[1].id, worker);
  });
});
