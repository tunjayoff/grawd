import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { AcpWorker } from './acp-worker.js';
import { HttpError } from './errors.js';
import { CONFIG_DIR } from './config.js';
import { isConversationId } from './ids.js';
import { countSteps } from './lineage.js';
import { OwnTurns } from './own-turns.js';
import { planFromToolCall } from './plan.js';
import { deleteConversation } from './system.js';
import { askedArguments } from './tool-arguments.js';
import { findMentionedFiles } from './workspace-files.js';

const IDLE_TIMEOUT_MS = 15 * 60 * 1000;
const BYPASS_MODE = 'bypass';
// The real `agy` runs un-gated only through its CLI flag; this is the closest ACP mode to pair with it.
const ACP_MODE_FOR_BYPASS = 'auto';
// The conversation database reports the end of a turn a little after ACP does
const COMPLETION_ECHO_MS = 30_000;
// Tokens arrive far faster than a phone can draw them
const STREAM_FLUSH_MS = 40;
// Older versions fork the whole conversation, whatever message is named
const FIRST_VERSION_WITH_FORK_POINTS = [1, 5, 28];
const FORK_RECORDED_MS = 3000;
const FORK_POLL_MS = 50;
const INVALID_PARAMS = -32602;
const METHOD_NOT_FOUND = -32601;

export class AcpManager {
  #workers = new Set();
  #attaching = new Map(); // sessionId -> Promise<state>
  #permissions = new Map(); // requestId -> { state, worker, rpcId, permission }
  #questions = new Map(); // requestId -> { state, worker, rpcId, schema, question }
  #turnEndedAt = new Map(); // sessionId -> epoch ms
  ownTurns = new OwnTurns(path.join(CONFIG_DIR, 'turns.json'));
  #starting = new Map(); // sessionId -> { cancelled } of the prompt whose turn has not reached the agent yet
  #sendEvent;
  #unsentDeltas = new Map(); // sessionId -> stream event whose delta is still growing
  #flushTimer = null;

  constructor(broadcast, { idleTimeoutMs = IDLE_TIMEOUT_MS } = {}) {
    this.#sendEvent = broadcast;
    this.idleTimeoutMs = idleTimeoutMs;
    this.sessions = new Map();
  }

  /** Streamed text goes first, so no event overtakes the tokens that preceded it. */
  broadcast(event) {
    this.#flushDeltas();
    this.#sendEvent(event);
  }

  #broadcastDelta(type, sessionId, delta) {
    const unsent = this.#unsentDeltas.get(sessionId);
    if (unsent?.type === type) {
      unsent.delta += delta;
      return;
    }
    if (unsent) this.#flushDeltas();
    this.#unsentDeltas.set(sessionId, { type, sessionId, delta });
    this.#flushTimer ??= setTimeout(() => this.#flushDeltas(), STREAM_FLUSH_MS);
  }

  #flushDeltas() {
    clearTimeout(this.#flushTimer);
    this.#flushTimer = null;
    const events = [...this.#unsentDeltas.values()];
    this.#unsentDeltas.clear();
    for (const event of events) this.#sendEvent(event);
  }

  // ---- Read model ----------------------------------------------------------------------------

  getLiveMap() {
    const map = new Map();
    for (const [id, s] of this.sessions) {
      map.set(id, {
        attached: isAttached(s),
        running: s.running,
        title: s.title,
        userInitiated: Boolean(s.userInitiated),
        currentModelId: s.currentModelId,
        currentModeId: s.currentModeId,
        pendingPermission: s.pendingPermissions[0] || null,
        pendingQuestion: s.pendingQuestions[0] || null,
        lastError: s.lastError || '',
      });
    }
    return map;
  }

  getSessionState(sessionId) {
    const s = this.sessions.get(sessionId);
    if (!s) return null;
    // The snapshot contains the streamed text so far; sending the same tokens after it would double them
    this.#flushDeltas();
    return {
      sessionId,
      cwd: s.cwd,
      title: s.title,
      attached: isAttached(s),
      running: s.running,
      userInitiated: Boolean(s.userInitiated),
      currentModelId: s.currentModelId,
      currentModeId: s.currentModeId,
      configOptions: s.configOptions,
      availableModels: s.availableModels,
      availableModes: s.availableModes,
      availableCommands: s.availableCommands,
      usage: s.usage,
      plan: s.plan,
      pendingPermissions: s.pendingPermissions,
      pendingQuestion: s.pendingQuestions[0] || null,
      streaming: s.streaming,
      queuedMessages: publicQueue(s),
    };
  }

  getPendingPermissions() {
    return [...this.sessions.values()].flatMap((s) => s.pendingPermissions);
  }

  /** True while ACP itself announces turn ends, so the transcript watcher must not announce them again. */
  ownsTurnEvents(sessionId) {
    if (this.#attaching.has(sessionId) || isAttached(this.sessions.get(sessionId))) return true;
    return Date.now() - (this.#turnEndedAt.get(sessionId) || 0) < COMPLETION_ECHO_MS;
  }

  // ---- Session lifecycle ---------------------------------------------------------------------

  async createSession({ cwd, modelId, modeId, thoughtLevel }) {
    const state = createSessionState(null, requireDirectory(cwd));
    state.userInitiated = true;
    const bypass = modeId === BYPASS_MODE;
    const worker = this.#spawnWorker(state, bypass);
    try {
      await initialize(worker);
      const res = await worker.request('session/new', { cwd: state.cwd, mcpServers: [] });
      state.sessionId = res.sessionId;
      hydrateMetadata(state, res);
      if (modelId) await this.#applyModel(state, modelId);
      if (modeId) await this.#applyMode(state, modeId);
      if (thoughtLevel) await this.#applyConfigOption(state, 'thought_level', thoughtLevel);
    } catch (err) {
      await this.#dispose(state);
      throw err;
    }
    return this.#addSession(state);
  }

  #addSession(state) {
    this.sessions.set(state.sessionId, state);
    this.#touchIdle(state);
    this.broadcast({ type: 'session_created', session: this.getSessionState(state.sessionId) });
    return this.getSessionState(state.sessionId);
  }

  /**
   * Opens a new session that has the first `stepCount` steps of another one, which stays as it is and may be open
   * elsewhere. Where to fork is told in a field that agy does not document, and one that it does not understand it
   * ignores without a word. So the result is counted, and thrown away if it is not what was asked for.
   */
  async forkSession(sourceId, { cwd, lastStep, stepCount, modeId = '' }) {
    const state = createSessionState(null, resolveResumeDirectory(cwd));
    state.userInitiated = true;
    const worker = this.#spawnWorker(state, false);
    try {
      if (!canForkAtMessage(await initialize(worker))) throw forkNotSupported();
      const res = await worker.request('session/fork', {
        sessionId: sourceId,
        cwd: state.cwd,
        mcpServers: [],
        _meta: { jetbrains: { air: { fork: { messageId: `step-${lastStep}` } } } },
      }).catch((err) => { throw toForkError(err); });
      if (!isConversationId(res?.sessionId) || res.sessionId === sourceId) throw forkMismatch();
      state.sessionId = res.sessionId;
      if (!await hasSteps(state.sessionId, stepCount)) throw forkMismatch();
      hydrateMetadata(state, res);
      if (modeId && modeId !== state.currentModeId) await this.#applyMode(state, modeId);
    } catch (err) {
      await this.#dispose(state);
      if (state.sessionId) {
        await deleteConversation(state.sessionId).catch((failure) => {
          console.error(`[grawd-daemon] the failed fork ${state.sessionId} could not be deleted: ${failure.message}`);
        });
      }
      throw err;
    }
    return this.#addSession(state);
  }

  /** Whether a turn of this session is running or about to start. */
  isBusy(sessionId) {
    return Boolean(this.sessions.get(sessionId)?.running) || this.#starting.has(sessionId);
  }

  /** Concurrent callers share one attach, so a conversation is never opened by two `agy` processes. */
  async ensureAttached(sessionId, cwd, { preferredModeId = '' } = {}) {
    const inFlight = this.#attaching.get(sessionId);
    if (inFlight) return inFlight;
    const existing = this.sessions.get(sessionId);
    if (isAttached(existing)) {
      this.#touchIdle(existing);
      return existing;
    }
    return this.#exclusively(sessionId, async () => {
      // An unattached container may still hold queued messages, so it is reused rather than replaced
      const state = existing || createSessionState(sessionId, resolveResumeDirectory(cwd));
      await this.#openWorker(state, preferredModeId === BYPASS_MODE);
      this.sessions.set(sessionId, state);
      if (preferredModeId && preferredModeId !== state.currentModeId) {
        // Resuming must still work when a remembered mode is unavailable; the state keeps the real mode
        await this.#applyMode(state, preferredModeId).catch(() => {});
      }
      this.#touchIdle(state);
      return state;
    });
  }

  #exclusively(sessionId, task) {
    const promise = task().finally(() => this.#attaching.delete(sessionId));
    this.#attaching.set(sessionId, promise);
    return promise;
  }

  async #openWorker(state, bypass) {
    requireDirectory(state.cwd);
    const worker = this.#spawnWorker(state, bypass);
    try {
      await initialize(worker);
      const res = await worker.request('session/resume', {
        sessionId: state.sessionId,
        cwd: state.cwd,
        mcpServers: [],
      });
      hydrateMetadata(state, res);
      if (bypass) await this.#applyMode(state, BYPASS_MODE);
    } catch (err) {
      state.worker = null;
      await worker.kill();
      throw err;
    }
  }

  /** `--dangerously-skip-permissions` is fixed at process start, so crossing that line needs a new process. */
  async #restartWorker(state, bypass) {
    const { sessionId, currentModelId, thoughtLevel, worker: previous } = state;
    await this.#exclusively(sessionId, async () => {
      state.worker = null;
      await previous.kill();
      try {
        await this.#openWorker(state, bypass);
        if (currentModelId && currentModelId !== state.currentModelId) await this.#applyModel(state, currentModelId);
        if (thoughtLevel) await this.#applyConfigOption(state, 'thought_level', thoughtLevel);
      } catch (err) {
        await this.#detach(state);
        throw err;
      }
      return state;
    });
  }

  /** Stops the agent for good, whatever it is doing. */
  async close(sessionId) {
    await this.#attaching.get(sessionId)?.catch(() => {});
    const state = this.sessions.get(sessionId);
    if (!state) return;
    state.queuedMessages = [];
    await this.#dispose(state);
  }

  /** Hands an idle conversation over to another process; refuses while there is work to lose. */
  async release(sessionId) {
    const state = this.sessions.get(sessionId);
    if (!state || this.#attaching.has(sessionId)) return !state;
    if (state.running || state.queuedMessages.length > 0) return false;
    await this.#dispose(state);
    return true;
  }

  closeAll() {
    for (const state of this.sessions.values()) this.#clearIdle(state);
    this.sessions.clear();
    this.#unsentDeltas.clear();
    clearTimeout(this.#flushTimer);
    this.#flushTimer = null;
    for (const worker of this.#workers) worker.kill();
  }

  async #dispose(state) {
    const { worker } = state;
    state.worker = null;
    state.running = false;
    this.#clearIdle(state);
    this.#dropRequests(state);
    this.ownTurns.broken(state.sessionId); // Unless the turn has ended already
    if (this.sessions.get(state.sessionId) === state) this.sessions.delete(state.sessionId);
    await worker?.kill();
  }

  /** The process is gone but queued messages are not: only a container without a queue may be forgotten. */
  async #detach(state) {
    if (state.queuedMessages.length === 0) {
      await this.#dispose(state);
      return;
    }
    const { worker } = state;
    state.worker = null;
    this.#clearIdle(state);
    this.#dropRequests(state);
    await worker?.kill();
  }

  #spawnWorker(state, bypassPermissions) {
    const worker = new AcpWorker({
      cwd: state.cwd,
      bypassPermissions,
      onNotification: (msg) => this.#handleNotification(state, msg),
      onServerRequest: (msg, source) => this.#handleServerRequest(state, source, msg),
      onExit: (source) => {
        this.#workers.delete(source);
        this.#dropRequestsOf(state, source);
        // A replaced worker no longer speaks for the session, and a running turn reports its own failure
        if (state.worker === source && !state.running && this.sessions.has(state.sessionId)) this.#detach(state);
      },
    });
    this.#workers.add(worker);
    state.worker = worker;
    return worker;
  }

  #touchIdle(state) {
    this.#clearIdle(state);
    state.idleTimer = setTimeout(() => {
      if (!state.running) this.#detach(state);
    }, this.idleTimeoutMs);
    state.idleTimer.unref();
  }

  #clearIdle(state) {
    clearTimeout(state.idleTimer);
    state.idleTimer = null;
  }

  // ---- Turns and queue -----------------------------------------------------------------------

  async sendPrompt(sessionId, { cwd, text, images = [], modelId, modeId, thoughtLevel }) {
    const message = {
      id: crypto.randomUUID(),
      text: String(text || '').trim(),
      images: (Array.isArray(images) ? images : []).filter((img) => img?.data && img?.mimeType),
      modelId,
      modeId,
      thoughtLevel,
    };
    if (!message.text && message.images.length === 0) throw new HttpError(400, 'Prompt cannot be empty');

    const ahead = this.#starting.get(sessionId);
    const start = { cancelled: false };
    if (!ahead) this.#starting.set(sessionId, start);
    try {
      const state = await this.ensureAttached(sessionId, cwd, { preferredModeId: modeId || '' });
      if (start.cancelled) return { ok: true, sessionId, cancelled: true };
      if (state.running || ahead?.cancelled || (ahead && this.#starting.has(sessionId))) {
        state.queuedMessages.push(message);
        this.#broadcastQueue(state);
        return { ok: true, sessionId, queued: true, id: message.id };
      }
      try {
        const started = await this.#startTurn(state, message, start);
        return started ? { ok: true, sessionId } : { ok: true, sessionId, cancelled: true };
      } catch (err) {
        // Prompts that arrived while this one was starting must not wait for it
        if (state.queuedMessages.length > 0) this.#runQueue(state);
        throw err;
      }
    } finally {
      this.#forgetStart(sessionId, start);
    }
  }

  #forgetStart(sessionId, start) {
    if (this.#starting.get(sessionId) === start) this.#starting.delete(sessionId);
  }

  /** Returns false when the turn was cancelled before the agent heard of it. */
  async #startTurn(state, { text, images, modelId, modeId, thoughtLevel }, start = { cancelled: false }) {
    const { sessionId } = state;
    // Claimed before the first await so a second prompt is queued instead of starting a parallel turn
    state.running = true;
    this.#starting.set(sessionId, start);
    this.#clearIdle(state);
    let mentioned;
    try {
      await this.ensureAttached(sessionId, state.cwd, { preferredModeId: modeId || '' });
      if (modelId && modelId !== state.currentModelId) await this.#applyModel(state, modelId);
      if (modeId && modeId !== state.currentModeId) await this.#applyMode(state, modeId);
      if (thoughtLevel) await this.#applyConfigOption(state, 'thought_level', thoughtLevel);
      mentioned = await findMentionedFiles(state.cwd, text);
      if (!isAttached(state)) throw new Error('ACP process exited before the turn could start');
    } catch (err) {
      state.running = false;
      state.lastError = err.message;
      if (isAttached(state)) this.#touchIdle(state);
      throw err;
    } finally {
      this.#forgetStart(sessionId, start);
    }
    if (start.cancelled) {
      state.running = false;
      state.promoteQueued = false;
      this.#touchIdle(state);
      this.#broadcastCancelledStart(sessionId, state.title);
      return false;
    }

    state.userInitiated = true;
    state.lastError = '';
    this.ownTurns.started(sessionId);
    state.streaming = { text: '', thinking: '', toolCalls: [], startedAt: new Date().toISOString() };
    this.broadcast({ type: 'turn_started', sessionId, userText: text, imageCount: images.length });

    const prompt = [
      ...(text ? [{ type: 'text', text }] : []),
      ...mentionBlocks(mentioned),
      ...images.map(({ data, mimeType }) => ({ type: 'image', data, mimeType })),
    ];
    // Deliberately not awaited: progress arrives through notifications
    state.worker.request('session/prompt', { sessionId, prompt }, 0).then(
      (result) => this.#completeTurn(state, result || {}),
      (err) => this.#failTurn(state, err),
    );
    return true;
  }

  #broadcastCancelledStart(sessionId, title = '') {
    this.broadcast({ type: 'turn_completed', sessionId, stopReason: 'cancelled', usage: null, title, finalText: '' });
  }

  #endTurn(state) {
    const finished = state.streaming;
    state.running = false;
    state.streaming = null;
    this.#dropRequests(state);
    this.#rememberTurnEnd(state.sessionId);
    if (isAttached(state)) this.ownTurns.ended(state.sessionId);
    else this.ownTurns.broken(state.sessionId);
    return finished;
  }

  #completeTurn(state, { usage, stopReason = 'end_turn' }) {
    const finished = this.#endTurn(state);
    state.lastError = '';
    if (usage) state.usage = { ...state.usage, turnUsage: usage };
    this.broadcast({
      type: 'turn_completed',
      sessionId: state.sessionId,
      stopReason,
      usage: usage || null,
      title: state.title,
      finalText: finished?.text || '',
    });
    const continueQueue = stopReason !== 'cancelled' || state.promoteQueued;
    state.promoteQueued = false;
    this.#afterTurn(state, continueQueue);
  }

  #failTurn(state, err) {
    // A disposed session was stopped on purpose; there is nobody left to inform
    if (this.sessions.get(state.sessionId) !== state) return;
    this.#endTurn(state);
    state.promoteQueued = false;
    state.lastError = err.message;
    const code = err instanceof HttpError ? err.code : undefined;
    this.broadcast({ type: 'turn_error', sessionId: state.sessionId, code, error: err.message });
    this.#afterTurn(state, true);
  }

  #afterTurn(state, continueQueue) {
    if (continueQueue && state.queuedMessages.length > 0) this.#runQueue(state);
    else if (isAttached(state)) this.#touchIdle(state);
    else this.#detach(state);
  }

  /** Sends every queued message as one turn. If it does not start, the messages return to the queue. */
  async #runQueue(state) {
    const batch = state.queuedMessages.splice(0);
    this.#broadcastQueue(state);
    const latest = (key) => batch.findLast((q) => q[key])?.[key];
    try {
      const started = await this.#startTurn(state, {
        text: batch.map((q) => q.text).filter(Boolean).join('\n'),
        images: batch.flatMap((q) => q.images),
        modelId: latest('modelId'),
        modeId: latest('modeId'),
        thoughtLevel: latest('thoughtLevel'),
      });
      if (!started) {
        state.queuedMessages.unshift(...batch);
        this.#broadcastQueue(state);
      }
      return true;
    } catch (err) {
      state.queuedMessages.unshift(...batch);
      this.sessions.set(state.sessionId, state);
      state.lastError = err.message;
      this.#broadcastQueue(state);
      this.broadcast({
        type: 'turn_error',
        sessionId: state.sessionId,
        code: 'queued_message_not_sent',
        error: `The queued message could not be sent and stays in the queue: ${err.message}`,
      });
      return false;
    }
  }

  async sendQueuedNow(sessionId) {
    const state = this.sessions.get(sessionId);
    if (!state?.queuedMessages.length) return { ok: false };
    if (state.running) {
      state.promoteQueued = true;
      this.#requestCancel(state);
      return { ok: true, via: 'acp' };
    }
    return { ok: await this.#runQueue(state), via: 'acp' };
  }

  removeQueuedMessage(sessionId, messageId) {
    const state = this.sessions.get(sessionId);
    const index = state ? state.queuedMessages.findIndex((q) => q.id === messageId) : -1;
    if (index < 0) return null;
    const [removed] = state.queuedMessages.splice(index, 1);
    this.#broadcastQueue(state);
    if (!isAttached(state)) this.#detach(state);
    return removed;
  }

  #broadcastQueue(state) {
    this.broadcast({ type: 'queue_updated', sessionId: state.sessionId, queuedMessages: publicQueue(state) });
  }

  cancelTurn(sessionId) {
    const state = this.sessions.get(sessionId);
    const start = this.#starting.get(sessionId);
    if (start) {
      start.cancelled = true;
      // A session that is still being opened is free for the next prompt at once; a claimed one ends its start first
      if (!state?.running) {
        this.#starting.delete(sessionId);
        this.#broadcastCancelledStart(sessionId, state?.title);
      }
      return { ok: true };
    }
    if (!isAttached(state) || !state.running) return { ok: false };
    this.#requestCancel(state);
    return { ok: true };
  }

  /**
   * Stops everything that agy does for this session: a turn, and the subagents and background tasks, for which there is
   * no request of their own. agy also takes a cancel between two turns for that.
   */
  stopAll(sessionId) {
    const isStarting = this.#starting.has(sessionId) && this.cancelTurn(sessionId).ok;
    const state = this.sessions.get(sessionId);
    if (!isAttached(state)) return { ok: isStarting };
    this.#requestCancel(state);
    return { ok: true };
  }

  #requestCancel(state) {
    state.worker.notify('session/cancel', { sessionId: state.sessionId });
    // ACP requires the client to answer every outstanding request when it cancels a turn
    for (const { requestId } of [...state.pendingPermissions]) this.respondPermission(requestId, null, true);
    for (const { requestId } of [...state.pendingQuestions]) this.respondQuestion(requestId, [], true);
  }

  #rememberTurnEnd(sessionId) {
    const now = Date.now();
    for (const [id, endedAt] of this.#turnEndedAt) {
      if (now - endedAt > COMPLETION_ECHO_MS) this.#turnEndedAt.delete(id);
    }
    this.#turnEndedAt.set(sessionId, now);
  }

  // ---- Model, mode and options ---------------------------------------------------------------

  #requireAttached(sessionId) {
    const state = this.sessions.get(sessionId);
    if (!isAttached(state)) throw new HttpError(409, 'Session not attached');
    return state;
  }

  async setModel(sessionId, modelId) {
    const state = this.#requireAttached(sessionId);
    await this.#applyModel(state, modelId);
    return this.#publishConfig(state);
  }

  async setMode(sessionId, modeId) {
    const state = this.#requireAttached(sessionId);
    const needsRestart = (modeId === BYPASS_MODE) !== state.worker.bypassPermissions;
    if (needsRestart && state.running) {
      throw new HttpError(409, 'Skipping permissions can only be changed between turns. Stop this turn first.', {
        code: 'bypass_change_while_running',
      });
    }
    await this.#applyMode(state, modeId);
    return this.#publishConfig(state);
  }

  async setConfigOption(sessionId, configId, value) {
    const state = this.#requireAttached(sessionId);
    await this.#applyConfigOption(state, configId, value);
    return this.#publishConfig(state);
  }

  #publishConfig(state) {
    const snapshot = this.getSessionState(state.sessionId);
    this.broadcast({ type: 'session_config', sessionId: state.sessionId, state: snapshot });
    return snapshot;
  }

  async #applyModel(state, modelId) {
    await state.worker.request('session/set_model', { sessionId: state.sessionId, modelId });
    state.currentModelId = modelId;
  }

  async #applyMode(state, modeId) {
    const bypass = modeId === BYPASS_MODE;
    if (bypass !== state.worker.bypassPermissions) await this.#restartWorker(state, bypass);
    const { sessionId } = state;
    if (bypass) {
      // The CLI flag already bypasses every check, so a refused mode change does not alter behaviour
      await state.worker.request('session/set_mode', { sessionId, modeId: ACP_MODE_FOR_BYPASS }).catch(() => {});
    } else {
      await state.worker.request('session/set_mode', { sessionId, modeId });
    }
    state.currentModeId = modeId;
  }

  async #applyConfigOption(state, configId, value) {
    const { sessionId } = state;
    const res = await state.worker.request('session/set_config_option', { sessionId, configId, value });
    if (res?.configOptions) state.configOptions = res.configOptions;
    if (configId === 'thought_level') state.thoughtLevel = value;
  }

  // ---- Permission and question requests ------------------------------------------------------

  respondPermission(requestId, optionId, cancelled = false) {
    const entry = this.#permissions.get(requestId);
    if (!entry) throw new HttpError(404, 'This permission request is no longer waiting.', { code: 'permission_not_pending' });
    const { state, worker, rpcId, permission } = entry;
    const known = permission.options.length === 0 || permission.options.some((o) => o.optionId === optionId);
    if (!cancelled && (!optionId || !known)) throw new HttpError(400, 'Unknown permission option');
    worker.respond(rpcId, { outcome: cancelled ? { outcome: 'cancelled' } : { outcome: 'selected', optionId } });
    this.#forgetPermission(state, requestId, cancelled ? null : optionId);
  }

  #forgetPermission(state, requestId, optionId) {
    this.#permissions.delete(requestId);
    state.pendingPermissions = state.pendingPermissions.filter((p) => p.requestId !== requestId);
    this.broadcast({ type: 'permission_resolved', sessionId: state.sessionId, requestId, optionId });
  }

  /** Returns false when the id does not belong to an ACP question. */
  respondQuestion(requestId, answers = [], cancelled = false) {
    const entry = this.#questions.get(requestId);
    if (!entry) return false;
    const { state, worker, rpcId, schema } = entry;
    worker.respond(rpcId, cancelled
      ? { action: 'cancel' }
      : { action: 'accept', content: buildElicitationContent(schema, answers) });
    this.#forgetQuestion(state, requestId);
    // Only the first question is on screen; the next one becomes visible now
    if (state.pendingQuestions.length > 0) this.#broadcastQuestion(state, state.pendingQuestions[0]);
    return true;
  }

  #forgetQuestion(state, requestId) {
    this.#questions.delete(requestId);
    state.pendingQuestions = state.pendingQuestions.filter((q) => q.requestId !== requestId);
    this.broadcast({ type: 'question_resolved', sessionId: state.sessionId, requestId });
  }

  #broadcastQuestion(state, question) {
    this.broadcast({
      type: 'question_request',
      sessionId: state.sessionId,
      sessionTitle: state.title,
      question,
    });
  }

  /** The agent stopped waiting (turn over or process gone), so the phone must stop showing these. */
  #dropRequests(state) {
    for (const { requestId } of [...state.pendingPermissions]) this.#forgetPermission(state, requestId, null);
    for (const { requestId } of [...state.pendingQuestions]) this.#forgetQuestion(state, requestId);
  }

  /** Nobody can answer a process that is gone, not even when its request arrived while it was being stopped. */
  #dropRequestsOf(state, worker) {
    for (const [requestId, entry] of this.#permissions) {
      if (entry.worker === worker) this.#forgetPermission(state, requestId, null);
    }
    for (const [requestId, entry] of this.#questions) {
      if (entry.worker === worker) this.#forgetQuestion(state, requestId);
    }
  }

  #handleServerRequest(state, worker, msg) {
    if (state.worker !== worker) return; // Being stopped; nobody would see the answer
    if (msg.method === 'session/request_permission') this.#handlePermissionRequest(state, worker, msg);
    else if (msg.method === 'elicitation/create') this.#handleQuestionRequest(state, worker, msg);
    else worker.respondMethodNotFound(msg.id, msg.method);
  }

  #handlePermissionRequest(state, worker, { id: rpcId, params = {} }) {
    const options = params.options || [];
    if (worker.bypassPermissions) {
      const allow = options.find((o) => o.kind === 'allow_always') || options.find((o) => o.kind === 'allow_once');
      if (allow?.optionId) {
        worker.respond(rpcId, { outcome: { outcome: 'selected', optionId: allow.optionId } });
        return;
      }
    }
    const toolCall = params.toolCall || {};
    const rawInput = askedArguments(toolCall.rawInput || toolCall.args);
    const title = toolCall.title || toolCall.name || 'Permission required';
    const permission = {
      requestId: crypto.randomUUID(),
      sessionId: state.sessionId,
      title: title === rawInput.CommandLine ? 'Run this command?' : title, // The command is shown below it anyway
      kind: toolCall.kind || 'execute',
      rawInput,
      options: options.map((o) => ({
        optionId: o.optionId,
        name: o.name || o.optionId,
        kind: o.kind || 'allow_once',
      })),
      createdAt: new Date().toISOString(),
    };
    state.pendingPermissions = [...state.pendingPermissions, permission];
    this.#permissions.set(permission.requestId, { state, worker, rpcId, permission });
    this.broadcast({ type: 'permission_request', permission });
  }

  #handleQuestionRequest(state, worker, { id: rpcId, params = {} }) {
    const schema = params.requestedSchema || {};
    const question = {
      requestId: crypto.randomUUID(),
      sessionId: state.sessionId,
      source: 'acp',
      questions: questionsFromSchema(schema, params.message),
      createdAt: new Date().toISOString(),
    };
    state.pendingQuestions = [...state.pendingQuestions, question];
    this.#questions.set(question.requestId, { state, worker, rpcId, schema });
    if (state.pendingQuestions.length === 1) this.#broadcastQuestion(state, question);
  }

  // ---- Streaming updates ---------------------------------------------------------------------

  #updatePlan(state, sessionId, entries) {
    state.plan = entries;
    this.broadcast({ type: 'stream_plan', sessionId, entries });
  }

  #handleNotification(state, msg) {
    if (msg.method !== 'session/update') return;
    const upd = msg.params?.update;
    if (!upd) return;
    const sessionId = msg.params?.sessionId || state.sessionId;
    const kind = upd.sessionUpdate;

    if (kind === 'agent_message_chunk' && upd.content?.type === 'text') {
      if (state.streaming) state.streaming.text += upd.content.text;
      this.#broadcastDelta('stream_text', sessionId, upd.content.text);
    } else if (kind === 'agent_thought_chunk' && upd.content?.type === 'text') {
      if (state.streaming) state.streaming.thinking += upd.content.text;
      this.#broadcastDelta('stream_thinking', sessionId, upd.content.text);
    } else if (kind === 'tool_call') {
      const tc = {
        id: upd.toolCallId,
        name: upd.name || 'tool',
        kind: upd.kind || 'tool',
        title: upd.title || upd.name || 'Tool',
        status: upd.status || 'in_progress',
        args: upd.args || upd.rawInput || {},
        output: '',
        diff: extractDiff(upd),
      };
      if (state.streaming) {
        const idx = state.streaming.toolCalls.findIndex((t) => t.id === tc.id);
        if (idx >= 0) state.streaming.toolCalls[idx] = tc;
        else state.streaming.toolCalls.push(tc);
      }
      this.broadcast({ type: 'stream_tool_call', sessionId, toolCall: tc });
      const plan = planFromToolCall(tc);
      if (plan) this.#updatePlan(state, sessionId, plan);
    } else if (kind === 'tool_call_update') {
      const patch = {
        id: upd.toolCallId,
        status: upd.status || 'completed',
        title: upd.title,
        output: extractToolOutput(upd),
        diff: extractDiff(upd),
      };
      const existing = state.streaming?.toolCalls.find((t) => t.id === patch.id);
      if (existing) {
        existing.status = patch.status;
        if (patch.title) existing.title = patch.title;
        if (patch.output) existing.output = patch.output;
        if (patch.diff) existing.diff = patch.diff;
      }
      this.broadcast({ type: 'stream_tool_update', sessionId, toolCall: patch });
    } else if (kind === 'plan' && Array.isArray(upd.entries)) {
      this.#updatePlan(state, sessionId, upd.entries);
    } else if (kind === 'session_info_update' && upd.title) {
      state.title = upd.title;
      this.broadcast({ type: 'session_info', sessionId, title: upd.title });
    } else if (kind === 'usage_update') {
      state.usage = {
        used: upd.used ?? state.usage?.used ?? 0,
        size: upd.size ?? state.usage?.size ?? 0,
        turnUsage: upd._meta?.antigravity?.turnUsage || state.usage?.turnUsage || null,
      };
      this.broadcast({ type: 'stream_usage', sessionId, usage: state.usage });
    } else if (kind === 'config_option_update' && Array.isArray(upd.configOptions)) {
      state.configOptions = upd.configOptions;
      this.broadcast({ type: 'session_config', sessionId, state: this.getSessionState(sessionId) });
    } else if (kind === 'available_commands_update' && Array.isArray(upd.availableCommands)) {
      state.availableCommands = upd.availableCommands;
      this.broadcast({ type: 'session_commands', sessionId, commands: upd.availableCommands });
    }
  }
}

function isAttached(state) {
  return Boolean(state?.worker && !state.worker.closed);
}

/** Never substitutes another folder: an agent working in the wrong place can do real damage. */
function requireDirectory(cwd) {
  const requested = String(cwd || '').trim();
  if (!requested) throw new HttpError(400, 'No working folder was selected.', { code: 'folder_not_selected' });
  if (!fs.statSync(requested, { throwIfNoEntry: false })?.isDirectory()) {
    throw new HttpError(400, `Folder not found: ${requested}`, { code: 'folder_not_found', details: { path: requested } });
  }
  return path.resolve(requested);
}

/** Conversations started without a workspace have no folder on record; those belong to the home directory. */
function resolveResumeDirectory(cwd) {
  return cwd ? requireDirectory(cwd) : os.homedir();
}

/**
 * agy puts the blocks of a prompt together without anything in between, and a link becomes "@[/path]". In lines of their
 * own at the end they leave the text as it was typed; `withoutMentionLinks()` in store.js takes them off again.
 */
function mentionBlocks(files) {
  return files.flatMap(({ uri, name }, i) => [
    { type: 'text', text: i === 0 ? '\n\n' : '\n' },
    { type: 'resource_link', uri, name },
  ]);
}

function initialize(worker) {
  return worker.request('initialize', {
    protocolVersion: 1,
    clientCapabilities: { elicitation: { form: {} } },
  });
}

/** Whether this version of agy can fork at a message, going by its number. */
export function isForkVersion(version) {
  const parts = String(version ?? '').match(/^(\d+)\.(\d+)\.(\d+)/)?.slice(1).map(Number);
  if (!parts) return false;
  const differing = parts.findIndex((part, i) => part !== FIRST_VERSION_WITH_FORK_POINTS[i]);
  return differing < 0 || parts[differing] > FIRST_VERSION_WITH_FORK_POINTS[differing];
}

const canForkAtMessage = (agent) => (
  Boolean(agent?.agentCapabilities?.sessionCapabilities?.fork) && isForkVersion(agent.agentInfo?.version)
);

const forkNotSupported = () => new HttpError(409, 'The installed agy cannot fork at a message. Update agy on the PC.', {
  code: 'fork_not_supported',
});
const forkMismatch = () => new HttpError(409, 'agy did not fork at this message. The new session was removed again.', {
  code: 'fork_mismatch',
});

function toForkError(err) {
  if (err.rpcCode === METHOD_NOT_FOUND) return forkNotSupported();
  if (err.rpcCode !== INVALID_PARAMS) return err;
  return new HttpError(409, 'This message is no longer part of the session.', { code: 'fork_target_gone' });
}

/** Whether agy has recorded exactly this many steps. It writes them right away, but may not be done with that yet. */
async function hasSteps(sessionId, expected) {
  for (const end = Date.now() + FORK_RECORDED_MS; ;) {
    const count = countSteps(sessionId);
    if (count === expected) return true;
    if (count > expected || Date.now() > end) return false;
    await new Promise((resolve) => { setTimeout(resolve, FORK_POLL_MS); });
  }
}

function createSessionState(sessionId, cwd) {
  return {
    sessionId,
    cwd,
    title: '',
    running: false,
    userInitiated: false,
    lastError: '',
    currentModelId: '',
    currentModeId: 'default',
    thoughtLevel: '',
    availableModels: [],
    availableModes: [],
    configOptions: [],
    availableCommands: [],
    usage: null,
    plan: [],
    pendingPermissions: [],
    pendingQuestions: [],
    streaming: null,
    queuedMessages: [],
    promoteQueued: false,
    worker: null,
    idleTimer: null,
  };
}

function hydrateMetadata(state, res) {
  if (res?.models) {
    state.availableModels = res.models.availableModels || [];
    state.currentModelId = res.models.currentModelId || state.currentModelId;
  }
  if (res?.modes) {
    state.availableModes = res.modes.availableModes || [];
    state.currentModeId = res.modes.currentModeId || state.currentModeId;
  }
  if (Array.isArray(res?.configOptions)) state.configOptions = res.configOptions;
}

function publicQueue(state) {
  return state.queuedMessages.map(({ id, text, images }) => ({ id, text, imageCount: images.length }));
}

function questionsFromSchema(schema, message) {
  const props = schema.properties && typeof schema.properties === 'object' ? schema.properties : {};
  const questions = questionKeys(props).map((key) => {
    const def = props[key];
    const isMultiSelect = def?.type === 'array';
    const options = schemaChoices(def).map((choice) => choice.label).filter(Boolean);
    return {
      key,
      question: String(def?.title || def?.description || message || key).trim(),
      options,
      isMultiSelect,
      allowOther: true,
    };
  });
  if (questions.length > 0) return questions;
  return [{
    key: 'answer',
    question: String(message || 'Question from agent').trim(),
    options: [],
    isMultiSelect: false,
    allowOther: true,
  }];
}

/** agy asks for a free-form answer in a second property next to the one with the choices. */
function writeInKey(props, key) {
  const other = `${key}_other`;
  return schemaChoices(props[key]).length > 0 && props[other]?.type === 'string' ? other : '';
}

/** The properties that are questions of their own. */
function questionKeys(props) {
  const writeIns = new Set(Object.keys(props).map((key) => writeInKey(props, key)));
  return Object.keys(props).filter((key) => !writeIns.has(key));
}

/** The allowed answers to one schema property: what the phone shows, and the value the agent expects for it. */
function schemaChoices(def) {
  const source = (def?.type === 'array' ? def.items : def) || {};
  const choices = source.enum || source.oneOf || source.anyOf;
  if (Array.isArray(choices)) {
    return choices.map((choice) => (choice && typeof choice === 'object'
      ? { label: String(choice.title || (choice.const ?? '')), value: choice.const ?? choice.title }
      : { label: String(choice ?? ''), value: choice }));
  }
  return source.type === 'boolean' ? [{ label: 'true', value: true }, { label: 'false', value: false }] : [];
}

/** Turns the text the phone sent into the value the schema asks for; unknown text stays as it is. */
function toSchemaValue(def, text) {
  const choice = schemaChoices(def).find(({ label }) => label === text);
  if (choice) return choice.value;
  const type = def?.type === 'array' ? def.items?.type : def?.type;
  const isNumber = (type === 'number' || type === 'integer') && text !== '' && Number.isFinite(Number(text));
  return isNumber ? Number(text) : text;
}

function buildElicitationContent(schema, answers) {
  const props = schema?.properties && typeof schema.properties === 'object' ? schema.properties : {};
  const propKeys = questionKeys(props);
  const content = {};
  answers.forEach((answer, i) => {
    const key = answer?.key || propKeys[i] || `q${i}`;
    const selected = Array.isArray(answer?.selectedValues) ? answer.selectedValues.filter(Boolean) : [];
    const custom = String(answer?.customText || '').trim();
    const otherKey = custom && writeInKey(props, key);
    if (otherKey) {
      content[otherKey] = custom;
      // One choice and an own answer exclude each other; several choices can stand beside it
      if (props[key].type === 'array') content[key] = selected.map((text) => toSchemaValue(props[key], text));
      return;
    }
    content[key] = props[key]?.type === 'array'
      ? [...selected, ...(custom ? [custom] : [])].map((text) => toSchemaValue(props[key], text))
      : toSchemaValue(props[key], custom || selected[0] || '');
  });
  return content;
}

function extractToolOutput(upd) {
  if (typeof upd.rawOutput === 'string') return upd.rawOutput.slice(0, 6000);
  if (upd.rawOutput && typeof upd.rawOutput === 'object') {
    if (typeof upd.rawOutput.output === 'string') return upd.rawOutput.output.slice(0, 6000);
    if (typeof upd.rawOutput.content === 'string') return upd.rawOutput.content.slice(0, 6000);
    return JSON.stringify(upd.rawOutput, null, 2).slice(0, 6000);
  }
  if (Array.isArray(upd.content)) {
    return upd.content
      .map((c) => {
        if (c.type === 'content' && c.content?.text) return c.content.text;
        if (c.text) return c.text;
        return '';
      })
      .filter(Boolean)
      .join('\n')
      .slice(0, 6000);
  }
  return '';
}

function extractDiff(upd) {
  if (!Array.isArray(upd.content)) return null;
  const diffItem = upd.content.find((c) => c.type === 'diff');
  if (!diffItem) return null;
  return {
    path: diffItem.path || '',
    oldText: (diffItem.oldText || '').slice(0, 8000),
    newText: (diffItem.newText || '').slice(0, 8000),
  };
}
