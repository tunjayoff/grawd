import crypto from 'node:crypto';
import { HttpError } from './errors.js';
import { askedArguments } from './tool-arguments.js';
import { findCall, readApproval, readSubagentApproval } from './terminal-screen.js';

const CTRL_K = '\x0b';
const ALT_J = '\x1bj';
const ESCAPE = '\x1b';
const POLL_MS = 200;
const POLLS = 10;
const ESCAPES = 4;
// A redraw can hide or half-draw a dialog for one frame, and the transcript may lag behind a fresh screen
const MISSES_UNTIL_GONE = 2;
const LOOKS_FOR_CALL = 3;

const MORE_LINES = /^\s*(?:…|\.\.\.)\s*\d+ more lines?\b/;
const HIDDEN_LINES = /^\s*⋯ \((\d+) lines? hidden\)$/;
const TRAILING_ELLIPSIS = /\.\.\.\s*$/;
const AUTO_APPROVE_HINT = /^\s*shift\+tab to auto-approve file edits\s*$/;
const OPTION_CURSOR = /^> (?=\d{1,2}\. )/;

const SUBAGENT_OPTIONS = [
  { optionId: '1', name: 'Yes, approve', kind: 'allow_once' },
  { optionId: '2', name: 'No, deny', kind: 'reject_once' },
];

const notPending = () => new HttpError(409, 'This approval is no longer waiting; nothing was typed into the terminal.', {
  code: 'permission_not_pending',
});

const read = (lines) => readApproval(lines) ?? readSubagentApproval(lines);
const isReject = ({ kind }) => kind.startsWith('reject');
const squash = (text) => String(text ?? '').replace(/\s+/g, '');
const eitherPrefix = (a, b) => Boolean(a && b) && (a.startsWith(b) || b.startsWith(a));
const callKey = (approval, call) => JSON.stringify([approval.question ?? approval.tool, call.agentId ?? null, call.id]);

function fileBody(rows) {
  const body = [...rows];
  if (AUTO_APPROVE_HINT.test(body.at(-1) ?? '')) body.pop();
  while (body.length && !body.at(-1).trim()) body.pop();
  if (MORE_LINES.test(body.at(-1) ?? '')) body.pop();
  return squash(body.join(''));
}

function commandBody(rows) {
  const last = rows.at(-1) ?? '';
  const hidden = last.match(HIDDEN_LINES)?.[1] ?? null;
  if (hidden) return { text: squash(rows.slice(0, -1).join('')), isCut: true, hidden };
  if (TRAILING_ELLIPSIS.test(last)) {
    return { text: squash([...rows.slice(0, -1), last.replace(TRAILING_ELLIPSIS, '')].join('')), isCut: true, hidden: null };
  }
  return { text: squash(rows.join('')), isCut: false, hidden: null };
}

/** Unverified commands only allow prefix matching when a terminal cut one off; an uncut command cannot be shorter. */
function isSameCommand(rowsA, rowsB) {
  if (squash(rowsA.join('')) === squash(rowsB.join(''))) return true;
  const a = commandBody(rowsA);
  const b = commandBody(rowsB);
  if (!a.isCut && !b.isCut) return false;
  if (a.hidden && b.hidden) return a.hidden === b.hidden && a.text === b.text;
  if (a.isCut && b.isCut) return eitherPrefix(a.text, b.text);
  const [cut, full] = a.isCut ? [a.text, b.text] : [b.text, a.text];
  return Boolean(cut) && full.length > cut.length && full.startsWith(cut);
}

/** Whether two unverified approvals still show the same dialog, ignoring cursor moves and terminal resizes. */
function isSameUnverified(a, b) {
  if (a.question !== b.question || a.tool !== b.tool || Boolean(a.isCommand) !== Boolean(b.isCommand)) return false;
  if (a.tool) return squash(a.shown) === squash(b.shown);
  if (a.shown.length === 0 || b.shown.length === 0) {
    if (a.shown.length !== b.shown.length) return false;
    const strip = (lines) => squash(lines.map((line) => line.replace(OPTION_CURSOR, '  ')).join(''));
    return strip(a.lines) === strip(b.lines);
  }
  if (a.isCommand) return isSameCommand(a.shown, b.shown);
  const [headA, ...restA] = a.shown;
  const [headB, ...restB] = b.shown;
  const [headerA, headerB] = [squash(headA), squash(headB)];
  const [bodyA, bodyB] = [fileBody(restA), fileBody(restB)];
  if (!bodyA && !bodyB) return headerA === headerB;
  return eitherPrefix(headerA, headerB) && eitherPrefix(bodyA, bodyB);
}

/** Approvals that agy shows in terminals, offered to the phone in the same form as those of `agy acp`. */
export class TerminalApprovals {
  #open = new Map(); // sessionId -> { key, approval, call, sockPath, permission, misses, looks, isAnswering }

  /** `readCalls(sessionId, isSubagent)` returns the tool calls that the agent, or its subagents, have made last. */
  constructor({ bridge, broadcast, readCalls, sleep }) {
    Object.assign(this, { bridge, broadcast, readCalls, sleep });
  }

  list() {
    return [...this.#open.values()].map((entry) => entry.permission).filter(Boolean);
  }

  get sessionIds() {
    return new Set(this.list().map((permission) => permission.sessionId));
  }

  find(sessionId) {
    return this.#open.get(sessionId)?.permission ?? null;
  }

  has(requestId) {
    return this.list().some((permission) => permission.requestId === requestId);
  }

  /** Takes over what the terminal shows now. `term` is null when no terminal has reported the session. */
  sync(sessionId, term) {
    const entry = this.#open.get(sessionId);
    if (entry?.isAnswering) return;
    const approval = term?.screen ? read(term.screen) : null;
    if (!approval) {
      if (entry && ++entry.misses >= MISSES_UNTIL_GONE) this.#close(sessionId, null);
      return;
    }
    const call = findCall(approval, this.readCalls(sessionId, Boolean(approval.tool)));
    const key = call ? callKey(approval, call) : null;
    if (entry) {
      if (key && entry.key === key) {
        Object.assign(entry, { approval, call, sockPath: term.sockPath, misses: 0 });
        return;
      }
      if (!key && !entry.key && isSameUnverified(entry.approval, approval)) {
        Object.assign(entry, { approval, sockPath: term.sockPath, misses: 0 });
        if (!entry.permission && ++entry.looks >= LOOKS_FOR_CALL) this.#announce(sessionId, entry);
        return;
      }
      // Tolerate one mismatching frame on a verified dialog (e.g. a half-drawn redraw) before closing it
      if (entry.key && !key && ++entry.misses < MISSES_UNTIL_GONE) return;
      this.#close(sessionId, null);
    }
    const opened = { key, approval, call, sockPath: term.sockPath, permission: null, misses: 0, looks: 1, isAnswering: false };
    this.#open.set(sessionId, opened);
    if (call) this.#announce(sessionId, opened);
  }

  /** Has to be called regularly with the sessions that are open in a terminal: the approvals of others end. */
  keepOnly(openSessionIds) {
    for (const sessionId of [...this.#open.keys()]) if (!openSessionIds.has(sessionId)) this.sync(sessionId, null);
  }

  #announce(sessionId, entry) {
    const { approval, call } = entry;
    const args = askedArguments(call?.args);
    const options = approval.tool ? SUBAGENT_OPTIONS : approval.options;
    entry.permission = {
      requestId: crypto.randomUUID(),
      sessionId,
      source: 'terminal',
      title: approval.question ?? `${call?.agentTitle || 'Subagent'}: ${approval.tool}`,
      kind: approval.isCommand || typeof args.CommandLine === 'string' ? 'execute' : 'other',
      rawInput: {
        ...(call ? args : { CommandLine: [approval.shown].flat().join('\n') }),
        ...(approval.reason && { Reason: approval.reason.replace(/^Reason: /, '') }),
      },
      // Nothing may be allowed from afar that could not be shown for certain
      options: call ? options : options.filter(isReject),
      isVerified: Boolean(call),
      createdAt: new Date().toISOString(),
    };
    this.broadcast({ type: 'permission_request', permission: entry.permission });
  }

  #close(sessionId, optionId) {
    const { permission } = this.#open.get(sessionId);
    this.#open.delete(sessionId);
    if (permission) this.broadcast({ type: 'permission_resolved', sessionId, requestId: permission.requestId, optionId });
  }

  async respond(requestId, optionId, cancelled) {
    const [sessionId, entry] = [...this.#open].find(([, { permission }]) => permission?.requestId === requestId) ?? [];
    if (!entry) throw notPending();
    if (entry.isAnswering) throw new HttpError(409, 'The previous answer is still being sent.', { code: 'answer_in_progress' });
    const { options } = entry.permission;
    const option = cancelled ? options.find(isReject) : options.find((o) => o.optionId === optionId);
    if (!option) throw new HttpError(400, 'Unknown permission option');
    if (!isReject(option)) {
      const current = findCall(entry.approval, this.readCalls(sessionId, Boolean(entry.approval.tool)));
      if (!current || callKey(entry.approval, current) !== entry.key) {
        this.#close(sessionId, null);
        throw notPending();
      }
    }
    entry.isAnswering = true;
    try {
      if (!entry.approval.tool) await this.#press(entry, option.optionId);
      else if (isReject(option)) await this.#denySubagent(entry);
      else await this.#press(entry, CTRL_K);
      await this.#waitUntilGone(entry);
    } catch (err) {
      entry.isAnswering = false;
      if (err.code === 'permission_not_pending') this.#close(sessionId, null);
      throw err;
    }
    this.#close(sessionId, option.optionId);
  }

  /** The bridge checks once more that the very same dialog is open: anything else must not receive the key. */
  async #press(entry, keys, expect = entry.approval.lines) {
    const sent = await this.bridge.sendRawKeysToSocket(entry.sockPath, keys, { expect }).catch(() => ({ ok: false }));
    if (sent.ok) return;
    if (sent.reason === 'screen_changed') throw notPending();
    throw new HttpError(502, 'The terminal did not respond; check it on the PC.', { code: 'terminal_no_response' });
  }

  async #waitFor(entry, check) {
    for (let i = 0; i < POLLS; i++) {
      await this.sleep(POLL_MS);
      const screen = await this.bridge.readScreen(entry.sockPath);
      const found = screen && check(screen.lines);
      if (found) return found;
    }
    return null;
  }

  async #waitUntilGone(entry) {
    const before = entry.approval.lines.join('\n');
    const isGone = await this.#waitFor(entry, (lines) => read(lines)?.lines.join('\n') !== before);
    if (isGone) return;
    throw new HttpError(409, 'The terminal has not confirmed the answer yet; check it there or try again.', {
      code: 'answer_unconfirmed',
    });
  }

  /** agy can only deny a subagent's request on that subagent's own page. */
  async #denySubagent(entry) {
    const { agentId } = entry.call ?? {};
    const page = (lines) => lines.find((line) => /^\s*ID: [0-9a-f-]{36}$/.test(line));
    await this.#press(entry, ALT_J);
    const idRow = await this.#waitFor(entry, (lines) => lines.some((line) => /\b2\. No, deny$/.test(line)) && page(lines));
    if (idRow && (!agentId || idRow.trim() === `ID: ${agentId}`)) await this.#press(entry, '2', [idRow]);
    // The first Escape can end a selection only. Anywhere but on that page, it would stop the turn
    for (let i = 0; i < ESCAPES; i++) {
      await this.sleep(POLL_MS);
      const row = page((await this.bridge.readScreen(entry.sockPath))?.lines ?? []);
      if (!row) break;
      await this.#press(entry, ESCAPE, [row]).catch((err) => { if (err.code !== 'permission_not_pending') throw err; });
    }
  }
}
