import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { after, afterEach, beforeEach, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { PANELS } from './fixtures/panels.js';
import { AgyPanels } from './helpers/agy-panels.js';
import {
  addConversation, appendSteps, createDatabase, openFakeTerminal, questionStep, resetAgy, setRunning, startDaemon, waitFor,
} from './helpers/harness.js';

const { TerminalBridge } = await import('../src/terminal-bridge.js');
const { readTerminalView } = await import('../src/terminal-screen.js');

createDatabase();
const locks = new Map();
const daemon = await startDaemon({ terminalBridge: new TerminalBridge({ scanLocks: async () => ({ locks, complete: true }) }) });
after(() => daemon.close());

const ESCAPE = '\x1b';
const RULE = '─'.repeat(60);
const STATUS = '? for shortcuts            Model A';
const BOX = [RULE, '>', RULE];
const COMPOSER = ['● chat', '', ...BOX, STATUS];
const panel = ([title, keys], rows = ['> first', '  second']) => ['● chat', '', ...BOX, '', title, '', ...rows, '', keys, STATUS];
const COMMAND = [
  'Command', RULE, '', 'Requesting permission for:', '   touch a.txt', '', 'Run this command?', '> 1. Yes, run command', '  2. No, cancel',
  '', '  ↑/↓ Navigate · tab Amend · ctrl+g edit/expand command', '', STATUS,
];
const VIM = ['{', '  "f6": "live.toggle"', '}', '~', '~', '"keybindings.json" 43L, 1469B           1,1           Top'];
const AGENTS_VIEW = ['  Agents            │ ● chat', '                    │', ' ? all keys · alt+] chat     │ ? for shortcuts'];

/** Everything that Escape must never reach from the phone, with the kind that it is told apart as. */
const FORBIDDEN = {
  'an approval': [COMMAND, 'approval'],
  'the end of an approval that is too long for the terminal': [COMMAND.slice(-6), 'approval'],
  'an approval in a form that nobody knows': [['Something new?', '> 1. Yes, go on', '  2. No', '', 'Keyboard: ↑/↓ Navigate  esc Cancel', STATUS], 'approval'],
  'an approval below the input box': [panel(['Allow this?', 'Keyboard: ↑/↓ Navigate  esc Cancel'], ['  > 1. Yes', '    2. No']), 'approval'],
  'an approval without any keys': [['Allow this?', '> 1. Yes, once', '  2. No, never', ''], 'approval'],
  'an approval on the page of a subagent': [
    ['  main › self', '  ● running', '  ID: 5322df2f-59b0-4313-a86a-a5baabcf0cef', '      > 1. Yes, approve', '        2. No, deny', '', '  ↑/↓ navigate · enter confirm · esc cancel', STATUS], 'approval',
  ],
  'the same in the form of a panel': [
    ['  main › self', '  ID: 5322df2f-59b0-4313-a86a-a5baabcf0cef', '      > 1. Yes, approve', '        2. No, deny', '  ↑/↓ scroll · esc back', STATUS], 'approval',
  ],
  'the folder trust': [['Do you trust the contents of this project?', '> Yes, I trust this folder', '  No, exit', '', '  ↑/↓ Navigate · enter Confirm'], 'approval'],
  'a question': [[RULE, 'Question 1/1: Tea or coffee?', '> 1. Tea', '  2. Coffee', '  ↑/↓ Navigate · enter Select · esc Skip', STATUS], 'question'],
  'a written answer': [[RULE, '> 2. Write-in...', '  Your answer:', '  enter Submit All · esc Back', STATUS], 'question'],
  'an editor': [VIM, 'unknown'],
  'the shell after agy has ended': [['$ ls', 'a.txt', '$'], 'unknown'],
  'an empty screen': [['', ''], 'unknown'],
  'the input box': [COMPOSER, 'composer'],
  'the input box while a turn is running': [['⣯  Generating...', ...BOX, 'esc to cancel   Model A'], 'composer'],
  'the keys of a panel that are only quoted in the chat': [[...PANELS.tasks, ...BOX, STATUS], 'composer'],
  'the list of commands at the input box': [[RULE, '> /ta', RULE, '> /tasks  View background tasks', '  ↑/↓ Navigate · enter Select · tab Complete', STATUS], 'composer'],
  'the list of agents beside the chat': [AGENTS_VIEW, 'panel'],
};

let id;
let terminal;
let phone;

async function open(screen, options = {}) {
  id = addConversation({ cwd: home });
  terminal = await openFakeTerminal(id, { screen, ...options });
}
const url = () => `/api/sessions/${id}/terminal`;
const look = async () => (await daemon.get(url())).body;
const press = async (key, screenId) => {
  const { status, body } = await daemon.post(url(), { key, screenId });
  return status === 200 ? body : `${status} ${body.code}`;
};
const session = async () => (await daemon.get(`/api/sessions/${id}`)).body;

beforeEach(async () => {
  resetAgy();
  locks.clear();
  phone = await daemon.connect();
});
afterEach(async () => {
  phone.ws.terminate();
  await terminal?.close();
  terminal = null;
  await sleep(850); // Until the terminal list is out of date
});

describe('looking at the terminal', () => {
  test('shows what is on its screen, and which keys the phone has', async () => {
    const screen = panel(PANELS.tasks);
    await open(screen);
    const { screenId, ...shown } = await look();
    assert.deepEqual(shown, { kind: 'panel', title: 'Tasks', lines: screen, cols: PANELS.tasks[1].length, keys: ['escape'] });
    assert.match(screenId, /^[0-9a-f]{64}$/);
    assert.deepEqual(terminal.keys, []);
  });

  test('every panel can be closed', () => {
    for (const [name, content] of Object.entries(PANELS)) {
      const { kind, keys, title } = readTerminalView(panel(content));
      assert.deepEqual([kind, keys], ['panel', ['escape']], name);
      assert.equal(title, content[0].replace(/^└ /, '').replace(/\s+/g, ' ').trim());
    }
  });

  test('names a panel by a short title, whatever its first row is', () => {
    const { title, kind } = readTerminalView(['x'.repeat(500), '> first', PANELS.tasks[1], STATUS]);
    assert.deepEqual([kind, title], ['panel', 'x'.repeat(80)]);
  });

  test('is only possible where there is one', async () => {
    await open(undefined, { protocol: 2 });
    assert.equal((await daemon.get(url())).body.code, 'terminal_tab_outdated');
    assert.equal(await press('escape', 'x'), '409 terminal_tab_outdated');
    await terminal.close();
    terminal = null;
    await sleep(850);
    assert.equal((await daemon.get(url())).body.code, 'terminal_not_synced');
    assert.equal(await press('escape', 'x'), '409 terminal_not_synced');
    assert.equal((await daemon.get(url(), { auth: false })).status, 401);
  });
});

describe('Escape from the phone', () => {
  test('closes a panel, and is told to the bridge together with the panel', async () => {
    let expected;
    await open(panel(PANELS.tasks), { onKeys: (t) => { t.screen = COMPOSER; }, reply: (req) => { expected = req.expect; } });
    assert.deepEqual(await press('escape', (await look()).screenId), { ok: true, kind: 'composer' });
    assert.deepEqual(terminal.keys, [ESCAPE]);
    assert.deepEqual([expected[0], expected.at(-1)], PANELS.tasks);
    assert.equal(await press('escape', (await look()).screenId), '409 key_not_allowed', 'the next one would stop a turn');
    assert.deepEqual(terminal.keys, [ESCAPE]);
  });

  for (const [name, [screen, kind]] of Object.entries(FORBIDDEN)) {
    test(`never reaches ${name}`, async () => {
      await open(screen);
      const shown = await look();
      assert.deepEqual([shown.kind, shown.keys], [kind, []]);
      const code = kind === 'approval' || kind === 'question' ? 'terminal_approval_open' : 'key_not_allowed';
      assert.equal(await press('escape', shown.screenId), `409 ${code}`);
      assert.deepEqual(terminal.keys, []);
    });
  }

  test('is not sent while a question is waiting, however the terminal looks', async () => {
    await open(panel(PANELS.tasks));
    setRunning(id, true);
    appendSteps(id, [questionStep(1, [{ question: 'Tea?', options: ['a', 'b'] }])]);
    assert.equal(await press('escape', (await look()).screenId), '409 terminal_approval_open');
    assert.deepEqual(terminal.keys, []);
  });

  test('is the only key there is', async () => {
    await open(panel(PANELS.tasks));
    const { screenId } = await look();
    const others = [
      'enter', 'Escape', 'esc', ESCAPE, '\r', '1', 'y', 'k', 'up', 'ctrl+c', '\x03', 'rm -rf /', '', null, undefined, 1, true, ['escape'], { key: 'escape' },
      '__proto__', 'constructor', 'toString',
    ];
    for (const key of others) assert.equal(await press(key, screenId), '409 key_not_allowed', JSON.stringify(key));
    assert.equal((await daemon.post(url(), { key: 'escape', screenId, keys: '\r', expect: [] })).status, 200, 'and nothing else is passed on');
    assert.deepEqual(terminal.keys, [ESCAPE]);
  });

  test('is only for the screen that the phone has seen', async () => {
    await open(panel(PANELS.tasks));
    const { screenId } = await look();
    for (const other of [undefined, null, '', 'x', [screenId], screenId.toUpperCase()]) {
      assert.equal(await press('escape', other), '409 terminal_screen_changed', JSON.stringify(other));
    }
    for (const screen of [
      panel(PANELS.agents), panel(PANELS.tasks, ['  first', '> second']), panel(PANELS.tasks, ['> first', '  2nd']), panel(PANELS.tasks, ['> first']),
      COMPOSER, VIM,
    ]) {
      terminal.screen = screen;
      assert.equal(await press('escape', screenId), '409 terminal_screen_changed');
    }
    terminal.screen = COMMAND;
    assert.equal(await press('escape', screenId), '409 terminal_approval_open');
    assert.deepEqual(terminal.keys, []);
  });

  test('does not mind that clocks tick and a turn goes on behind the panel', async () => {
    const at = (seconds, chat) => [
      `⣯  ${chat}... ${seconds}s`, ...panel(PANELS.agents, ['  ▾ do it  (1 running)', `>   |_ * Agent(self: Runner) · Neon  Generating · 1m${seconds}s`]),
    ];
    await open(at(12, 'Generating'));
    const { screenId } = await look();
    let looks = 0;
    Object.defineProperty(terminal, 'screen', { get: () => at(13 + Math.floor(looks++ / 5), 'Running') });
    assert.deepEqual(await press('escape', screenId), { ok: true, kind: 'panel' });
    assert.deepEqual(terminal.keys, [ESCAPE]);
  });

  test('closes the page of a subagent although its text grows', () => {
    const page = (word, { id: agentId = '5322df2f-59b0-4313-a86a-a5baabcf0cef', seconds = 1 } = {}) => readTerminalView([
      '  main › self', `  ● running · Neon · ${seconds}s · ${seconds} steps`, `  ID: ${agentId}`, `  ${RULE}`, '  Prompt', `  ${word}`,
      '  ↑/↓ scroll · pgup/pgdown page · ctrl+end bottom · ctrl+home top · shift+k kill · esc back', STATUS,
    ]);
    assert.deepEqual([page('a').kind, page('a').title, page('a').keys], ['panel', 'main › self', ['escape']]);
    assert.equal(page('a').screenId, page('a b', { seconds: 65 }).screenId);
    assert.notEqual(page('a').screenId, page('a', { id: 'cf1721fd-9fb9-41e6-8774-b320a9ecba95' }).screenId);
  });

  test('does not reach an approval that opens at the last moment', async () => {
    await open(panel(PANELS.tasks), { beforeKeys: (t) => { t.screen = COMMAND; } });
    assert.equal(await press('escape', (await look()).screenId), '409 terminal_approval_open');
    assert.deepEqual(terminal.keys, []);
  });

  test('is sent once when it is asked for twice', async () => {
    await open(panel(PANELS.agents), { onKeys: (t) => { t.screen = t.keys.length === 1 ? COMPOSER : VIM; } });
    const { screenId } = await look();
    const both = await Promise.all([press('escape', screenId), press('escape', screenId)]);
    assert.deepEqual(both, [{ ok: true, kind: 'composer' }, '409 terminal_screen_changed']);
    assert.deepEqual(terminal.keys, [ESCAPE]);
  });

  test('tells when the terminal does not react, or does not answer', async () => {
    await open(panel(PANELS.tasks));
    const { screenId } = await look();
    assert.deepEqual(await press('escape', screenId), { ok: true, kind: 'panel' });
    terminal.reply = () => null;
    assert.equal(await press('escape', screenId), '502 terminal_no_response');
  });
});

describe('the banner of an open panel', () => {
  const told = () => phone.events.filter((e) => ['session_delta', 'transcript_updated'].includes(e.type) && e.sessionId === id)
    .map((e) => (e.payload ?? e).terminalPanel).filter((value, i, all) => JSON.stringify(value) !== JSON.stringify(all[i - 1]));
  const nextPanel = (match) => waitFor(() => match(told().at(-1)), 'the banner');
  const watch = () => phone.ws.send(JSON.stringify({ type: 'watch', sessionId: id, delta: true }));

  test('reaches the phone when it opens and when it closes, without what the screen shows', async () => {
    const secret = 'export TOKEN=hunter2';
    await open([secret, ...COMPOSER], { onKeys: (t) => { t.screen = [secret, ...COMPOSER]; } });
    watch();
    await nextPanel((shown) => shown === null);
    terminal.screen = [secret, ...panel(PANELS.tasks, ['> secret-command'])];
    await nextPanel((shown) => shown?.title === 'Tasks');
    assert.deepEqual((await session()).terminalPanel, { kind: 'panel', title: 'Tasks', keys: ['escape'] });
    assert.equal((await daemon.post(`/api/sessions/${id}/prompt`, { text: 'hi' })).body.code, 'terminal_panel_open');
    const seen = await look();
    assert.ok(seen.lines.includes(secret), 'who asks for the screen gets it');
    assert.equal((await press('escape', seen.screenId)).kind, 'composer');
    assert.equal((await session()).terminalPanel, null, 'at once');
    await nextPanel((shown) => shown === null);

    const everything = JSON.stringify([phone.events, await session(), (await daemon.get('/api/sessions')).body]);
    for (const text of [secret, 'secret-command', '"screen"', '"lines"']) assert.equal(everything.includes(text), false, text);
  });

  test('of another program offers no key, and does not flicker', async () => {
    await open(COMPOSER);
    watch();
    await nextPanel((shown) => shown === null);
    setRunning(id, true); // Looked at more often then
    await sleep(1200);
    terminal.screen = ['Loading...'];
    await sleep(700);
    terminal.screen = COMPOSER;
    await sleep(700);
    assert.deepEqual(told(), [null], 'nothing is known in the middle of a redraw');
    terminal.screen = VIM;
    await nextPanel((shown) => shown?.kind === 'unknown');
    assert.deepEqual((await session()).terminalPanel, { kind: 'unknown', title: '', keys: [] });
    await terminal.close();
    terminal = null;
    await nextPanel((shown) => shown === null);
  });

  test('is not raised for approvals, nor for somebody who is typing', async () => {
    for (const [name, [screen, kind]] of Object.entries(FORBIDDEN)) {
      if (kind !== 'question' && kind !== 'composer' && name !== 'an approval') continue;
      await open(screen);
      await sleep(2300);
      assert.equal((await session()).terminalPanel, null, name);
      await terminal.close();
    }
    terminal = null;
  });

  test('offers no key while something looks like an approval', async () => {
    await open(['  1. Yes, this is a list in the chat', ...panel(PANELS.tasks)]);
    const shown = await waitFor(async () => (await session()).terminalPanel, 'the banner');
    assert.deepEqual(shown, { kind: 'panel', title: 'Tasks', keys: [] });
  });

  test('is not raised for a panel that the daemon opens itself', async () => {
    const tui = new AgyPanels();
    await open(tui.screen, { protocol: 4, onKeys: (t) => { tui.press(t.keys.at(-1)); t.screen = tui.screen; } });
    const agentId = addConversation({ parentId: id, agentName: 'self', title: 'Runner', running: true });
    tui.agents = [{ id: agentId, role: 'Runner', status: 'running' }];
    tui.onStop = () => {}; // Nothing confirms it, so the panel stays open for a while
    watch();
    await nextPanel((panelShown) => panelShown === null);
    await daemon.post(`/api/sessions/${id}/tasks-stop`, { kind: 'agent', id: agentId });
    assert.deepEqual(told(), [null]);
    assert.equal(tui.panel, null);
  });
});

test('the app can tell that this daemon has it', async () => {
  const { capabilities } = (await daemon.get('/api/status')).body;
  assert.ok(['terminal_panel', 'stop_tasks'].every((name) => capabilities.includes(name)));
});
