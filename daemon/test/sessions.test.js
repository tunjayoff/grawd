import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { after, afterEach, before, beforeEach, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import {
  addConversation, agyLog, appendSteps, createDatabase, liveAgents, openFakeTerminal, questionStep,
  resetAgy, setAgyBehavior, setRunning, startDaemon, waitFor,
} from './helpers/harness.js';

const { AGY_BRAIN_DIR, AGY_DATA_DIR, AGY_DB_PATH, CONFIG_DIR } = await import('../src/config.js');
const { OwnTurns } = await import('../src/own-turns.js');
const { findQueuedIndex } = await import('../src/server.js');
const { SessionModes } = await import('../src/session-modes.js');

let daemon;
let phone;

before(async () => {
  createDatabase();
  daemon = await startDaemon();
});
beforeEach(async () => {
  resetAgy();
  phone = await daemon.connect();
});
afterEach(async () => {
  phone.ws.terminate();
  for (const id of [...daemon.bridge.acp.sessions.keys()]) await daemon.bridge.acp.close(id);
});
after(() => daemon.close());

const createSession = async (body = {}) => {
  const res = await daemon.post('/api/sessions', { cwd: home, ...body });
  assert.equal(res.status, 201, JSON.stringify(res.body));
  return res.body.session.sessionId;
};
const prompt = (id, text, extra = {}) => daemon.post(`/api/sessions/${id}/prompt`, { text, ...extra });
const live = async (id) => (await daemon.get(`/api/sessions/${id}`)).body.live;
const promptsSeen = () => agyLog('rpc').filter((e) => e.method === 'session/prompt').map((e) => e.params.prompt[0].text);
const rpcCount = (method) => agyLog('rpc').filter((e) => e.method === method).length;

describe('turns', () => {
  test('streams a reply and completes exactly once, even after the database catches up', async () => {
    const id = addConversation({ cwd: home });
    phone.ws.send(JSON.stringify({ type: 'watch', sessionId: id }));
    setRunning(id, true);
    await prompt(id, 'hello');
    const done = await phone.next('turn_completed');
    assert.equal(done.finalText, 'echo:hello');
    await sleep(800); // The watcher sees the running row first...
    setRunning(id, false);
    await sleep(1300); // ...and only then its end
    assert.equal(phone.of('turn_completed').length, 1);
  });

  test('a JSON-RPC request the daemon does not support gets an error, not a result', async () => {
    const id = await createSession();
    await prompt(id, 'UNKNOWN-METHOD');
    await phone.next('turn_completed');
    assert.equal(agyLog('unknown-method-reply')[0].reply.error.code, -32601);
  });

  test('an empty prompt is refused', async () => {
    const id = await createSession();
    assert.equal((await prompt(id, '   ')).status, 400);
  });
});

describe('queue (O1, O5)', () => {
  test('continues after a failed turn', async () => {
    const id = await createSession();
    await prompt(id, 'SLOW');
    assert.equal((await prompt(id, 'FAIL second')).body.queued, true);
    await daemon.post(`/api/sessions/${id}/queue-send-now`);
    await phone.next('turn_error', (e) => /quota/.test(e.error));
    await prompt(id, 'third');
    await phone.next('turn_completed', (e) => e.finalText === 'echo:third');
  });

  test('messages queued behind a crashed agent are delivered by a new one', async () => {
    const id = await createSession();
    await prompt(id, 'SLOW');
    await prompt(id, 'survivor');
    process.kill(liveAgents()[0].pid, 'SIGKILL');
    await phone.next('turn_error');
    await phone.next('turn_completed', (e) => e.finalText === 'echo:survivor');
    assert.equal(liveAgents().length, 1);
  });

  test('keeps the messages when the queued turn cannot start', async () => {
    const id = await createSession();
    await prompt(id, 'SLOW');
    await prompt(id, 'precious', { modelId: 'broken-model' });
    await daemon.post(`/api/sessions/${id}/queue-send-now`);
    await phone.next('turn_error', (e) => e.code === 'queued_message_not_sent');
    const state = await live(id);
    assert.deepEqual(state.queuedMessages.map((q) => q.text), ['precious']);
    assert.equal(state.running, false);
    assert.equal((await prompt(id, 'next')).status, 202, 'the session is still usable');
  });

  test('a failed model change is reported to the sender', async () => {
    const id = await createSession();
    const res = await prompt(id, 'hello', { modelId: 'broken-model' });
    assert.equal(res.status, 500);
    assert.match(res.body.error, /unknown model/);
    assert.equal(rpcCount('session/prompt'), 0);
  });

  test('removes exactly the requested message', async () => {
    const id = await createSession();
    await prompt(id, 'SLOW');
    await prompt(id, 'keep');
    const { body } = await prompt(id, 'drop');
    assert.equal((await daemon.post(`/api/sessions/${id}/queue-remove`, { id: 'stale', text: 'gone' })).status, 409);
    const removed = await daemon.post(`/api/sessions/${id}/queue-remove`, { id: body.id });
    assert.equal(removed.body.removedText, 'drop');
    assert.deepEqual((await live(id)).queuedMessages.map((q) => q.text), ['keep']);
  });

  test('positional terminal ids only match together with their text', () => {
    const queue = [{ id: 'tui-0', text: 'b' }, { id: 'tui-1', text: 'c' }];
    assert.equal(findQueuedIndex(queue, 'tui-0', 'b'), 0);
    assert.equal(findQueuedIndex(queue, 'tui-0', 'c'), 1, 'the list shifted by one');
    assert.equal(findQueuedIndex(queue, 'tui-0', 'a'), -1);
    assert.equal(findQueuedIndex([{ id: 'x', text: 'a' }, { id: 'y', text: 'a' }], 'z', 'a'), -1, 'ambiguous');
    assert.equal(findQueuedIndex([], 'tui-0', ''), -1);
  });
});

test('a signed-out agy is reported with what to do about it', async () => {
  setAgyBehavior({ 'session/new': 'Authentication required' });
  const { status, body } = await daemon.post('/api/sessions', { cwd: home });
  assert.deepEqual([status, body.code], [502, 'agent_signed_out'], 'not 401, which would sign the phone out');
});

test('an agent that dies in a turn is reported, and the next prompt gets a new one', async () => {
  const id = await createSession();
  await prompt(id, 'CRASH');
  const failed = await phone.next('turn_error');
  assert.deepEqual([failed.code, failed.error], ['agent_exited', 'agy stopped unexpectedly (3).']);
  assert.equal((await live(id)).running, false);
  await prompt(id, 'again');
  await phone.next('turn_completed', (e) => e.finalText === 'echo:again');
});

test('a turn of the phone shows its plan and its subagents while it runs', async () => {
  const id = await createSession();
  phone.ws.send(JSON.stringify({ type: 'watch', sessionId: id }));
  await prompt(id, 'PLAN SLOW');
  await waitFor(() => phone.of('stream_plan').length === 2, 'the plan');
  assert.deepEqual(phone.of('stream_plan').map((e) => e.entries), [[{ content: 'one', status: 'in_progress' }], []]);
  const child = addConversation({ cwd: home, title: 'helper' });
  const db = new DatabaseSync(AGY_DB_PATH);
  db.prepare('UPDATE conversation_summaries SET parent_conversation_id = ? WHERE conversation_id = ?').run(id, child);
  db.close();
  await phone.next('stream_overview', (e) => e.subagents.some((s) => s.id === child));
  await daemon.post(`/api/sessions/${id}/cancel`);
});

describe('stopping a turn that is still starting', () => {
  const cancel = async (id) => assert.deepEqual((await daemon.post(`/api/sessions/${id}/cancel`)).body, { ok: true });
  const queued = async (id) => (await live(id)).queuedMessages.map((q) => q.text);

  test('while the agent resumes the session', async () => {
    const id = addConversation({ cwd: home });
    setAgyBehavior({ 'session/resume': { hold: true } });
    const stopped = prompt(id, 'unwanted');
    await waitFor(() => rpcCount('session/resume') === 1, 'the resume');
    const waiting = prompt(id, 'behind it');
    await sleep(300); // Until it has reached the daemon
    await cancel(id);
    assert.equal((await phone.next('turn_completed')).stopReason, 'cancelled');
    setAgyBehavior({});
    assert.deepEqual((await stopped).body, { ok: true, sessionId: id, cancelled: true });
    assert.equal((await waiting).body.queued, true);
    assert.equal((await live(id)).running, false);
    assert.deepEqual(await queued(id), ['behind it']);
    assert.deepEqual(promptsSeen(), []);
    assert.equal((await daemon.post(`/api/sessions/${id}/cancel`)).body.ok, false, 'nothing is left to stop');

    await prompt(id, 'wanted');
    await phone.next('turn_completed', (e) => e.finalText === 'echo:behind it');
    assert.deepEqual(promptsSeen(), ['wanted', 'behind it']);
  });

  test('a prompt sent right after the stop is a turn of its own', async () => {
    const id = addConversation({ cwd: home });
    setAgyBehavior({ 'session/resume': { hold: true } });
    const stopped = prompt(id, 'unwanted');
    await waitFor(() => rpcCount('session/resume') === 1, 'the resume');
    await cancel(id);
    const wanted = prompt(id, 'wanted');
    setAgyBehavior({});
    assert.deepEqual((await wanted).body, { ok: true, sessionId: id });
    assert.equal((await stopped).body.cancelled, true);
    await phone.next('turn_completed', (e) => e.finalText === 'echo:wanted');
    assert.deepEqual(promptsSeen(), ['wanted']);
  });

  test('while the model changes, for a new prompt and for the queue', async () => {
    const id = await createSession();
    await prompt(id, 'SLOW');
    await prompt(id, 'precious', { modelId: 'model-b' });
    setAgyBehavior({ 'session/set_model': { hold: true } });
    await daemon.post(`/api/sessions/${id}/queue-send-now`);
    await waitFor(() => rpcCount('session/set_model') === 1, 'the queue to start');
    phone.events.length = 0;
    await cancel(id);
    setAgyBehavior({});
    assert.equal((await phone.next('turn_completed')).stopReason, 'cancelled');
    assert.deepEqual(await queued(id), ['precious'], 'the queued message is kept');

    await daemon.post(`/api/sessions/${id}/config`, { modelId: 'model-a' });
    setAgyBehavior({ 'session/set_model': { hold: true } });
    const stopped = prompt(id, 'unwanted', { modelId: 'model-b' });
    await waitFor(() => rpcCount('session/set_model') === 3, 'the prompt to start');
    await cancel(id);
    setAgyBehavior({});
    assert.equal((await stopped).body.cancelled, true);
    assert.equal((await live(id)).running, false);
    assert.deepEqual(promptsSeen(), ['SLOW']);
  });
});

describe('agent processes', () => {
  test('simultaneous prompts share one agent (O2)', async () => {
    const id = addConversation({ cwd: home });
    const results = await Promise.all(['SLOW', 'two', 'three'].map((t) => prompt(id, t)));
    assert.deepEqual(results.map((r) => r.status), [202, 202, 202]);
    // The daemon answers before the agent has read its prompt
    await waitFor(() => rpcCount('session/prompt') > 0, 'the first prompt to arrive');
    assert.equal(rpcCount('session/prompt'), 1);
    assert.equal(agyLog('start').length, 1);
  });

  test('a failed creation leaves no process behind (O3)', async () => {
    setAgyBehavior({ 'session/new': 'not signed in' });
    const res = await daemon.post('/api/sessions', { cwd: home });
    assert.match(res.body.error, /not signed in/);
    assert.equal((await daemon.post('/api/sessions', { cwd: home, modelId: 'broken-model' })).status, 500);
    await waitFor(() => liveAgents().length === 0, 'agents to exit');
    assert.equal(agyLog('start').length, 2);
  });

  test('a missing folder is refused instead of falling back to home (O4)', async () => {
    const gone = path.join(home, 'gone');
    for (const cwd of [gone, '', undefined]) assert.equal((await daemon.post('/api/sessions', { cwd })).status, 400);
    const id = addConversation({ cwd: gone });
    const res = await prompt(id, 'hello');
    assert.equal(res.status, 400);
    assert.match(res.body.error, /gone/);
    assert.equal(agyLog('start').length, 0);
  });

  test('a missing agy binary is an error response, not a crash (Y5)', async () => {
    const { PATH } = process.env;
    process.env.PATH = path.join(home, 'nothing-here');
    try {
      const res = await daemon.post('/api/sessions', { cwd: home });
      assert.ok(res.status >= 500);
      assert.match(res.body.error, /agy/);
    } finally {
      process.env.PATH = PATH;
    }
    assert.equal((await daemon.get('/healthz')).status, 200);
  });

  test('deleting stops the running agent first (O6)', async () => {
    const id = await createSession();
    await prompt(id, 'SLOW');
    assert.equal((await daemon.del(`/api/sessions/${id}`)).status, 200);
    assert.equal(liveAgents().length, 0);
    const deletion = agyLog('conversations')[0];
    assert.ok(deletion.args.includes(id));
    assert.ok(agyLog().findIndex((e) => e.event === 'exit') < agyLog().findIndex((e) => e.event === 'conversations'));
  });

  test('deleting takes the files of a session and of all its subagents along, and nothing else', async (t) => {
    const id = addConversation();
    const child = addConversation({ parentId: id });
    const grandchild = addConversation({ parentId: child });
    const linked = addConversation({ parentId: id });
    const other = addConversation();
    for (const each of [id, child, grandchild, other]) appendSteps(each, [{ step_index: 0, type: 'USER_INPUT', content: 'private' }]);
    const elsewhere = fs.mkdtempSync(path.join(home, 'elsewhere-'));
    fs.writeFileSync(path.join(elsewhere, 'mine.txt'), 'x');
    fs.symlinkSync(elsewhere, path.join(AGY_BRAIN_DIR, linked));
    const kept = () => [id, child, grandchild, linked, other].filter((each) => fs.existsSync(path.join(AGY_BRAIN_DIR, each)));

    setAgyBehavior({ clean: 'database is locked' });
    t.mock.method(console, 'error', () => {});
    assert.equal((await daemon.del(`/api/sessions/${id}`)).status, 500);
    assert.equal(kept().length, 5, 'agy still has the session, so its files stay');

    setAgyBehavior({});
    assert.equal((await daemon.del(`/api/sessions/${id}`)).status, 200);
    assert.deepEqual(kept(), [other]);
    assert.ok(fs.existsSync(path.join(elsewhere, 'mine.txt')), 'links are not followed');
  });

  test('only real conversation ids reach the agy command line (O6)', async () => {
    for (const bad of ['-y', '--all', '..', 'abc']) {
      assert.equal((await daemon.del(`/api/sessions/${bad}`)).status, 404);
      assert.equal((await daemon.post(`/api/sessions/${bad}/prompt`, { text: 'x' })).status, 404);
    }
    assert.deepEqual(agyLog(), []);
  });
});

describe('a session of the phone whose agent was let go because it was idle', () => {
  const settingsPath = path.join(AGY_DATA_DIR, 'settings.json');
  const listed = async (id) => (await daemon.get('/api/sessions?limit=200')).body.sessions.find((s) => s.id === id);
  const modesSet = () => agyLog('rpc').filter((e) => e.method === 'session/set_mode').map((e) => e.params.modeId);
  let idleTimeoutMs;

  /** Lets the real timer run out. */
  async function becomeIdle(id) {
    await waitFor(() => !daemon.bridge.acp.sessions.has(id), 'the agent to be let go');
    await waitFor(() => liveAgents().length === 0, 'the agent to exit');
  }

  beforeEach(() => {
    ({ idleTimeoutMs } = daemon.bridge.acp);
    daemon.bridge.acp.idleTimeoutMs = 50;
    // With this setting, a session without a known mode counts as "auto"
    fs.writeFileSync(settingsPath, JSON.stringify({ toolPermission: 'always-proceed' }));
  });
  afterEach(() => {
    daemon.bridge.acp.idleTimeoutMs = idleTimeoutMs;
    fs.rmSync(settingsPath, { force: true });
  });

  test('keeps the mode it was created in, also after it was archived', async () => {
    const id = await createSession({ modeId: 'default' });
    addConversation({ id });
    await becomeIdle(id);
    assert.equal((await live(id)).currentModeId, 'default');
    await daemon.post(`/api/sessions/${id}/archive`);
    await daemon.post(`/api/sessions/${id}/unarchive`);
    assert.equal((await live(id)).currentModeId, 'default');
    assert.deepEqual(new SessionModes(path.join(CONFIG_DIR, 'modes.json')).get(id), 'default', 'also after a restart of the daemon');
    assert.equal((await live(addConversation())).currentModeId, 'auto', 'any other session follows the setting');
  });

  test('is opened again in the mode that was chosen last, however that happens', async () => {
    const id = addConversation();
    assert.equal((await daemon.post(`/api/sessions/${id}/config`, { modeId: 'plan' })).status, 200);
    await becomeIdle(id);
    // An answer from a notification does not name a mode
    for (const reopen of [() => prompt(id, 'hi'), () => daemon.post(`/api/sessions/${id}/attach`), () => daemon.post(`/api/sessions/${id}/config`, { modelId: 'model-b' })]) {
      const before = modesSet().length;
      assert.ok((await reopen()).status < 300);
      assert.equal((await live(id)).currentModeId, 'plan');
      assert.deepEqual(modesSet().slice(before), ['plan']);
      await becomeIdle(id);
    }
    await daemon.del(`/api/sessions/${id}`);
    assert.equal(new SessionModes(path.join(CONFIG_DIR, 'modes.json')).get(id), '', 'a deleted session is forgotten');
  });

  test('stays among the active ones until it is archived', async () => {
    const created = await createSession();
    addConversation({ id: created });
    const prompted = addConversation();
    assert.equal((await listed(prompted)).isActive, false);
    assert.equal((await prompt(prompted, 'hi')).status, 202);
    for (const id of [created, prompted]) {
      await becomeIdle(id);
      assert.equal((await listed(id)).isActive, true);
      assert.ok(JSON.parse(fs.readFileSync(path.join(CONFIG_DIR, 'unarchived.json'), 'utf8')).includes(id));
      await daemon.post(`/api/sessions/${id}/archive`);
      assert.equal((await listed(id)).isActive, false);
    }
    assert.equal((await prompt(prompted, 'FAIL')).status, 202, 'a new message brings it back');
    assert.equal((await listed(prompted)).isActive, true);
  });
});

test('the phone is told when agy asks for no approval in any mode', async (t) => {
  const settingsPath = path.join(AGY_DATA_DIR, 'settings.json');
  t.after(() => fs.rmSync(settingsPath, { force: true }));
  const isAlways = async () => (await daemon.get('/api/status')).body.alwaysProceed;
  assert.equal(await isAlways(), false);
  for (const [settings, expected] of [['{"toolPermission":"always-proceed"}', true], ['{"toolPermission":"request-review"}', false], ['{', false]]) {
    fs.writeFileSync(settingsPath, settings);
    assert.equal(await isAlways(), expected, settings);
  }
});

test('the session list names how many there are', async () => {
  const cwd = path.join(home, 'many');
  for (let i = 0; i < 3; i++) addConversation({ cwd });
  const { sessions, counts } = (await daemon.get(`/api/sessions?limit=2&workspace=${encodeURIComponent(cwd)}`)).body;
  assert.deepEqual([sessions.length, counts], [2, { all: 3, active: 0 }]);
});

describe('bypass mode (Y3)', () => {
  const isBypassing = () => liveAgents().map((a) => a.args.includes('--dangerously-skip-permissions'));
  const setMode = (id, modeId) => daemon.post(`/api/sessions/${id}/config`, { modeId });

  test('leaving it replaces the ungated process', async () => {
    const id = await createSession({ modeId: 'bypass', modelId: 'model-b' });
    assert.deepEqual(isBypassing(), [true]);
    const res = await setMode(id, 'default');
    assert.equal(res.body.state.currentModeId, 'default');
    assert.equal(res.body.state.currentModelId, 'model-b', 'the model survives the restart');
    assert.deepEqual(isBypassing(), [false]);
    await prompt(id, 'PERMISSIONS');
    await phone.next('permission_request');
  });

  test('cannot be toggled under a running turn, and says so', async () => {
    const id = await createSession({ modeId: 'bypass' });
    await prompt(id, 'SLOW');
    assert.equal((await setMode(id, 'default')).status, 409);
    assert.equal((await live(id)).currentModeId, 'bypass', 'the reported mode is the real one');
  });

  test('never stays ungated when the safer process cannot start', async () => {
    const id = await createSession({ modeId: 'bypass' });
    setAgyBehavior({ 'session/resume': 'resume failed' });
    assert.equal((await setMode(id, 'default')).status, 500);
    await waitFor(() => liveAgents().length === 0, 'agents to exit');
  });

  test('answers permission requests itself while bypassing', async () => {
    const id = await createSession({ modeId: 'bypass' });
    await prompt(id, 'PERMISSIONS');
    await phone.next('turn_completed');
    assert.equal(phone.of('permission_request').length, 0);
  });
});

describe('permissions and questions (Y6)', () => {
  test('keeps every permission request until it is answered', async () => {
    const id = await createSession();
    await prompt(id, 'PERMISSIONS');
    await waitFor(() => phone.of('permission_request').length === 2, 'both requests');
    const [first, second] = (await live(id)).pendingPermissions;
    assert.deepEqual([first, second].map((p) => [p.title, p.rawInput]), ['first', 'second'].map((c) => ['Run this command?', { CommandLine: c }]));

    assert.equal((await daemon.post(`/api/permissions/${first.requestId}`, { optionId: 'made-up' })).status, 400);
    assert.equal((await live(id)).pendingPermissions.length, 2);
    assert.equal((await daemon.post(`/api/permissions/${second.requestId}`, { optionId: 'no' })).status, 200);
    assert.deepEqual((await live(id)).pendingPermissions.map((p) => p.rawInput.CommandLine), ['first']);
    assert.equal((await daemon.post(`/api/permissions/${second.requestId}`, { optionId: 'yes' })).status, 404, 'no double answer');
    await daemon.post(`/api/permissions/${first.requestId}`, { optionId: 'yes' });
    await phone.next('turn_completed');
    assert.deepEqual(agyLog('permission-answers')[0].answers.map((a) => a.outcome.optionId), ['yes', 'no']);
  });

  test('cancelling a turn answers and clears outstanding requests', async () => {
    const id = await createSession();
    await prompt(id, 'PERMISSIONS');
    await waitFor(() => phone.of('permission_request').length === 2, 'both requests');
    await daemon.post(`/api/sessions/${id}/cancel`);
    await phone.next('turn_completed');
    assert.deepEqual(agyLog('permission-answers')[0].answers.map((a) => a.outcome.outcome), ['cancelled', 'cancelled']);
    assert.deepEqual((await live(id)).pendingPermissions, []);
  });

  test('shows simultaneous questions one after the other', async () => {
    const id = await createSession();
    await prompt(id, 'QUESTIONS');
    const answer = (requestId, value) => daemon.post(`/api/sessions/${id}/question-answer`, {
      requestId, answers: [{ key: 'choice', selectedValues: [value], selectedIndices: [0] }],
    });
    const first = await phone.next('question_request');
    await answer(first.question.requestId, 'a');
    const second = await phone.next('question_request', (e) => e.question.requestId !== first.question.requestId);
    await answer(second.question.requestId, 'b');
    await phone.next('turn_completed');
    assert.deepEqual(agyLog('question-answers')[0].answers.map((a) => a.content.choice), ['a', 'b']);
  });
});

test('answers reach the agent as the values its schema defines, not as their labels', async () => {
  const environments = { oneOf: [{ const: 'prod-1', title: 'Production' }, { const: 'st-1', title: 'Staging' }] };
  setAgyBehavior({
    schema: {
      properties: {
        env: { type: 'string', ...environments }, sure: { type: 'boolean' }, count: { type: 'integer' },
        size: { enum: [1, 2] }, all: { type: 'array', items: { anyOf: environments.oneOf } }, note: { type: 'string' },
      },
    },
  });
  const id = await createSession();
  await prompt(id, 'SCHEMA');
  const { question } = await phone.next('question_request');
  assert.deepEqual(question.questions.map((q) => q.options), [
    ['Production', 'Staging'], ['true', 'false'], [], ['1', '2'], ['Production', 'Staging'], [],
  ]);
  const selected = (key, ...selectedValues) => ({ key, selectedValues });
  await daemon.post(`/api/sessions/${id}/question-answer`, {
    requestId: question.requestId,
    answers: [
      selected('env', 'Production'), selected('sure', 'false'), { key: 'count', customText: '3' }, selected('size', '2'),
      selected('all', 'Staging', 'Production'), { key: 'note', customText: '42' },
    ],
  });
  await phone.next('turn_completed');
  assert.deepEqual(agyLog('schema-answer')[0].answer.content, {
    env: 'prod-1', sure: false, count: 3, size: 2, all: ['st-1', 'prod-1'], note: '42',
  });
});

test('an own answer goes to the field that agy reads it from, which is no question of its own', async () => {
  const colours = { oneOf: [{ const: '1', title: 'Red' }, { const: '2', title: 'Blue' }] };
  const other = { type: 'string', title: 'Other' };
  setAgyBehavior({
    schema: {
      properties: {
        q1: { type: 'string', title: 'One?', ...colours }, q1_other: other,
        q2: { type: 'array', title: 'Some?', items: colours }, q2_other: other,
        q3: { type: 'string', title: 'Which?', ...colours }, q3_other: other,
      },
    },
  });
  const id = await createSession();
  await prompt(id, 'SCHEMA');
  const { question } = await phone.next('question_request');
  assert.deepEqual(question.questions.map((q) => q.question), ['One?', 'Some?', 'Which?']);
  await daemon.post(`/api/sessions/${id}/question-answer`, {
    requestId: question.requestId,
    answers: [
      { key: 'q1', customText: 'Purple' }, { key: 'q2', selectedValues: ['Blue'], customText: 'Pink' }, { key: 'q3', selectedValues: ['Red'] },
    ],
  });
  await phone.next('turn_completed');
  assert.deepEqual(agyLog('schema-answer').at(-1).answer.content, { q1_other: 'Purple', q2: ['2'], q2_other: 'Pink', q3: '1' });
});

describe('sessions open in a PC terminal', () => {
  let id;
  let terminal;
  const open = async (options) => {
    id = addConversation({ cwd: home, running: true });
    terminal = await openFakeTerminal(id, options);
  };
  afterEach(() => terminal?.close());

  const ask = (step) => appendSteps(id, [
    { step_index: step - 1, type: 'USER_INPUT', content: '<USER_REQUEST>go</USER_REQUEST>' },
    questionStep(step, [{ question: `Q${step}`, options: ['a', 'b', 'c'], is_multi_select: false }]),
  ]);
  const answer = (requestId, body) => daemon.post(`/api/sessions/${id}/question-answer`, { requestId, ...body });

  test('an answer is typed only for the question it was given to (Y4)', async () => {
    await open({ onKeys: ({ keys }) => { if (keys.at(-1) === '\r') setRunning(id, false); } });
    ask(2);
    const stale = (await live(id)).pendingQuestion;
    assert.ok(stale, 'question is visible');
    ask(12);
    const current = (await live(id)).pendingQuestion;
    assert.notEqual(current.requestId, stale.requestId);

    assert.equal((await answer(stale.requestId, { answers: [{ selectedIndices: [2] }] })).status, 409);
    assert.equal((await answer(stale.requestId, { cancelled: true })).status, 409);
    assert.equal((await answer(current.requestId, { answers: [{}] })).status, 400, 'nothing selected');
    assert.deepEqual(terminal.keys, [], 'no blind keystrokes');

    assert.equal((await answer(current.requestId, { answers: [{ selectedIndices: [2] }] })).status, 200);
    assert.deepEqual(terminal.keys, ['\x1b[A', '\x1b[A', '\x1b[A', '\x1b[B', '\x1b[B', '\r']);
  });

  test('reports an answer the terminal never accepted', async () => {
    await open();
    ask(2);
    const { requestId } = (await live(id)).pendingQuestion;
    assert.equal((await answer(requestId, { answers: [{ selectedIndices: [0] }] })).status, 409);
    assert.deepEqual(terminal.keys.filter((k) => k === '\r'), ['\r'], 'and does not keep pressing Enter');
  });

  test('prompts go to the terminal and never start a second agent (O2)', async () => {
    await open();
    const long = 'ş'.repeat(80_000);
    const res = await prompt(id, long);
    assert.equal(res.body.via, 'terminal');
    assert.deepEqual(terminal.prompts, [long]);
    for (const action of ['config', 'attach']) {
      assert.equal((await daemon.post(`/api/sessions/${id}/${action}`, { modeId: 'auto' })).status, 409);
    }
    assert.equal((await daemon.del(`/api/sessions/${id}`)).status, 409);
    assert.deepEqual(agyLog('start'), []);
  });

  test('an unknown queue entry presses no keys (O5)', async () => {
    await open();
    for (const text of ['one', 'two']) await prompt(id, text);
    terminal.prompts.length = 0;
    terminal.queuedMessages = ['one', 'two'];
    const remove = (body) => daemon.post(`/api/sessions/${id}/queue-remove`, body);
    assert.equal((await remove({ id: 'tui-0', text: 'zero' })).status, 409);
    assert.deepEqual(terminal.keys, []);
    assert.equal((await remove({ id: 'tui-0', text: 'two' })).body.removedText, 'two');
    assert.deepEqual(terminal.prompts, ['one'], 'the rest is queued again');
  });

  test('an empty queue presses no keys (O5)', async () => {
    await open();
    assert.equal((await daemon.post(`/api/sessions/${id}/queue-remove`, { id: 'tui-0', text: 'x' })).status, 409);
    assert.equal((await daemon.post(`/api/sessions/${id}/queue-send-now`)).status, 409);
    assert.deepEqual(terminal.keys, []);
  });
});

test('the phone hears of sessions that change at the PC, but not of every step', async (t) => {
  const changes = () => phone.of('sessions_changed').length;
  await sleep(2500); // The first look only remembers the list
  const before = changes();
  const id = addConversation({ cwd: home, title: 'Started at the PC' });
  await waitFor(() => changes() === before + 1, 'the new session');
  setRunning(id, true);
  await waitFor(() => changes() === before + 2, 'the running session');
  const terminal = await openFakeTerminal(id);
  t.after(() => terminal.close());
  await waitFor(() => changes() === before + 3, 'the terminal');
  appendSteps(id, [{ step_index: 1, type: 'PLANNER_RESPONSE', content: 'working' }]);
  await sleep(2500);
  assert.equal(changes(), before + 3);
});

const TURNS_FILE = path.join(CONFIG_DIR, 'turns.json');

describe('a turn that agy could not finish', () => {
  // agy never takes "running" back when it is killed
  const statusOf = async (id) => (await daemon.get('/api/sessions')).body.sessions.find((s) => s.id === id)?.status;
  const touch = (id, msAgo) => {
    const db = new DatabaseSync(AGY_DB_PATH);
    db.prepare('UPDATE conversation_summaries SET last_modified_time = ? WHERE conversation_id = ?')
      .run(new Date(Date.now() - msAgo).toISOString(), id);
    db.close();
  };

  test('is over as soon as its agent has died', async () => {
    const id = addConversation({ cwd: home });
    await prompt(id, 'SLOW');
    setRunning(id, true);
    assert.equal(await statusOf(id), 'running');
    process.kill(agyLog('start').at(-1).pid, 'SIGKILL');
    await phone.next('turn_error');
    assert.equal(await statusOf(id), 'idle');
    assert.equal((await live(id)).running, false);
    assert.equal(new OwnTurns(TURNS_FILE).has(id), true, 'and a later daemon knows it, too');
  });

  test('is over after a crash of the daemon, but not while a terminal runs it', async (t) => {
    const id = addConversation({ cwd: home });
    await prompt(id, 'SLOW');
    assert.equal(JSON.parse(fs.readFileSync(TURNS_FILE, 'utf8')).at(-1), id, 'remembered on disk while it runs');
    assert.equal(new OwnTurns(TURNS_FILE).has(id), true, 'and known to the next daemon');
    await daemon.post(`/api/sessions/${id}/cancel`);
    await phone.next('turn_completed');
    assert.equal(JSON.parse(fs.readFileSync(TURNS_FILE, 'utf8')).includes(id), false);

    await daemon.bridge.acp.close(id);
    setRunning(id, true);
    assert.equal(await statusOf(id), 'idle');
    const terminal = await openFakeTerminal(id);
    t.after(() => terminal.close());
    await waitFor(async () => await statusOf(id) === 'running', 'the terminal to be noticed');
  });

  test('of another program is over once it has been silent for long', async () => {
    const id = addConversation({ cwd: home, running: true });
    touch(id, 5 * 60_000);
    assert.equal(await statusOf(id), 'running', 'a long tool call');
    touch(id, 11 * 60_000);
    assert.equal(await statusOf(id), 'idle');
  });
});

test('a locked conversation database is a temporary error, not a crash (Y5)', async () => {
  const id = addConversation({ cwd: home });
  phone.ws.send(JSON.stringify({ type: 'watch', sessionId: id }));
  const blocker = new DatabaseSync(AGY_DB_PATH);
  blocker.exec('BEGIN EXCLUSIVE');
  try {
    assert.equal((await daemon.get('/api/sessions')).status, 503);
    await sleep(700); // The watcher ticks meanwhile
  } finally {
    blocker.exec('ROLLBACK');
    blocker.close();
  }
  assert.equal((await daemon.get('/api/sessions')).status, 200);
});

test('unknown sessions do not break the detail view', async () => {
  const res = await daemon.get(`/api/sessions/${crypto.randomUUID()}`);
  assert.equal(res.status, 200);
  assert.ok(fs.existsSync(home));
});
