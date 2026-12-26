import crypto from 'node:crypto';
import fs from 'node:fs';
import https from 'node:https';
import os from 'node:os';
import path from 'node:path';
import { WebSocketServer } from 'ws';
import { BoundedMap } from './bounded-map.js';
import { AGY_BRAIN_DIR, CONFIG_DIR } from './config.js';
import { CredentialStore } from './credentials.js';
import { HttpError, isDatabaseBusy, toHttpError } from './errors.js';
import { sendFile } from './file-response.js';
import { isConversationId } from './ids.js';
import { imagePromptText } from './image-names.js';
import { sendJson } from './json-response.js';
import { SessionModes } from './session-modes.js';
import { SessionRevisions } from './session-revisions.js';
import {
  closeConversationDb,
  extractLastContextUsage,
  extractLastModel,
  extractLatestPlan,
  extractLiveActivity,
  extractPendingQuestion,
  findForkPoint,
  findRewindTarget,
  forgetConversation,
  getAgyTitle,
  getConversationMeta,
  getForkParent,
  hasEarlierMessages,
  isAtWork,
  isDatabaseReadable,
  listBackgroundTasks,
  listConversations,
  listDescendants,
  listRecentWorkspaces,
  listSessionFolders,
  listSessionArtifacts,
  listSessionPage,
  listSubagents,
  noticeRewind,
  plainMentions,
  previewRewind,
  readAgyDefaultSettings,
  readEarlierMessages,
  readMessagesUntil,
  readTranscriptMessages,
  readWaitingCalls,
  setAbandonedCheck,
  setLocalTitles,
  TranscriptWatcher,
} from './store.js';
import {
  browseDirectories,
  createDirectory,
  deleteConversation,
  describeSafeUserPath,
  findTerminalOnlyCommand,
  getAgyModels,
  getAgyUsage,
  getAgyUsageFresh,
  getAgyVersion,
  getCustomizationsSummary,
  getGitDiff,
  getGitSummary,
  getNetworkEndpoints,
  getSlashCommands,
  resolveSafeUserFile,
  warmSystemCaches,
} from './system.js';
import { AcpManager, isForkVersion } from './acp-manager.js';
import { listUserSteps } from './lineage.js';
import { TerminalBridge, detectModeFromCmdline } from './terminal-bridge.js';
import { TerminalApprovals } from './terminal-approvals.js';
import { configureTerminal, isBusy, renameInTerminal } from './terminal-config.js';
import { answerTerminalQuestion } from './terminal-question.js';
import { isRewindScope, notOffered, rewindInTerminal, targetGone } from './terminal-rewind.js';
import {
  hasDraft, isOrchestrator, isShellInput, readInputBox, readStatusRow, readSubagentApproval, readTerminalAttachments, readTerminalState,
  readTerminalView,
} from './terminal-screen.js';
import { notRunning, stopAgentInTerminal, stopTaskInTerminal, unconfirmed } from './terminal-tasks.js';
import { LocalTitles, cleanTitle } from './titles.js';
import { searchTranscript } from './transcript-search.js';
import { searchWorkspaceFiles } from './workspace-files.js';

const MAX_BODY_BYTES = 16 * 1024 * 1024; // Allow image attachments up to 16MB
const MAX_DISCARDED_BYTES = 8 * MAX_BODY_BYTES;
const MAX_WS_MESSAGE_BYTES = 64 * 1024; // Clients only send small control messages
const ABANDONED_AFTER_MS = 10 * 60_000; // Longer than a tool call of agy is likely to stay silent
const MAX_WS_BACKLOG_BYTES = 32 * 1024 * 1024; // A frozen phone must not grow the daemon without bound
const WS_CLOSE_REVOKED = 4001;
const ESCAPE_GAP_MS = 1500; // Between two Escapes: in quick succession, they open agy's list for rewinding
const TURN_START_MS = 5000; // Until agy's database says so, a prompt that was just typed counts as a running turn
const UNKNOWN_SETTLES_MS = 1500;
const REDRAW_POLL_MS = 100;
const REDRAW_POLLS = 6;
const DRAFT_SETTLES_MS = 1000; // What was just sent stays in the input box until the terminal is drawn again
const STOP_PATIENCE_MS = 5000;
const STOP_POLL_MS = 100;
const NOTE_PATIENCE_MS = 1000;
const STAGE_PATIENCE_MS = 6000; // Until agy has read the pictures and says that they are attached
/** The bridge protocol that types a key only while the cursor of a list is where it was seen. */
const EXACT_KEYS_PROTOCOL = 4;
/** Every key that a phone can press in a terminal. It names one of them; which screens take it, readTerminalView decides. */
const TERMINAL_KEYS = new Map([['escape', '\x1b']]);
const KEY_TRIES = 5; // Clocks on the screen tick, and then the bridge does not find what was read a moment ago

async function readJsonBody(req) {
  const chunks = [];
  let total = 0;
  for await (const chunk of req) {
    total += chunk.length;
    // Reads on without keeping anything: a request left unread would block the next one on this connection
    if (total <= MAX_BODY_BYTES) chunks.push(chunk);
    else if (total > MAX_DISCARDED_BYTES) break; // Closes the connection
    else chunks.length = 0;
  }
  if (total > MAX_BODY_BYTES) {
    throw new HttpError(413, 'This is too large to send at once (16 MB at most). Attach fewer or smaller images.', { code: 'request_too_large' });
  }
  if (chunks.length === 0) return {};
  let body;
  try {
    body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    throw new HttpError(400, 'Request body is not valid JSON');
  }
  if (!body || typeof body !== 'object') throw new HttpError(400, 'Request body must be a JSON object');
  return body;
}

/**
 * Finds the queued message the phone meant, or -1. Positional `tui-N` ids shift whenever the terminal
 * redraws its queue, so those also have to match by text; guessing would delete someone else's message.
 */
export function findQueuedIndex(queue, id, text) {
  const isSameText = (q) => (q.text || '').trim() === text;
  const byId = queue.findIndex((q) => q.id === id);
  if (byId >= 0 && (!id.startsWith('tui-') || isSameText(queue[byId]))) return byId;
  const byText = text ? queue.flatMap((q, i) => (isSameText(q) ? [i] : [])) : [];
  return byText.length === 1 ? byText[0] : -1;
}

/**
 * Why `agy acp` must stay away from a conversation, given a fresh terminal lookup; null when it may attach.
 * One conversation, one `agy`: two processes must never write to it.
 */
function terminalConflict(term, code, message) {
  if (!term) return null;
  if (term.state === 'unknown') {
    return new HttpError(503, 'Could not check whether this session is open in a terminal. Try again in a moment.', {
      code: 'terminal_state_unknown',
    });
  }
  return new HttpError(409, message, { code });
}

const INJECTION_ERRORS = {
  too_large: [413, 'The message is too long for the terminal (8 MB at most).', { code: 'prompt_too_long' }],
  outdated_bridge: [
    409,
    'This terminal tab uses an old bridge that cuts long messages off. Close the tab and open it again.',
    { code: 'terminal_bridge_outdated' },
  ],
  approval_open: [
    409,
    'A dialog is open in the terminal; typing now would answer it. Answer it on the PC first.',
    { code: 'terminal_approval_open' },
  ],
  panel_open: [
    409,
    'A panel or another program is open in the terminal and would receive the text. Close it on the PC first.',
    { code: 'terminal_panel_open' },
  ],
  draft: [
    409,
    'There is unsent text in the input box of the terminal. Send or clear it there first.',
    { code: 'terminal_draft' },
  ],
  attached: [
    409,
    'Something is attached in the input box of the terminal, which going back would discard. Send or remove it there first.',
    { code: 'terminal_attachments' },
  ],
};
/** Whether typed text would reach neither the input box nor an approval or a question. */
const isPanel = (kind) => kind === 'panel' || kind === 'unknown';

/** What an app cannot tell from the version of the daemon. Apps that know a feature hide it when it is missing here. */
const CAPABILITIES = ['rename', 'fork', 'search', 'terminal_panel', 'stop_tasks', 'rewind', 'stage_attachments'];

const CLIENT_ID_RE = /^[A-Za-z0-9-]{1,64}$/;

/** Collapses the line breaks and runs of spaces that a terminal shows differently from the original text. */
const collapse = (text) => plainMentions(String(text || '')).replace(/\s+/g, ' ').trim();

/**
 * Pairs the rows of the terminal's queue with the messages this daemon typed there, or null for the others. The
 * terminal shows only the beginning of a long message, so what is left after exact matches is paired by prefix.
 */
export function matchQueueRows(rows, sent) {
  const free = [...sent];
  const take = (test) => {
    const index = free.findIndex(test);
    return index < 0 ? null : free.splice(index, 1)[0];
  };
  const matches = rows.map((row) => take((item) => collapse(item.text) === collapse(row)));
  return matches.map((match, i) => {
    if (match) return match;
    const beginning = collapse(rows[i]).replace(/\s*(?:…|\.\.\.)$/, '');
    return beginning ? take((item) => collapse(item.text).startsWith(beginning)) : null;
  });
}

const sleep = (ms) => new Promise((resolve) => { setTimeout(resolve, ms); });

export function createBridgeServer(config, { terminalBridge = new TerminalBridge() } = {}) {
  const clients = new Set();

  const credentials = new CredentialStore(config.token, {
    onRevoked: () => {
      for (const ws of clients) ws.close(WS_CLOSE_REVOKED, 'credentials revoked');
    },
  });
  const stopFollowingConfig = credentials.followConfigFile();

  function sendTo(recipients, event) {
    const payload = JSON.stringify(event);
    for (const ws of recipients) {
      if (ws.readyState !== ws.OPEN) continue;
      if (ws.bufferedAmount > MAX_WS_BACKLOG_BYTES) ws.terminate();
      else ws.send(payload);
    }
  }

  const titles = new LocalTitles(path.join(CONFIG_DIR, 'titles.json'));
  setLocalTitles(titles);

  function broadcast(event) {
    sendTo(clients, event);
  }

  /** `agy acp` only knows its own titles. */
  function broadcastFromAcp(event) {
    const { type, sessionId, title } = event;
    const local = type === 'session_info' ? titles.resolve(sessionId, title) : type === 'turn_completed' ? titles.get(sessionId) : '';
    broadcast(local ? { ...event, title: local } : event);
  }

  warmSystemCaches();

  const acp = new AcpManager(broadcastFromAcp);
  setAbandonedCheck((sessionId, quietMs) => {
    if (acp.getSessionState(sessionId)?.running) return false;
    const isOpen = terminalBridge.isKnownOpen?.(sessionId) ?? null;
    if (isOpen) acp.ownTurns.forget(sessionId);
    if (isOpen !== false) return false;
    return acp.ownTurns.has(sessionId) || quietMs > ABANDONED_AFTER_MS;
  });
  const modes = new SessionModes(path.join(CONFIG_DIR, 'modes.json'));
  const unarchivedFile = path.join(CONFIG_DIR, 'unarchived.json');
  const unarchivedSet = new Set();
  try {
    if (fs.existsSync(unarchivedFile)) {
      const saved = JSON.parse(fs.readFileSync(unarchivedFile, 'utf8'));
      if (Array.isArray(saved)) saved.forEach((id) => { if (typeof id === 'string') unarchivedSet.add(id); });
    }
  } catch {
    // Ignore corrupt state file
  }
  function saveUnarchivedSet() {
    try {
      fs.mkdirSync(path.dirname(unarchivedFile), { recursive: true, mode: 0o700 });
      fs.writeFileSync(unarchivedFile, JSON.stringify([...unarchivedSet], null, 2), { mode: 0o600 });
    } catch {
      // Ignore write errors
    }
  }
  /** A session that the phone works in belongs to its active ones until somebody archives it, not only while its agent runs. */
  function keepActive(sessionId) {
    if (unarchivedSet.has(sessionId)) return;
    unarchivedSet.add(sessionId);
    saveUnarchivedSet();
  }

  // Track messages queued from mobile into a live running terminal until they appear in transcript.jsonl
  const terminalQueuedBySession = new Map(); // sessionId -> [{ id, text, imageCount, files, addedAt, seenInTui }]
  const terminalQueueSuppressTuiUntil = new BoundedMap(256); // sessionId -> epoch ms (ignore stale TUI frame right after clear)

  async function resolveQueuedMessages(sessionId, messages, isRunningNow, termInfo = null) {
    const live = acp.getSessionState(sessionId);
    if (live?.queuedMessages?.length) return live.queuedMessages;

    // Prune any phone-queued terminal items once they show up in transcript or turn ends
    const localQueue = terminalQueuedBySession.get(sessionId) || [];
    if (localQueue.length > 0) {
      const recentUserTexts = new Set(
        (messages || []).slice(-6).filter((m) => m.role === 'user').map((m) => (m.text || '').trim()),
      );
      const remaining = isRunningNow
        ? localQueue.filter((q) => !q.text || !recentUserTexts.has(plainMentions(q.text.trim())))
        : [];
      if (remaining.length > 0) terminalQueuedBySession.set(sessionId, remaining);
      else terminalQueuedBySession.delete(sessionId);
    }

    const fromPhone = terminalQueuedBySession.get(sessionId) || [];
    const suppressUntil = terminalQueueSuppressTuiUntil.get(sessionId) || 0;
    const term = termInfo || await terminalBridge.findTerminalForSession(sessionId);
    const rawTui = (isRunningNow && Date.now() >= suppressUntil && Array.isArray(term?.queuedMessages))
      ? term.queuedMessages
      : [];

    if (rawTui.length > 0) {
      // Preserve stable local IDs where text matches so tapping Edit/Cancel never hits an ID mismatch
      return matchQueueRows(rawTui, fromPhone).map((match, i) => {
        if (!match) return { id: `tui-${i}`, text: String(rawTui[i] || '').trim(), imageCount: 0 };
        match.seenInTui = true;
        return { id: match.id, text: match.text, imageCount: match.imageCount || 0 };
      });
    }

    // If TUI is currently empty (and not inside post-clear grace window), drop any phone items that
    // were previously confirmed in TUI (user edited/cancelled them on PC)
    if (fromPhone.length > 0 && Date.now() >= suppressUntil) {
      const stillPending = fromPhone.filter((q) => !q.seenInTui);
      if (stillPending.length !== fromPhone.length) {
        if (stillPending.length > 0) terminalQueuedBySession.set(sessionId, stillPending);
        else terminalQueuedBySession.delete(sessionId);
      }
      return stillPending.map(({ id, text, imageCount }) => ({ id, text, imageCount }));
    }

    return fromPhone.map(({ id, text, imageCount }) => ({ id, text, imageCount }));
  }

  /** The tool calls that the agent of this session, or its subagents at work, are still waiting on. */
  function readLastCalls(sessionId, ofSubagents) {
    if (ofSubagents) {
      return listSubagents(sessionId, acp.getLiveMap())
        .filter(isAtWork)
        .flatMap((agent) => readWaitingCalls(agent.id).map((call) => ({ ...call, agentId: agent.id, agentTitle: agent.title })));
    }
    return readWaitingCalls(sessionId);
  }

  const terminalApprovals = new TerminalApprovals({ bridge: terminalBridge, broadcast, readCalls: readLastCalls, sleep });
  const pendingPermissions = () => [...acp.getPendingPermissions(), ...terminalApprovals.list()];

  /** Mode and model as the terminal shows them. Whether agy skips all permissions is not among that. */
  function readTerminalConfig(sessionId, term) {
    const models = getAgyModels();
    const shown = term?.screen ? readStatusRow(term.screen, models) : null;
    const isOne = (modelId) => isOrchestrator(models.find((m) => m.modelId === modelId));
    const chosen = chosenModels.get(sessionId);
    return {
      modeId: term?.mode === 'bypass' ? 'bypass' : shown?.modeId || term?.mode || '',
      modelId: isOne(shown?.modelId) && isOne(chosen) ? chosen : shown?.modelId || '',
    };
  }

  const chosenModels = new BoundedMap(256); // sessionId -> the model that the phone has last set in its terminal
  const lastTerminalConfig = new BoundedMap(256); // sessionId -> json string

  function publishTerminalConfig(sessionId, term) {
    const { modeId, modelId } = readTerminalConfig(sessionId, term);
    const state = { sessionId, cwd: term.cwd, currentModeId: modeId, currentModelId: modelId };
    const json = JSON.stringify(state);
    if (modeId && json !== lastTerminalConfig.get(sessionId)) {
      lastTerminalConfig.set(sessionId, json);
      broadcast({ type: 'session_config', sessionId, state });
    }
    return state;
  }

  const terminalPanels = new Map(); // sessionId -> { kind, title, keys } of what has the keyboard instead of the input box
  const unknownSince = new Map(); // sessionId -> epoch ms

  /** Tells the phone that a panel or another program is open. What the screen shows is only sent to those who ask. */
  function syncTerminalPanel(sessionId, term) {
    if (typing.has(sessionId)) return; // The panels that the daemon opens itself are closed again in a moment
    const kind = term?.screen ? readTerminalState(term.screen).kind : 'composer';
    if (kind !== 'unknown') unknownSince.delete(sessionId);
    else if (!unknownSince.has(sessionId)) unknownSince.set(sessionId, Date.now());
    // In the middle of a redraw, or while agy starts, nothing is recognised for a moment
    if (kind === 'unknown' && Date.now() - unknownSince.get(sessionId) < UNKNOWN_SETTLES_MS) return;
    const view = isPanel(kind) ? readTerminalView(term.screen) : null;
    // The list of commands or files at the input box is not worth a word
    const panel = view && view.kind !== 'composer' ? { kind, title: view.title, keys: view.keys } : null;
    if (JSON.stringify(panel) === JSON.stringify(terminalPanels.get(sessionId) ?? null)) return;
    if (panel) terminalPanels.set(sessionId, panel);
    else terminalPanels.delete(sessionId);
    publishSessionState(sessionId).catch(() => {}); // The next change of the session brings it along
  }

  const terminalAttachments = new Map(); // sessionId -> { count, summary } of what waits in the input box of its terminal

  /** Remembers what the terminal has attached; returns whether that is news. `lines` is null when there is no terminal. */
  function noteAttachments(sessionId, lines) {
    if (lines && !readInputBox(lines)) return false; // Behind a dialog, or in the middle of a redraw: it is still there
    const attached = lines && readTerminalAttachments(lines);
    if (JSON.stringify(attached) === JSON.stringify(terminalAttachments.get(sessionId) ?? null)) return false;
    if (attached) terminalAttachments.set(sessionId, attached);
    else terminalAttachments.delete(sessionId);
    return true;
  }

  function syncTerminalAttachments(sessionId, term) {
    if (typing.has(sessionId)) return; // Pictures of the phone arrive one after the other
    if (noteAttachments(sessionId, term?.screen ?? null)) publishSessionState(sessionId).catch(() => {});
  }

  /** What only the screen of a terminal tells: approvals, mode and model, open panels, and what is attached. */
  function syncTerminalScreen(sessionId, term) {
    terminalApprovals.sync(sessionId, term);
    syncTerminalPanel(sessionId, term);
    syncTerminalAttachments(sessionId, term);
    publishTerminalConfig(sessionId, term);
  }

  const lastBroadcastQueueSig = new BoundedMap(256); // sessionId -> json string
  const lastPendingQuestionId = new Map(); // sessionId -> requestId
  const questionAskedAt = new Map(); // sessionId -> epoch ms

  function syncTerminalPendingQuestionBroadcast(sessionId, pendingQuestion, metaTitle = '') {
    const prevId = lastPendingQuestionId.get(sessionId) || '';
    const nextId = pendingQuestion?.requestId || '';
    if (nextId && nextId !== prevId) {
      lastPendingQuestionId.set(sessionId, nextId);
      questionAskedAt.set(sessionId, Date.now());
      broadcast({
        type: 'question_request',
        sessionId,
        sessionTitle: metaTitle || '',
        question: pendingQuestion,
      });
    } else if (!nextId && prevId) {
      lastPendingQuestionId.delete(sessionId);
      broadcast({
        type: 'question_resolved',
        sessionId,
        requestId: prevId,
      });
    }
  }

  const revisions = new SessionRevisions();

  /** The session that this one was forked from. Its title is missing when it is gone, and its id when agy does not tell. */
  function readForkedFrom(sessionId) {
    const id = getForkParent(sessionId);
    if (id === null) return null;
    const parent = id && getConversationMeta(id, acp.getLiveMap());
    return { id, title: parent?.title ?? '', exists: Boolean(parent) };
  }

  /** What can be done with a session right now. */
  function readActions(meta, termInfo, live) {
    if (meta?.isSubagent) return { fork: false, rename: 'none', stopTasks: 'none', rewind: 'none', stageAttachments: false };
    return {
      fork: isForkVersion(getAgyVersion()),
      rename: termInfo?.state === 'synced' ? 'agy' : 'grawd',
      stopTasks: readStopSupport(termInfo, live),
      rewind: canRewind(termInfo, live) ? 'terminal' : 'none',
      stageAttachments: Boolean(meta) && termInfo?.state === 'synced' && !live?.running && meta.status !== 'running',
    };
  }

  /** Whether background tasks and subagents can be stopped one by one, only "all" at once, or not from here. */
  function readStopSupport(termInfo, live) {
    if (termInfo?.state === 'synced' && !live?.running) return termInfo.protocol >= EXACT_KEYS_PROTOCOL ? 'each' : 'none';
    return live?.attached ? 'all' : 'none';
  }

  /** `agy acp` has no way to rewind; the phone offers to fork there. */
  const canRewind = (termInfo, live) => termInfo?.state === 'synced' && !live?.running && termInfo.protocol >= EXACT_KEYS_PROTOCOL;

  /** What the chat screen shows of a session. HTTP and WebSocket clients both get it from here. */
  async function readSessionState(sessionId) {
    const terminalMap = await terminalBridge.getTerminalStateMap();
    const termInfo = terminalMap.get(sessionId);
    const meta = getConversationMeta(sessionId, acp.getLiveMap(), terminalMap, unarchivedSet);
    const live = acp.getSessionState(sessionId);
    const isRunning = Boolean(live?.running) || meta?.status === 'running';
    const terminalConfig = readTerminalConfig(sessionId, termInfo);
    // Nothing below waits for I/O, so of two simultaneous readers the one with the older state also commits first
    const messages = readTranscriptMessages(sessionId, { isRunning });
    const queuedMessages = await resolveQueuedMessages(sessionId, messages, isRunning, termInfo || {});
    const liveActivity = extractLiveActivity(messages, isRunning);
    const state = {
      messages,
      hasEarlierMessages: hasEarlierMessages(sessionId),
      title: meta?.title || titles.get(sessionId) || live?.title || 'New session',
      forkedFrom: readForkedFrom(sessionId),
      actions: readActions(meta, termInfo, live),
      status: meta?.status || (live?.running ? 'running' : 'idle'),
      isRunning,
      terminalState: termInfo?.state || 'none',
      terminalMode: termInfo?.mode || '',
      terminalPanel: terminalPanels.get(sessionId) ?? null,
      terminalAttachments: terminalAttachments.get(sessionId) ?? null,
      liveStatus: liveActivity,
      liveActivity, // the name used by transcript_updated and the HTTP response
      queuedMessages,
      // Once a turn is over the transcript knows best which steps got done
      plan: live?.running && live.plan.length > 0 ? live.plan : extractLatestPlan(messages),
      backgroundTasks: listBackgroundTasks(sessionId, acp.getLiveMap()),
      subagents: listSubagents(sessionId, acp.getLiveMap()),
      artifacts: listSessionArtifacts(sessionId),
      pendingApproval: live?.pendingPermissions[0] || terminalApprovals.find(sessionId),
      pendingQuestion: live?.pendingQuestion || extractPendingQuestion(messages, isRunning, sessionId),
      usage: live?.usage || extractLastContextUsage(messages),
      currentModelId: terminalConfig.modelId || live?.currentModelId || extractLastModel(messages) || '',
      currentModeId: terminalConfig.modeId || live?.currentModeId || modes.get(sessionId) || readAgyDefaultSettings().defaultMode || 'default',
      hasError: Boolean(meta?.hasError),
    };
    return { state, meta, live, termInfo };
  }

  /** Numbers the state and brings every delta viewer up to it: with the difference if possible, else in full. */
  function commitSessionState(sessionId, state) {
    const { rev, delta } = revisions.commit(sessionId, state);
    // ACP streams a running turn itself; the transcript would show the same text a second time
    if (acp.getSessionState(sessionId)?.running) return rev;
    const viewers = [...clients]
      .filter((ws) => ws.wantsDelta && ws.watchedSessionId === sessionId && ws.sentRev !== null);
    const current = viewers.filter((ws) => delta && ws.sentRev === delta.baseRev);
    const outdated = viewers.filter((ws) => ws.sentRev !== rev && !current.includes(ws));
    if (current.length > 0) sendTo(current, { type: 'session_delta', sessionId, ...delta });
    if (outdated.length > 0) sendTo(outdated, fullUpdate(sessionId, rev, state));
    for (const ws of viewers) ws.sentRev = rev;
    return rev;
  }

  const fullUpdate = (sessionId, rev, state) => ({ type: 'transcript_updated', sessionId, rev, ...state });

  async function publishSessionState(sessionId) {
    commitSessionState(sessionId, (await readSessionState(sessionId)).state);
  }

  /** Starts a delta subscription; a client that already holds the current revision needs no snapshot. */
  async function startDeltas(ws, sessionId, knownRev) {
    const { state } = await readSessionState(sessionId);
    const rev = commitSessionState(sessionId, state);
    if (ws.watchedSessionId !== sessionId || !ws.wantsDelta) return; // It moved on meanwhile
    if (knownRev !== rev) sendTo([ws], fullUpdate(sessionId, rev, state));
    ws.sentRev = rev;
  }

  const watcher = new TranscriptWatcher({
    onUpdate: async (sessionId, messages, isRunning) => {
      const live = acp.getSessionState(sessionId);
      if (live?.running) return; // ACP streams this turn itself
      const runningNow = isRunning && !live?.attached;
      const queuedMessages = await resolveQueuedMessages(sessionId, messages, runningNow);
      const pendingQuestion = extractPendingQuestion(messages, runningNow, sessionId);
      const title = pendingQuestion ? getConversationMeta(sessionId, acp.getLiveMap())?.title : '';
      lastBroadcastQueueSig.set(sessionId, JSON.stringify(queuedMessages));
      syncTerminalPendingQuestionBroadcast(sessionId, pendingQuestion, title);

      const watching = [...clients].filter((ws) => ws.watchedSessionId === sessionId);
      if (watching.some((ws) => ws.wantsDelta)) await publishSessionState(sessionId);
      const viewers = watching.filter((ws) => !ws.wantsDelta);
      if (viewers.length === 0) return;
      sendTo(viewers, {
        type: 'transcript_updated',
        sessionId,
        messages,
        isRunning: runningNow,
        plan: extractLatestPlan(messages),
        liveActivity: extractLiveActivity(messages, runningNow),
        usage: extractLastContextUsage(messages),
        subagents: listSubagents(sessionId, acp.getLiveMap()),
        backgroundTasks: listBackgroundTasks(sessionId, acp.getLiveMap()),
        artifacts: listSessionArtifacts(sessionId),
        queuedMessages,
        pendingQuestion,
      });
    },
    onTurnEnd: (sessionId, { title, finalText }) => {
      promptTypedAt.delete(sessionId);
      if (acp.ownsTurnEvents(sessionId)) return;
      lastBroadcastQueueSig.delete(sessionId);
      syncTerminalPendingQuestionBroadcast(sessionId, null);
      broadcast({ type: 'turn_completed', sessionId, stopReason: 'end_turn', title, finalText });
    },
    onRunningTick: async (sessionId) => {
      if (acp.getSessionState(sessionId)?.attached) return;
      const term = await terminalBridge.findTerminalForSession(sessionId);
      if (term?.state === 'synced') syncTerminalScreen(sessionId, term);
      const queuedMessages = await resolveQueuedMessages(sessionId, [], true, term || {});
      const sig = JSON.stringify(queuedMessages);
      if (sig === (lastBroadcastQueueSig.get(sessionId) || '[]')) return;
      lastBroadcastQueueSig.set(sessionId, sig);
      broadcast({ type: 'queue_updated', sessionId, queuedMessages });
    },
  });

  function publishTerminalQueue(sessionId, items) {
    const queuedMessages = items.map(({ id, text, imageCount }) => ({ id, text, imageCount: imageCount || 0 }));
    lastBroadcastQueueSig.set(sessionId, JSON.stringify(queuedMessages));
    broadcast({ type: 'queue_updated', sessionId, queuedMessages });
  }

  /** The queue visible in the terminal right now; a terminal that is not running a turn has none. */
  async function currentTerminalQueue(sessionId, term) {
    if (term?.state !== 'synced' || acp.getSessionState(sessionId)?.queuedMessages.length) return [];
    if (getConversationMeta(sessionId)?.status !== 'running') return [];
    return resolveQueuedMessages(sessionId, readTranscriptMessages(sessionId, { isRunning: true }), true, term);
  }

  function readTerminalQuestion(sessionId) {
    const running = getConversationMeta(sessionId)?.status === 'running';
    return extractPendingQuestion(readTranscriptMessages(sessionId, { isRunning: running }), running, sessionId);
  }

  /**
   * What the keyboard of a terminal belongs to. In the middle of a redraw the input box can be missing for a moment;
   * what stays "unknown" is something else, for example an editor that agy has started.
   */
  async function readKeyboardOwner({ sockPath, screen, approvalOpen }) {
    let now = { lines: screen, approvalOpen };
    for (let i = 0; i < REDRAW_POLLS; i++) {
      if (readTerminalState(now.lines).kind !== 'unknown') break;
      await sleep(REDRAW_POLL_MS);
      now = await terminalBridge.readScreen(sockPath) ?? now;
    }
    return { kind: readTerminalState(now.lines).kind, approvalOpen: now.approvalOpen };
  }

  /**
   * The Enter that sends a prompt, and the keys that edit the queue, would act on an open dialog or panel instead. The
   * bridge of a tab that was opened before an update does not report every panel, so its screen is read here as well.
   */
  async function requireNoDialog(sessionId, term) {
    const { kind, approvalOpen } = term?.screen ? await readKeyboardOwner(term) : { kind: 'composer', approvalOpen: term?.approvalOpen };
    if (isPanel(kind)) throw new HttpError(...INJECTION_ERRORS.panel_open);
    if (approvalOpen || kind !== 'composer') throw new HttpError(...INJECTION_ERRORS.approval_open);
    if (readTerminalQuestion(sessionId)) {
      throw new HttpError(409, 'The terminal is waiting for an answer to a question. Answer or skip it first.', {
        code: 'terminal_question_open',
      });
    }
  }

  /**
   * What is typed is added to the text in the input box, and Enter sends both as one message. Returns the terminal as it
   * looks once the box is empty. Bridges older than protocol 3 do not tell what is in there.
   */
  async function requireNoDraft(term) {
    let now = term;
    for (const end = Date.now() + DRAFT_SETTLES_MS; now.screen && hasDraft(now.screen);) {
      if (Date.now() > end) throw new HttpError(...INJECTION_ERRORS.draft);
      await sleep(REDRAW_POLL_MS);
      const read = await terminalBridge.readScreen(term.sockPath);
      if (read) now = { ...term, screen: read.lines, approvalOpen: read.approvalOpen };
    }
    return now;
  }

  async function sendTerminalKeys(sockPath, keys, delayMs) {
    const sent = await terminalBridge.sendRawKeysToSocket(sockPath, keys).catch(() => ({ ok: false }));
    if (!sent.ok) {
      throw new HttpError(502, 'The terminal did not respond; check it on the PC.', { code: 'terminal_no_response' });
    }
    await sleep(delayMs);
  }

  async function saveUploadedImages(sessionId, images) {
    if (images.length === 0) return [];
    const uploadDir = path.join(AGY_BRAIN_DIR, sessionId, '.user_uploaded');
    await fs.promises.mkdir(uploadDir, { recursive: true });
    return Promise.all(images.map(async (img, idx) => {
      const ext = img.mimeType === 'image/png' ? 'png' : 'jpg';
      const filePath = path.join(uploadDir, `mobile_${Date.now()}_${idx}.${ext}`);
      await fs.promises.writeFile(filePath, Buffer.from(img.data, 'base64'));
      return filePath;
    }));
  }

  /**
   * Attaches pictures to the message that is being written in the terminal, next to what is there already, and sends
   * nothing. It counts as done once agy shows them: until then, the phone keeps its own.
   */
  async function stageAttachments(sessionId, body) {
    const images = (Array.isArray(body.images) ? body.images : []).filter((img) => img?.data);
    if (images.length === 0) throw new HttpError(400, 'There is nothing to attach');
    const term = await requireTerminal(sessionId);
    if (getConversationMeta(sessionId)?.isSubagent) {
      throw new HttpError(409, 'Nothing can be attached to a subagent.', { code: 'stage_not_supported' });
    }
    const requireIdle = () => { if (acp.getSessionState(sessionId)?.running || isTurnInTerminal(sessionId)) throw stillRunning(); };
    requireIdle();
    const attached = await inTerminal(sessionId, term, async (requireInput) => {
      requireIdle();
      await requireInput();
      const { lines } = await readTerminalScreen(term);
      if (!readInputBox(lines)) throw isBusy();
      if (isShellInput(lines)) throw new HttpError(...INJECTION_ERRORS.draft); // The path would become part of the command
      const before = readTerminalAttachments(lines)?.count ?? 0;
      const files = await saveUploadedImages(sessionId, images);
      const staged = await terminalBridge.stageAttachments(term.sockPath, files);
      if (!staged.ok && staged.reason !== 'unreachable') {
        await Promise.all(files.map((file) => fs.promises.rm(file, { force: true }))); // Nothing was typed
        if (staged.reason === 'outdated_bridge') throw outdatedTab();
        if (staged.reason === 'approval_open') throw new HttpError(...INJECTION_ERRORS.approval_open);
        throw new HttpError(502, 'The terminal did not respond; check it on the PC.', { code: 'terminal_no_response' });
      }
      return waitForAttachments(sessionId, term, before + files.length);
    });
    await publishSessionState(sessionId).catch(() => {}); // It is done, and the next change of the session brings this along
    return { ok: true, terminalAttachments: attached };
  }

  /** What the terminal has attached once there are at least `count`. */
  async function waitForAttachments(sessionId, term, count) {
    for (const end = Date.now() + STAGE_PATIENCE_MS; Date.now() < end;) {
      const screen = await terminalBridge.readScreen(term.sockPath);
      const attached = screen && readTerminalAttachments(screen.lines);
      if (attached?.count >= count) {
        noteAttachments(sessionId, screen.lines);
        return attached;
      }
      await sleep(REDRAW_POLL_MS);
    }
    throw new HttpError(502, 'The terminal did not confirm that the images are attached. Check it on the PC before adding them again.', {
      code: 'stage_unconfirmed',
    });
  }

  const stageAttachmentsOnce = oncePerClientId(stageAttachments);

  async function sendPromptToTerminal(sessionId, term, typed, attached) {
    // An idle ACP agent from an earlier phone turn would be a second process on this conversation
    await acp.release(sessionId);
    // First, because the list of commands at the input box would pass for a panel. It is no draft that a dialog covers
    await requireNoDialog(sessionId, await requireNoDraft(term));
    const queued = getConversationMeta(sessionId)?.status === 'running';
    const images = attached.filter((img) => img?.data);
    const files = await saveUploadedImages(sessionId, images);
    const text = typed || imagePromptText(images, files);
    if (!queued) promptTypedAt.set(sessionId, Date.now());
    const injected = await terminalBridge.injectPrompt(sessionId, text, files);
    if (!injected.ok) {
      if (!queued) promptTypedAt.delete(sessionId);
      const isPanelOpen = injected.reason === 'approval_open' && injected.screen && isPanel(readTerminalState(injected.screen).kind);
      const known = INJECTION_ERRORS[isPanelOpen ? 'panel_open' : injected.reason];
      if (known) throw new HttpError(...known);
      console.error(`[grawd-daemon] terminal prompt failed: ${injected.error || injected.reason || injected.state}`);
      throw new HttpError(502, 'The terminal did not confirm the message. Check the terminal before sending it again.', {
        code: 'prompt_delivery_unconfirmed',
      });
    }
    escapedAt.delete(sessionId); // What was typed since separates it from the next one
    watcher.watch(sessionId);
    if (!queued) {
      broadcast({ type: 'turn_started', sessionId, userText: text, imageCount: images.length, via: 'terminal' });
      return { ok: true, sessionId, via: 'terminal' };
    }
    const item = { id: `tq-${crypto.randomUUID()}`, text, imageCount: images.length, files, addedAt: Date.now(), seenInTui: false };
    const queue = [...(terminalQueuedBySession.get(sessionId) || []), item];
    terminalQueuedBySession.set(sessionId, queue);
    publishTerminalQueue(sessionId, queue);
    return { ok: true, sessionId, via: 'terminal', queued: true, id: item.id };
  }

  async function removeFromTerminalQueue(sessionId, messageId, text) {
    const term = await terminalBridge.findTerminalForSession(sessionId);
    const current = await currentTerminalQueue(sessionId, term);
    const index = findQueuedIndex(current, messageId, text);
    if (index < 0) {
      throw new HttpError(409, 'This message is no longer queued; the terminal was left alone.', { code: 'queued_message_gone' });
    }
    // Up Arrow replaces what is in the input box, and the keys after it clear it
    await requireNoDialog(sessionId, await requireNoDraft(term));
    const trackedBefore = terminalQueuedBySession.get(sessionId) || [];
    const remaining = current
      .filter((_, i) => i !== index)
      .map((q) => trackedBefore.find((sent) => sent.id === q.id));
    // The terminal can only empty its whole queue, and shows neither every message nor all of its text
    if (remaining.includes(undefined) || trackedBefore.some((sent) => !current.some((q) => q.id === sent.id))) {
      throw new HttpError(409, 'The other queued messages could not be restored in full. Remove this one in the terminal.', {
        code: 'queue_not_restorable',
      });
    }

    const trackQueue = (items) => {
      if (items.length > 0) terminalQueuedBySession.set(sessionId, items);
      else terminalQueuedBySession.delete(sessionId);
    };
    terminalQueueSuppressTuiUntil.set(sessionId, Date.now() + 1400);
    trackQueue(remaining.map((item) => ({ ...item, addedAt: Date.now(), seenInTui: false })));

    try {
      // Up Arrow pulls every queued item into the input box; Ctrl+U + Backspace then wipes it line by line
      await sendTerminalKeys(term.sockPath, '\x1b[A', 90);
      await sendTerminalKeys(term.sockPath, '\x15\x7f'.repeat(Math.max(4, current.length * 3 + 2)), 90);
    } catch {
      // Queueing the rest again now would duplicate what is still there
      terminalQueueSuppressTuiUntil.delete(sessionId);
      trackQueue(trackedBefore);
      publishTerminalQueue(sessionId, current);
      throw new HttpError(502, 'The terminal did not confirm the removal. Check its queue.', { code: 'queue_remove_unconfirmed' });
    }
    const lost = [];
    for (const item of remaining) {
      const injected = await terminalBridge.injectPrompt(sessionId, item.text, item.files);
      if (!injected.ok) lost.push(item);
      await sleep(90);
    }
    const kept = remaining.filter((item) => !lost.includes(item));
    trackQueue(kept.map((item) => ({ ...item, addedAt: Date.now(), seenInTui: false })));
    publishTerminalQueue(sessionId, kept);
    if (lost.length > 0) {
      // The requested message is gone from the terminal as well, so its text must not get lost here
      const texts = [current[index], ...lost].map((q) => q.text);
      throw new HttpError(502, `The queue could not be restored in full, check the terminal. No longer queued: ${texts.join(' | ')}`, {
        code: 'queue_restore_incomplete', details: { texts },
      });
    }
    return current[index].text;
  }

  async function requireNoTerminal(sessionId, code, message) {
    const conflict = terminalConflict(await terminalBridge.findTerminalForSession(sessionId, { fresh: true }), code, message);
    if (conflict) throw conflict;
  }

  const outdatedTab = () => new HttpError(409, 'This terminal tab was opened with an older version of Grawd. Close it and open the session again with agy -c.', {
    code: 'terminal_tab_outdated',
  });

  const typing = new Map(); // sessionId -> Promise of what is typed last

  /** What the phone changes in a terminal is typed one after the other: the keys of two changes must not mix. */
  function inTerminal(sessionId, term, task) {
    const change = (typing.get(sessionId) ?? Promise.resolve()).then(async () => {
      if (!term.screen) throw outdatedTab();
      return task(async () => {
        const current = await terminalBridge.readScreen(term.sockPath);
        await requireNoDialog(sessionId, { ...term, screen: current?.lines ?? term.screen, approvalOpen: current?.approvalOpen });
      });
    });
    const settled = change.catch(() => {}).then(() => {
      if (typing.get(sessionId) === settled) typing.delete(sessionId);
    });
    typing.set(sessionId, settled);
    return change;
  }

  function configureInTerminal(sessionId, term, body) {
    return inTerminal(sessionId, term, async (requireInput) => {
      if (body.modeId && body.modeId !== term.mode && [body.modeId, term.mode].includes('bypass')) {
        throw new HttpError(409, 'Skipping permissions is decided when agy starts. Open the session again on the PC, with or without --dangerously-skip-permissions.', {
          code: 'bypass_in_terminal',
        });
      }
      await requireInput();
      await configureTerminal({
        sockPath: term.sockPath,
        bridge: terminalBridge,
        models: getAgyModels(),
        modeId: body.modeId === 'bypass' ? undefined : body.modeId,
        modelId: body.modelId,
        sleep,
      });
      if (body.modelId) chosenModels.set(sessionId, body.modelId);
      // Skipping all permissions was chosen for this terminal, not for the session
      if (body.modeId && body.modeId !== 'bypass') modes.set(sessionId, body.modeId);
      const screen = (await terminalBridge.readScreen(term.sockPath))?.lines ?? term.screen;
      return publishTerminalConfig(sessionId, { ...term, screen });
    });
  }

  /** The terminal of a session, for looking at it and typing into it. */
  async function requireTerminal(sessionId) {
    const term = await terminalBridge.findTerminalForSession(sessionId, { fresh: true });
    if (term?.state !== 'synced') {
      throw new HttpError(409, 'No live terminal was found for this session.', { code: 'terminal_not_synced' });
    }
    if (!term.screen) throw outdatedTab();
    return term;
  }

  async function readTerminalScreen({ sockPath }) {
    const screen = await terminalBridge.readScreen(sockPath);
    if (screen) return screen;
    throw new HttpError(502, 'The terminal did not respond; check it on the PC.', { code: 'terminal_no_response' });
  }

  /** The screen of a terminal as it is right now. Only for the phone that asks: it is neither logged nor broadcast. */
  async function showTerminal(sessionId) {
    const { lines, cols } = await readTerminalScreen(await requireTerminal(sessionId));
    const { kind, title, screenId, keys } = readTerminalView(lines);
    return { kind, title, lines, cols, screenId, keys };
  }

  /**
   * Presses one key in the terminal, if what is open there still is what the phone has seen, and takes that key. This is
   * no way to answer an approval or a question, nor to type anything: see `readTerminalView` and `TERMINAL_KEYS`.
   */
  async function pressTerminalKey(sessionId, { key, screenId }) {
    const sequence = TERMINAL_KEYS.get(key);
    const notAllowed = () => new HttpError(409, 'This key cannot be pressed from the phone here.', { code: 'key_not_allowed' });
    if (!sequence) throw notAllowed();
    const hasChanged = () => new HttpError(409, 'The terminal shows something else by now. Look at it again.', { code: 'terminal_screen_changed' });
    const term = await requireTerminal(sessionId);
    const pressed = await inTerminal(sessionId, term, async () => {
      for (let i = 0; i < KEY_TRIES; i++) {
        const { lines } = await readTerminalScreen(term);
        const view = readTerminalView(lines);
        const isAsked = view.kind === 'approval' || view.kind === 'question' || readTerminalQuestion(sessionId);
        if (isAsked) throw new HttpError(...INJECTION_ERRORS.approval_open);
        if (view.screenId !== screenId) throw hasChanged();
        if (!view.keys.includes(key)) throw notAllowed();
        const sent = await terminalBridge.sendRawKeysToSocket(term.sockPath, sequence, { expect: view.block }).catch(() => ({ ok: false }));
        if (sent.ok) return waitForOtherScreen(term, screenId);
        if (sent.reason !== 'screen_changed') {
          throw new HttpError(502, 'The terminal did not respond; check it on the PC.', { code: 'terminal_no_response' });
        }
      }
      throw hasChanged();
    });
    await refreshTerminalPanel(sessionId, term);
    return { ok: true, kind: pressed };
  }

  /** The same as `syncTerminalPanel` without waiting for the next look at all terminals. */
  async function refreshTerminalPanel(sessionId, term) {
    await typing.get(sessionId);
    const screen = await terminalBridge.readScreen(term.sockPath);
    if (screen) syncTerminalPanel(sessionId, { ...term, screen: screen.lines });
  }

  /** What is open once the terminal has reacted to a key, or still is if it does not. */
  async function waitForOtherScreen(term, screenId) {
    let view;
    for (let i = 0; i < REDRAW_POLLS; i++) {
      await sleep(REDRAW_POLL_MS);
      view = readTerminalView((await readTerminalScreen(term)).lines);
      if (view.screenId !== screenId && view.kind !== 'unknown') break;
    }
    return view.kind;
  }

  const findTask = (sessionId, id) => listBackgroundTasks(sessionId, acp.getLiveMap()).find((task) => task.id === id);
  const findAgent = (sessionId, id) => listSubagents(sessionId, acp.getLiveMap()).find((agent) => agent.id === id);

  /**
   * Stops a background task ("task") or a subagent ("agent") in the terminal of the session, or everything that an agent
   * of the phone does ("all"). It is always agy that stops them: the daemon ends no process of theirs itself.
   */
  async function stopTasks(sessionId, { kind, id }) {
    if (!['task', 'agent', 'all'].includes(kind)) throw new HttpError(400, 'Unknown kind of task');
    const term = await terminalBridge.findTerminalForSession(sessionId, { fresh: true });
    const support = readStopSupport(term, acp.getSessionState(sessionId));
    if (kind === 'all' && support === 'all') return stopAllOverAcp(sessionId);
    if (kind !== 'all' && term?.state === 'synced' && term.protocol < EXACT_KEYS_PROTOCOL) throw outdatedTab();
    if (kind === 'all' || support !== 'each' || getConversationMeta(sessionId)?.isSubagent) {
      throw new HttpError(409, 'This cannot be stopped from the phone. Stop it on the PC.', { code: 'stop_not_supported' });
    }
    await inTerminal(sessionId, term, async (requireInput) => {
      const find = () => (kind === 'task' ? findTask(sessionId, id) : findAgent(sessionId, id));
      const item = find();
      if (!isAtWork(item)) throw notRunning();
      const { lines } = await readTerminalScreen(term);
      // A subagent asks above the input box, but the same on the page that would have to be opened
      if (readSubagentApproval(lines)) throw new HttpError(...INJECTION_ERRORS.approval_open);
      await requireInput();
      const terminal = { sockPath: term.sockPath, bridge: terminalBridge, sleep, isRunning: () => isAtWork(find()) };
      if (kind === 'agent') await stopAgentInTerminal({ ...terminal, agent: item });
      else if (item.command) await stopTaskInTerminal({ ...terminal, task: item });
      // Neither the terminal nor agy's files would tell for sure what has become of a timer
      else throw new HttpError(409, 'Timers can only be stopped on the PC.', { code: 'stop_not_supported' });
      // agy notes who has stopped a subagent a moment after it has
      for (const end = Date.now() + NOTE_PATIENCE_MS; kind === 'agent' && find()?.status === 'idle' && Date.now() < end;) await sleep(STOP_POLL_MS);
    });
    await publishSessionState(sessionId);
    return { ok: true, via: 'terminal' };
  }

  async function stopAllOverAcp(sessionId) {
    const isAnythingAtWork = () => acp.isBusy(sessionId)
      || listBackgroundTasks(sessionId, acp.getLiveMap()).some(isAtWork)
      || listSubagents(sessionId, acp.getLiveMap()).some(isAtWork);
    if (!isAnythingAtWork()) throw notRunning();
    if (!acp.stopAll(sessionId).ok) throw unconfirmed();
    for (const end = Date.now() + STOP_PATIENCE_MS; isAnythingAtWork();) {
      if (Date.now() > end) throw unconfirmed();
      await sleep(STOP_POLL_MS);
    }
    await publishSessionState(sessionId);
    return { ok: true, via: 'acp' };
  }

  const stillRunning = () => new HttpError(409, 'The agent is still working in this session. Try again when it is done.', {
    code: 'session_running',
  });

  /**
   * Goes back to the point before one of the user's messages in the terminal of the session, and returns the text of that
   * message. With the scope "conversation_and_files", agy also restores the files that it has edited since.
   */
  async function rewindSession(sessionId, { messageId, scope }) {
    if (typeof scope !== 'string' || !isRewindScope(scope)) throw new HttpError(400, 'Unknown scope');
    const term = await terminalBridge.findTerminalForSession(sessionId, { fresh: true });
    const live = acp.getSessionState(sessionId);
    if (live?.running) throw stillRunning();
    if (term?.state !== 'synced' || getConversationMeta(sessionId)?.isSubagent) throw notOffered();
    if (!canRewind(term, live)) throw outdatedTab();
    const { text, result } = await inTerminal(sessionId, term, async (requireInput) => {
      const requireIdle = () => { if (isTurnInTerminal(sessionId)) throw stillRunning(); };
      requireIdle();
      if (term.queuedMessages.length > 0) throw isBusy(); // agy is about to begin a turn with them
      const { lines } = await readTerminalScreen(term);
      // A subagent asks above the input box, which the list for rewinding leaves as it is
      if (readSubagentApproval(lines)) throw new HttpError(...INJECTION_ERRORS.approval_open);
      // The first Escape in an empty input box takes away what is attached there
      if (readTerminalAttachments(lines)) throw new HttpError(...INJECTION_ERRORS.attached);
      await requireNoDraft({ ...term, screen: lines });
      await requireInput();
      const target = findRewindTarget(sessionId, String(messageId ?? ''));
      if (!target) throw targetGone();
      if (scope === 'conversation_and_files' && !target.canRestoreFiles) throw notOffered();
      const rewound = await rewindInTerminal({
        scope, target, requireIdle, readUserSteps: () => listUserSteps(sessionId), sockPath: term.sockPath, bridge: terminalBridge, sleep,
      });
      noticeRewind(sessionId, { isCertain: true });
      return { text: target.text, result: rewound };
    });
    await publishSessionState(sessionId).catch(() => {}); // It is done, and the next change of the session brings this along
    return { ok: true, text, ...result };
  }

  const rewindSessionOnce = oncePerClientId(rewindSession);

  /**
   * In a terminal, agy renames the session itself. Elsewhere it has no way to be asked for that, so the title is only kept
   * here: `scope` tells which. agy's own files are never written to.
   */
  async function renameSession(sessionId, body) {
    const title = cleanTitle(body.title);
    if (!title) throw new HttpError(400, 'A session needs a name.', { code: 'title_empty' });
    const term = await terminalBridge.findTerminalForSession(sessionId, { fresh: true });
    const live = acp.getSessionState(sessionId);
    const agyTitle = getAgyTitle(sessionId);
    if (agyTitle === null && !live && !term) {
      throw new HttpError(409, 'This session no longer exists.', { code: 'session_missing' });
    }
    const isInTerminal = term?.state === 'synced' && !live?.running;
    if (isInTerminal && title !== agyTitle) {
      await inTerminal(sessionId, term, async (requireInput) => {
        if (isTurnInTerminal(sessionId)) throw stillRunning();
        await requireInput();
        await renameInTerminal({
          sockPath: term.sockPath, bridge: terminalBridge, title, readTitle: () => getAgyTitle(sessionId) ?? '', sleep,
        });
      });
    }
    const isKnownToAgy = isInTerminal || title === agyTitle;
    if (isKnownToAgy) titles.delete(sessionId);
    else titles.set(sessionId, title, agyTitle ?? '');
    broadcast({ type: 'session_info', sessionId, title });
    return { ok: true, title, scope: isKnownToAgy ? 'agy' : 'grawd' };
  }

  async function attachForConfig(sessionId, body) {
    if (!acp.getSessionState(sessionId)?.running) {
      await requireNoTerminal(
        sessionId, 'config_in_terminal', 'This session is open in a PC terminal; change its mode and model there.',
      );
    }
    const meta = getConversationMeta(sessionId, acp.getLiveMap());
    const preferredModeId = body.modeId
      || acp.getSessionState(sessionId)?.currentModeId
      || modes.get(sessionId)
      || readAgyDefaultSettings().defaultMode;
    await acp.ensureAttached(sessionId, body.cwd || meta?.cwd, { preferredModeId });
  }

  async function removeConversation(sessionId) {
    await requireNoTerminal(
      sessionId, 'delete_in_terminal', 'This session is open in a PC terminal. Close that tab first, then delete it.',
    );
    const subagentIds = listDescendants(sessionId);
    await acp.close(sessionId);
    watcher.unwatch(sessionId); // It would keep the transcript open
    await deleteConversation(sessionId, subagentIds);
    forgetConversation(sessionId);
    revisions.forget(sessionId);
    for (const map of [terminalPanels, terminalAttachments, unknownSince, terminalQueuedBySession, terminalQueueSuppressTuiUntil, lastBroadcastQueueSig, lastPendingQuestionId, questionAskedAt]) {
      map.delete(sessionId);
    }
    if (unarchivedSet.delete(sessionId)) saveUnarchivedSet();
    titles.delete(sessionId);
    modes.delete(sessionId);
  }

  const answeringSessions = new Set();

  async function answerInTerminal(sessionId, { requestId, answers, cancelled }) {
    if (answeringSessions.has(sessionId)) {
      throw new HttpError(409, 'The previous answer is still being sent.', { code: 'answer_in_progress' });
    }
    answeringSessions.add(sessionId);
    try {
      const term = await terminalBridge.findTerminalForSession(sessionId);
      if (term?.state !== 'synced') {
        throw new HttpError(409, 'No live terminal was found for this session.', { code: 'terminal_not_synced' });
      }
      await answerTerminalQuestion({
        requestId,
        answers,
        cancelled,
        readPending: () => readTerminalQuestion(sessionId),
        // Enter and Escape switch what the TUI shows, which takes it longer than moving the cursor
        sendKeys: (keys) => sendTerminalKeys(term.sockPath, keys, keys === '\r' || keys === '\x1b' ? 120 : 60),
        sleep,
      });
      syncTerminalPendingQuestionBroadcast(sessionId, null);
    } finally {
      answeringSessions.delete(sessionId);
    }
  }

  // A new session is not in the database before its first turn
  const sessionFolders = () => [...acp.sessions.values()].map((s) => s.cwd).filter(Boolean).concat(listSessionFolders());

  const sessionFolder = (sessionId) =>
    acp.getSessionState(sessionId)?.cwd || getConversationMeta(sessionId, acp.getLiveMap())?.cwd || '';

  const routingPrompts = new Set(); // { sessionId, cancelled } of prompts still looking for their terminal or agent

  const promptTypedAt = new BoundedMap(256); // sessionId -> epoch ms of the prompt that started a turn in its terminal
  const escapedAt = new BoundedMap(256); // sessionId -> epoch ms of the last Escape that was to stop a turn there

  function isTurnInTerminal(sessionId) {
    if (Date.now() - (promptTypedAt.get(sessionId) ?? 0) < TURN_START_MS) return true;
    try {
      const meta = getConversationMeta(sessionId);
      return !meta || meta.status === 'running';
    } catch (err) {
      if (isDatabaseBusy(err)) return true; // Nobody knows, and a turn must be possible to stop
      throw err;
    }
  }

  /**
   * Stops the turn with Escape. Without a turn, agy offers to rewind the conversation at the first Escape and opens the
   * list for that at the second, which is what tapping Stop twice at the end of a turn would do.
   */
  async function cancelTurnInTerminal(sessionId) {
    if (!isTurnInTerminal(sessionId)) return false;
    if (Date.now() - (escapedAt.get(sessionId) ?? 0) < ESCAPE_GAP_MS) return true;
    escapedAt.set(sessionId, Date.now());
    let isSent = false;
    try {
      isSent = (await terminalBridge.cancelTurn(sessionId)).ok;
    } finally {
      if (!isSent) escapedAt.delete(sessionId);
    }
    return isSent;
  }

  async function cancelTurn(sessionId) {
    const viaAcp = acp.cancelTurn(sessionId);
    if (viaAcp.ok) return viaAcp;
    if (await cancelTurnInTerminal(sessionId)) return { ok: true, via: 'terminal' };
    const routing = [...routingPrompts].filter((route) => route.sessionId === sessionId);
    if (routing.length === 0) return acp.cancelTurn(sessionId); // One may have reached the agent meanwhile
    for (const route of routing) route.cancelled = true;
    broadcast({ type: 'turn_completed', sessionId, stopReason: 'cancelled', usage: null, title: '', finalText: '' });
    return { ok: true };
  }

  async function sendPrompt(sessionId, body) {
    const text = String(body.text || '').trim();
    const images = Array.isArray(body.images) ? body.images : [];
    if (!text && images.length === 0) throw new HttpError(400, 'Prompt cannot be empty');
    const route = { sessionId, cancelled: false };
    routingPrompts.add(route);
    const term = await terminalBridge.findTerminalForSession(sessionId, { fresh: true })
      .finally(() => routingPrompts.delete(route));
    if (route.cancelled) return { ok: true, sessionId, cancelled: true };

    const live = acp.getSessionState(sessionId);
    const meta = getConversationMeta(sessionId, acp.getLiveMap());
    const isInTerminal = term?.state === 'synced' && !live?.running;
    const cwd = body.cwd || meta?.cwd;
    const command = findTerminalOnlyCommand(text, { isInTerminal, offered: live?.availableCommands, cwd });
    if (command) {
      throw new HttpError(409, `/${command} only works in the terminal on the PC. Nothing was sent.`, {
        code: 'terminal_only_command', details: { command },
      });
    }
    if (isInTerminal) {
      return sendPromptToTerminal(sessionId, term, text, images);
    }
    const conflict = term?.state !== 'synced' && terminalConflict(
      term,
      'terminal_not_bridged',
      'This session is open in a terminal without live sync. Close that tab and open the session again with agy -c.',
    );
    if (conflict) throw conflict;

    const sent = await acp.sendPrompt(sessionId, {
      cwd,
      text,
      images,
      modelId: body.modelId,
      modeId: body.modeId || modes.get(sessionId),
      thoughtLevel: body.thoughtLevel,
    });
    if (!sent.cancelled) keepActive(sessionId);
    return sent;
  }

  /** Keeps what is known of a session that the phone has opened: its agent is let go when it is idle. */
  function rememberSession(session) {
    modes.set(session.sessionId, session.currentModeId);
    keepActive(session.sessionId);
  }

  /**
   * Makes a request that `run` carries out safe to repeat, which a phone does that missed the response: the same `clientId`
   * never has an effect twice. After a failure, or a result that `isVoid`, the repeated request is a new one.
   */
  function oncePerClientId(run, isVoid = () => false) {
    const results = new BoundedMap(256); // sessionId + clientId -> Promise<result>
    return async (sessionId, body) => {
      const { clientId } = body;
      if (clientId === undefined || clientId === null) return run(sessionId, body);
      if (typeof clientId !== 'string' || !CLIENT_ID_RE.test(clientId)) {
        throw new HttpError(400, 'Invalid clientId', { code: 'invalid_client_id' });
      }
      const key = `${sessionId}/${clientId}`;
      const earlier = results.get(key);
      if (earlier) return earlier;
      const running = run(sessionId, body);
      results.set(key, running);
      const forget = () => { if (results.get(key) === running) results.delete(key); };
      // Nothing has happened, or nobody knows: the retry decides
      running.then((result) => { if (isVoid(result)) forget(); }, forget);
      return running;
    };
  }

  const sendPromptOnce = oncePerClientId(sendPrompt, (result) => result.cancelled);

  /**
   * Opens a new session with everything before one of the user's messages, or with everything up to the end of the turn
   * that a message belongs to. The session itself is only read, so it does not matter where else it is open.
   */
  async function forkSession(sessionId, { messageId, position = 'before' }) {
    if (position !== 'before' && position !== 'after') throw new HttpError(400, 'Unknown position');
    const meta = getConversationMeta(sessionId, acp.getLiveMap());
    const isTyped = Date.now() - (promptTypedAt.get(sessionId) ?? 0) < TURN_START_MS;
    const isRouting = [...routingPrompts].some((route) => route.sessionId === sessionId);
    if (acp.isBusy(sessionId) || isTyped || isRouting || meta?.status === 'running') throw stillRunning();
    const point = await findForkPoint(sessionId, String(messageId ?? ''), { withTurnEnd: position === 'after' });
    if (!point) throw new HttpError(409, 'This message is no longer part of the session.', { code: 'fork_target_gone' });
    if (position === 'before' && point.role !== 'user') throw new HttpError(400, 'Only a message of the user can be forked before');
    const cwd = sessionFolder(sessionId);
    const stepCount = position === 'before' ? point.stepIndex : point.turnEnd;
    // Skipping all permissions is not passed on: that is decided for every session anew
    const modeId = modes.get(sessionId) === 'bypass' ? '' : modes.get(sessionId);
    const session = stepCount === 0
      ? await acp.createSession({ cwd: cwd || os.homedir(), modeId })
      : await acp.forkSession(sessionId, { cwd, lastStep: position === 'before' ? stepCount - 1 : point.stepIndex, stepCount, modeId });
    rememberSession(session);
    return { session, text: point.text };
  }

  const forkSessionOnce = oncePerClientId(forkSession);

  async function handleRequest(req, res) {
    const url = new URL(req.url || '/', 'https://localhost');
    const pathname = url.pathname;
    const method = req.method || 'GET';

    if (method === 'GET' && pathname === '/healthz') {
      return sendJson(res, 200, { ok: true, machineName: config.machineName, pid: process.pid });
    }

    if (!credentials.verify(req.headers.authorization)) {
      return sendJson(res, 401, { error: 'Unauthorized' });
    }

    // The new token takes effect, and signs every other device out, once this phone first uses it
    if (method === 'POST' && pathname === '/api/auth/rotate') {
      return sendJson(res, 200, { token: credentials.beginRotation() });
    }

    if (method === 'GET' && pathname === '/api/status') {
      const refresh = url.searchParams.get('refresh') === '1';
      const usage = refresh ? await getAgyUsageFresh() : getAgyUsage(false);
      const models = getAgyModels(); // The list rarely changes and renews itself after ten minutes
      const customizations = getCustomizationsSummary();
      return sendJson(res, 200, {
        ok: true,
        machineName: config.machineName,
        endpoints: getNetworkEndpoints(config.port),
        usage,
        models,
        customizations,
        alwaysProceed: readAgyDefaultSettings().alwaysProceed,
        commands: getSlashCommands(),
        capabilities: CAPABILITIES,
        pendingPermissions: pendingPermissions(),
      });
    }

    if (method === 'GET' && pathname === '/api/sessions') {
      const terminalMap = await terminalBridge.getTerminalStateMap();
      const pendingQSet = new Set(lastPendingQuestionId.keys());
      const page = listSessionPage({
        query: url.searchParams.get('q') || '',
        workspace: url.searchParams.get('workspace') || '',
        status: url.searchParams.get('status') || '',
        limit: url.searchParams.get('limit') || 60,
        offset: url.searchParams.get('offset') || 0,
      }, acp.getLiveMap(), terminalMap, unarchivedSet, pendingQSet, terminalApprovals.sessionIds);
      return sendJson(res, 200, page);
    }

    if (method === 'POST' && pathname === '/api/sessions') {
      const body = await readJsonBody(req);
      const created = await acp.createSession({
        cwd: body.cwd,
        modelId: body.modelId,
        modeId: body.modeId,
        thoughtLevel: body.thoughtLevel,
      });
      rememberSession(created);
      return sendJson(res, 201, { session: created });
    }

    const sessionMatch = pathname.match(/^\/api\/sessions\/([^/]+)(?:\/([a-z-]+))?$/);
    if (sessionMatch && isConversationId(sessionMatch[1])) {
      const [, sessionId, action] = sessionMatch;

      if (!action && method === 'GET') {
        const { state, meta, live, termInfo } = await readSessionState(sessionId);
        const rev = commitSessionState(sessionId, state);
        const cwd = live?.cwd || meta?.cwd || '';
        const git = cwd ? await getGitSummary(cwd) : { isRepo: false };
        const baseCommands = getSlashCommands(cwd);
        const mergedCommands = [];
        const seenCmds = new Set();
        for (const c of [...(live?.availableCommands || []), ...baseCommands]) {
          const key = String(c?.name || '').toLowerCase();
          if (!key || seenCmds.has(key)) continue;
          seenCmds.add(key);
          mergedCommands.push({ name: c.name, description: c.description || '' });
        }
        watcher.watch(sessionId);
        return sendJson(res, 200, {
          rev,
          meta: meta || {
            id: sessionId,
            title: state.title,
            cwd,
            workspaceName: cwd ? path.basename(cwd) : '',
            status: live?.running ? 'running' : 'idle',
            stepCount: state.messages.length,
            updatedAt: new Date().toISOString(),
            terminalState: termInfo?.state || 'none',
            isActive: true,
          },
          live: {
            ...(live || { sessionId, cwd }),
            running: state.isRunning,
            currentModeId: state.currentModeId,
            currentModelId: state.currentModelId,
            availableCommands: mergedCommands,
            usage: state.usage,
            plan: live?.plan.length > 0 ? live.plan : state.plan,
            liveActivity: state.liveActivity,
            queuedMessages: state.queuedMessages,
            pendingQuestion: state.pendingQuestion,
            // The phone drops every approval of this session that is missing here
            pendingPermissions: pendingPermissions().filter((permission) => permission.sessionId === sessionId),
          },
          git,
          subagents: state.subagents,
          backgroundTasks: state.backgroundTasks,
          artifacts: state.artifacts,
          messages: state.messages,
          hasEarlierMessages: state.hasEarlierMessages,
          forkedFrom: state.forkedFrom,
          actions: state.actions,
          terminalPanel: state.terminalPanel,
          terminalAttachments: state.terminalAttachments,
        }, { revalidate: true });
      }

      if (action === 'earlier' && method === 'GET') {
        const [before, until] = ['before', 'until'].map((name) => url.searchParams.get(name) || '');
        const page = until ? await readMessagesUntil(sessionId, before, until) : readEarlierMessages(sessionId, before);
        // Not 404: that is how a daemon without this route answers
        if (!page) throw new HttpError(409, 'The transcript has changed, load the session again.');
        return sendJson(res, 200, page);
      }

      if (!action && method === 'DELETE') {
        await removeConversation(sessionId);
        return sendJson(res, 200, { ok: true });
      }

      if (action === 'search' && method === 'GET') {
        const { searchParams } = url;
        return sendJson(res, 200, await searchTranscript(sessionId, searchParams.get('q'), {
          limit: searchParams.get('limit'),
          isRunning: acp.isBusy(sessionId) || getConversationMeta(sessionId)?.status === 'running',
          isCancelled: () => res.destroyed, // While somebody types, every further letter is a new search
        }));
      }

      if (action === 'rename' && method === 'POST') {
        return sendJson(res, 200, await renameSession(sessionId, await readJsonBody(req)));
      }

      if (action === 'fork' && method === 'POST') {
        return sendJson(res, 201, await forkSessionOnce(sessionId, await readJsonBody(req)));
      }

      if (action === 'rewind-preview' && method === 'GET') {
        const preview = await previewRewind(sessionId, url.searchParams.get('messageId') || '');
        if (!preview) throw targetGone();
        return sendJson(res, 200, preview);
      }

      if (action === 'rewind' && method === 'POST') {
        return sendJson(res, 200, await rewindSessionOnce(sessionId, await readJsonBody(req)));
      }

      if (action === 'prompt' && method === 'POST') {
        return sendJson(res, 202, await sendPromptOnce(sessionId, await readJsonBody(req)));
      }

      if (action === 'stage-attachments' && method === 'POST') {
        return sendJson(res, 200, await stageAttachmentsOnce(sessionId, await readJsonBody(req)));
      }

      if (action === 'unarchive' && method === 'POST') {
        keepActive(sessionId);
        return sendJson(res, 200, { ok: true, isActive: true });
      }

      if (action === 'archive' && method === 'POST') {
        const body = await readJsonBody(req);
        unarchivedSet.delete(sessionId);
        saveUnarchivedSet();
        let closedTerminal = false;
        if (body.closeTerminal) {
          const resClose = await terminalBridge.closeTerminal(sessionId);
          closedTerminal = Boolean(resClose?.ok);
        }
        await acp.release(sessionId);
        return sendJson(res, 200, { ok: true, isActive: false, closedTerminal });
      }

      if (action === 'cancel' && method === 'POST') {
        return sendJson(res, 200, await cancelTurn(sessionId));
      }

      if (action === 'queue-remove' && method === 'POST') {
        const body = await readJsonBody(req);
        const messageId = String(body.id || '');
        const removed = acp.removeQueuedMessage(sessionId, messageId);
        const removedText = removed
          ? removed.text
          : await removeFromTerminalQueue(sessionId, messageId, String(body.text || '').trim());
        return sendJson(res, 200, { ok: true, removedText });
      }

      if (action === 'queue-send-now' && method === 'POST') {
        const viaAcp = await acp.sendQueuedNow(sessionId);
        if (viaAcp.ok) return sendJson(res, 200, viaAcp);
        const term = await terminalBridge.findTerminalForSession(sessionId);
        if ((await currentTerminalQueue(sessionId, term)).length === 0) {
          throw new HttpError(409, 'There is no queued message to send.', { code: 'queue_empty' });
        }
        await requireNoDialog(sessionId, term);
        // agy finishes its current step first; until then the messages stay in its queue, and so on the phone
        await sendTerminalKeys(term.sockPath, '\x1bm', 0);
        return sendJson(res, 200, { ok: true, via: 'terminal' });
      }

      if (action === 'question-answer' && method === 'POST') {
        const body = await readJsonBody(req);
        const requestId = String(body.requestId || '');
        const cancelled = Boolean(body.cancelled);
        const answers = Array.isArray(body.answers) ? body.answers : [];
        if (acp.respondQuestion(requestId, answers, cancelled)) return sendJson(res, 200, { ok: true, via: 'acp' });
        await answerInTerminal(sessionId, { requestId, answers, cancelled });
        return sendJson(res, 200, { ok: true, via: 'terminal' });
      }

      if (action === 'terminal' && method === 'GET') {
        return sendJson(res, 200, await showTerminal(sessionId));
      }

      if (action === 'terminal' && method === 'POST') {
        return sendJson(res, 200, await pressTerminalKey(sessionId, await readJsonBody(req)));
      }

      if (action === 'tasks-stop' && method === 'POST') {
        return sendJson(res, 200, await stopTasks(sessionId, await readJsonBody(req)));
      }

      if (action === 'config' && method === 'POST') {
        const body = await readJsonBody(req);
        const term = await terminalBridge.findTerminalForSession(sessionId, { fresh: true });
        if (term?.state === 'synced' && !acp.getSessionState(sessionId)?.running) {
          return sendJson(res, 200, { state: await configureInTerminal(sessionId, term, body) });
        }
        await attachForConfig(sessionId, body);
        let state = acp.getSessionState(sessionId);
        if (body.modelId) state = await acp.setModel(sessionId, body.modelId);
        if (body.modeId && body.modeId !== state.currentModeId) state = await acp.setMode(sessionId, body.modeId);
        if (body.modeId) modes.set(sessionId, body.modeId);
        if (body.thoughtLevel) state = await acp.setConfigOption(sessionId, 'thought_level', body.thoughtLevel);
        return sendJson(res, 200, { state });
      }

      if (action === 'attach' && method === 'POST') {
        const body = await readJsonBody(req);
        await attachForConfig(sessionId, body);
        return sendJson(res, 200, { state: acp.getSessionState(sessionId) });
      }

      if (action === 'git' && method === 'GET') {
        const cwd = sessionFolder(sessionId);
        const filePath = url.searchParams.get('file') || '';
        const [summary, diff] = await Promise.all([getGitSummary(cwd, { fresh: true }), getGitDiff(cwd, filePath)]);
        return sendJson(res, 200, { ...summary, diff: diff.diff });
      }

      if (action === 'files' && method === 'GET') {
        const { searchParams } = url;
        const found = await searchWorkspaceFiles(sessionFolder(sessionId), searchParams.get('q'), searchParams.get('limit') ?? undefined);
        // Not 404: that is how a daemon without this route answers
        if (!found) throw new HttpError(409, 'The working folder of this session does not exist.', { code: 'session_folder_missing' });
        return sendJson(res, 200, found);
      }
    }

    const permMatch = pathname.match(/^\/api\/permissions\/([a-zA-Z0-9-]+)$/);
    if (permMatch && method === 'POST') {
      const body = await readJsonBody(req);
      if (terminalApprovals.has(permMatch[1])) await terminalApprovals.respond(permMatch[1], body.optionId, Boolean(body.cancelled));
      else acp.respondPermission(permMatch[1], body.optionId, Boolean(body.cancelled));
      return sendJson(res, 200, { ok: true });
    }

    if (method === 'GET' && pathname === '/api/workspaces') {
      return sendJson(res, 200, { workspaces: listRecentWorkspaces(25) });
    }

    if (method === 'GET' && pathname === '/api/fs') {
      const dir = url.searchParams.get('path') || '';
      return sendJson(res, 200, browseDirectories(dir, sessionFolders));
    }

    if (method === 'POST' && pathname === '/api/fs/mkdir') {
      const body = await readJsonBody(req);
      const created = await createDirectory(body.parentPath || '', body.name || '', { gitInit: Boolean(body.gitInit), sessionFolders });
      return sendJson(res, 201, created);
    }

    if (method === 'GET' && pathname === '/api/file-meta') {
      const filePath = url.searchParams.get('path') || '';
      const cwd = url.searchParams.get('cwd') || '';
      const info = describeSafeUserPath(filePath, cwd, sessionFolders);
      if (!info) return sendJson(res, 404, { error: 'File not found' });
      return sendJson(res, 200, info);
    }

    if ((method === 'GET' || method === 'HEAD') && pathname === '/api/file') {
      const filePath = url.searchParams.get('path') || '';
      const cwd = url.searchParams.get('cwd') || '';
      const info = resolveSafeUserFile(filePath, cwd, sessionFolders);
      if (!info) return sendJson(res, 404, { error: 'File not found' });

      return sendFile(req, res, info);
    }

    return sendJson(res, 404, { error: 'Not found' });
  }

  const server = https.createServer({
    key: config.tls.key,
    cert: config.tls.cert,
    minVersion: 'TLSv1.2',
  }, async (req, res) => {
    try {
      await handleRequest(req, res);
    } catch (err) {
      // Once the response has started, the only honest signal left is to break the connection
      if (res.headersSent) {
        res.destroy();
        return;
      }
      const { statusCode, message, code, details } = toHttpError(err);
      await sendJson(res, statusCode, { error: message, code, details });
    }
  });

  server.keepAliveTimeout = 65_000;
  server.headersTimeout = 66_000;
  server.requestTimeout = 0;

  const wss = new WebSocketServer({
    noServer: true,
    maxPayload: MAX_WS_MESSAGE_BYTES,
    perMessageDeflate: { zlibDeflateOptions: { level: 1 }, threshold: 8192 },
  });

  server.on('upgrade', (req, socket, head) => {
    // Without a listener, a reset during the handshake would be an uncaught exception
    socket.on('error', () => socket.destroy());
    let authorized = false;
    try {
      const { pathname } = new URL(req.url, 'https://localhost');
      authorized = pathname === '/ws' && credentials.verify(req.headers.authorization);
    } catch {
      // An unparsable request target is simply not authorized
    }
    if (!authorized) {
      socket.end('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n');
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => {
      wss.emit('connection', ws, req);
    });
  });

  function watchFor(ws, { sessionId, delta, rev }) {
    if (!isConversationId(sessionId)) return;
    ws.watchedSessionId = sessionId;
    ws.wantsDelta = delta === true;
    ws.sentRev = null; // The session state revision this client holds; null until its first snapshot is ready
    watcher.watch(sessionId);
    if (!ws.wantsDelta) return;
    startDeltas(ws, sessionId, rev).catch((err) => {
      // A locked database, for example: the next change delivers the snapshot instead
      ws.sentRev ??= 0;
      console.error(`[grawd-daemon] snapshot of ${sessionId} failed: ${err.message}`);
    });
  }

  function unwatchFor(ws, sessionId) {
    if (ws.watchedSessionId === sessionId) ws.watchedSessionId = '';
  }

  wss.on('connection', (ws) => {
    clients.add(ws);
    // `close` follows every error, including malformed or oversized frames
    ws.on('error', () => {});
    ws.on('close', () => clients.delete(ws));
    ws.on('message', (raw) => {
      let msg;
      try {
        msg = JSON.parse(raw.toString('utf8'));
      } catch {
        return;
      }
      if (msg?.type === 'ping') ws.send(JSON.stringify({ type: 'pong', ts: Date.now() }));
      else if (msg?.type === 'watch') watchFor(ws, msg);
      else if (msg?.type === 'unwatch') unwatchFor(ws, msg.sessionId);
    });
    ws.send(JSON.stringify({
      type: 'hello',
      machineName: config.machineName,
      pendingPermissions: pendingPermissions(),
    }));
  });

  // Auto-watch all live synced terminal sessions so push notifications (ask_question, turn_completed)
  // fire immediately and terminal focus/activity clears unread indicators on the phone in real time.
  const lastOverviews = new BoundedMap(64); // sessionId -> JSON of what its viewers were told last

  /** ACP streams a turn without its subagents and background tasks; those are only in agy's files. */
  function streamOverviews() {
    const watched = new Set([...clients].map((ws) => ws.watchedSessionId).filter((id) => id && acp.getSessionState(id)?.running));
    for (const sessionId of watched) {
      const overview = {
        subagents: listSubagents(sessionId, acp.getLiveMap()),
        backgroundTasks: listBackgroundTasks(sessionId, acp.getLiveMap()),
        artifacts: listSessionArtifacts(sessionId),
      };
      const json = JSON.stringify(overview);
      if (json === lastOverviews.get(sessionId)) continue;
      lastOverviews.set(sessionId, json);
      sendTo([...clients].filter((ws) => ws.watchedSessionId === sessionId), { type: 'stream_overview', sessionId, ...overview });
    }
  }

  const lastTerminalReadAt = new BoundedMap(256); // sessionId -> epoch ms
  const sessionByTerminal = new Map(); // sockPath -> the session that was last open there

  /**
   * A terminal goes on with another session after /resume, /fork or /clear, and with the first message after a rewind to
   * the beginning. In between, it can have none for a while.
   */
  function announceMovedTerminals(terms) {
    for (const { sockPath, conversationId } of terms) {
      const before = sessionByTerminal.get(sockPath);
      if (!conversationId || conversationId === before) continue;
      sessionByTerminal.set(sockPath, conversationId);
      if (!before) continue;
      promptTypedAt.delete(before); // The turn that it began is one of the other session
      broadcast({ type: 'terminal_moved', fromSessionId: before, toSessionId: conversationId });
    }
    const open = new Set(terms.map((term) => term.sockPath));
    for (const sockPath of sessionByTerminal.keys()) {
      if (!open.has(sockPath) && !fs.existsSync(sockPath)) sessionByTerminal.delete(sockPath);
    }
  }
  let lastSessionList = '';

  /** Sessions also start, wait and end at the PC, where nothing else would tell the phone's session list. */
  async function announceSessionListChange() {
    const list = listConversations(
      { limit: 60 }, acp.getLiveMap(), await terminalBridge.getTerminalStateMap(), unarchivedSet, new Set(lastPendingQuestionId.keys()),
      terminalApprovals.sessionIds,
    );
    // Not the order or the step count, which change all the time while an agent works
    const current = JSON.stringify(list
      .map((s) => [s.id, s.title, s.status, s.terminalState, s.isActive, s.hasPendingQuestion, s.hasPendingPermission, s.hasError])
      .sort(([a], [b]) => a.localeCompare(b)));
    if (lastSessionList && current !== lastSessionList) broadcast({ type: 'sessions_changed' });
    lastSessionList = current;
  }

  const autoWatchTimer = setInterval(async () => {
    try {
      const terms = await terminalBridge.listSyncedTerminals();
      for (const t of terms) {
        if (!t.conversationId) continue;
        watcher.watch(t.conversationId);
        await acp.release(t.conversationId);
        syncTerminalScreen(t.conversationId, { ...t, mode: detectModeFromCmdline(t.args.join(' ')) });
        const readAt = Number(t.lastReadAt || 0);
        const prevReadAt = lastTerminalReadAt.get(t.conversationId) || 0;
        // Having typed the prompt is not having seen what the agent asks since then
        const askedAt = Math.max(
          lastPendingQuestionId.has(t.conversationId) ? questionAskedAt.get(t.conversationId) : 0,
          Date.parse(terminalApprovals.find(t.conversationId)?.createdAt) || 0,
        );
        if (readAt > prevReadAt && readAt > askedAt) {
          lastTerminalReadAt.set(t.conversationId, readAt);
          if (prevReadAt > 0 || (Date.now() - readAt < 10_000)) {
            broadcast({ type: 'session_read', sessionId: t.conversationId, readAt });
          }
        }
      }
      announceMovedTerminals(terms);
      const open = new Set(terms.map((t) => t.conversationId));
      terminalApprovals.keepOnly(open);
      for (const sessionId of new Set([...terminalPanels.keys(), ...unknownSince.keys()])) {
        if (!open.has(sessionId)) syncTerminalPanel(sessionId, null);
      }
      for (const sessionId of terminalAttachments.keys()) {
        if (!open.has(sessionId)) syncTerminalAttachments(sessionId, null);
      }
      for (const { watchedSessionId } of clients) {
        if (watchedSessionId) watcher.watch(watchedSessionId);
      }
      watcher.prune();
      if (clients.size === 0 || !isDatabaseReadable()) return;
      streamOverviews();
      await announceSessionListChange();
    } catch {
      // Ignore transient socket errors
    }
  }, 2000);
  autoWatchTimer.unref();

  function close() {
    clearInterval(autoWatchTimer);
    stopFollowingConfig();
    watcher.closeAll();
    acp.closeAll();
    closeConversationDb();
    for (const ws of clients) ws.terminate();
    wss.close();
    server.close();
    server.closeAllConnections();
  }

  return { server, acp, watcher, close };
}
