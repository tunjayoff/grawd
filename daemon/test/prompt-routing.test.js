import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { after, afterEach, beforeEach, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import {
  addConversation, agyLog, appendSteps, createDatabase, openFakeTerminal, questionStep, resetAgy, setAgyBehavior, setRunning,
  startDaemon, waitFor,
} from './helpers/harness.js';

const { TerminalBridge } = await import('../src/terminal-bridge.js');

const IMAGE = { data: 'aGk=', mimeType: 'image/png' };
let scan; // what the process scan reports, a promise of it, or a function that returns one
let scans = 0;
let terminal;
let id;

createDatabase();
const daemon = await startDaemon({ terminalBridge: new TerminalBridge({ scanLocks: async (options) => { scans++; return typeof scan === 'function' ? scan(options) : scan; } }) });
after(() => daemon.close());

const unknown = () => ({ locks: new Map(), complete: false });
const unbridged = () => ({ locks: new Map([[id, { pid: process.pid, cwd: home, cmdline: 'agy' }]]), complete: true });
const closed = () => ({ locks: new Map(), complete: true });

beforeEach(() => {
  resetAgy();
  id = addConversation({ cwd: home });
  scan = closed();
});
afterEach(async () => {
  await terminal?.close();
  terminal = null;
  await daemon.bridge.acp.close(id);
});

const post = (action, body) => daemon.post(`/api/sessions/${id}/${action}`, body);
const prompt = (body) => post('prompt', body);
const promptCount = () => agyLog('rpc').filter((e) => e.method === 'session/prompt').length;

// The daemon must never attach a second agy to a conversation that a terminal has, or may have, open
const attaching = {
  prompt: () => prompt({ text: 'hi' }),
  config: () => post('config', { modelId: 'model-b' }),
  attach: () => post('attach', {}),
  delete: () => daemon.del(`/api/sessions/${id}`),
};
for (const [name, act] of Object.entries(attaching)) {
  test(`${name} is refused while a terminal has, or may have, the session open`, async () => {
    scan = unknown();
    const undecided = await act();
    assert.equal(undecided.status, 503);
    assert.equal(undecided.body.code, 'terminal_state_unknown');
    scan = unbridged();
    assert.equal((await act()).status, 409);
    assert.deepEqual(agyLog(), []);
  });
}

test('a prompt goes to agy acp once no terminal has the session open', async () => {
  assert.equal((await prompt({ text: 'hi' })).status, 202);
  assert.equal(agyLog('start').length, 1);
});

test('a prompt can be stopped while the daemon still looks for a terminal', async () => {
  let finishScan;
  scan = new Promise((resolve) => { finishScan = () => resolve(closed()); });
  scans = 0;
  const stopped = prompt({ text: 'unwanted' });
  await waitFor(() => scans > 0, 'the scan');
  const cancelled = post('cancel');
  await sleep(100); // Both now wait for the same scan
  finishScan();
  const results = [(await cancelled).body.ok, (await stopped).body.cancelled];
  assert.deepEqual(results, [true, true]);
  assert.equal((await post('cancel')).body.ok, false);
  assert.deepEqual(agyLog('rpc').filter((e) => e.method === 'session/prompt'), []);
});

test('a stop whose own lookup is slower than the prompt still stops the turn', async () => {
  setAgyBehavior({ 'session/resume': { hold: true } });
  await sleep(850); // Until the terminal list of the previous test is out of date
  scan = async ({ fresh }) => {
    await sleep(fresh ? 100 : 300);
    return closed();
  };
  const stopped = prompt({ text: 'unwanted' });
  assert.equal((await post('cancel')).body.ok, true);
  setAgyBehavior({});
  assert.equal((await stopped).body.cancelled, true);
  assert.deepEqual(agyLog('rpc').filter((e) => e.method === 'session/prompt'), []);
});

test('a prompt the live terminal does not take is reported, never handed to agy acp', async (t) => {
  t.mock.method(console, 'error', () => {});
  terminal = await openFakeTerminal(id);
  assert.equal((await prompt({ text: 'x'.repeat(8 * 1024 * 1024), images: [IMAGE] })).status, 413);
  assert.deepEqual([terminal.keys, terminal.prompts], [[], []], 'nothing is left in the input box');
  assert.equal((await prompt({ text: ' ' })).status, 400);

  terminal.reply = () => ({ ok: false, error: 'Malformed request' });
  assert.equal((await prompt({ text: 'hi' })).status, 502);
  assert.equal((await prompt({ text: 'hi', images: [IMAGE] })).status, 502);
  terminal.reply = () => null; // never confirmed: runs into the socket timeout
  assert.equal((await prompt({ text: 'hi' })).status, 502);
  assert.deepEqual(agyLog('start'), []);
});

test('removing a queued message reports the ones that could not be queued again', async () => {
  setRunning(id, true); // Only a busy terminal queues
  terminal = await openFakeTerminal(id);
  const queueAll = async () => {
    for (const text of ['one', 'two', 'three']) await prompt({ text });
    terminal.prompts.length = 0;
  };
  await queueAll();
  const removed = await post('queue-remove', { text: 'one' });
  assert.deepEqual([removed.status, removed.body], [200, { ok: true, removedText: 'one' }]);
  assert.deepEqual(terminal.prompts, ['two', 'three']);

  // The terminal takes the keys, but refuses one of the messages
  await prompt({ text: 'one' });
  terminal.reply = (req) => ({ ok: req.text !== 'two' });
  const partial = await post('queue-remove', { text: 'one' });
  assert.equal(partial.status, 502);
  assert.match(partial.body.error, /one \| two$/, 'no text gets lost');
  assert.deepEqual([partial.body.code, partial.body.details], ['queue_restore_incomplete', { texts: ['one', 'two'] }]);

  // The queue could not even be cleared: queueing again would duplicate the messages
  terminal.reply = undefined;
  await prompt({ text: 'four' });
  terminal.prompts.length = 0;
  terminal.reply = () => ({ ok: false });
  assert.equal((await post('queue-remove', { text: 'three' })).status, 502);
  assert.deepEqual(terminal.prompts, []);
  assert.deepEqual((await queueTexts()), ['three', 'four']);
});

const queueTexts = async () => (await daemon.get(`/api/sessions/${id}`)).body.live.queuedMessages.map((q) => q.text);

test('messages queued from the phone return in full, with their images, when another one is removed', async () => {
  setRunning(id, true);
  terminal = await openFakeTerminal(id);
  const long = 'Refactor the parser\nbut do NOT touch the public API';
  for (const body of [{ text: 'drop' }, { text: long, images: [IMAGE] }, { text: `${'word '.repeat(40)}end` }]) await prompt(body);
  // What the TUI has room for
  terminal.queuedMessages = ['drop', 'Refactor the parser', `${'word '.repeat(12)}…`];
  assert.deepEqual(await queueTexts(), ['drop', long, `${'word '.repeat(40)}end`]);
  terminal.keys.length = 0;
  terminal.prompts.length = 0;
  assert.equal((await post('queue-remove', { text: 'drop' })).status, 200);
  assert.deepEqual(terminal.prompts, [long, `${'word '.repeat(40)}end`]);
  assert.equal(terminal.keys.filter((keys) => /mobile_\d+_0\.png/.test(keys)).length, 1, 'the image is attached again');
});

test('the terminal queue is left alone when the other messages are not known in full', async () => {
  setRunning(id, true);
  terminal = await openFakeTerminal(id);
  const refused = async () => {
    terminal.keys.length = 0;
    const res = await post('queue-remove', { text: 'mine' });
    assert.deepEqual([res.status, res.body.code, terminal.keys], [409, 'queue_not_restorable', []]);
  };
  await prompt({ text: 'mine' });
  terminal.queuedMessages = ['mine', 'typed on the PC'];
  await refused();
  // The bridge reports two equal messages once
  await prompt({ text: 'mine' });
  terminal.queuedMessages = ['mine'];
  await refused();
});

test('messages sent now stay visible until the terminal has passed them on', async () => {
  setRunning(id, true);
  terminal = await openFakeTerminal(id);
  await prompt({ text: 'urgent' });
  terminal.queuedMessages = ['urgent'];
  assert.equal((await post('queue-send-now')).status, 200);
  assert.deepEqual(terminal.keys, ['\x1bm']);
  const queue = async () => (await daemon.get(`/api/sessions/${id}`)).body.live.queuedMessages.map((q) => q.text);
  assert.deepEqual(await queue(), ['urgent']);
  terminal.queuedMessages = [];
  await waitFor(async () => (await queue()).length === 0, 'the empty queue'); // Terminal scans are reused for a moment
});

test('nothing is typed while the terminal shows a question or an approval', async () => {
  setRunning(id, true);
  terminal = await openFakeTerminal(id);
  await prompt({ text: 'queued' });
  terminal.prompts.length = 0;
  const refused = async (code) => {
    for (const act of [
      () => prompt({ text: 'wait', images: [IMAGE] }), () => post('queue-remove', { text: 'queued' }), () => post('queue-send-now'),
    ]) {
      const res = await act();
      assert.deepEqual([res.status, res.body.code], [409, code]);
    }
    assert.deepEqual([terminal.keys, terminal.prompts], [[], []]);
  };
  terminal.approvalOpen = true;
  await refused('terminal_approval_open');
  terminal.approvalOpen = false;
  appendSteps(id, [questionStep(1, [{ question: 'Delete it?', options: ['Yes', 'No'] }])]);
  await refused('terminal_question_open');
  // The dialog can also open after the daemon looked; the bridge then refuses by itself
  setRunning(id, false);
  terminal.reply = () => ({ ok: false, error: 'approval_open' });
  assert.equal((await prompt({ text: 'wait' })).body.code, 'terminal_approval_open');
});

describe('a repeated clientId', () => {
  const clientId = 'a1b2-C3';

  test('sends once to the terminal, in flight and afterwards', async () => {
    setRunning(id, true);
    terminal = await openFakeTerminal(id);
    const [first, second] = await Promise.all([prompt({ text: 'hi', clientId }), prompt({ text: 'hi', clientId })]);
    const third = await prompt({ text: 'hi', clientId });
    assert.equal(first.status, 202);
    for (const repeated of [second, third]) assert.deepEqual([repeated.status, repeated.body], [202, first.body]);
    assert.deepEqual(terminal.prompts, ['hi']);
    await prompt({ text: 'hi' });
    await prompt({ text: 'hi', clientId: 'other' });
    assert.equal(terminal.prompts.length, 3, 'without or with another id it is a new message');
  });

  test('starts one turn, and belongs to one session', async () => {
    const [first, second] = await Promise.all([prompt({ text: 'hi', clientId }), prompt({ text: 'hi', clientId })]);
    assert.deepEqual([first.body, second.body], [{ ok: true, sessionId: id }, { ok: true, sessionId: id }]);
    const other = addConversation({ cwd: home });
    await daemon.post(`/api/sessions/${other}/prompt`, { text: 'hi', clientId });
    await waitFor(() => promptCount() === 2, 'one turn in each session');
    await daemon.bridge.acp.close(other);
  });

  test('may be used again after a failure', async () => {
    setAgyBehavior({ 'session/resume': 'not now' });
    assert.equal((await prompt({ text: 'hi', clientId })).status, 500);
    setAgyBehavior({});
    assert.deepEqual((await prompt({ text: 'hi', clientId })).body, { ok: true, sessionId: id });
    await waitFor(() => promptCount() === 1, 'the turn');
  });

  test('may be used again after the turn was stopped before it started', async () => {
    setAgyBehavior({ 'session/resume': { hold: true } });
    const stopped = prompt({ text: 'hi', clientId });
    await waitFor(() => agyLog('rpc').some((e) => e.method === 'session/resume'), 'the resume');
    await post('cancel');
    setAgyBehavior({});
    assert.equal((await stopped).body.cancelled, true);
    assert.deepEqual((await prompt({ text: 'hi', clientId })).body, { ok: true, sessionId: id });
    await waitFor(() => promptCount() === 1, 'the turn');
  });

  test('must be a short plain string', async () => {
    for (const bad of ['', 'a b', 'x'.repeat(65), 5, {}]) {
      const res = await prompt({ text: 'hi', clientId: bad });
      assert.deepEqual([res.status, res.body.code], [400, 'invalid_client_id']);
    }
    assert.deepEqual(agyLog(), []);
  });
});
