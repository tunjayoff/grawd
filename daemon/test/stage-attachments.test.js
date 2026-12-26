import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { after, afterEach, beforeEach, describe, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { PANELS } from './fixtures/panels.js';
import {
  addConversation, appendSteps, createDatabase, openFakeTerminal, resetAgy, setRunning, startDaemon, waitFor,
} from './helpers/harness.js';

const { AGY_BRAIN_DIR } = await import('../src/config.js');
const { TerminalBridge } = await import('../src/terminal-bridge.js');

createDatabase();
const daemon = await startDaemon({ terminalBridge: new TerminalBridge({ scanLocks: async () => ({ locks: new Map(), complete: true }) }) });
after(() => daemon.close());

const RULE = '─'.repeat(80);
const IDLE = '? for shortcuts                                             Gemini 3.1 Pro · low';
const PIXEL = { data: Buffer.from('not really a picture').toString('base64'), mimeType: 'image/png', name: 'shot.png' };
const strip = (count) => (count === 1
  ? '  ▸ 📎 1 media attached (file, 95 KB, image/png)  (ctrl+o to expand)'
  : `  ▸ 📎 ${count} media attached  (ctrl+o to expand)`);

let id;
let terminal;
let tui;

/** An agy at its input box that attaches what is pasted, as soon as it `reads` it, and whose bridge knows how to do that. */
async function open({ attached = 0, text = '>', reads = true, knowsStaging = true, ...options } = {}) {
  id = addConversation({ cwd: home });
  appendSteps(id, [{ step_index: 1, type: 'USER_INPUT', content: 'hi' }, { step_index: 2, type: 'PLANNER_RESPONSE', content: 'hello' }]);
  tui = { attached, text, staged: [], panel: null };
  terminal = await openFakeTerminal(id, {
    screen: [],
    protocol: 4,
    reply: (req) => {
      if (req.action !== 'stage_attachments') return undefined;
      if (!knowsStaging) return { ok: true, protocol: 4 };
      if (tui.refuses) return { ok: false, error: tui.refuses };
      tui.staged.push(req.attachments);
      setTimeout(() => { if (reads) tui.attached += req.attachments.length; }, 150);
      return { ok: true, staged: true };
    },
    ...options,
  });
  Object.defineProperty(terminal, 'screen', {
    get: () => ['  hello', '', ...(tui.attached ? [strip(tui.attached)] : []), RULE, tui.text, RULE, ...(tui.panel ?? []), IDLE],
  });
}

const stage = async (body = { images: [PIXEL] }) => {
  const { status, body: answer } = await daemon.post(`/api/sessions/${id}/stage-attachments`, body);
  return status === 200 ? answer : answer.code ?? status;
};
const session = async () => (await daemon.get(`/api/sessions/${id}`)).body;
const uploads = () => {
  const dir = path.join(AGY_BRAIN_DIR, id, '.user_uploaded');
  return fs.existsSync(dir) ? fs.readdirSync(dir) : [];
};
const nothing = () => assert.deepEqual([tui.staged, terminal.keys, terminal.prompts], [[], [], []]);

beforeEach(() => resetAgy());
afterEach(async () => {
  await terminal?.close();
  terminal = null;
  await sleep(850); // Until the terminal list is out of date
});

describe('images of the phone are attached in the terminal', () => {
  test('and nothing is sent', async () => {
    await open();
    assert.equal((await session()).actions.stageAttachments, true);
    assert.equal((await session()).terminalAttachments, null);
    assert.deepEqual(await stage(), { ok: true, terminalAttachments: { count: 1, summary: '95 KB, image/png' } });
    assert.equal(tui.staged.length, 1);
    const [file] = tui.staged[0];
    assert.equal(fs.readFileSync(file, 'utf8'), 'not really a picture');
    assert.deepEqual([terminal.keys, terminal.prompts], [[], []]);
    assert.deepEqual((await session()).terminalAttachments, { count: 1, summary: '95 KB, image/png' });
  });

  test('next to what is there already, also when a message is begun', async () => {
    await open({ attached: 1, text: '> half a thought' });
    assert.deepEqual(await stage({ images: [PIXEL, PIXEL] }), { ok: true, terminalAttachments: { count: 3, summary: '' } });
    assert.equal(new Set(tui.staged[0]).size, 2);
  });

  test('once, however often the phone asks', async () => {
    await open();
    const body = { images: [PIXEL], clientId: 'stage-1' };
    const answers = await Promise.all([stage(body), stage(body)]);
    answers.push(await stage(body));
    for (const answer of answers) assert.deepEqual(answer, { ok: true, terminalAttachments: { count: 1, summary: '95 KB, image/png' } });
    assert.equal(tui.staged.length, 1);
    assert.equal((await stage({ ...body, clientId: 'stage-2' })).terminalAttachments.count, 2);
    assert.equal(await stage({ ...body, clientId: '../x' }), 'invalid_client_id');
  });

  test('one request after the other', async () => {
    await open();
    const counts = (await Promise.all([stage(), stage()])).map((answer) => answer.terminalAttachments.count);
    assert.deepEqual(counts.sort(), [1, 2]);
  });

  test('and go with the next prompt of the phone', async () => {
    await open({ attached: 1 });
    assert.equal((await daemon.post(`/api/sessions/${id}/prompt`, { text: 'what is this?', images: [PIXEL] })).status, 202);
    assert.deepEqual(terminal.prompts, ['what is this?']);
    assert.equal(terminal.keys.length, 1, 'the image of the phone, pasted next to the one of the PC');
  });
});

describe('nothing is attached', () => {
  test('in a tab whose bridge does not know how, and a repeated request is a new one', async () => {
    await open({ knowsStaging: false });
    const body = { images: [PIXEL], clientId: 'stage-3' };
    for (let i = 0; i < 2; i++) assert.equal(await stage(body), 'terminal_tab_outdated');
    assert.deepEqual(uploads(), [], 'and no file is left behind');
    nothing();
  });

  test('in a tab that does not even show its screen', async () => {
    await open();
    await terminal.close();
    terminal = await openFakeTerminal(id, { protocol: 2 });
    assert.equal(await stage(), 'terminal_tab_outdated');
  });

  test('while a panel or a dialog is open', async () => {
    await open();
    for (const [name, panel] of Object.entries(PANELS).slice(0, 3)) {
      tui.panel = panel;
      if (await stage() !== 'terminal_panel_open') assert.fail(name);
    }
    tui.panel = null;
    tui.refuses = 'approval_open'; // It has opened after the daemon has looked
    assert.equal(await stage(), 'terminal_approval_open');
    tui.refuses = 'something else';
    assert.equal(await stage(), 'terminal_no_response');
    assert.deepEqual(uploads(), []);
    nothing();
  });

  test('to a command for the shell, which the path would become a part of', async () => {
    await open({ text: '!' });
    assert.equal(await stage(), 'terminal_draft');
    nothing();
  });

  test('while a turn is running', async () => {
    await open();
    setRunning(id, true);
    assert.equal((await session()).actions.stageAttachments, false);
    assert.equal(await stage(), 'session_running');
    nothing();
  });

  test('to a subagent, to nothing, or without a terminal', async () => {
    await open();
    assert.equal(await stage({ images: [] }), 400);
    assert.equal(await stage({ images: [{ name: 'empty' }] }), 400);
    const child = addConversation({ parentId: id, agentName: 'self' });
    assert.equal((await daemon.get(`/api/sessions/${child}`)).body.actions.stageAttachments, false);
    const other = addConversation();
    assert.equal((await daemon.get(`/api/sessions/${other}`)).body.actions.stageAttachments, false);
    assert.equal((await daemon.post(`/api/sessions/${other}/stage-attachments`, { images: [PIXEL] })).body.code, 'terminal_not_synced');
    nothing();
  });

  test('is what the phone is told when agy does not show it', { timeout: 30_000 }, async () => {
    await open({ reads: false });
    assert.equal(await stage(), 'stage_unconfirmed');
    assert.equal(uploads().length, 1, 'agy may still read it');
  });
});

describe('what is attached at the PC', () => {
  test('is shown on the phone as it comes and goes', async () => {
    await open();
    const phone = await daemon.connect();
    phone.ws.send(JSON.stringify({ type: 'watch', sessionId: id, delta: true }));
    assert.equal((await phone.next('transcript_updated')).terminalAttachments, null);
    const next = (match) => phone.next('session_delta', (e) => match(e.payload.terminalAttachments));

    tui.attached = 1;
    assert.deepEqual((await next((it) => it?.count === 1)).payload.terminalAttachments, { count: 1, summary: '95 KB, image/png' });
    tui.attached = 2;
    await next((it) => it?.count === 2);
    phone.events.length = 0;
    tui.attached = 0;
    await next((it) => it === null);
    phone.ws.terminate();
  });

  test('is still there behind a dialog, and gone with the terminal', async () => {
    await open({ attached: 1 });
    const attached = async () => (await session()).terminalAttachments?.count ?? 0;
    await waitFor(async () => await attached() === 1, 'the attachment');
    Object.defineProperty(terminal, 'screen', { value: ['Run this command?', '> 1. Yes, run command', '  2. No, cancel', '', '  ↑/↓ Navigate · tab Amend', '', IDLE] });
    await sleep(2500);
    assert.equal(await attached(), 1);
    await terminal.close();
    terminal = null;
    await waitFor(async () => await attached() === 0, 'the end');
  });
});

test('apps can tell that this daemon knows how', async () => {
  assert.ok((await daemon.get('/api/status')).body.capabilities.includes('stage_attachments'));
});
