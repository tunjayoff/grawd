import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { after, afterEach, beforeEach, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import {
  addConversation, agyLog, appendSteps, createDatabase, openFakeTerminal, questionStep, resetAgy, setAgyBehavior, setRunning,
  startDaemon, waitFor,
} from './helpers/harness.js';
import { PANELS } from './fixtures/panels.js';

const { AGY_BRAIN_DIR } = await import('../src/config.js');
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

test('images without text are sent with their names, because agy ignores Enter in an empty input box', async () => {
  terminal = await openFakeTerminal(id);
  const client = await daemon.connect();
  assert.equal((await prompt({ text: ' ', images: [{ ...IMAGE, name: 'Kedi 1.jpg' }, { ...IMAGE, name: '/etc/@b.png' }] })).status, 202);
  assert.deepEqual(terminal.prompts, ['Kedi 1.jpg, b.png']);
  assert.equal(terminal.keys.length, 2, 'one paste for each image, and no Enter of its own');
  for (const [i, keys] of terminal.keys.entries()) assert.match(keys, new RegExp(`^\\x1b\\[200~/.*/mobile_\\d+_${i}\\.png\\x1b\\[201~$`));
  const started = await client.next('turn_started');
  assert.deepEqual([started.userText, started.imageCount], ['Kedi 1.jpg, b.png', 2]);

  // Older apps do not tell the name
  terminal.prompts.length = 0;
  await prompt({ text: '', images: [IMAGE] });
  assert.match(terminal.prompts[0], /^mobile_\d+_0\.png$/);
  // What somebody has written stays as it is
  await prompt({ text: 'look', images: [{ ...IMAGE, name: 'a.png' }] });
  assert.equal(terminal.prompts[1], 'look');
  assert.deepEqual(agyLog('start'), []);
});

test('images without text can be taken off the queue of the terminal like any other message', async () => {
  setRunning(id, true);
  terminal = await openFakeTerminal(id);
  await prompt({ text: '', images: [{ ...IMAGE, name: 'a.png' }] });
  await prompt({ text: 'drop' });
  terminal.queuedMessages = ['a.png', 'drop'];
  assert.deepEqual(await queueTexts(), ['a.png', 'drop']);
  terminal.prompts.length = 0;
  assert.equal((await post('queue-remove', { text: 'drop' })).status, 200);
  assert.deepEqual(terminal.prompts, ['a.png']);
});

test('images without text reach agy acp without any', async () => {
  assert.equal((await prompt({ text: '', images: [{ ...IMAGE, name: 'a.png' }] })).status, 202);
  await waitFor(() => promptCount() === 1, 'the prompt');
  const sent = agyLog('rpc').find((e) => e.method === 'session/prompt');
  assert.ok(!JSON.stringify(sent).includes('a.png'));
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

describe('a panel in the terminal', () => {
  const RULE = '─'.repeat(60);
  const BOX = ['● Done', '', RULE, '>', RULE];
  const IDLE = [...BOX, '? for shortcuts            Model A'];
  const refused = async (code) => {
    for (const act of [
      () => prompt({ text: 'wait', images: [IMAGE] }), () => post('queue-remove', { text: 'queued' }), () => post('queue-send-now'),
      () => post('config', { modeId: 'plan' }),
    ]) {
      const res = await act();
      assert.deepEqual([res.status, res.body.code], [409, code], `${act}`);
    }
    assert.deepEqual([terminal.keys, terminal.prompts], [[], []]);
  };

  test('takes no prompt, also when the bridge is too old to know the panel', async () => {
    setRunning(id, true);
    terminal = await openFakeTerminal(id, { screen: IDLE });
    await prompt({ text: 'queued' });
    terminal.prompts.length = 0;
    for (const [title, keys] of Object.values(PANELS)) {
      terminal.screen = [...BOX, '', title, '', '> first', keys, ''];
      await refused('terminal_panel_open');
    }
    // A new bridge reports it as well, and the reason stays the same
    terminal.approvalOpen = true;
    await refused('terminal_panel_open');
    // An editor covers everything
    terminal.approvalOpen = false;
    terminal.screen = ['{', '}', '~', '~', '"keybindings.json" 2L, 4B'];
    await refused('terminal_panel_open');
    terminal.screen = IDLE;
    assert.equal((await prompt({ text: 'now' })).status, 202);
    assert.deepEqual(terminal.prompts, ['now']);
  });

  test('is told apart from an approval and a question', async () => {
    const options = ['> 1. Yes, run command', '  2. No, cancel', ''];
    terminal = await openFakeTerminal(id, { screen: ['Command', RULE, '', 'Requesting permission for:', '   ls', '', 'Run this command?', ...options, '  ↑/↓ Navigate · tab Amend'] });
    assert.equal((await prompt({ text: 'wait' })).body.code, 'terminal_approval_open');
    terminal.screen = [RULE, 'Question 1/1: Tea?', '> 1. Tea', '  2. Coffee', '  ↑/↓ Navigate · enter Select · esc Skip'];
    assert.equal((await prompt({ text: 'wait' })).body.code, 'terminal_approval_open');
    assert.deepEqual(terminal.prompts, []);
  });

  test('that opens right before the text is typed is reported by the bridge', async () => {
    terminal = await openFakeTerminal(id, { screen: IDLE });
    const [title, keys] = PANELS.rewind;
    terminal.reply = () => ({ ok: false, error: 'approval_open', screen: [...BOX, title, '> (current)', keys] });
    assert.equal((await prompt({ text: 'wait' })).body.code, 'terminal_panel_open');
    terminal.reply = () => ({ ok: false, error: 'approval_open', screen: ['> 1. Yes', '  2. No', '  ↑/↓ Navigate'] });
    assert.equal((await prompt({ text: 'wait' })).body.code, 'terminal_approval_open');
  });

  test('is not suspected in the middle of a redraw', async () => {
    terminal = await openFakeTerminal(id, { screen: ['● Done', '', RULE] });
    const sent = prompt({ text: 'hi' });
    await sleep(150);
    terminal.screen = IDLE;
    assert.equal((await sent).status, 202);
    assert.deepEqual(terminal.prompts, ['hi']);
  });
});

describe('unsent text in the terminal', () => {
  const RULE = '─'.repeat(110);
  const CHAT = ['─'.repeat(60), '> an earlier prompt', '  Reply.', ''];
  const box = (rows, status = '                              Model A') => [...CHAT, RULE, ...rows, RULE, status];
  const EMPTY = box(['>'], '? for shortcuts               Model A');

  test('is neither sent along with a message of the phone nor lost', async () => {
    terminal = await openFakeTerminal(id, { screen: EMPTY });
    const drafts = {
      typed: box(['> HALFDRAFT do not send']),
      'put there by a rewind': box(['> second message, taken back', '  with another line']),
      'a command': [...box(['> /mod'], '> /model  Set a model'), '', '  ↑/↓ Navigate · enter Select · tab Complete', 'esc to cancel    Model A'],
      'a shell command': box(['! ls'], ' activated bash mode · esc to cancel'),
    };
    for (const [name, screen] of Object.entries(drafts)) {
      terminal.screen = screen;
      const res = await prompt({ text: 'PHONEMSG', images: [IMAGE], clientId: 'same' });
      assert.deepEqual([res.status, res.body.code], [409, 'terminal_draft'], name);
    }
    assert.deepEqual([terminal.keys, terminal.prompts], [[], []]);
    assert.equal(fs.existsSync(path.join(AGY_BRAIN_DIR, id, '.user_uploaded')), false, 'no image is left behind');
    assert.equal((await post('cancel')).body.ok, false, 'and no turn is thought to be running');
    terminal.screen = EMPTY;
    assert.equal((await prompt({ text: 'PHONEMSG', clientId: 'same' })).status, 202);
    assert.deepEqual(terminal.prompts, ['PHONEMSG']);
  });

  test('is not taken for a hint in the empty box, also not while a turn is running', async () => {
    terminal = await openFakeTerminal(id, { screen: EMPTY });
    const hint = ['> Plan mode: research & plan only (shift+tab to cycle)'];
    terminal.screen = box(hint, '? for shortcuts               plan · Model A');
    assert.equal((await prompt({ text: 'idle' })).status, 202);
    setRunning(id, true);
    terminal.screen = box(hint, 'esc to cancel                 plan · Model A');
    assert.equal((await prompt({ text: 'queued' })).body.queued, true);
    terminal.screen = box(['>'], '  Press up to edit queued messages   plan · Model A');
    assert.equal((await prompt({ text: 'queued too' })).body.queued, true);
    terminal.screen = box(['> my draft'], '  Press up to edit queued messages   plan · Model A');
    assert.equal((await prompt({ text: 'no' })).body.code, 'terminal_draft');
    assert.deepEqual(terminal.prompts, ['idle', 'queued', 'queued too']);
  });

  test('is not a message that has just been sent and is still on the screen', async () => {
    terminal = await openFakeTerminal(id, { screen: box(['> the message before']) });
    const sent = prompt({ text: 'hi' });
    await sleep(250);
    assert.deepEqual(terminal.prompts, []);
    terminal.screen = EMPTY;
    assert.equal((await sent).status, 202);
    assert.deepEqual(terminal.prompts, ['hi']);
  });

  test('a dialog that opens meanwhile still gets no message', async () => {
    terminal = await openFakeTerminal(id, { screen: box(['> the message before']) });
    const sent = prompt({ text: 'hi' });
    await sleep(150);
    terminal.screen = [...CHAT, 'Command', RULE, '', 'Requesting permission for:', '   ls', '', 'Run this command?', '> 1. Yes, run command', '  2. No, cancel', '', '  ↑/↓ Navigate · tab Amend'];
    assert.equal((await sent).body.code, 'terminal_approval_open');
    assert.deepEqual(terminal.prompts, []);
  });

  test('outlives the removal of a queued message, which would clear the box', async () => {
    setRunning(id, true);
    terminal = await openFakeTerminal(id, { screen: EMPTY });
    await prompt({ text: 'queued' });
    terminal.screen = box(['> my draft'], '  Press up to edit queued messages   Model A');
    assert.equal((await post('queue-remove', { text: 'queued' })).body.code, 'terminal_draft');
    assert.deepEqual(terminal.keys, []);
    terminal.screen = EMPTY;
    assert.equal((await post('queue-remove', { text: 'queued' })).status, 200);
  });
});

describe('commands that only the terminal has', () => {
  const PANEL_COMMANDS = ['resume', 'theme', 'config', 'mcp', 'skills', 'help', 'permissions', 'keybindings', 'rewind', 'rename', 'fork'];
  const refusal = async (text) => {
    const res = await prompt({ text });
    return [res.status, res.body.code, res.body.details?.command];
  };

  test('are not suggested, those with a sheet on the phone are', async () => {
    const names = async (url, pick) => pick((await daemon.get(url)).body).map((c) => c.name);
    for (const listed of [
      await names('/api/status', (body) => body.commands), await names(`/api/sessions/${id}`, (body) => body.live.availableCommands),
    ]) {
      assert.deepEqual(listed.filter((name) => PANEL_COMMANDS.includes(name)), []);
      for (const name of ['compact', 'plan', 'goal', 'grill-me', 'boost', 'model', 'mode', 'usage', 'diff', 'tasks', 'agents', 'artifact']) {
        assert.ok(listed.includes(name), name);
      }
      assert.equal(new Set(listed).size, listed.length);
    }
  });

  test('reach neither the terminal nor the model', async () => {
    const typed = [...PANEL_COMMANDS, 'model', 'mode', 'diff', 'tasks', 'agents', 'artifact'];
    const all = [...typed.map((name) => [`/${name}`, name]), ['/rename A new title', 'rename'], ['/Rewind', 'rewind'], ['/mcp\nlist', 'mcp']];
    for (const [text, command] of all) assert.deepEqual(await refusal(text), [409, 'terminal_only_command', command], text);
    assert.deepEqual(agyLog(), [], 'no agy is started for it');
    terminal = await openFakeTerminal(id);
    for (const [text, command] of [...all, ['/usage', 'usage']]) {
      assert.deepEqual(await refusal(text), [409, 'terminal_only_command', command], text);
    }
    assert.deepEqual([terminal.prompts, terminal.keys], [[], []]);
  });

  test('do not stand in the way of anything else', async () => {
    terminal = await openFakeTerminal(id);
    const texts = [
      '/compact', '/plan do it', '/goal', '/grill-me', '/boost', '/model model-b', '/my-skill x', '/fork-lift', '/config/app.yml is broken',
      'use /rewind', '/', '/ help',
    ];
    for (const text of texts) assert.equal((await prompt({ text })).status, 202, text);
    assert.deepEqual(terminal.prompts, texts);
  });

  test('may be sent when agy acp offers them or a skill has that name', async () => {
    const sent = () => agyLog('rpc').filter((e) => e.method === 'session/prompt').length;
    assert.equal((await prompt({ text: '/usage' })).status, 202, 'every agy acp has this one');
    await waitFor(() => sent() === 1, 'the first turn');
    await waitFor(async () => !(await daemon.get(`/api/sessions/${id}`)).body.live.running, 'its end');
    assert.equal((await prompt({ text: '/fork' })).status, 409);
    daemon.bridge.acp.sessions.get(id).availableCommands = [{ name: 'fork', description: '' }];
    assert.equal((await prompt({ text: '/fork it' })).status, 202);

    const cwd = path.join(home, 'with-skill');
    fs.mkdirSync(path.join(cwd, '.agents', 'skills', 'theme'), { recursive: true });
    fs.writeFileSync(path.join(cwd, '.agents', 'skills', 'theme', 'SKILL.md'), '---\nname: theme\ndescription: Colours\n---\n');
    const other = addConversation({ cwd });
    assert.equal((await daemon.post(`/api/sessions/${other}/prompt`, { text: '/theme dark' })).status, 202);
    await daemon.bridge.acp.close(other);
  });

  test('the same clientId may be used for the corrected prompt', async () => {
    terminal = await openFakeTerminal(id);
    assert.equal((await prompt({ text: '/rewind', clientId: 'again' })).status, 409);
    assert.equal((await prompt({ text: 'go back', clientId: 'again' })).status, 202);
  });
});

describe('stopping a turn in the terminal', () => {
  const escapes = () => terminal.keys.filter((keys) => keys === 'CANCEL').length;
  const stop = async () => (await post('cancel')).body.ok;

  test('sends no Escape to an idle terminal', async () => {
    terminal = await openFakeTerminal(id);
    assert.deepEqual([await stop(), await stop(), escapes()], [false, false, 0]);
  });

  test('never sends two in quick succession', async () => {
    setRunning(id, true);
    terminal = await openFakeTerminal(id);
    assert.deepEqual(await Promise.all([stop(), stop()]), [true, true]);
    assert.equal(await stop(), true);
    assert.equal(escapes(), 1);
    await sleep(1600);
    assert.equal(await stop(), true);
    assert.equal(escapes(), 2, 'the turn still runs');
    setRunning(id, false);
    await sleep(1600);
    assert.equal(await stop(), false);
    assert.equal(escapes(), 2);
  });

  test('works before the database knows of the turn, and for the next turn at once', async () => {
    terminal = await openFakeTerminal(id);
    await prompt({ text: 'first' });
    assert.deepEqual([await stop(), escapes()], [true, 1]);
    await prompt({ text: 'second' });
    assert.deepEqual([await stop(), escapes()], [true, 2]);
  });

  test('is tried again when the terminal did not take it', async () => {
    setRunning(id, true);
    terminal = await openFakeTerminal(id);
    terminal.reply = () => ({ ok: false });
    await stop();
    terminal.reply = undefined;
    assert.equal(await stop(), true);
    assert.equal(escapes(), 2);
  });
});

test('a queued message with a mentioned file is taken off the queue once it is recorded', async () => {
  setRunning(id, true);
  terminal = await openFakeTerminal(id);
  await prompt({ text: 'look at @src/a.txt' });
  await prompt({ text: 'and @[src/b.txt]' });
  terminal.queuedMessages = ['look at @[src/a.txt]', 'and @[src/b.txt]'];
  assert.deepEqual(await queueTexts(), ['look at @src/a.txt', 'and @[src/b.txt]'], 'as it was sent');
  terminal.queuedMessages = [];
  appendSteps(id, ['look at @[src/a.txt]', 'and @[src/b.txt]'].map((content, i) => ({ step_index: i, type: 'USER_INPUT', source: 'USER_EXPLICIT', content })));
  await waitFor(async () => (await queueTexts()).length === 0, 'the empty queue'); // Terminal scans are reused for a moment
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
