import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { after, afterEach, beforeEach, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { writeConversation } from './helpers/agy-files.js';
import { AgyRewind } from './helpers/agy-rewind.js';
import {
  addConversation, agyLog, appendSteps, createDatabase, letSettle, openFakeTerminal, questionStep, resetAgy, setRunning, startDaemon, waitFor,
  writeStepsDb,
} from './helpers/harness.js';

const { AGY_CONVERSATIONS_DIR } = await import('../src/config.js');
const { TerminalBridge } = await import('../src/terminal-bridge.js');

createDatabase();
const daemon = await startDaemon({ terminalBridge: new TerminalBridge({ scanLocks: async () => ({ locks: new Map(), complete: true }) }) });
after(() => daemon.close());

const [UP, DOWN, ENTER, ESCAPE] = ['\x1b[A', '\x1b[B', '\r', '\x1b'];
const CHAT = 'conversation';
const FILES = 'conversation_and_files';
const COMMAND = '\x1b[200~/rewind\x1b[201~';
const isClearing = (keys) => /^(?:\x15\x7f)+$/.test(keys); // eslint-disable-line no-control-regex
const APPROVAL = [
  'Command', '─'.repeat(60), '', 'Requesting permission for:', '   rm -rf /', '', 'Run this command?', '> 1. Yes, run command', '  2. No, cancel',
  '', '  ↑/↓ Navigate · tab Amend', '',
];

let id;
let tui;
let terminal;

const user = (index, text) => ({ step_index: index, type: 'USER_INPUT', source: 'USER_EXPLICIT', content: `<USER_REQUEST>\n${text}\n</USER_REQUEST>` });
const reply = (index, content, calls) => ({
  step_index: index, type: 'PLANNER_RESPONSE', content, ...(calls && { tool_calls: calls.map(([name, args]) => ({ name, args })) }),
});

/**
 * A session in a terminal with these messages of the user, each with a reply. `atPc(keys)` is what happens there right
 * before the bridge looks whether these keys are still wanted.
 */
async function open(texts, { protocol = 4, atPc, shown = texts, knowsLastRead, ...options } = {}) {
  id = addConversation({ cwd: home });
  appendSteps(id, texts.flatMap((text, i) => [user(2 * i, text), reply(2 * i + 1, `reply ${i}`)]));
  writeConversation(AGY_CONVERSATIONS_DIR, id, { stepCount: 2 * texts.length, prompts: texts.map((_, i) => 2 * i), wal: true });
  tui = new AgyRewind({
    messages: shown.map((message, i) => ({ step: 2 * i, ...(typeof message === 'string' ? { text: message } : message) })),
    onRewind: ({ step }) => writeStepsDb(id, step),
    ...options,
  });
  terminal = await openFakeTerminal(id, {
    screen: tui.screen, protocol, knowsLastRead, beforeKeys: (_, keys) => atPc?.(keys), onKeys: (t) => tui.press(t.keys.at(-1)),
  });
  Object.defineProperty(terminal, 'screen', { get: () => tui.screen });
}

/** Somebody at the PC presses a key: agy gets it, and the bridge remembers when. */
function typeAtPc(keys, { isDrawn = true } = {}) {
  terminal.lastReadAt = (terminal.lastReadAt ?? 0) + 1;
  if (isDrawn) tui.press(keys);
  else tui.pressUndrawn(keys);
}

/** Runs `act` once, the `n`th time that `keys` are about to be typed. */
function onceBefore(keys, act, n = 1) {
  let count = 0;
  return (typed) => { if (typed === keys && ++count === n) act(); };
}

const session = async () => (await daemon.get(`/api/sessions/${id}`)).body;
const shown = async () => (await session()).messages.filter((m) => m.role === 'user').map((m) => m.text);
const idOf = async (number) => (await session()).messages.filter((m) => m.role === 'user')[number].id;
const preview = (messageId) => daemon.get(`/api/sessions/${id}/rewind-preview?messageId=${encodeURIComponent(messageId)}`);
const post = (body) => daemon.post(`/api/sessions/${id}/rewind`, body);
/** Rewinds to the message of the user with this number, or this id; returns the result, or the code of the error. */
async function rewind(target, scope = CHAT, more = {}) {
  const { status, body } = await post({ messageId: typeof target === 'number' ? await idOf(target) : target, scope, ...more });
  return status === 200 ? body : body.code;
}
const done = (text, more = {}) => ({ ok: true, text, startsNewSession: false, isBoxClear: true, ...more });
/** All terminals of these tests have the same socket, so the daemon also sees them move from one test to the next. */
const movesFromHere = (phone) => phone.of('terminal_moved').filter((event) => event.fromSessionId === id);
const isClosed = () => assert.deepEqual([tui.list, tui.input, tui.stray], [null, '', []], 'nothing is left open or typed');
const untouched = () => {
  assert.deepEqual(tui.rewound, []);
  isClosed();
};

beforeEach(() => resetAgy());
afterEach(async () => {
  await terminal?.close();
  terminal = null;
  await sleep(850); // Until the terminal list is out of date
});

describe('a rewind in a terminal', () => {
  test('of the chat only takes the list that leaves files alone', async () => {
    await open(['one', 'two', 'three']);
    assert.equal((await session()).actions.rewind, 'terminal');
    assert.deepEqual(await rewind(1), done('two'));
    assert.deepEqual(tui.rewound, [{ step: 2, withFiles: false }]);
    assert.deepEqual(terminal.keys.slice(0, -1), [ESCAPE, ESCAPE, UP, UP, ENTER], 'one key at a time');
    assert.ok(isClearing(terminal.keys.at(-1)));
    assert.deepEqual(await shown(), ['one'], 'the phone does not have to wait for that');
    isClosed();
  });

  test('of chat and files takes the other one', async () => {
    await open(['one', 'two', 'three']);
    assert.deepEqual(await rewind(2, FILES), done('three'));
    assert.deepEqual(tui.rewound, [{ step: 4, withFiles: true }]);
    assert.deepEqual(terminal.keys.slice(0, -1), [COMMAND, ENTER, UP, ENTER]);
    isClosed();
  });

  test('shows on a phone that has the session open at once', async () => {
    await open(['one', 'two', 'three']);
    const phone = await daemon.connect();
    phone.ws.send(JSON.stringify({ type: 'watch', sessionId: id, delta: true }));
    await phone.next('transcript_updated');
    const [, second, third] = await Promise.all([0, 1, 2].map(idOf));
    assert.equal((await rewind(1)).ok, true);
    const delta = await waitFor(() => phone.of('session_delta')[0], 'the change', 1000);
    assert.deepEqual(delta.payload.removedIds.filter((messageId) => [second, third].includes(messageId)), [second, third]);
    assert.deepEqual(delta.payload.messageOrder.length, 2);
    phone.ws.terminate();
  });

  for (const scope of [CHAT, FILES]) {
    test(`stops when the list for "${scope}" is not the one that opens`, async () => {
      await open(['one', 'two'], { opensWrongList: true });
      tui.opensWrongList = true;
      assert.equal(await rewind(1, scope), 'rewind_not_offered');
      assert.equal(terminal.keys.includes(UP), false);
      untouched();
    });
  }

  test('tells equal messages apart by their place, also in a list that is longer than the terminal', async () => {
    const texts = ['begin', ...Array.from({ length: 23 }, () => 'devam et')];
    await open(texts, { window: 6 });
    assert.deepEqual(await rewind(5), done('devam et'));
    assert.deepEqual(tui.rewound, [{ step: 10, withFiles: false }]);
    assert.equal(terminal.keys.filter((keys) => keys === UP).length, 19);
    assert.equal((await shown()).length, 5);
  });

  test('knows a message by what is shown of it', async () => {
    const texts = [
      'first', `uzun ${'mesaj ığüşöç '.repeat(20)}`, 'emoji 👩‍👩‍👧 e\u0301 日本語', 'two\n\nlines\n    indented\t!', 'look at @[src/a.txt] please',
      'it ends in ...', `${'x'.repeat(90)} 1`, `${'x'.repeat(90)} 2`,
    ];
    const cases = [{ cols: 130 }, { cols: 80 }, { cols: 50 }];
    for (const options of cases) {
      await open(texts, options);
      for (let i = texts.length - 1; i > 0; i--) assert.equal((await rewind(i)).ok, true, `${texts[i].slice(0, 20)} at ${options.cols}`);
      assert.deepEqual(tui.rewound.map(({ step }) => step), [14, 12, 10, 8, 6, 4, 2]);
      isClosed();
      await terminal.close();
      await sleep(850);
    }
    terminal = null;
  });

  test('does not go to a row that says something else', async () => {
    await open(['one', 'two', 'three'], { shown: ['one', 'something else', 'three'] });
    assert.equal(await rewind(1), 'rewind_not_offered');
    assert.equal(terminal.keys.includes(ENTER), false);
    untouched();
  });

  test('does not guess when the list and the database do not agree', async () => {
    await open(['one', 'two', 'three'], { shown: ['one', 'two'] });
    assert.equal(await rewind(1), 'rewind_not_offered');
    assert.equal(terminal.keys.includes(UP), false);
    untouched();
  });

  test('is refused for a message that agy has cleared', async () => {
    const texts = ['one', 'two', 'three', 'four'];
    await open(texts, { shown: ['one', { text: 'two', isCleared: true }, 'three', 'four'] });
    assert.equal(await rewind(1), 'rewind_not_offered');
    untouched();
    assert.deepEqual(await rewind(0), done('one', { startsNewSession: true }), 'the cursor passes over it');
    await terminal.close();
    await sleep(850);
    await open(texts, { shown: [{ text: 'one', isCleared: true }, { text: 'two', isCleared: true }, 'three', 'four'] });
    assert.equal(await rewind(0), 'rewind_not_offered', 'the cursor cannot go further up');
    untouched();
  });
});

describe('the message in the input box', () => {
  test('is taken out again, however many lines it has', async () => {
    const long = Array.from({ length: 80 }, (_, i) => `satır ${i} 👩‍👩‍👧`).join('\n');
    await open(['one', long, 'three', 'a\n\n\n  b\n']);
    assert.deepEqual(await rewind(3), done('a\n\n\n  b'));
    isClosed();
    assert.deepEqual(await rewind(1), done(long));
    isClosed();
    const next = await daemon.post(`/api/sessions/${id}/prompt`, { text: 'afterwards' });
    assert.equal(next.status, 202);
    assert.deepEqual(terminal.prompts, ['afterwards'], 'on its own');
  });

  test('is left there when somebody at the PC goes on with it', async () => {
    await open(['one', 'two'], { atPc: (keys) => { if (isClearing(keys) && tui.input === 'two') tui.input = 'two and a half'; } });
    assert.deepEqual(await rewind(1), done('two', { isBoxClear: false }));
    assert.equal(tui.input, 'two and a half');
    assert.equal((await daemon.post(`/api/sessions/${id}/prompt`, { text: 'next' })).body.code, 'terminal_draft');
  });

  test('that cannot be taken out is reported', async () => {
    await open(['one', 'two']);
    tui.isVim = true;
    assert.deepEqual(await rewind(1, FILES), done('two', { isBoxClear: false }));
    assert.equal(tui.input, 'two');
  });

  test('is no proof of a rewind', async () => {
    await open(['one', 'two', 'three']);
    tui.failsSilently = true;
    assert.equal(await rewind(1, FILES), 'rewind_unconfirmed');
    assert.deepEqual(await shown(), ['one', 'two', 'three']);
    tui.input = '';
    assert.equal(await rewind(0), 'rewind_unconfirmed', 'not even for the first message');
  });
});

describe('the first message', () => {
  test('leaves the session as it is, and the next message begins another one', async () => {
    await open(['one', 'two']);
    const phone = await daemon.connect();
    await sleep(2100); // Until the daemon has seen what the terminal has open
    const messageId = await idOf(0);
    assert.equal((await preview(messageId)).body.startsNewSession, true);
    assert.deepEqual(await rewind(messageId), done('one', { startsNewSession: true }));
    assert.deepEqual(await shown(), ['one', 'two']);
    isClosed();
    assert.deepEqual(movesFromHere(phone), []);

    assert.equal((await daemon.post(`/api/sessions/${id}/prompt`, { text: 'again' })).status, 202);
    terminal.conversationId = addConversation({ cwd: home });
    const moved = await phone.next('terminal_moved', (event) => event.fromSessionId === id);
    assert.deepEqual(moved, { type: 'terminal_moved', fromSessionId: id, toSessionId: terminal.conversationId });
    phone.ws.terminate();
  });
});

describe('a terminal that goes on with another session', () => {
  test('is announced once, also when it has none for a while', async () => {
    await open(['one']);
    const phone = await daemon.connect();
    await sleep(2100);
    terminal.conversationId = '';
    await sleep(2100);
    assert.deepEqual(movesFromHere(phone), [], 'nobody knows where to yet');
    const next = addConversation({ cwd: home });
    terminal.conversationId = next;
    await waitFor(() => movesFromHere(phone)[0], 'the move');
    await sleep(2100);
    assert.deepEqual(movesFromHere(phone).map((e) => e.toSessionId), [next]);
    phone.ws.terminate();
  });
});

describe('somebody at the PC is faster', () => {
  const cases = {
    'and moves the cursor on the way': [UP, 3, () => typeAtPc(DOWN)],
    'and moves the cursor to another message before Enter': [ENTER, 1, () => typeAtPc(UP)],
    'and has pressed a key that is not on the screen yet': [ENTER, 1, () => typeAtPc(UP, { isDrawn: false })],
    'and closes the list': [ENTER, 1, () => typeAtPc(ESCAPE)],
    'and closes the list on the way': [UP, 2, () => typeAtPc(ESCAPE)],
  };
  for (const [name, [keys, n, act]] of Object.entries(cases)) {
    test(`${name}: nothing is rewound`, async () => {
      await open(['one', 'devam', 'devam', 'devam', 'devam'], { atPc: onceBefore(keys, act, n) });
      assert.equal(await rewind(1), 'terminal_busy');
      assert.equal(terminal.keys.includes(ENTER), false);
      untouched();
    });
  }

  test('with a cursor that only moved on the screen, a bridge that was opened earlier refuses as well', async () => {
    await open(['one', 'devam', 'devam', 'devam'], { knowsLastRead: false, atPc: onceBefore(ENTER, () => typeAtPc(DOWN)) });
    assert.equal(await rewind(1), 'terminal_busy');
    untouched();
  });

  test('with a key that such a bridge cannot know of: the wrong result is not reported as the right one', async () => {
    await open(['one', 'devam', 'devam', 'devam'], { knowsLastRead: false, atPc: onceBefore(ENTER, () => typeAtPc(UP, { isDrawn: false })) });
    assert.equal(await rewind(2), 'rewind_unconfirmed');
    assert.equal(tui.input, 'devam', 'and what was rewound stays there for the person at the PC');
  });

  test('and is asked for approval meanwhile: that gets no key at all', async () => {
    for (const [keys, scope] of [[UP, CHAT], [ENTER, CHAT], [UP, FILES]]) {
      await open(['one', 'two', 'three'], { atPc: onceBefore(keys, () => { tui.dialog = APPROVAL; }) });
      assert.equal(await rewind(1, scope), 'terminal_busy');
      assert.deepEqual([tui.stray, tui.rewound], [[], []], `before ${JSON.stringify(keys)}`);
      await terminal.close();
      await sleep(850);
    }
    terminal = null;
  });

  test('and has started a turn: it is not rewound under the agent', async () => {
    await open(['one', 'two', 'three'], { atPc: onceBefore(UP, () => setRunning(id, true)) });
    assert.equal(await rewind(1), 'session_running');
    untouched();
  });
});

describe('nothing is typed', () => {
  const nothing = () => assert.deepEqual([terminal.keys, tui.rewound], [[], []]);

  test('into a tab whose bridge does not look where the cursor is', async () => {
    await open(['one', 'two'], { protocol: 3 });
    assert.equal((await session()).actions.rewind, 'none');
    for (const scope of [CHAT, FILES]) assert.equal(await rewind(1, scope), 'terminal_tab_outdated');
    nothing();
  });

  test('while there is unsent text', async () => {
    await open(['one', 'two'], { draft: 'half a thought' });
    for (const scope of [CHAT, FILES]) assert.equal(await rewind(1, scope), 'terminal_draft');
    assert.equal(tui.input, 'half a thought');
    nothing();
  });

  test('while something is attached, which Escape would discard', async () => {
    await open(['one', 'two']);
    const { screen } = tui;
    const box = screen.findIndex((line) => line.startsWith('>') && /^─{10,}$/.test(screen[screen.indexOf(line) + 1]));
    const strip = '  ▸ 📎 1 media attached (file, 95 KB, image/png)  (ctrl+o to expand)';
    Object.defineProperty(terminal, 'screen', { value: screen.toSpliced(box - 1, 0, strip) });
    for (const scope of [CHAT, FILES]) assert.equal(await rewind(1, scope), 'terminal_attachments');
    nothing();
  });

  test('while a turn is running', async () => {
    await open(['one', 'two'], { isRunning: true });
    setRunning(id, true);
    assert.equal(await rewind(1), 'session_running');
    nothing();
  });

  test('while messages are waiting in the queue', async () => {
    await open(['one', 'two']);
    terminal.queuedMessages = ['later'];
    assert.equal(await rewind(1), 'terminal_busy');
    nothing();
  });

  test('while something else is open there', async () => {
    await open(['one', 'two']);
    const messageId = await idOf(1);
    tui.list = { withFiles: true, selected: 0 };
    assert.equal(await rewind(messageId), 'terminal_panel_open');
    assert.deepEqual(tui.list, { withFiles: true, selected: 0 }, 'the list of the person at the PC stays open');
    tui.list = null;
    tui.dialog = APPROVAL;
    assert.equal(await rewind(messageId), 'terminal_approval_open');
    tui.dialog = null;
    tui.strip = [' ┃ self needs approval for Bash', ` ┃ ${'─'.repeat(60)}`, ' ┃ ● Bash(ls)', ' ┃', ' ┃ ctrl+k approve · alt+j manage', ''];
    assert.equal(await rewind(messageId), 'terminal_approval_open');
    nothing();
  });

  test('in Vim mode, where Escape belongs to the editor', async () => {
    await open(['one', 'two']);
    tui.isVim = true;
    assert.equal(await rewind(1), 'rewind_not_offered');
    nothing();
  });

  test('for a message that is not, or no longer, there', async () => {
    await open(['one', 'two', 'three']);
    const [second, third] = [await idOf(1), await idOf(2)];
    const answer = (await session()).messages[1].id;
    for (const messageId of ['step-99-0', 'step-2-zz', 'local-1', '../x', '', undefined, 7, answer]) {
      assert.equal((await post({ messageId, scope: CHAT })).body.code, 'rewind_target_gone', String(messageId));
      assert.equal((await preview(messageId ?? '')).body.code, 'rewind_target_gone');
    }
    writeStepsDb(id, 4); // Somebody has rewound at the PC a moment ago, which the transcript does not tell
    assert.equal(await rewind(third), 'rewind_target_gone');
    nothing();
    assert.equal((await rewind(second)).code, undefined);
  });

  test('for an unknown scope', async () => {
    await open(['one', 'two']);
    for (const scope of [undefined, '', 'files', 'toString', ['conversation']]) {
      assert.equal((await post({ messageId: await idOf(1), scope })).status, 400);
    }
    nothing();
  });

  test('for a session without a terminal, and no agent is started', async () => {
    await open(['one', 'two']);
    const messageId = await idOf(1);
    await terminal.close();
    terminal = null;
    await sleep(850);
    assert.equal((await session()).actions.rewind, 'none');
    assert.equal(await rewind(messageId), 'rewind_not_offered');
    assert.deepEqual(agyLog('start'), []);
  });

  test('for a subagent', async () => {
    await open(['one', 'two']);
    const child = addConversation({ parentId: id, agentName: 'self' });
    assert.equal((await daemon.get(`/api/sessions/${child}`)).body.actions.rewind, 'none');
    assert.equal((await daemon.post(`/api/sessions/${child}/rewind`, { messageId: 'step-0-0', scope: CHAT })).body.code, 'rewind_not_offered');
    nothing();
  });

  test('while a question is waiting', async () => {
    await open(['one', 'two']);
    const messageId = await idOf(1);
    appendSteps(id, [questionStep(4, [{ question: 'Which?', options: ['a', 'b'] }])]);
    setRunning(id, true);
    assert.equal(await rewind(messageId), 'session_running');
    nothing();
  });
});

describe('a repeated request', () => {
  test('rewinds once, and gets the same answer', async () => {
    await open(['one', 'devam', 'devam', 'devam']);
    const messageId = await idOf(2);
    const clientId = 'c-1';
    const both = await Promise.all([rewind(messageId, CHAT, { clientId }), rewind(messageId, CHAT, { clientId })]);
    assert.deepEqual(both, [done('devam'), done('devam')]);
    assert.deepEqual(await rewind(messageId, CHAT, { clientId }), done('devam'), 'also later, when the message is gone');
    assert.equal(tui.rewound.length, 1);
    assert.equal(await rewind(messageId, CHAT, { clientId: 'c-2' }), 'rewind_target_gone');
    assert.equal((await post({ messageId, scope: CHAT, clientId: 'no/slash' })).body.code, 'invalid_client_id');
  });

  test('is a new one after a refusal', async () => {
    await open(['one', 'two'], { draft: 'x' });
    const messageId = await idOf(1);
    assert.equal(await rewind(messageId, CHAT, { clientId: 'c-3' }), 'terminal_draft');
    tui.input = '';
    assert.deepEqual(await rewind(messageId, CHAT, { clientId: 'c-3' }), done('two'));
  });

  test('two different ones are done one after the other', async () => {
    await open(['one', 'two', 'three', 'four']);
    const [third, second] = [await idOf(2), await idOf(1)];
    assert.deepEqual(await Promise.all([rewind(third), rewind(second)]), [done('three'), done('two')]);
    assert.deepEqual(tui.rewound.map(({ step }) => step), [4, 2]);
    isClosed();
  });
});

describe('the preview', () => {
  const at = (name) => path.join(home, name);
  const write = (name) => ['write_file', { Path: JSON.stringify(at(name)), Content: '"x"' }];
  const edit = (name) => ['edit_file', { Path: JSON.stringify(at(name)), Target: '"a"', Replacement: '"b"' }];
  const result = (index, status = 'DONE') => ({ step_index: index, type: 'GENERIC', source: 'MODEL', content: 'x', status });

  test('names what goes: messages, and the files that the agent has written since', async () => {
    id = addConversation({ cwd: home });
    appendSteps(id, [
      user(0, 'one'), reply(1, '', [write('before.txt')]), result(2), reply(3, 'done'),
      user(4, 'two'), reply(5, '', [write('a.txt'), ['run_command', { CommandLine: '"touch shell.txt"' }]]), result(6), result(7),
      reply(8, 'now b', [edit('b.txt'), edit('a.txt'), edit('failed.txt')]), result(9), result(10), result(11, 'ERROR'), reply(12, 'done'),
      user(13, 'three'), reply(14, 'three done'),
    ]);
    writeConversation(AGY_CONVERSATIONS_DIR, id, { stepCount: 15, prompts: [0, 4, 13] });
    letSettle(id);
    const before = fs.readdirSync(AGY_CONVERSATIONS_DIR);
    const of = async (number) => (await preview(await idOf(number))).body;
    assert.deepEqual(await of(1), { removedMessages: 4, files: [at('a.txt'), at('b.txt')], startsNewSession: false, canRestoreFiles: true });
    assert.deepEqual(await of(2), { removedMessages: 1, files: [], startsNewSession: false, canRestoreFiles: true });
    const first = await of(0);
    assert.deepEqual([first.files.at(-1), first.startsNewSession, first.removedMessages], [at('before.txt'), true, 6]);
    assert.deepEqual(fs.readdirSync(AGY_CONVERSATIONS_DIR), before, 'and leaves nothing behind in the folder of agy');
  });

  test('does not count what an earlier rewind has taken back', async () => {
    id = addConversation({ cwd: home });
    appendSteps(id, [
      user(0, 'one'), reply(1, 'r'), user(2, 'two'), reply(3, 'gone', [write('gone.txt')]), result(4), user(2, 'two again'), reply(3, 'kept', [write('kept.txt')]), result(4),
    ]);
    writeConversation(AGY_CONVERSATIONS_DIR, id, { stepCount: 5, prompts: [0, 2] });
    const { body } = await preview(await idOf(0));
    assert.deepEqual([body.removedMessages, body.files], [3, [at('kept.txt')]]);
  });

  test('of what a fork has inherited says that files cannot be restored, and that is not tried', async () => {
    const parent = addConversation({ cwd: home });
    appendSteps(parent, [user(0, 'one'), reply(1, 'r'), user(2, 'two'), reply(3, 'r', [write('parent.txt')]), result(4)]);
    writeConversation(AGY_CONVERSATIONS_DIR, parent, { stepCount: 5, prompts: [0, 2] });
    await open([]);
    appendSteps(id, [user(5, 'own'), reply(6, 'r', [write('own.txt')]), result(7)]);
    writeConversation(AGY_CONVERSATIONS_DIR, id, { stepCount: 8, prompts: [0, 2, 5], references: [{ conversationId: parent, lastStep: 4 }], wal: true });
    tui.messages = [{ text: 'one', step: 0 }, { text: 'two', step: 2 }, { text: 'own', step: 5 }];
    const [inherited, own] = [await idOf(1), await idOf(2)];
    assert.deepEqual((await preview(inherited)).body.canRestoreFiles, false);
    assert.equal(await rewind(inherited, FILES), 'rewind_not_offered');
    assert.deepEqual(terminal.keys, []);
    assert.deepEqual((await preview(own)).body, { removedMessages: 1, files: [at('own.txt')], startsNewSession: false, canRestoreFiles: true });
    assert.deepEqual(await rewind(own, FILES), done('own'));
    assert.deepEqual(await rewind(inherited), done('two'));
    assert.deepEqual(await shown(), ['one']);
  });
});
