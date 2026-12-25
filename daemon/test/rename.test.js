import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { after, afterEach, beforeEach, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import {
  addConversation, agyLog, createDatabase, openFakeTerminal, resetAgy, setRunning, startDaemon,
} from './helpers/harness.js';

const { AGY_DB_PATH, CONFIG_DIR } = await import('../src/config.js');
const store = await import('../src/store.js');
const { TerminalBridge } = await import('../src/terminal-bridge.js');
const { LocalTitles, cleanTitle } = await import('../src/titles.js');
const { readRenameReply } = await import('../src/terminal-screen.js');

const TITLES = path.join(CONFIG_DIR, 'titles.json');
createDatabase();
const locks = new Map();
const daemon = await startDaemon({ terminalBridge: new TerminalBridge({ scanLocks: async () => ({ locks, complete: true }) }) });
after(() => daemon.close());

/** What agy itself does when it names a conversation. */
function setAgyTitle(id, title) {
  const db = new DatabaseSync(AGY_DB_PATH);
  db.prepare('UPDATE conversation_summaries SET title = ? WHERE conversation_id = ?').run(title, id);
  db.close();
}
const rename = async (id, title) => {
  const { status, body } = await daemon.post(`/api/sessions/${id}/rename`, { title });
  return { status, ...body };
};
const list = async (query = '') => (await daemon.get(`/api/sessions?limit=200&q=${encodeURIComponent(query)}`)).body.sessions;
const titleOf = async (id) => (await list()).find((session) => session.id === id)?.title;
const saved = () => JSON.parse(fs.readFileSync(TITLES, 'utf8'));

let phone;
beforeEach(async () => {
  resetAgy();
  locks.clear();
  phone = await daemon.connect();
});
afterEach(() => phone.ws.terminate());

test('a title is one line without anything invisible', () => {
  const cases = {
    '  New \r\n name\t! ': 'New name !',
    'a\x1b[201~\x07b\x00': 'a[201~b',
    'x\u202egnp.exe\u200b\ufeff': 'xgnp.exe',
    'aile 👨‍👩‍👧 İşık': 'aile 👨‍👩‍👧 İşık',
    'half \ud83d': 'half \ufffd',
    ' \n\u200b ': '',
  };
  for (const [raw, clean] of Object.entries(cases)) assert.equal(cleanTitle(raw), clean);
  assert.equal(cleanTitle(undefined), '');
  assert.equal([...cleanTitle('🙂'.repeat(500))].length, 120, 'no sign is cut in half');
});

describe('outside of a terminal', () => {
  test('the title is kept in Grawd, everywhere it is shown', async () => {
    const id = addConversation({ title: 'By agy' });
    assert.deepEqual(await rename(id, ' Yeni\nad '), { status: 200, ok: true, title: 'Yeni ad', scope: 'grawd' });
    await phone.next('session_info', (e) => e.sessionId === id && e.title === 'Yeni ad');
    assert.equal(await titleOf(id), 'Yeni ad');
    assert.equal((await daemon.get(`/api/sessions/${id}`)).body.meta.title, 'Yeni ad');
    assert.equal(store.getAgyTitle(id), 'By agy', 'agy still has its own');
    assert.deepEqual(saved()[id], { title: 'Yeni ad', agyTitleAtRename: 'By agy' });
    assert.equal(fs.statSync(TITLES).mode & 0o777, 0o600);
    assert.equal(new LocalTitles(TITLES).get(id), 'Yeni ad', 'and it is there after a restart');
    assert.deepEqual(agyLog('rpc'), [], 'the model never hears of it');
  });

  test('a newer title of agy wins, for good', async () => {
    const id = addConversation({ title: 'First' });
    await rename(id, 'Mine');
    setAgyTitle(id, 'Renamed on the PC');
    assert.equal(await titleOf(id), 'Renamed on the PC');
    assert.equal(id in saved(), false);
    setAgyTitle(id, 'First');
    assert.equal(await titleOf(id), 'First', 'the old one does not come back');
  });

  test('the name that agy has anyway need not be kept', async () => {
    const id = addConversation({ title: 'Same' });
    await rename(id, 'Other');
    assert.equal((await rename(id, 'Same')).scope, 'agy');
    assert.equal(id in saved(), false);
    assert.equal(await titleOf(id), 'Same');
  });

  test('a session is found by its new title, in its place among the others', async () => {
    const [older, renamed, newer] = ['zebra old', 'nothing', 'zebra new'].map((title) => addConversation({ title }));
    const found = async (query) => (await list(query)).map((session) => session.id);
    assert.deepEqual(await found('zebra'), [newer, older]);
    await rename(renamed, 'İyi bir Zebra çalışması');
    assert.deepEqual(await found('zebra'), [newer, renamed, older]);
    for (const query of ['iyi zebra', 'CALISMA', 'nothing']) assert.deepEqual(await found(query), [renamed], query);
    await rename(newer, 'Zebra newest');
    assert.deepEqual(await found('zebra'), [newer, renamed, older], 'nothing is listed twice');
  });

  test('a session that agy has not recorded yet can be renamed as well', async () => {
    const { sessionId } = (await daemon.post('/api/sessions', { cwd: home })).body.session;
    assert.equal((await rename(sessionId, 'Plan')).scope, 'grawd');
    assert.equal((await daemon.get(`/api/sessions/${sessionId}`)).body.meta.title, 'Plan');
    await daemon.bridge.acp.close(sessionId);
  });

  test('turns of agy acp are announced with the new title', async () => {
    const id = addConversation({ title: 'By agy' });
    await rename(id, 'Mine');
    await daemon.post(`/api/sessions/${id}/prompt`, { text: 'hello' });
    assert.equal((await phone.next('turn_completed', (e) => e.sessionId === id)).title, 'Mine');
    await daemon.bridge.acp.close(id);
  });

  test('a deleted session takes its title along', async () => {
    const id = addConversation();
    await rename(id, 'Short-lived');
    assert.ok(id in saved());
    assert.equal((await daemon.del(`/api/sessions/${id}`)).status, 200);
    assert.equal(id in saved(), false);
  });

  test('a blank title and an unknown session are refused', async () => {
    const id = addConversation();
    for (const title of ['', ' \n ', '\x07', undefined, null]) assert.equal((await rename(id, title)).code, 'title_empty');
    assert.equal((await rename(id, '')).status, 400);
    const missing = await rename(crypto.randomUUID(), 'x');
    assert.deepEqual([missing.status, missing.code], [409, 'session_missing'], 'not 404: older daemons answer that');
  });

  test('a terminal without a bridge cannot be typed into', async () => {
    const id = addConversation();
    locks.set(id, { pid: 1, cwd: home, cmdline: 'agy' });
    assert.equal((await rename(id, 'Mine')).scope, 'grawd');
  });

  test('a damaged file only loses the titles in it', () => {
    const file = path.join(home, 'broken-titles.json');
    for (const text of ['{broken', 'null', '[1]', '{"a":1,"b":{"title":5},"c":{"title":"ok"}}']) {
      fs.writeFileSync(file, text);
      const titles = new LocalTitles(file);
      titles.set('d', 'new', '');
      assert.equal(new LocalTitles(file).get('d'), 'new', text);
    }
    assert.equal(new LocalTitles(file).get('c'), 'ok');
  });
});

describe('in a terminal', () => {
  const RULE = '─'.repeat(40);
  const wrap = (text, width) => text.match(new RegExp(`[^]{1,${width}}`, 'gu')) ?? [''];
  let id;
  let agy;
  let terminal;

  /** Shows and does what agy 1.5.32 does with "/rename". */
  class Agy {
    constructor({ draft = '', renames = true } = {}) {
      Object.assign(this, { input: draft, renames, chat: [], sent: [] });
    }

    get offersFiles() {
      return /@\S+$/.test(this.input);
    }

    get screen() {
      const [first, ...rest] = wrap(this.input, 38);
      const files = this.offersFiles ? ['> src/alpha.txt  File', '', '  ↑/↓ Navigate · enter Select · tab Complete'] : [];
      return ['● chat', ...this.chat, '', RULE, `> ${first}`, ...rest.map((row) => `  ${row}`), RULE, ...files, '? for shortcuts   Gemini X · low'];
    }

    press(keys) {
      if (keys.startsWith('\x1b[200~')) this.input += keys.slice(6, -6);
      else if (/^\x7f+$/.test(keys)) {
        // A whole sign at a time
        const signs = [...new Intl.Segmenter().segment(this.input)].map(({ segment }) => segment);
        this.input = signs.slice(0, -keys.length).join('');
      } else if (keys === '\r' && this.offersFiles) this.input = this.input.replace(/@\S+$/, '@src/alpha.txt ');
      else if (keys === '\r') {
        const [, title] = this.input.match(/^\/rename (.*)$/) ?? [];
        if (title === undefined) this.sent.push(this.input);
        else if (this.renames) {
          setAgyTitle(id, title.trim());
          const [first, ...rest] = wrap(`Conversation renamed to: ${title.trim()}`, 50);
          this.chat = ['> /rename', `  ⎿  ${first}`, ...rest.map((row) => `     ${row}`)];
        }
        this.input = '';
      } else assert.fail(`unexpected ${JSON.stringify(keys)}`);
    }
  }

  async function open(options, bridge = {}) {
    agy = new Agy(options);
    terminal = await openFakeTerminal(id, {
      screen: agy.screen,
      onKeys: (t) => {
        agy.press(t.keys.at(-1));
        t.screen = agy.screen;
      },
      ...bridge,
    });
  }

  beforeEach(() => { id = addConversation({ title: 'Before' }); });
  afterEach(async () => {
    await terminal?.close();
    terminal = null;
    await sleep(850); // Until the terminal list is out of date
  });

  test('agy renames the session itself', async () => {
    await open();
    for (const title of ['Yeni ad: çalışma "x" 🙂', `${'uzun başlık '.repeat(9)}son`, 'fix @src/al']) {
      assert.deepEqual(await rename(id, title), { status: 200, ok: true, title, scope: 'agy' });
      assert.equal(store.getAgyTitle(id), title);
      assert.equal(await titleOf(id), title);
    }
    assert.deepEqual(terminal.keys.slice(0, 2), ['\x1b[200~/rename Yeni ad: çalışma "x" 🙂\x1b[201~', '\r'], 'pasted, so that nothing in it is a key');
    const typed = terminal.keys.length;
    await rename(id, 'fix @src/al');
    assert.equal(terminal.keys.length, typed, 'it has that name already');
    assert.equal((await daemon.get(`/api/sessions/${id}`)).body.actions.rename, 'agy');
    assert.deepEqual([terminal.prompts, agy.sent, agyLog('start')], [[], [], []]);
  });

  test('a title given before the session was opened there makes way', async () => {
    await rename(id, 'Only in Grawd');
    await open();
    assert.equal((await rename(id, 'In agy')).scope, 'agy');
    assert.equal(id in saved(), false);
    assert.equal(await titleOf(id), 'In agy');
  });

  test('unsent text there is left exactly as it was', async () => {
    for (const draft of ['half a thought', 'emoji 🙂']) {
      await open({ draft });
      const res = await rename(id, 'aile 👨‍👩‍👧 é 🇹🇷');
      assert.deepEqual([res.status, res.code], [409, 'terminal_draft']);
      assert.deepEqual([agy.input, agy.sent, store.getAgyTitle(id)], [draft, [], 'Before']);
      await terminal.close();
      await sleep(850);
    }
    // One that looks like nothing would still turn the command into a prompt
    await open({ draft: ' ' });
    assert.equal((await rename(id, 'x')).code, 'terminal_draft');
    assert.deepEqual([agy.input, agy.sent], [' ', []]);
  });

  test('is refused while the terminal has something else to do, and nothing is typed', async () => {
    await open();
    setRunning(id, true);
    assert.deepEqual(Object.values(await rename(id, 'x')).slice(0, 1), [409]);
    assert.equal((await rename(id, 'x')).code, 'session_running');
    setRunning(id, false);
    terminal.approvalOpen = true;
    assert.equal((await rename(id, 'x')).code, 'terminal_approval_open');
    terminal.approvalOpen = false;
    terminal.screen = [...agy.screen.slice(0, -1), 'Rewind Conversation', '> (current)', 'Keyboard: ↑/↓ Navigate  enter Select  esc Cancel'];
    assert.equal((await rename(id, 'x')).code, 'terminal_panel_open');
    assert.deepEqual(terminal.keys, []);
    await terminal.close();
    await sleep(850);
    terminal = await openFakeTerminal(id); // A bridge that does not report its screen
    assert.equal((await rename(id, 'x')).code, 'terminal_tab_outdated');
    assert.deepEqual([terminal.keys, store.getAgyTitle(id)], [[], 'Before']);
  });

  test('is not reported as done unless agy says so', async () => {
    await open({ renames: false });
    assert.equal((await rename(id, 'x')).code, 'config_unconfirmed');
    assert.equal(await titleOf(id), 'Before');
  });
});

test('the reply of agy is read from the screen, over several lines', () => {
  const screen = [
    '> /rename', '  ⎿  Conversation renamed to: old', '> /rename', '  ⎿  Conversation renamed to: uzun başlık uzun', '     başlık', '─'.repeat(20), '>',
  ];
  assert.equal(readRenameReply(screen), 'uzun başlık uzun başlık');
  assert.equal(readRenameReply(['  ⎿  Conversation renamed to: end']), 'end');
  assert.equal(readRenameReply(['Conversation renamed to: quoted', '  ⎿  Model set to X']), '');
});
