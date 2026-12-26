import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import https from 'node:https';
import net from 'node:net';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { setTimeout as sleep } from 'node:timers/promises';
import WebSocket from 'ws';
import { showsLines } from '../../../windows/tui-queue.js';
import { home } from './env.js';

const { AGY_BRAIN_DIR, AGY_CONVERSATIONS_DIR, AGY_DATA_DIR, AGY_DB_PATH, CONFIG_DIR, loadOrCreateConfig } = await import('../../src/config.js');
const { createBridgeServer } = await import('../../src/server.js');

const LOG_PATH = path.join(home, 'agy-log.jsonl');
const BEHAVIOR_PATH = path.join(home, 'agy-behavior.json');

export async function waitFor(check, message, timeoutMs = 20_000) {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const value = await check();
    if (value) return value;
    if (Date.now() > deadline) assert.fail(`Timed out waiting for ${message}`);
    await sleep(20);
  }
}

// ---- Antigravity's own files -----------------------------------------------------------------

export function createDatabase() {
  fs.mkdirSync(AGY_DATA_DIR, { recursive: true });
  fs.rmSync(AGY_DB_PATH, { force: true });
  const db = new DatabaseSync(AGY_DB_PATH);
  db.exec(`
    CREATE TABLE conversation_summaries (
      conversation_id text PRIMARY KEY, title text DEFAULT '', preview text DEFAULT '', step_count integer DEFAULT 0,
      last_modified_time text, workspace_uris text, status text DEFAULT '', agent_name text DEFAULT '',
      parent_conversation_id text DEFAULT '', not_fully_idle numeric DEFAULT 0, killed numeric DEFAULT 0,
      last_user_input_time text DEFAULT ''
    );
    CREATE VIRTUAL TABLE conversations_fts USING fts5(conversation_id UNINDEXED, title);
  `);
  db.close();
}

const START = Date.now();
let nextModified = 0;

export function addConversation({ id = crypto.randomUUID(), title = 'Test', cwd = home, running = false, parentId = '', agentName = '' } = {}) {
  const db = new DatabaseSync(AGY_DB_PATH);
  db.prepare(`
    INSERT INTO conversation_summaries (conversation_id, title, last_modified_time, workspace_uris, status, parent_conversation_id, agent_name)
    VALUES (?, ?, ?, ?, ?, ?, ?)
  `).run(
    id, title, new Date(START - 60_000 + nextModified++ * 1000).toISOString(),
    JSON.stringify([`file://${encodeURI(cwd)}`]), statusValue(running), parentId, agentName,
  );
  db.prepare('INSERT INTO conversations_fts (conversation_id, title) VALUES (?, ?)').run(id, title);
  db.close();
  return id;
}

const statusValue = (running) => (running ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE');

export function setRunning(id, running) {
  const db = new DatabaseSync(AGY_DB_PATH);
  db.prepare('UPDATE conversation_summaries SET status = ? WHERE conversation_id = ?').run(statusValue(running), id);
  db.close();
}

/** A subagent without a turn that waits for its own command, and the agent that waits for a subagent. */
export function setWaiting(id, waiting) {
  const db = new DatabaseSync(AGY_DB_PATH);
  db.prepare("UPDATE conversation_summaries SET status = 'CASCADE_RUN_STATUS_IDLE', not_fully_idle = ? WHERE conversation_id = ?").run(Number(waiting), id);
  db.close();
}

export function setKilled(id) {
  const db = new DatabaseSync(AGY_DB_PATH);
  db.prepare("UPDATE conversation_summaries SET status = 'CASCADE_RUN_STATUS_IDLE', not_fully_idle = 0, killed = 1 WHERE conversation_id = ?").run(id);
  db.close();
}

/** What agy tells the main agent about its subagents, as 1.5.32 writes it. */
export const NOTES = {
  cancelled: (id) => `Subagent "${id}" has been explicitly canceled by the user and will be idle until you send a message to it directly.`,
  gone: (id) => `Subagent ${id} has gone idle. This was the subagent's most recent response: done`,
  all: () => '[Notice] All your subagents and background tasks have been stopped due to user force cancellation. If you want a subagent to continue working, it needs to be revived by sending it a new message.',
};

export function leaveNote(conversationId, content, { sender = 'system', at = new Date() } = {}) {
  const dir = path.join(AGY_BRAIN_DIR, conversationId, '.system_generated', 'messages');
  fs.mkdirSync(dir, { recursive: true });
  const note = { id: crypto.randomUUID(), recipient: conversationId, sender, timestamp: at.toISOString(), hideFromUser: true, content };
  fs.writeFileSync(path.join(dir, `${note.id}.json`), JSON.stringify(note));
}

export function transcriptPath(id) {
  return path.join(AGY_BRAIN_DIR, id, '.system_generated', 'logs', 'transcript.jsonl');
}

export function appendSteps(id, steps) {
  fs.mkdirSync(path.dirname(transcriptPath(id)), { recursive: true });
  fs.appendFileSync(transcriptPath(id), steps.map((s) => JSON.stringify(s) + '\n').join(''));
}

export const stepsDbPath = (id) => path.join(AGY_CONVERSATIONS_DIR, `${id}.db`);

/** The database that agy keeps for one conversation: the only place that shows a rewind at once. */
export function writeStepsDb(id, stepCount) {
  fs.mkdirSync(AGY_CONVERSATIONS_DIR, { recursive: true });
  const db = new DatabaseSync(stepsDbPath(id));
  db.exec('PRAGMA journal_mode = WAL; CREATE TABLE IF NOT EXISTS steps (idx integer PRIMARY KEY, step_type integer, status integer)');
  db.prepare('DELETE FROM steps WHERE idx >= ?').run(stepCount);
  const insert = db.prepare('INSERT OR IGNORE INTO steps VALUES (?, 15, 3)');
  for (let i = 0; i < stepCount; i++) insert.run(i);
  db.close();
}

export function setStepStatus(id, index, status) {
  const db = new DatabaseSync(stepsDbPath(id));
  db.prepare('UPDATE steps SET status = ? WHERE idx = ?').run(status, index);
  db.close();
}

/** Makes the files of a conversation look as if nobody had written to them for a while. */
export function letSettle(id, seconds = 60) {
  const then = new Date(Date.now() - seconds * 1000);
  for (const file of [transcriptPath(id), stepsDbPath(id), `${stepsDbPath(id)}-wal`]) {
    if (fs.existsSync(file)) fs.utimesSync(file, then, then);
  }
}

export function questionStep(stepIndex, questions) {
  return {
    step_index: stepIndex,
    type: 'PLANNER_RESPONSE',
    tool_calls: [{ name: 'ask_question', args: { questions: JSON.stringify(questions) } }],
  };
}

// ---- Fake agy ---------------------------------------------------------------------------------

export function resetAgy(behavior = {}) {
  fs.rmSync(LOG_PATH, { force: true });
  setAgyBehavior(behavior);
}

/**
 * Maps a JSON-RPC method to the error message it should fail with, or to `{ hold: true }`: then it answers once the
 * behavior no longer says so. `schema` is what SCHEMA asks.
 */
export function setAgyBehavior(behavior) {
  fs.writeFileSync(BEHAVIOR_PATH, JSON.stringify(behavior));
}

export function agyLog(event) {
  if (!fs.existsSync(LOG_PATH)) return [];
  const entries = fs.readFileSync(LOG_PATH, 'utf8').split('\n').filter(Boolean).map((l) => JSON.parse(l));
  return event ? entries.filter((e) => e.event === event) : entries;
}

function isAlive(pid) {
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
}

export function liveAgents() {
  return agyLog('start').filter((e) => isAlive(e.pid));
}

// ---- Fake terminal bridge ---------------------------------------------------------------------

/**
 * Speaks the grawd-bridge.py socket protocol for one open terminal and records what it was told to type.
 * `reply(request)` replaces the answer to anything but `info`; returning null hangs up without one.
 * With `screen` it is a bridge of protocol 3 or later: it shows these lines, and types keys only while `expect` is among
 * them. `beforeKeys(terminal, keys)` is what somebody at the PC does at the very last moment. `knowsLastRead: false` makes
 * it one of the first bridges of protocol 4, which do not compare `lastReadAt`.
 */
export async function openFakeTerminal(conversationId, {
  queuedMessages = [], approvalOpen = false, screen, protocol = screen ? 3 : 2, args = [], beforeKeys, onKeys, reply,
  knowsLastRead = protocol >= 4, onPrompt, pid = process.pid,
} = {}) {
  const dir = path.join(CONFIG_DIR, 'terminals');
  fs.mkdirSync(dir, { recursive: true });
  // The daemon ignores sockets whose name is not a live process id
  const sockPath = path.join(dir, `${pid}.sock`);
  fs.rmSync(sockPath, { force: true });
  const terminal = { conversationId, sockPath, keys: [], prompts: [], queuedMessages, approvalOpen, screen, reply };
  const server = net.createServer((conn) => {
    let buf = '';
    conn.setEncoding('utf8');
    conn.on('error', () => {}); // The daemon does not wait for a slow answer, and on a busy PC every answer can be slow
    conn.on('data', (chunk) => {
      buf += chunk;
      if (!buf.includes('\n')) return;
      const req = JSON.parse(buf);
      if (req.action === 'send_keys') beforeKeys?.(terminal, req.keys);
      const isExact = protocol >= 4 && req.exact === true; // Older ones do not know the word
      const isTouched = knowsLastRead && (req.lastReadAt ?? terminal.lastReadAt ?? 0) !== (terminal.lastReadAt ?? 0);
      const isExpected = !terminal.screen || (!isTouched && showsLines(terminal.screen, req.expect ?? [], isExact));
      if (req.action === 'send_keys' && isExpected) {
        terminal.keys.push(req.keys);
        onKeys?.(terminal);
      }
      if (req.action === 'inject_prompt') {
        terminal.prompts.push(req.text);
        onPrompt?.(terminal);
      }
      if (req.action === 'cancel') terminal.keys.push('CANCEL');
      const answer = req.action === 'info' ? undefined : terminal.reply?.(req);
      if (answer === null) return conn.destroy();
      conn.end(JSON.stringify(answer ?? {
        ok: isExpected, error: isExpected ? undefined : 'screen_changed', protocol, pid,
        cwd: home, conversationId: terminal.conversationId, args, queuedMessages: terminal.queuedMessages, approvalOpen: terminal.approvalOpen, screen: terminal.screen,
        lastReadAt: terminal.lastReadAt,
      }) + '\n');
    });
  });
  await new Promise((resolve) => { server.listen(sockPath, resolve); });
  terminal.close = () => new Promise((resolve) => { server.close(resolve); });
  return terminal;
}

// ---- Daemon and client ------------------------------------------------------------------------

export async function startDaemon(options) {
  const config = loadOrCreateConfig();
  const bridge = createBridgeServer(config, options);
  await new Promise((resolve) => { bridge.server.listen(0, '127.0.0.1', resolve); });
  const { port } = bridge.server.address();
  // The daemon advertises this port to clients; the default one may belong to a real daemon on this machine
  config.port = port;
  let { token } = config;

  function request(method, urlPath, { body, headers = {}, auth = true, bearer = token } = {}) {
    return new Promise((resolve, reject) => {
      const req = https.request({
        host: '127.0.0.1', port, method, path: urlPath, ca: config.tls.cert, checkServerIdentity: () => undefined,
        headers: { ...(auth && { Authorization: `Bearer ${bearer}` }), ...headers },
      }, (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('error', reject);
        res.on('end', () => {
          const raw = Buffer.concat(chunks);
          const isJson = String(res.headers['content-type']).startsWith('application/json');
          resolve({ status: res.statusCode, headers: res.headers, raw, body: isJson ? JSON.parse(raw.toString()) : null });
        });
      });
      req.on('error', reject);
      req.end(body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body));
    });
  }

  async function connect({ bearer = token } = {}) {
    const ws = new WebSocket(`wss://127.0.0.1:${port}/ws`, {
      ca: config.tls.cert, checkServerIdentity: () => undefined, headers: { Authorization: `Bearer ${bearer}` },
    });
    const events = [];
    ws.on('message', (data) => events.push(JSON.parse(data.toString())));
    await new Promise((resolve, reject) => {
      ws.once('open', resolve);
      ws.once('error', reject);
    });
    return {
      ws,
      events,
      of: (type) => events.filter((e) => e.type === type),
      next: (type, match = () => true) => waitFor(() => events.find((e) => e.type === type && match(e)), `event ${type}`),
    };
  }

  return {
    config,
    port,
    bridge,
    connect,
    get token() { return token; },
    set token(value) { token = value; },
    request,
    get: (p, opts) => request('GET', p, opts),
    post: (p, body = {}, opts) => request('POST', p, { body, ...opts }),
    del: (p, opts) => request('DELETE', p, opts),
    close: () => bridge.close(),
  };
}
