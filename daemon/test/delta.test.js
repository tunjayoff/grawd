import './helpers/env.js';
import assert from 'node:assert/strict';
import { after, afterEach, before, beforeEach, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { DatabaseSync } from 'node:sqlite';
import {
  addConversation, appendSteps, createDatabase, openFakeTerminal, resetAgy, setRunning, startDaemon, waitFor,
} from './helpers/harness.js';

const { AGY_DB_PATH } = await import('../src/config.js');

let daemon;
let phone;
before(async () => {
  createDatabase();
  resetAgy();
  daemon = await startDaemon();
});
beforeEach(async () => { phone = await daemon.connect(); });
afterEach(() => phone.ws.terminate());
after(() => daemon.close());

const step = (i, content, extra = {}) => ({ step_index: i, type: 'PLANNER_RESPONSE', content, created_at: 't', ...extra });
const user = (i, text) => ({ step_index: i, type: 'USER_INPUT', source: 'USER_EXPLICIT', content: text, created_at: 't' });
const watch = (client, sessionId, extra = {}) => client.ws.send(JSON.stringify({ type: 'watch', sessionId, ...extra }));
const texts = (messages) => messages.map((m) => m.text);

/** What the app does with the events: a snapshot replaces, a delta applies only to the revision it is based on. */
function replay(events) {
  let state = null;
  for (const e of events) {
    if (e.type === 'transcript_updated') state = { rev: e.rev, messages: e.messages };
    if (e.type !== 'session_delta') continue;
    assert.equal(e.baseRev, state.rev);
    const byId = new Map(state.messages.map((m) => [m.id, m]));
    for (const id of e.payload.removedIds) assert.ok(byId.delete(id));
    for (const m of e.payload.upserts) byId.set(m.id, m);
    assert.equal(byId.size, e.payload.messageOrder.length);
    state = { rev: e.rev, messages: e.payload.messageOrder.map((id) => byId.get(id)) };
  }
  return state;
}

test('a delta watcher gets one snapshot, then only what changed', async () => {
  const id = addConversation({ title: 'Başlık', running: true });
  appendSteps(id, [user(1, 'go'), step(2, 'one'), step(3, 'run', { tool_calls: [{ name: 'run_command', args: { CommandLine: '"ls"' } }] })]);
  watch(phone, id, { delta: true });
  const snapshot = await phone.next('transcript_updated');
  assert.ok(Number.isInteger(snapshot.rev));
  assert.deepEqual(texts(snapshot.messages), ['go', 'one', 'run']);

  appendSteps(id, [{ step_index: 4, type: 'GENERIC', source: 'MODEL', content: 'files' }, step(5, 'two')]);
  const delta = await phone.next('session_delta');
  assert.deepEqual(Object.keys(delta), ['type', 'sessionId', 'baseRev', 'rev', 'payload']);
  assert.equal(delta.sessionId, id);
  assert.equal(delta.baseRev, snapshot.rev);
  assert.ok(delta.rev > delta.baseRev);
  const { payload } = delta;
  assert.deepEqual(texts(payload.upserts), ['run', 'two'], 'the finished tool call and the new reply');
  assert.deepEqual([payload.upserts[0].toolCalls[0].status, payload.upserts[0].toolCalls[0].output], ['completed', 'files']);
  assert.deepEqual(payload.removedIds, []);
  assert.equal(payload.messageOrder.length, 4);
  for (const key of [
    'title', 'status', 'isRunning', 'terminalState', 'terminalMode', 'liveStatus', 'queuedMessages', 'plan', 'backgroundTasks',
    'subagents', 'artifacts', 'pendingApproval', 'pendingQuestion', 'usage', 'currentModelId', 'currentModeId', 'hasError',
  ]) assert.ok(key in payload, key);
  assert.deepEqual([payload.sessionId, payload.rev, payload.title, payload.status], [id, delta.rev, 'Başlık', 'running']);

  setRunning(id, false);
  const idle = await phone.next('session_delta', (e) => e.payload.isRunning === false);
  assert.deepEqual([idle.payload.upserts, idle.payload.liveStatus], [[], '']);
  assert.equal(phone.of('transcript_updated').length, 1);

  const { body } = await daemon.get(`/api/sessions/${id}`);
  assert.deepEqual(replay(phone.events), { rev: body.rev, messages: body.messages }, 'both sides agree with a full read');
});

test('messages that leave the window are named', async () => {
  const id = addConversation({ running: true });
  appendSteps(id, Array.from({ length: 250 }, (_, i) => step(i, `r${i}`)));
  assert.equal((await daemon.get(`/api/sessions/${id}`)).body.hasEarlierMessages, false);
  watch(phone, id, { delta: true });
  const snapshot = await phone.next('transcript_updated');
  appendSteps(id, [step(250, 'r250'), step(251, 'r251')]);
  const { payload } = await phone.next('session_delta');
  assert.deepEqual(payload.removedIds, snapshot.messages.slice(0, 2).map((m) => m.id));
  assert.deepEqual(texts(payload.upserts), ['r250', 'r251']);
  assert.ok(JSON.stringify(payload).length < JSON.stringify(snapshot).length / 4);
  const { body } = await daemon.get(`/api/sessions/${id}`);
  assert.equal(body.hasEarlierMessages, true);
});

test('a client that already holds the current revision skips the snapshot', async () => {
  const id = addConversation({ running: true });
  appendSteps(id, [step(1, 'one')]);
  const { body } = await daemon.get(`/api/sessions/${id}`);
  watch(phone, id, { delta: true, rev: body.rev });
  // A read that starts after the daemon has seen the request also finishes after it
  phone.ws.send(JSON.stringify({ type: 'ping' }));
  await phone.next('pong');
  await daemon.get(`/api/sessions/${id}`);
  assert.equal(phone.of('transcript_updated').length, 0);
  appendSteps(id, [step(2, 'two')]);
  assert.equal((await phone.next('session_delta')).baseRev, body.rev);

  const late = await daemon.connect();
  watch(late, id, { delta: true, rev: body.rev });
  assert.deepEqual(texts((await late.next('transcript_updated')).messages), ['one', 'two'], 'an outdated one gets everything');
  late.ws.terminate();
});

test('an HTTP read in between does not break the chain', async () => {
  const id = addConversation({ running: true });
  appendSteps(id, [step(1, 'one')]);
  watch(phone, id, { delta: true });
  await phone.next('transcript_updated');
  for (let i = 2; i < 8; i++) {
    appendSteps(id, [step(i, `n${i}`)]);
    await Promise.all([daemon.get(`/api/sessions/${id}`), daemon.get(`/api/sessions/${id}`), sleep(i * 40)]);
  }
  await waitFor(() => replay(phone.events).messages.length === 7, 'every message');
  assert.equal(phone.of('transcript_updated').length, 1);
});

test('a client that did not ask for deltas gets the same full updates as before', async () => {
  const id = addConversation({ running: true });
  appendSteps(id, [step(1, 'one')]);
  const modern = await daemon.connect();
  watch(modern, id, { delta: true });
  watch(phone, id);
  await modern.next('transcript_updated');
  assert.equal(phone.of('transcript_updated').length, 0, 'nothing until something changes');
  appendSteps(id, [step(2, 'two')]);
  const full = await phone.next('transcript_updated');
  assert.deepEqual(texts(full.messages), ['one', 'two']);
  assert.deepEqual(Object.keys(full), [
    'type', 'sessionId', 'messages', 'isRunning', 'plan', 'liveActivity', 'usage', 'subagents', 'backgroundTasks', 'artifacts',
    'queuedMessages', 'pendingQuestion',
  ]);
  await modern.next('session_delta');
  assert.equal(phone.of('session_delta').length, 0);

  watch(modern, id); // Changed its mind
  modern.events.length = 0;
  appendSteps(id, [step(3, 'three')]);
  assert.equal((await modern.next('transcript_updated')).rev, undefined);
  modern.ws.terminate();
});

test('unwatch ends the updates', async () => {
  const id = addConversation({ running: true });
  appendSteps(id, [step(1, 'one')]);
  watch(phone, id, { delta: true });
  await phone.next('transcript_updated');
  phone.ws.send(JSON.stringify({ type: 'unwatch', sessionId: id }));
  phone.ws.send(JSON.stringify({ type: 'ping' }));
  await phone.next('pong');
  appendSteps(id, [step(2, 'two')]);
  await sleep(900);
  assert.equal(phone.of('session_delta').length, 0);
});

test('a snapshot that could not be read follows with the next change', async (t) => {
  t.mock.method(console, 'error', () => {});
  const id = addConversation({ running: true });
  appendSteps(id, [step(1, 'one')]);
  const blocker = new DatabaseSync(AGY_DB_PATH);
  blocker.exec('BEGIN EXCLUSIVE');
  watch(phone, id, { delta: true });
  phone.ws.send(JSON.stringify({ type: 'ping' }));
  await phone.next('pong');
  await sleep(1200);
  blocker.exec('ROLLBACK');
  blocker.close();
  appendSteps(id, [step(2, 'two')]);
  assert.deepEqual(texts((await phone.next('transcript_updated')).messages), ['one', 'two']);
});

test('the terminal state is part of the snapshot', async () => {
  const id = addConversation({ running: true });
  const terminal = await openFakeTerminal(id, { queuedMessages: ['later'] });
  try {
    await sleep(900); // The list of open terminals is reused for 800 ms
    watch(phone, id, { delta: true });
    const snapshot = await phone.next('transcript_updated');
    assert.equal(snapshot.terminalState, 'synced');
    assert.deepEqual(snapshot.queuedMessages.map((q) => q.text), ['later']);
  } finally {
    await terminal.close();
  }
});

test('large WebSocket messages are compressed', async () => {
  const id = addConversation();
  appendSteps(id, [step(1, 'tekrar '.repeat(20_000))]);
  assert.match(phone.ws.extensions, /permessage-deflate/);
  const before = phone.ws._socket.bytesRead;
  watch(phone, id, { delta: true });
  const snapshot = await phone.next('transcript_updated');
  assert.ok(snapshot.messages[0].text.length > 100_000);
  assert.ok(phone.ws._socket.bytesRead - before < 20_000);
});
