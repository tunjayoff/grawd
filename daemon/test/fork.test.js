import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { after, afterEach, before, beforeEach, describe, test } from 'node:test';
import { writeConversation } from './helpers/agy-files.js';
import {
  addConversation, agyLog, appendSteps, createDatabase, liveAgents, openFakeTerminal, resetAgy, setAgyBehavior, setRunning, startDaemon,
  stepsDbPath, transcriptPath, waitFor,
} from './helpers/harness.js';

const { AGY_BRAIN_DIR, AGY_CONVERSATIONS_DIR } = await import('../src/config.js');
const { isForkVersion } = await import('../src/acp-manager.js');
const { readLineage } = await import('../src/lineage.js');
const store = await import('../src/store.js');

let daemon;
before(async () => {
  createDatabase();
  daemon = await startDaemon();
});
after(() => daemon.close());
beforeEach(() => resetAgy());

const START = Date.parse('2026-12-25T10:00:00Z');
/** Times are given in seconds from the start of a test. */
const at = (seconds) => START + seconds * 1000;
const stamp = (seconds) => new Date(at(seconds)).toISOString().replace('.000', '');
const user = (i, text, seconds = i) => ({
  step_index: i, type: 'USER_INPUT', source: 'USER_EXPLICIT', content: `<USER_REQUEST>${text}</USER_REQUEST>`, created_at: stamp(seconds),
});
const reply = (i, text, seconds = i) => ({ step_index: i, type: 'PLANNER_RESPONSE', content: text, created_at: stamp(seconds) });
const self = (id, lastStep) => ({ conversationId: id, lastStep });

const texts = (messages) => messages.map((m) => m.text);
const shown = (id) => texts(store.readTranscriptMessages(id, { isRunning: false }));
/** Everything the phone can load, the way it does that. */
function readAll(id) {
  const all = store.readTranscriptMessages(id, { isRunning: false });
  for (let hasMore = store.hasEarlierMessages(id); hasMore;) {
    const page = store.readEarlierMessages(id, all[0].id);
    assert.ok(page.messages.length > 0 || !page.hasEarlierMessages, 'an empty page is the last one');
    all.unshift(...page.messages);
    hasMore = page.hasEarlierMessages;
  }
  assert.equal(new Set(all.map((m) => m.id)).size, all.length, 'every id is unique');
  return all;
}

/** A conversation with its transcript and its database. */
function conversation(steps, { id = addConversation({ cwd: home }), ...origin } = {}) {
  if (steps.length > 0) appendSteps(id, steps);
  const own = steps.filter((step) => step.type === 'USER_INPUT').map((step) => step.step_index);
  const stepCount = Math.max(-1, ...steps.map((step) => step.step_index)) + 1;
  writeConversation(AGY_CONVERSATIONS_DIR, id, { stepCount, prompts: own, createdAt: at(0), ...origin });
  return id;
}
const threeTurns = () => conversation([
  user(0, 'one'), reply(1, 'r1'), user(2, 'two'), reply(3, 'r3'), user(4, 'three'), reply(5, 'r5'),
]);

describe('the history of a fork', () => {
  test('comes from its parent, up to the step it was forked at', () => {
    const parent = threeTurns();
    const fork = conversation([], { stepCount: 4, references: [self(parent, 3)], createdAt: at(10) });
    assert.deepEqual(shown(fork), ['one', 'r1', 'two', 'r3'], 'before its first own message');
    assert.equal(store.hasEarlierMessages(fork), false);
    appendSteps(fork, [user(4, 'elsewhere', 20), reply(5, 'own', 21)]);
    const messages = store.readTranscriptMessages(fork, { isRunning: false });
    assert.deepEqual(texts(messages), ['one', 'r1', 'two', 'r3', 'elsewhere', 'own']);
    assert.equal(messages[0].id, `step-0.${parent.slice(0, 8)}-0`);
    for (const { id } of messages) assert.match(id, /^step-.*-([0-9a-z]+)$/);
    assert.deepEqual(shown(parent), ['one', 'r1', 'two', 'r3', 'three', 'r5'], 'which has its own');
  });

  test('is not a rewind: those name the conversation itself', () => {
    const id = addConversation();
    conversation([user(0, 'one'), reply(1, 'r1'), user(2, 'two')], { id, references: [self(id, 1), self(id, 1)] });
    assert.equal(readLineage(id).length, 1);
    assert.equal(store.getForkParent(id), null);
  });

  test('of a rewound parent: agy copies the references of the parent into the fork', () => {
    const parent = addConversation();
    conversation([user(0, 'one'), reply(1, 'r1'), user(2, 'gone'), reply(3, 'gone too'), user(2, 'two', 6), reply(3, 'r3', 7)], {
      id: parent, references: [self(parent, 1)],
    });
    // Seen from the fork, the rewind of its parent looks like a fork at step 1
    const fork = conversation([], { stepCount: 4, references: [self(parent, 1), self(parent, 3)], createdAt: at(10) });
    assert.deepEqual(shown(fork), ['one', 'r1', 'two', 'r3']);
  });

  test('stays as it was when the parent goes on, or is rewound and uses the same steps again', () => {
    const parent = threeTurns();
    const fork = conversation([user(6, 'mine', 30)], { stepCount: 7, references: [self(parent, 5)], createdAt: at(10) });
    const expected = ['one', 'r1', 'two', 'r3', 'three', 'r5', 'mine'];
    assert.deepEqual(shown(fork), expected);
    appendSteps(parent, [user(6, 'goes on', 40), reply(7, 'r7', 41), user(2, 'two again', 50), reply(3, 'another r3', 51)]);
    assert.deepEqual(shown(parent), ['one', 'r1', 'two again', 'another r3']);
    store.forgetConversation(fork); // Nothing is remembered from before
    assert.deepEqual(shown(fork), expected);
  });

  test('goes through forks of forks', () => {
    const a = threeTurns();
    const b = conversation([user(4, 'b', 20), reply(5, 'rb', 21), user(6, 'b2', 22), reply(7, 'rb2', 23)], {
      stepCount: 8, references: [self(a, 3)], createdAt: at(10),
    });
    const c = conversation([user(6, 'c', 40)], { stepCount: 7, references: [self(a, 3), self(b, 5)], createdAt: at(30) });
    assert.deepEqual(shown(c), ['one', 'r1', 'two', 'r3', 'b', 'rb', 'c']);
    // Forked at a step that `c` has itself inherited; agy cuts the copied references down to it
    const d = conversation([user(2, 'd', 60)], { stepCount: 3, references: [self(a, 1), self(b, 1), self(c, 1)], createdAt: at(50) });
    assert.deepEqual(shown(d), ['one', 'r1', 'd']);
    // Should another version of agy not copy them, the parents know them as well
    const e = conversation([], { stepCount: 6, references: [self(b, 5)], createdAt: at(50) });
    assert.deepEqual(shown(e), ['one', 'r1', 'two', 'r3', 'b', 'rb']);
    assert.deepEqual([c, d, e].map(store.getForkParent), [b, c, b]);
  });

  test('ends where a rewind of the fork itself has gone back into it', () => {
    const parent = threeTurns();
    const fork = addConversation();
    conversation([user(4, 'mine', 20), user(2, 'back', 30)], {
      id: fork, stepCount: 3, references: [self(parent, 3), self(fork, 1)], createdAt: at(10),
    });
    assert.deepEqual(shown(fork), ['one', 'r1', 'back']);
  });

  test('survives circles and endless chains', () => {
    const [a, b] = [addConversation(), addConversation()];
    conversation([user(0, 'a')], { id: a, stepCount: 1, references: [self(b, 0)] });
    conversation([user(0, 'b')], { id: b, stepCount: 1, references: [self(a, 0)] });
    assert.deepEqual(readLineage(a).map((segment) => segment.conversationId), [a, b]);
    let last = threeTurns();
    for (let i = 0; i < 30; i++) last = conversation([], { stepCount: 4, references: [self(last, 3)], createdAt: at(10) });
    assert.equal(readLineage(last).length, 9);
    assert.deepEqual(shown(last), []);
  });

  test('is missing without its parent, or when agy describes that in an unknown way', () => {
    const parent = threeTurns();
    const fork = conversation([user(4, 'mine', 20)], { references: [self(parent, 3)], createdAt: at(10) });
    const inherited = store.readTranscriptMessages(fork, { isRunning: false })[1].id;
    fs.rmSync(path.join(AGY_BRAIN_DIR, parent), { recursive: true });
    fs.rmSync(stepsDbPath(parent));
    assert.deepEqual(shown(fork), ['mine']);
    assert.equal(store.hasEarlierMessages(fork), false);
    assert.equal(store.readEarlierMessages(fork, inherited), null);
    assert.equal(store.getForkParent(fork), parent);

    for (const data of ['', '\x00\x01', '\x12\xff\xff', '\x32\x03abc', '\x0b', '\xff'.repeat(40)].map((raw) => Buffer.from(raw, 'latin1'))) {
      const odd = conversation([user(4, 'mine', 20)], { references: [data] });
      assert.deepEqual(shown(odd), ['mine'], data.toString('hex'));
      assert.equal(store.getForkParent(odd), '');
    }
  });

  test('leaves nothing behind in the folder of agy', () => {
    const parent = threeTurns();
    const fork = conversation([], { stepCount: 4, references: [self(parent, 3)], createdAt: at(10) });
    const before = fs.readdirSync(AGY_CONVERSATIONS_DIR).sort();
    shown(fork);
    assert.deepEqual(fs.readdirSync(AGY_CONVERSATIONS_DIR).sort(), before);
  });

  test('is loaded page by page like that of any other session', async () => {
    const long = Array.from({ length: 700 }, (_, i) => (i === 0 ? user(0, 'the task') : reply(i, `r${i}`)));
    // What the parent has written since is passed over
    const parent = conversation([...long, ...Array.from({ length: 3000 }, (_, i) => reply(700 + i, 'x'.repeat(400), 5000 + i))]);
    const own = Array.from({ length: 300 }, (_, i) => reply(600 + i, `own ${i}`, 2000 + i));
    const fork = conversation(own, { references: [self(parent, 599)], createdAt: at(1000) });
    const expected = [...texts(long.slice(0, 600).map((s) => ({ text: s.content }))).with(0, 'the task'), ...own.map((s) => s.content)];
    const all = readAll(fork);
    assert.deepEqual(texts(all), expected);

    const jump = await store.readMessagesUntil(fork, all[700].id, all[10].id);
    assert.equal(jump.truncated, false);
    const ids = jump.messages.map((m) => m.id);
    assert.ok(ids.includes(all[10].id));
    assert.deepEqual(ids, all.slice(all.findIndex((m) => m.id === ids[0]), 700).map((m) => m.id), 'without a gap');
  });
});

describe('POST /api/sessions/:id/fork', () => {
  let phone;
  beforeEach(async () => {
    setAgyBehavior({});
    phone = await daemon.connect();
  });
  afterEach(async () => {
    phone.ws.terminate();
    for (const id of [...daemon.bridge.acp.sessions.keys()]) await daemon.bridge.acp.close(id);
  });

  const get = async (id) => (await daemon.get(`/api/sessions/${id}`)).body;
  const fork = (id, messageId, extra = {}) => daemon.post(`/api/sessions/${id}/fork`, { messageId, ...extra });
  const messageOf = async (id, text) => (await get(id)).messages.find((m) => m.text === text).id;
  const calls = (method) => agyLog('rpc').filter((e) => e.method === method);
  const refusal = async (response) => {
    const { status, body } = await response;
    return [status, body.code];
  };

  test('opens a session with everything before the message, whose text comes back', async () => {
    const id = threeTurns();
    const { status, body } = await fork(id, await messageOf(id, 'three'));
    assert.equal(status, 201, JSON.stringify(body));
    assert.equal(body.text, 'three');
    assert.deepEqual(calls('session/fork').map((e) => [e.params.sessionId, e.params.cwd, e.params._meta]), [
      [id, home, { jetbrains: { air: { fork: { messageId: 'step-3' } } } }],
    ]);
    const forked = body.session.sessionId;
    assert.notEqual(forked, id);
    await phone.next('session_created', (e) => e.session.sessionId === forked);
    const opened = await get(forked);
    assert.deepEqual(texts(opened.messages), ['one', 'r1', 'two', 'r3']);
    assert.deepEqual(opened.forkedFrom, { id, title: 'Test', exists: true });
    assert.equal((await get(id)).forkedFrom, null);
  });

  test('asks for as many approvals as its parent does', async () => {
    const id = threeTurns();
    const setMode = (modeId) => daemon.post(`/api/sessions/${id}/config`, { modeId });
    assert.equal((await setMode('plan')).status, 200);
    for (const text of ['three', 'one']) {
      const { body } = await fork(id, await messageOf(id, text));
      assert.equal(body.session.currentModeId, 'plan', text);
      await daemon.bridge.acp.close(body.session.sessionId);
      assert.equal((await get(body.session.sessionId)).live.currentModeId, 'plan', 'also once its agent is gone');
    }
    assert.equal((await setMode('bypass')).status, 200);
    assert.equal((await fork(id, await messageOf(id, 'three'))).body.session.currentModeId, 'default', 'but skips none by itself');
  });

  test('or with everything up to the end of its turn', async () => {
    const id = threeTurns();
    for (const text of ['one', 'r1']) {
      const { body } = await fork(id, await messageOf(id, text), { position: 'after' });
      assert.deepEqual(texts((await get(body.session.sessionId)).messages), ['one', 'r1'], text);
    }
    const { body } = await fork(id, await messageOf(id, 'three'), { position: 'after' });
    assert.equal((await get(body.session.sessionId)).messages.length, 6);
  });

  test('before the first message there is nothing to fork: a new session begins', async () => {
    const id = threeTurns();
    const { status, body } = await fork(id, await messageOf(id, 'one'));
    assert.deepEqual([status, body.text, body.session.cwd], [201, 'one', home]);
    assert.deepEqual([calls('session/fork').length, calls('session/new').length], [0, 1]);
    assert.equal((await get(body.session.sessionId)).forkedFrom, null);
  });

  test('a fork can be forked, also at a message that it has inherited', async () => {
    const id = threeTurns();
    const first = (await fork(id, await messageOf(id, 'three'))).body.session.sessionId;
    const { body } = await fork(first, await messageOf(first, 'two'));
    assert.equal(body.text, 'two');
    assert.deepEqual(texts((await get(body.session.sessionId)).messages), ['one', 'r1']);
    assert.equal((await get(body.session.sessionId)).forkedFrom.id, first);
  });

  test('a repeated request does not fork twice', async () => {
    const id = threeTurns();
    const messageId = await messageOf(id, 'two');
    const [first, again] = await Promise.all([1, 2].map(() => fork(id, messageId, { clientId: 'c-1' })));
    const late = await fork(id, messageId, { clientId: 'c-1' });
    assert.deepEqual([again.status, late.status], [201, 201]);
    assert.deepEqual([again, late].map((r) => r.body.session.sessionId), [first, first].map((r) => r.body.session.sessionId));
    assert.equal(calls('session/fork').length, 1);
    await fork(id, messageId, { clientId: 'c-2' });
    assert.equal(calls('session/fork').length, 2);
    assert.equal((await fork(id, messageId, { clientId: '../x' })).status, 400);
  });

  test('an agy that ignores where to fork is noticed, and its session removed', async () => {
    const id = threeTurns();
    const messageId = await messageOf(id, 'two');
    setAgyBehavior({ ignoresForkPoint: true });
    const files = fs.readdirSync(AGY_CONVERSATIONS_DIR).sort();
    assert.deepEqual(await refusal(fork(id, messageId, { clientId: 'c-3' })), [409, 'fork_mismatch']);
    assert.equal(liveAgents().length, 0, 'its agent is stopped');
    const [removal, ...others] = agyLog('conversations');
    assert.deepEqual(others, []);
    assert.ok(!removal.args.includes(id), 'never the session itself');
    assert.deepEqual(fs.readdirSync(AGY_CONVERSATIONS_DIR).sort(), files);
    assert.deepEqual(phone.of('session_created'), []);
    setAgyBehavior({});
    assert.equal((await fork(id, messageId, { clientId: 'c-3' })).status, 201, 'the same request may be tried again');
  });

  test('is refused by an agy that is too old for it or does not offer it', async () => {
    const id = threeTurns();
    // Let the startup `agy --version` cache settle before temporarily mocking an older agy
    await waitFor(async () => (await get(id)).actions.fork, 'the version of agy');
    const messageId = await messageOf(id, 'two');
    for (const behavior of [{ version: '1.5.27' }, { withoutFork: true }]) {
      setAgyBehavior(behavior);
      assert.deepEqual(await refusal(fork(id, messageId)), [409, 'fork_not_supported']);
    }
    assert.deepEqual([calls('session/fork').length, liveAgents().length], [0, 0]);
    const versions = { '1.5.28': true, '1.5.27': false, '1.6.0': true, '2.0.0-beta': true, '1.4.99': false, '0.9.30': false, '': false };
    for (const [version, expected] of Object.entries(versions)) assert.equal(isForkVersion(version), expected, version);
  });

  test('a message that is gone cannot be forked at', async () => {
    const id = threeTurns();
    const rewound = await messageOf(id, 'three');
    appendSteps(id, [user(2, 'two again', 20)]);
    for (const messageId of [rewound, 'step-2-zzz', 'step-7.deadbeef-0', 'nonsense', undefined]) {
      assert.deepEqual(await refusal(fork(id, messageId)), [409, 'fork_target_gone'], messageId);
    }
    // Rewound on the PC a moment ago: only agy knows
    const other = threeTurns();
    const messageId = await messageOf(other, 'three');
    writeConversation(AGY_CONVERSATIONS_DIR, other, { stepCount: 2 });
    assert.deepEqual(await refusal(fork(other, messageId)), [409, 'fork_target_gone']);
    assert.equal((await fork(id, await messageOf(id, 'r1'))).status, 400, 'not one of the user');
    assert.equal((await fork(id, rewound, { position: 'inside' })).status, 400);
  });

  test('waits for a running turn, wherever it runs', async () => {
    const id = threeTurns();
    const messageId = await messageOf(id, 'two');
    setRunning(id, true);
    assert.deepEqual(await refusal(fork(id, messageId)), [409, 'session_running']);
    setRunning(id, false);
    await daemon.post(`/api/sessions/${id}/prompt`, { text: 'SLOW' });
    assert.deepEqual(await refusal(fork(id, messageId)), [409, 'session_running']);
    await daemon.post(`/api/sessions/${id}/cancel`);
    await phone.next('turn_completed');
    assert.equal((await fork(id, messageId)).status, 201);
  });

  test('leaves a terminal alone that has the session open', async () => {
    const id = threeTurns();
    const terminal = await openFakeTerminal(id);
    try {
      assert.equal((await fork(id, await messageOf(id, 'two'))).status, 201);
      assert.deepEqual([terminal.keys, terminal.prompts], [[], []]);
    } finally {
      await terminal.close();
    }
  });

  test('is only offered where it works', async () => {
    const id = threeTurns();
    await waitFor(async () => (await get(id)).actions.fork, 'the version of agy');
    assert.equal((await get(id)).actions.rename, 'grawd');
    const { capabilities } = (await daemon.get('/api/status')).body;
    assert.deepEqual(capabilities, ['rename', 'fork', 'search', 'terminal_panel', 'stop_tasks', 'rewind', 'stage_attachments']);
  });

  test('a parent that has been deleted is still named, but cannot be opened', async () => {
    const gone = crypto.randomUUID();
    const id = conversation([user(4, 'mine', 20)], { references: [self(gone, 3)] });
    assert.deepEqual((await get(id)).forkedFrom, { id: gone, title: '', exists: false });
    assert.equal(fs.existsSync(transcriptPath(gone)), false);
  });
});
