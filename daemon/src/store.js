import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { BoundedMap } from './bounded-map.js';
import { AGY_BRAIN_DIR, AGY_DB_PATH } from './config.js';
import { ConversationDb, readStepCount, readStepStatuses } from './conversation-db.js';
import { isDatabaseBusy } from './errors.js';
import { JsonlFollower, JsonlTail, isLineStart, readLineAt, readLinesBefore } from './jsonl-reader.js';
import { conversationFiles, countSteps, forgetLineage, listUserSteps, readLineage } from './lineage.js';
import { planFromToolCall } from './plan.js';
import { fileUriToPath } from './platform.js';
import { wasStopped, wasStoppedWhileWaiting } from './subagent-ends.js';

// SQLite waits synchronously, so this is also how long one locked query may stall the whole daemon
const DB_BUSY_TIMEOUT_MS = 1000;
const WATCHER_BUSY_TIMEOUT_MS = 100;

const nextTurn = () => new Promise((resolve) => { setImmediate(resolve); });

const conversationDb = new ConversationDb(AGY_DB_PATH);

/** Lets go of the database file; the next query opens it again. */
export function closeConversationDb() {
  conversationDb.close();
}

export function parseWorkspaceUri(rawUris, platform = process.platform) {
  if (!rawUris) return '';
  try {
    const arr = JSON.parse(rawUris);
    if (Array.isArray(arr) && arr.length > 0 && typeof arr[0] === 'string') {
      return fileUriToPath(arr[0], platform);
    }
  } catch {
    if (typeof rawUris === 'string' && rawUris.startsWith('file://')) {
      return fileUriToPath(rawUris, platform);
    }
  }
  return '';
}

let isAbandoned = () => false;

/**
 * Sets `check(conversationId, quietMs)`: whether nobody works on a conversation although agy's database says so,
 * because agy was killed. `quietMs` is the time since it last changed.
 */
export function setAbandonedCheck(check) {
  isAbandoned = check;
}

let localTitles = { settle: () => '', search: () => [] };

/** Sets the `LocalTitles` that take the place of those in agy's database. */
export function setLocalTitles(titles) {
  localTitles = titles;
}

function quietMs(row) {
  const modified = Date.parse(row.last_modified_time) || 0;
  const written = fs.statSync(getTranscriptPath(row.conversation_id), { throwIfNoEntry: false })?.mtimeMs ?? 0;
  return Date.now() - Math.max(modified, written);
}

/** agy writes the year 1 for whatever has not happened yet. */
const realTime = (raw) => (raw && !/^[01]\d{3}-/.test(raw) ? raw : '');

function normalizeStatus(row, liveState) {
  const notFullyIdle = Boolean(row.not_fully_idle);
  if (liveState?.pendingPermission) return 'waiting_approval';
  if (liveState?.running) return 'running';
  // An attached agent knows its own state; the database still says "running" for a moment after a turn
  if (liveState?.attached) return notFullyIdle ? 'active' : 'idle';
  const isRunning = row.status === 'CASCADE_RUN_STATUS_RUNNING';
  if (!isRunning && !notFullyIdle) return 'idle';
  // A subagent lives in the process of the session at the top
  const owner = row.parent_conversation_id ? ownerOf(row.conversation_id) : row.conversation_id;
  if (isAbandoned(owner, quietMs(row))) return 'idle';
  if (isRunning) return 'running';
  if (notFullyIdle) return 'active';
  return 'idle';
}

const lastStepErrorCache = new BoundedMap(256); // conversationId -> { sig, error }

function readLastStepError(conversationId) {
  const fp = getTranscriptPath(conversationId);
  if (!fs.existsSync(fp)) return '';
  try {
    const st = fs.statSync(fp);
    const sig = `${st.size}:${st.mtimeMs}`;
    const cached = lastStepErrorCache.get(conversationId);
    if (cached && cached.sig === sig) return cached.error;

    const tailSize = Math.min(st.size, 8192);
    const fd = fs.openSync(fp, 'r');
    const buf = Buffer.alloc(tailSize);
    const bytes = fs.readSync(fd, buf, 0, tailSize, Math.max(0, st.size - tailSize));
    fs.closeSync(fd);

    const lines = buf.toString('utf8', 0, bytes).split('\n');
    let errText = '';
    for (let i = lines.length - 1; i >= 0; i--) {
      const line = lines[i].trim();
      if (!line) continue;
      let step;
      try {
        step = JSON.parse(line);
      } catch {
        continue;
      }
      if (step.type === 'ERROR_MESSAGE' || (step.source === 'SYSTEM' && step.error)) {
        errText = String(step.error || step.content || 'Error').trim().slice(0, 180);
      }
      break;
    }
    lastStepErrorCache.set(conversationId, { sig, error: errText });
    return errText;
  } catch {
    return '';
  }
}

function formatSessionRow(row, liveMap, terminalMap, unarchivedSet = null, pendingQuestionSet = null, pendingApprovalSet = null) {
  const cwd = parseWorkspaceUri(row.workspace_uris);
  const live = liveMap?.get(row.conversation_id) || null;
  const term = terminalMap?.get(row.conversation_id) || null;
  const agyTitle = (row.title || '').trim();
  const title = localTitles.settle(row.conversation_id, agyTitle)
    || agyTitle
    || live?.title
    || (row.preview && row.preview.trim().slice(0, 80))
    || 'Untitled session';
  const hasPendingQuestion = Boolean(live?.pendingQuestion || pendingQuestionSet?.has(row.conversation_id));
  const hasPendingPermission = Boolean(live?.pendingPermission || pendingApprovalSet?.has(row.conversation_id));
  const status = hasPendingPermission ? 'waiting_approval' : normalizeStatus(row, live);
  const terminalState = term?.state || 'none';
  const isActive = status === 'running'
    || status === 'waiting_approval'
    || hasPendingQuestion
    || terminalState !== 'none'
    || Boolean(live?.userInitiated)
    || Boolean(unarchivedSet?.has(row.conversation_id));
  const lastError = status === 'running'
    ? ''
    : (live?.lastError || (isActive ? readLastStepError(row.conversation_id) : ''));
  const hasError = Boolean(lastError);
  return {
    id: row.conversation_id,
    title,
    preview: (row.preview || '').trim().slice(0, 180),
    cwd,
    workspaceName: cwd ? path.basename(cwd) : '',
    stepCount: Number(row.step_count || 0),
    status,
    updatedAt: realTime(row.last_modified_time) || realTime(row.last_user_input_time),
    hasPendingPermission,
    hasPendingQuestion,
    hasError,
    lastError,
    model: live?.currentModelId || '',
    mode: live?.currentModeId || '',
    terminalState,
    terminalFocused: Boolean(term?.focused),
    terminalReadAt: Number(term?.lastReadAt || 0),
    isActive,
  };
}

// One character matches nearly every conversation, which costs a full-text scan and narrows nothing down
const MIN_SEARCH_CHARS = 2;
const FIRST_ROW_BATCH = 250;

const LIST_SQL = `
  SELECT conversation_id, title, preview, step_count, last_modified_time,
         workspace_uris, status, not_fully_idle, last_user_input_time
  FROM conversation_summaries
  WHERE parent_conversation_id = ''
  ORDER BY last_modified_time DESC
  LIMIT ?
`;
const SEARCH_SQL = `
  SELECT DISTINCT cs.conversation_id, cs.title, cs.preview, cs.step_count,
         cs.last_modified_time, cs.workspace_uris, cs.status, cs.not_fully_idle,
         cs.last_user_input_time
  FROM conversations_fts fts
  JOIN conversation_summaries cs ON cs.conversation_id = fts.conversation_id
  WHERE conversations_fts MATCH ?
    AND cs.parent_conversation_id = ''
  ORDER BY cs.last_modified_time DESC
  LIMIT ?
`;

/** The conversations that the phone has given a title with all of `terms`, newest first. agy's index does not know it. */
function findRenamedRows(terms) {
  const rows = localTitles.search(terms)
    .flatMap((id) => conversationDb.all(META_SQL, [id], DB_BUSY_TIMEOUT_MS) ?? [])
    .filter((row) => !row.parent_conversation_id);
  return rows.sort((a, b) => compareAge(b, a));
}

/** Orders like SQLite does. */
function compareAge(a, b) {
  const [older, newer] = [a, b].map((row) => String(row.last_modified_time ?? ''));
  return older === newer ? 0 : older < newer ? -1 : 1;
}

function* iterateConversationRows(query) {
  const trimmed = query.trim();
  const terms = trimmed.replace(/["'*]/g, ' ').split(/\s+/).filter(Boolean);
  if (trimmed && terms.length === 0) return;
  if (trimmed.length < MIN_SEARCH_CHARS) {
    yield* iterateRows(LIST_SQL, []);
    return;
  }
  const renamed = findRenamedRows(terms);
  const sent = new Set(renamed.map((row) => row.conversation_id));
  for (const row of iterateRows(SEARCH_SQL, [terms.map((t) => `"${t}"*`).join(' ')])) {
    while (renamed.length > 0 && compareAge(renamed[0], row) >= 0) yield renamed.shift();
    if (!sent.has(row.conversation_id)) yield row;
  }
  yield* renamed;
}

/** Most pages need only the newest conversations, so older ones are fetched in growing batches on demand. */
function* iterateRows(sql, params) {
  let sent = 0;
  for (let limit = FIRST_ROW_BATCH; ; limit *= 4) {
    const rows = conversationDb.all(sql, [...params, limit], DB_BUSY_TIMEOUT_MS) || [];
    for (; sent < rows.length; sent++) yield rows[sent];
    if (rows.length < limit) return;
  }
}

const pageLimit = (limit) => Math.min(Math.max(Number(limit) || 60, 1), 200);
const pageStart = (offset) => Math.max(Number(offset) || 0, 0);

/** All conversations that fit the filters, newest first. */
function* iterateConversations({ query = '', workspace = '', status = '' }, ...known) {
  // Filters depend on live state and decoded paths, so they run here before the page is cut
  const matches = (item) => {
    if (workspace && item.cwd !== workspace && item.workspaceName !== workspace) return false;
    if (status === 'running') return item.status === 'running' || item.status === 'waiting_approval';
    if (status === 'active') return item.status !== 'idle';
    return true;
  };

  for (const row of iterateConversationRows(query)) {
    const item = formatSessionRow(row, ...known);
    if (matches(item)) yield item;
  }
}

/** `known` is what the daemon knows beyond agy's database; see `formatSessionRow` for the order. */
export function listConversations({ limit, offset, ...filters } = {}, ...known) {
  return iterateConversations(filters, ...known).drop(pageStart(offset)).take(pageLimit(limit)).toArray();
}

/**
 * One page of the sessions, with how many there are in all. The first page also has the active ones that are too old
 * for it: they are waiting for somebody, and nothing else would show them.
 */
export function listSessionPage({ limit, offset, ...filters } = {}, ...known) {
  const first = pageStart(offset);
  const end = first + pageLimit(limit);
  const sessions = [];
  const counts = { all: 0, active: 0 };
  for (const item of iterateConversations(filters, ...known)) {
    const isOnPage = counts.all >= first && counts.all < end;
    counts.all++;
    if (item.isActive) counts.active++;
    if (isOnPage || (first === 0 && item.isActive)) sessions.push(item);
  }
  return { sessions, counts };
}

const META_SQL = `
  SELECT conversation_id, title, preview, step_count, last_modified_time,
         workspace_uris, status, agent_name, parent_conversation_id, not_fully_idle, last_user_input_time
  FROM conversation_summaries
  WHERE conversation_id = ?
`;

export function getConversationMeta(
  conversationId,
  liveMap = null,
  terminalMap = null,
  unarchivedSet = null,
  { busyTimeoutMs = DB_BUSY_TIMEOUT_MS } = {},
) {
  const row = conversationDb.all(META_SQL, [conversationId], busyTimeoutMs)?.[0];
  if (!row) return null;
  const formatted = {
    ...formatSessionRow(row, liveMap, terminalMap, unarchivedSet), isSubagent: Boolean(row.parent_conversation_id),
  };
  if (!row.title?.trim() && row.parent_conversation_id && !localTitles.settle(conversationId, '')) {
    const roleMap = getTranscriptIndex(row.parent_conversation_id).subagentRoles;
    const resolved = roleMap.get(conversationId) || row.agent_name || formatted.title;
    return { ...formatted, title: resolved };
  }
  return formatted;
}

/** The title that agy itself has for a conversation, or null when it does not know the conversation. */
export function getAgyTitle(conversationId) {
  const row = conversationDb.all(META_SQL, [conversationId], DB_BUSY_TIMEOUT_MS)?.[0];
  return row ? (row.title || '').trim() : null;
}

function readFirstPromptSnippet(conversationId) {
  try {
    const fp = getTranscriptPath(conversationId);
    if (!fs.existsSync(fp)) return '';
    const fd = fs.openSync(fp, 'r');
    const buf = Buffer.alloc(4096);
    const bytes = fs.readSync(fd, buf, 0, buf.length, 0);
    fs.closeSync(fd);
    const lines = buf.toString('utf8', 0, bytes).split('\n');
    for (const line of lines) {
      if (!line.trim()) continue;
      try {
        const step = JSON.parse(line);
        if (step.type === 'USER_INPUT' && step.content) {
          const clean = stripUserRequestTags(step.content)
            .split('\n')
            .map((l) => l.trim())
            .find((l) => l && !l.startsWith('#') && !l.startsWith('<'));
          if (clean) return clean.slice(0, 96);
        }
      } catch {
        // Ignore partial line
      }
    }
  } catch {
    // Ignore
  }
  return '';
}

export function parseTaskLogPath(content, platform = process.platform) {
  if (platform === 'win32') {
    // User profile folders often contain spaces, so take the rest of the line
    const match = content.match(/Task logs are available at:[ \t]*(file:\/\/[^\r\n]+)/i);
    return match ? fileUriToPath(match[1].trim(), platform) : '';
  }
  const match = content.match(/Task logs are available at:\s*file:\/\/([^\s]+)/i);
  return match ? match[1] : '';
}

const TASK_END = /Task id "([^"]+)" (finished|was canceled) with result:/;

/** What a message of agy says about the end of a background task, or null. */
function readTaskEnd(content) {
  const [, taskId, ending] = content.match(TASK_END) ?? [];
  if (!taskId) return null;
  if (ending === 'was canceled') return { taskId, status: 'stopped', exitCode: null };
  const exitCode = Number(content.match(/Command exited with code (\d+)/)?.[1] || 0);
  return { taskId, status: exitCode === 0 ? 'completed' : 'failed', exitCode };
}

const transcriptIndexes = new BoundedMap(64); // conversationId -> TranscriptIndex

// The replies to tools that are called together arrive in any order, so an index can be ahead by as many as those
const MAX_STEPS_AHEAD = 40;
const LATE_STEP_MS = 60_000; // Steps are not always written in the order of their times
const LANDMARK_BYTES = 256 * 1024;
const INDEX_CHUNK_BYTES = 1024 * 1024;

/**
 * Facts that need the whole transcript, not only its visible tail. Transcripts reach tens of megabytes,
 * so each refresh parses only the lines appended since the previous one.
 */
class TranscriptIndex {
  #follower;
  #tasks = new Map();
  #timers = new Map(); // task -> what ends it, for tasks of the `schedule` tool
  #tools = new BoundedMap(256); // step index of the reply -> the tool call it answers
  #pendingRoles = [];
  #cuts = []; // Rewinds: { offset, at, from, to, isResumed, previousStep }, see #recordPosition and endAt
  #landmarks = []; // { offset, at } of a step every now and then
  #lastStep = -1; // The highest step index of the conversation as it is now
  comparedWith = ''; // The files that noticeRewind has looked at last

  constructor(filePath) {
    this.#follower = new JsonlFollower(filePath);
    this.subagentRoles = new Map(); // conversationId -> role
  }

  refresh() {
    this.#read();
    return this;
  }

  /** The same without keeping everybody else waiting: a long transcript that is new here takes a while. */
  async refreshInSteps() {
    while (this.#read(INDEX_CHUNK_BYTES)) await nextTurn();
    return this;
  }

  /** Returns whether there is more to read. */
  #read(maxBytes) {
    try {
      return this.#follower.readNewLines({
        maxBytes,
        onRestart: () => {
          this.#tasks.clear();
          this.#timers.clear();
          this.#tools.clear();
          this.#pendingRoles = [];
          this.#cuts = [];
          this.#landmarks = [];
          this.#lastStep = -1;
          this.comparedWith = '';
          this.subagentRoles.clear();
        },
        onLine: (line, offset) => {
          let step;
          try {
            step = JSON.parse(line);
          } catch {
            return;
          }
          this.#recordPosition(step, offset);
          this.#recordTasks(step);
          this.#recordSubagents(step);
        },
      });
    } catch {
      return false; // A missing or unreadable transcript simply has nothing to report yet
    }
  }

  listTasks() {
    const now = Date.now();
    // A timer whose agy was killed never reports back, but it cannot outlast its duration either
    const list = [...this.#tasks.values()].reverse().map((task) => (
      task.status === 'running' && this.#timers.get(task)?.endsAt < now ? { ...task, status: 'completed' } : task
    ));
    return [
      ...list.filter((t) => t.status === 'running'),
      ...list.filter((t) => t.status !== 'running').slice(0, 20),
    ];
  }

  /** The end of what has been read of the file so far. */
  get position() {
    return this.#follower.position;
  }

  /** Changes whenever `endAt` does. */
  get end() {
    const cut = this.#cuts.at(-1);
    return cut?.previousStep === undefined ? '' : `${cut.offset}:${cut.from}`;
  }

  /** Whether a rewind has taken this step back since it was written, until the time `asOf`. */
  isRewound({ offset, stepIndex }, asOf = Infinity) {
    return this.#cuts.some((cut) => (
      offset < cut.offset && stepIndex >= cut.from && (!cut.isResumed || stepIndex <= cut.to) && !(cut.at > asOf)
    ));
  }

  /** A position in the file from which on everything was written after `asOf`. */
  endAsOf(asOf) {
    return this.#landmarks.find(({ at }) => at > asOf + LATE_STEP_MS)?.offset ?? this.position;
  }

  /**
   * agy never deletes anything from the transcript. After a rewind it goes on with the index of the message it went back
   * to, which only a prompt can do; replies are often out of order. When the indexes then jump ahead again, another agy
   * was still at work on the steps after that message: the conversation keeps those that are not written anew.
   */
  #recordPosition(step, offset) {
    const index = step.step_index;
    if (!Number.isInteger(index)) return;
    const at = Date.parse(step.created_at);
    if (at && offset - (this.#landmarks.at(-1)?.offset ?? 0) >= LANDMARK_BYTES) this.#landmarks.push({ offset, at });
    for (const cut of this.#cuts) {
      if (index > cut.to + MAX_STEPS_AHEAD) cut.isResumed = true;
      else cut.to = Math.max(cut.to, index);
    }
    if (step.type === 'USER_INPUT' && index <= this.#lastStep) {
      this.#cuts.push({ offset, at, from: index, to: index, isResumed: false });
      this.#lastStep = index;
    } else {
      this.#lastStep = Math.max(this.#lastStep, index);
    }
  }

  /**
   * Notes that the conversation has only `stepCount` steps although the transcript, as far as it is read, has more: it
   * was rewound, and no message has followed yet. What is said later about the same transcript replaces it.
   */
  endAt(stepCount) {
    const latest = this.#cuts.at(-1);
    if (latest?.previousStep !== undefined && latest.offset === this.position) {
      this.#lastStep = this.#cuts.pop().previousStep;
    }
    if (stepCount > this.#lastStep) return;
    // How long ago is unknown, but whoever has forked the conversation since has only the steps that were left
    this.#cuts.push({ offset: this.position, at: Infinity, from: stepCount, to: stepCount - 1, isResumed: false, previousStep: this.#lastStep });
    this.#lastStep = stepCount - 1;
  }

  #recordSubagents(step) {
    if (step.type === 'PLANNER_RESPONSE' && Array.isArray(step.tool_calls)) {
      for (const tc of step.tool_calls) {
        if (tc.name !== 'invoke_subagent') continue;
        const role = String(parseArgString(tc.args?.Role) || '').trim();
        const typeName = String(parseArgString(tc.args?.TypeName) || '').trim();
        this.#pendingRoles.push(role || typeName);
      }
    } else if (step.type === 'GENERIC' && this.#pendingRoles.length > 0) {
      const match = String(step.content || '')
        .match(/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})/i);
      if (!match) return;
      const role = this.#pendingRoles.shift();
      if (role) this.subagentRoles.set(match[1], role);
    }
  }

  #recordTasks(step) {
    if (step.type === 'PLANNER_RESPONSE' && Array.isArray(step.tool_calls)) {
      step.tool_calls.forEach((tc, i) => {
        const arg = (name) => String(parseArgString(tc.args?.[name]) || '').trim();
        // Replies can come late, out of order or twice, but each keeps the step index that follows from its call
        this.#tools.set(step.step_index + 1 + i, {
          name: tc.name || '',
          summary: arg('toolSummary'),
          command: arg('CommandLine'),
          prompt: arg('Prompt'),
          cron: arg('CronExpression'),
          durationSeconds: Number(arg('DurationSeconds')),
          timerCondition: arg('TimerCondition'),
          maxIterations: Number(arg('MaxIterations')),
        });
        const killed = tc.name === 'manage_task' && arg('Action') === 'kill' ? this.#tasks.get(arg('TaskId')) : null;
        if (killed?.status === 'running') killed.status = 'stopped';
      });
    } else if (step.type === 'GENERIC' && step.source === 'MODEL') {
      this.#recordStartedTask(step, this.#tools.get(step.step_index));
    } else if (step.type === 'SYSTEM_MESSAGE') {
      const content = String(step.content || '');
      this.#recordTaskEnd(content);
      this.#recordTimerEnd(content);
    }
  }

  #recordStartedTask(step, tool) {
    if (tool && tool.name !== 'run_command' && tool.name !== 'schedule') return;
    const content = String(step.content || '');
    // Only at the start: the output of a command or a file may quote the same words
    const idMatch = content.match(/^(?:Created At:.*\n)?Tool is running as a background task with task id:\s*([0-9a-f-]+\/task-\d+)/i);
    if (!idMatch) return;
    const id = idMatch[1];
    const shortId = id.split('/').pop();
    const description = content.split('\nTask Description: ')[1]?.split('\nTask logs are available at:')[0].trim() || '';
    const [schedule, kind] = description.match(/^(Timer|Cron): .*?, Prompt: /) || [];
    const isSchedule = tool ? tool.name === 'schedule' : Boolean(schedule);
    const command = tool?.command || (isSchedule ? '' : description);
    const subject = isSchedule ? tool?.prompt || description.slice(schedule?.length) : command;
    const task = {
      id,
      shortId,
      title: tool?.summary || subject.split('\n')[0].slice(0, 80) || shortId,
      command: command.slice(0, 4000),
      status: 'running',
      exitCode: null,
      createdAt: step.created_at || '',
      logPath: parseTaskLogPath(content),
    };
    this.#timers.delete(this.#tasks.get(id)); // The same step can be written twice
    this.#tasks.set(id, task);
    if (!isSchedule) return;
    const isRecurring = tool?.cron || kind === 'Cron';
    this.#timers.set(task, isRecurring ? { firesLeft: tool?.maxIterations || Infinity } : {
      firesLeft: 1,
      condition: tool?.timerCondition,
      endsAt: Date.parse(step.created_at) + (tool?.durationSeconds || NaN) * 1000,
    });
  }

  #recordTaskEnd(content) {
    const end = readTaskEnd(content);
    const ended = this.#tasks.get(end?.taskId);
    if (ended) {
      ended.exitCode = end.exitCode;
      ended.status = end.status;
    } else if (content.includes('All your subagents and background tasks have been stopped')) {
      for (const task of this.#tasks.values()) {
        if (task.status === 'running') task.status = 'stopped';
      }
    }
  }

  /** agy never says that a timer ended: it fires as a message of its own, or the message it waited for cancels it. */
  #recordTimerEnd(content) {
    const sender = content.match(/^\[Message\] .*?\bsender=(\S+)/m)?.[1];
    if (!sender) return;
    for (const [task, timer] of this.#timers) {
      if (task.status !== 'running') continue;
      if (task.id === sender) {
        timer.firesLeft--;
        if (timer.firesLeft <= 0) task.status = 'completed';
      } else if (timer.condition === 'any' || timer.condition === sender) {
        task.status = 'stopped';
      }
    }
  }
}

function openTranscriptIndex(conversationId) {
  const index = transcriptIndexes.get(conversationId) || new TranscriptIndex(getTranscriptPath(conversationId));
  transcriptIndexes.set(conversationId, index);
  return index;
}

const getTranscriptIndex = (conversationId) => openTranscriptIndex(conversationId).refresh();

// Long enough for agy to have written the same steps to both files, even on a busy PC
const REWIND_SETTLE_MS = 2000;

/**
 * A rewind shortens agy's database of the conversation at once, but shows in the transcript only with the next message.
 * Looks for that; only to be called while the conversation is idle. The two files are compared once neither has changed
 * for a while: a step that is not in the database yet must not disappear from the phone. `isCertain` skips that for a
 * rewind that Grawd has just made itself. Returns `TranscriptIndex.end`.
 */
export function noticeRewind(conversationId, { isCertain = false } = {}) {
  let index = transcriptIndexes.get(conversationId);
  const { dbPath, db, log } = conversationFiles(conversationId);
  const transcript = fs.statSync(getTranscriptPath(conversationId), { throwIfNoEntry: false });
  const files = [transcript, db, log];
  const isSettled = isCertain || files.every((file) => !file || Date.now() - file.mtimeMs >= REWIND_SETTLE_MS);
  if (!transcript || !db || !isSettled) return index?.end ?? '';
  const signature = files.map((file) => (file ? `${file.ino}:${file.size}:${file.mtimeMs}` : '')).join('|');
  if (index?.comparedWith === signature) return index.end;
  index = getTranscriptIndex(conversationId);
  if (index.position > transcript.size) return index.end; // It is growing right now
  let stepCount = null;
  try {
    stepCount = readStepCount(dbPath, { isInUse: Boolean(log) });
  } catch (err) {
    if (isDatabaseBusy(err)) return index.end; // Asked again soon. An unreadable database only once it has changed
  }
  if (stepCount !== null) index.endAt(stepCount);
  index.comparedWith = signature;
  return index.end;
}

const MAX_SUBAGENT_DEPTH = 6; // Levels below the session; also what ends a circle in a damaged database
const MAX_SUBAGENTS = 60;

// The most important ones first. Subagents of subagents count as well: agy lists all of them under /agents
const SUBAGENTS_SQL = `
  WITH RECURSIVE tree(id, level) AS (
    SELECT conversation_id, 1 FROM conversation_summaries WHERE parent_conversation_id = ?
    UNION
    SELECT conversation_id, level + 1 FROM conversation_summaries JOIN tree ON parent_conversation_id = tree.id
    WHERE level < ${MAX_SUBAGENT_DEPTH}
  )
  SELECT conversation_id, title, preview, step_count, last_modified_time, parent_conversation_id,
         workspace_uris, status, agent_name, not_fully_idle, killed, last_user_input_time
  FROM conversation_summaries
  WHERE conversation_id IN (SELECT id FROM tree)
  ORDER BY killed ASC, (status = 'CASCADE_RUN_STATUS_RUNNING' OR not_fully_idle) DESC, last_modified_time DESC
`;

/** Whether this item of `listSubagents` or `listBackgroundTasks` still works. "active" is a subagent that waits for its own command. */
export const isAtWork = (item) => ['running', 'active', 'waiting_approval'].includes(item?.status) && !item.killed;

const isMarkedAtWork = (row) => row.status === 'CASCADE_RUN_STATUS_RUNNING' || Boolean(row.not_fully_idle);

/** Whether the main agent waits for nothing. It is only marked as idle for good once none of its subagents works any more. */
function isDoneWithSubagents(conversationId, liveMap) {
  if (liveMap?.get(conversationId)?.running) return false;
  const row = conversationDb.all(META_SQL, [conversationId], DB_BUSY_TIMEOUT_MS)?.[0];
  return Boolean(row) && !isMarkedAtWork(row);
}

/**
 * "stopped" for a subagent that was stopped before it was done; "idle" also stands for one that is. `isOwnerDone` is
 * `isDoneWithSubagents` for the session at the top.
 */
function subagentStatus(row, status, { liveMap, isOwnerDone }) {
  const isKilled = Boolean(row.killed);
  const id = row.conversation_id;
  const end = {
    id, parentId: row.parent_conversation_id, transcriptPath: getTranscriptPath(id), isKilled, modifiedAt: Date.parse(row.last_modified_time) || 0,
  };
  // An agy that was killed leaves its subagents marked as waiting, and the next one never corrects that
  const isLeftOver = status === 'active' && !isKilled && isOwnerDone();
  if (status !== 'idle' && !isKilled && !isLeftOver) return status === 'active' && wasStoppedWhileWaiting(end) ? 'stopped' : status;
  if (isMarkedAtWork(row) && !liveMap?.has(id)) return 'stopped';
  return wasStopped(end) ? 'stopped' : 'idle';
}

/** The rows of a session's subagents as far as they fit, never one without those that it belongs to. */
function readSubagentRows(conversationId) {
  const rows = conversationDb.all(SUBAGENTS_SQL, [conversationId], DB_BUSY_TIMEOUT_MS) || [];
  if (rows.length <= MAX_SUBAGENTS) return rows;
  const byId = new Map(rows.map((row) => [row.conversation_id, row]));
  const chosen = new Set();
  for (const row of rows) {
    const branch = [];
    for (let at = row; at && !chosen.has(at) && !branch.includes(at); at = byId.get(at.parent_conversation_id)) branch.push(at);
    if (chosen.size + branch.length <= MAX_SUBAGENTS) branch.forEach((it) => chosen.add(it));
  }
  return rows.filter((row) => chosen.has(row));
}

/**
 * All subagents of a session, also those that its subagents have started: each one is followed by its own, and `depth` is
 * 0 for those of the session itself. Branches in which something works come first.
 */
export function listSubagents(parentConversationId, liveMap = null) {
  let isDone;
  const isOwnerDone = () => (isDone ??= isDoneWithSubagents(ownerOf(parentConversationId), liveMap));
  const rolesOf = new Map(); // conversationId -> the roles that it has given its subagents
  const childrenOf = new Map(); // conversationId -> its subagents
  for (const row of readSubagentRows(parentConversationId)) {
    const { conversation_id: id, parent_conversation_id: parentId } = row;
    if (id === parentConversationId) continue;
    const formatted = formatSessionRow(row, liveMap, null);
    const agentName = row.agent_name || 'subagent';
    if (!rolesOf.has(parentId)) rolesOf.set(parentId, getTranscriptIndex(parentId).subagentRoles);
    const title = rolesOf.get(parentId).get(id)
      || (row.title && row.title.trim())
      || readFirstPromptSnippet(id)
      || agentName;
    const agent = {
      ...formatted,
      status: subagentStatus(row, formatted.status, { liveMap, isOwnerDone }),
      title,
      agentName,
      killed: Boolean(row.killed),
      parentId,
    };
    childrenOf.set(parentId, [...(childrenOf.get(parentId) ?? []), agent]);
  }

  const isBusy = (agent) => isAtWork(agent) || (childrenOf.get(agent.id) ?? []).some(isBusy);
  const branchesOf = (parentId, depth) => (childrenOf.get(parentId) ?? [])
    .sort((a, b) => isBusy(b) - isBusy(a))
    .flatMap((agent) => [{ ...agent, depth }, ...branchesOf(agent.id, depth + 1)]);
  return branchesOf(parentConversationId, 0);
}

const DESCENDANTS_SQL = `
  WITH RECURSIVE descendants(id) AS (
    SELECT conversation_id FROM conversation_summaries WHERE parent_conversation_id = ?
    UNION
    SELECT conversation_id FROM conversation_summaries JOIN descendants ON parent_conversation_id = descendants.id
  )
  SELECT id FROM descendants
`;

/** The ids of all subagents of a conversation, and of theirs. */
export function listDescendants(conversationId) {
  return (conversationDb.all(DESCENDANTS_SQL, [conversationId], DB_BUSY_TIMEOUT_MS) || []).map((row) => row.id);
}

const OWNER_SQL = `
  WITH RECURSIVE line(id, parent, level) AS (
    SELECT conversation_id, parent_conversation_id, 0 FROM conversation_summaries WHERE conversation_id = ?
    UNION
    SELECT conversation_id, parent_conversation_id, level + 1 FROM conversation_summaries JOIN line ON conversation_id = line.parent
    WHERE level < ${2 * MAX_SUBAGENT_DEPTH}
  )
  SELECT id, parent FROM line ORDER BY level DESC LIMIT 1
`;
const CANCELLED_STEP = 6;
const cancelledSteps = new BoundedMap(32); // conversationId -> { signature, steps: Set of step indexes }

/** The step that a task belongs to: agy counts "task-12" by it. */
const stepOf = ({ shortId }) => Number(shortId.replace('task-', ''));

/**
 * Which of these tasks have been stopped according to agy's database. It says so at once, whereas the transcript only
 * tells with the next message of the conversation, and never when agy has ended meanwhile.
 */
function readCancelledSteps(conversationId, tasks) {
  const { dbPath, db, log } = conversationFiles(conversationId);
  if (!db) return new Set();
  const known = cancelledSteps.get(conversationId);
  const indexes = tasks.map(stepOf);
  const signature = [...[db, log].map((file) => (file ? `${file.ino}:${file.size}:${file.mtimeMs}` : '')), indexes].join('|');
  if (known?.signature === signature) return known.steps;
  try {
    const statuses = readStepStatuses(dbPath, indexes, { isInUse: Boolean(log) });
    const steps = new Set(indexes.filter((index) => statuses.get(index) === CANCELLED_STEP));
    cancelledSteps.set(conversationId, { signature, steps });
    return steps;
  } catch (err) {
    if (isDatabaseBusy(err)) return known?.steps ?? new Set(); // Asked again soon
    cancelledSteps.set(conversationId, { signature, steps: new Set() });
    return new Set(); // Older versions of agy may keep something else there
  }
}

/** The session whose agy runs this one: subagents, and those that they have started, live in the process of the one at the top. */
function ownerOf(conversationId) {
  const top = conversationDb.all(OWNER_SQL, [conversationId], DB_BUSY_TIMEOUT_MS)?.[0];
  return top?.parent || top?.id || conversationId;
}

/** Whether nobody runs these tasks any more. */
function isAbandonedWith(tasks, conversationId, liveMap) {
  const files = [getTranscriptPath(conversationId), ...tasks.map((task) => task.logPath).filter(Boolean)];
  const written = Math.max(0, ...files.map((file) => fs.statSync(file, { throwIfNoEntry: false })?.mtimeMs ?? 0));
  const owner = ownerOf(conversationId);
  // An agent that is attached keeps its tasks alive, however long they have been silent
  return !liveMap?.get(owner)?.attached && isAbandoned(owner, Date.now() - written);
}

/** The tasks of `run_command` and `schedule`. They end with their agy, which then has no chance to say so. */
export function listBackgroundTasks(conversationId, liveMap = null) {
  const tasks = getTranscriptIndex(conversationId).listTasks();
  const running = tasks.filter((task) => task.status === 'running');
  if (running.length === 0) return tasks;
  const isGone = isAbandonedWith(running, conversationId, liveMap);
  const cancelled = isGone ? null : readCancelledSteps(conversationId, running);
  const hasStopped = (task) => task.status === 'running' && (isGone || cancelled.has(stepOf(task)));
  return tasks.map((task) => (hasStopped(task) ? { ...task, status: 'stopped' } : task));
}

export function listSessionArtifacts(conversationId) {
  const dir = path.join(AGY_BRAIN_DIR, conversationId);
  if (!fs.existsSync(dir)) return [];
  const out = [];
  try {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (!entry.isFile() || entry.name.startsWith('.')) continue;
      if (entry.name.endsWith('.metadata.json') || entry.name.endsWith('.resolved')) continue;
      const fullPath = path.join(dir, entry.name);
      const stat = fs.statSync(fullPath);
      out.push({
        name: entry.name,
        path: fullPath,
        size: stat.size,
        updatedAt: stat.mtime.toISOString(),
      });
    }
  } catch {
    // Ignore unreadable brain dir
  }
  return out.sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
}

const WORKSPACES_SQL = `
  SELECT workspace_uris, MAX(last_modified_time) AS last_used, COUNT(*) AS conv_count
  FROM conversation_summaries
  WHERE parent_conversation_id = '' AND workspace_uris != '' AND workspace_uris != '[]'
  GROUP BY workspace_uris
  ORDER BY last_used DESC
  LIMIT ?
`;

export function listRecentWorkspaces(limit = 25) {
  const rows = conversationDb.all(WORKSPACES_SQL, [limit * 2], DB_BUSY_TIMEOUT_MS) || [];

  const home = os.homedir();
  const seen = new Set();
  const out = [];
  for (const row of rows) {
    const rawCwd = parseWorkspaceUri(row.workspace_uris);
    if (!rawCwd) continue;
    const cwd = path.resolve(rawCwd);
    if (seen.has(cwd) || !fs.existsSync(cwd)) continue;
    seen.add(cwd);
    out.push({
      path: cwd,
      name: cwd === home ? '~' : path.basename(cwd),
      lastUsed: row.last_used,
      sessionCount: Number(row.conv_count || 0),
    });
    if (out.length >= limit) break;
  }
  // Disambiguate workspaces sharing the same folder name (e.g. Desktop/tunjayoff vs ~)
  const nameCounts = new Map();
  for (const ws of out) nameCounts.set(ws.name, (nameCounts.get(ws.name) || 0) + 1);
  for (const ws of out) {
    if ((nameCounts.get(ws.name) || 0) > 1 && ws.path !== home) {
      const parentName = path.basename(path.dirname(ws.path));
      if (parentName) ws.name = `${parentName}/${ws.name}`;
    }
  }
  return out;
}

/** Background work asks this first: waiting for a locked database would stall everything else in the daemon. */
export function isDatabaseReadable() {
  try {
    conversationDb.all('SELECT 1 FROM conversation_summaries LIMIT 1', [], 20);
    return true;
  } catch (err) {
    if (isDatabaseBusy(err)) return false;
    throw err;
  }
}

/** The working folders of all sessions, subagents included. */
export function listSessionFolders() {
  const sql = "SELECT DISTINCT workspace_uris FROM conversation_summaries WHERE workspace_uris NOT IN ('', '[]')";
  const rows = conversationDb.all(sql, [], DB_BUSY_TIMEOUT_MS) || [];
  return rows.map((row) => parseWorkspaceUri(row.workspace_uris)).filter((folder) => path.isAbsolute(folder));
}

const MOBILE_UPLOAD_PATH_POSIX = /\/[^\s]+\/\.user_uploaded\/mobile_[^\s]+\.(?:png|jpe?g|webp|gif)/gi;
const ATTACHMENT_BULLET_POSIX = /^\s*-\s+(\/[^\s]+\.(?:png|jpe?g|webp|gif|pdf|wav|mp3|mp4|mov|webm|txt|md|json))/gim;
// Windows paths may contain spaces but never ':' after the drive, which bounds the match to one path
const MOBILE_UPLOAD_PATH_WINDOWS = /[a-z]:[\\/][^:\r\n"<>|?*]*?[\\/]\.user_uploaded[\\/]mobile_[^\s]+\.(?:png|jpe?g|webp|gif)/gi;
const ATTACHMENT_BULLET_WINDOWS = /^\s*-\s+([a-z]:[\\/][^:\r\n"<>|?*]+\.(?:png|jpe?g|webp|gif|pdf|wav|mp3|mp4|mov|webm|txt|md|json))/gim;

// Not a link, "@[text](address)", nor something within a word
const MENTION = /(?<![\w@])@\[([^\]\n]+)\](?!\()/g;

/** agy records a file that was typed as "@src/a.txt" as "@[src/a.txt]". */
export const plainMentions = (text) => text.replace(MENTION, '@$1');

const MENTION_LINK = /^@\[(.+)\]$/;

/** Without the links that `mentionBlocks()` in acp-manager.js has added for files which the text itself names. */
function withoutMentionLinks(text) {
  const lines = text.split('\n');
  let end = lines.length;
  while (end > 0 && MENTION_LINK.test(lines[end - 1])) end--;
  if (end === lines.length || end < 2 || lines[end - 1] !== '') return text;
  const typed = lines.slice(0, end - 1).join('\n').replaceAll('\\', '/');
  const isNamed = (line) => {
    const parts = line.match(MENTION_LINK)[1].replaceAll('\\', '/').split('/');
    return parts.some((_, i) => i > 0 && ['@', '@[', '@./', '@[./'].some((start) => typed.includes(start + parts.slice(i).join('/'))));
  };
  return lines.slice(end).every(isNamed) ? lines.slice(0, end - 1).join('\n') : text;
}

/** A message as agy itself shows it. */
const readUserRequest = (content) => (content.match(/<USER_REQUEST>\s*([\s\S]*?)\s*<\/USER_REQUEST>/)?.[1] ?? content).trim();

export function stripUserRequestTags(text, platform = process.platform) {
  if (!text) return '';
  let cleaned = readUserRequest(text);
  // Remove inline mobile bridge upload paths from visible message text (rendered as visual attachments instead)
  const uploadPath = platform === 'win32' ? MOBILE_UPLOAD_PATH_WINDOWS : MOBILE_UPLOAD_PATH_POSIX;
  cleaned = cleaned
    .replace(new RegExp(`${uploadPath.source}\\s*`, 'gi'), '')
    .trim();
  return plainMentions(withoutMentionLinks(cleaned));
}

export function findAttachmentPaths(text, platform = process.platform) {
  const patterns = platform === 'win32'
    ? [ATTACHMENT_BULLET_WINDOWS, MOBILE_UPLOAD_PATH_WINDOWS]
    : [ATTACHMENT_BULLET_POSIX, MOBILE_UPLOAD_PATH_POSIX];
  const found = patterns.flatMap((re) => [...text.matchAll(re)].map((m) => m[1] ?? m[0]));
  return [...new Set(found)];
}

function parseArgString(val) {
  if (typeof val !== 'string') return val;
  try {
    return JSON.parse(val);
  } catch {
    return val;
  }
}

function parseAskQuestionList(raw) {
  let list = raw;
  if (typeof list === 'string') {
    try {
      list = JSON.parse(list);
    } catch {
      return [];
    }
  }
  if (!Array.isArray(list)) return [];
  return list
    .filter((q) => q && typeof q.question === 'string' && q.question.trim())
    .map((q, idx) => ({
      key: `q${idx}`,
      question: String(q.question).trim(),
      options: Array.isArray(q.options) ? q.options.map((o) => String(o || '').trim()).filter(Boolean) : [],
      isMultiSelect: Boolean(q.is_multi_select ?? q.isMultiSelect),
      allowOther: true,
    }));
}

function parseAskQuestionAnswers(output = '') {
  const answers = new Map();
  if (!output) return answers;
  const lines = String(output).split('\n');
  let currentIdx = null;
  let buf = [];
  const flush = () => {
    if (currentIdx !== null) {
      const clean = buf.join('\n')
        .split(/,\s*/)
        .map((part) => part.replace(/^\(Recommended\)\s*/i, '').trim())
        .filter(Boolean)
        .join(', ');
      answers.set(currentIdx, clean);
    }
    currentIdx = null;
    buf = [];
  };
  for (const line of lines) {
    const m = line.match(/^A(\d+):\s*(.*)$/);
    if (m) {
      flush();
      currentIdx = Number(m[1]);
      buf.push(m[2] || '');
    } else if (currentIdx !== null) {
      buf.push(line);
    }
  }
  flush();
  return answers;
}

function summarizeToolCall(name, rawArgs) {
  const args = {};
  if (rawArgs && typeof rawArgs === 'object') {
    for (const [k, v] of Object.entries(rawArgs)) {
      args[k] = parseArgString(v);
    }
  }
  let title = name;
  let kind = 'tool';
  if (name === 'run_command') {
    kind = 'execute';
    title = args.toolSummary || args.CommandLine || 'Run command';
  } else if (name === 'read_file') {
    kind = 'read';
    title = args.Path ? `Read ${path.basename(String(args.Path))}` : 'Read file';
  } else if (name === 'edit_file' || name === 'write_file') {
    kind = 'edit';
    const verb = name === 'write_file' ? 'Write' : 'Edit';
    title = args.Path ? `${verb} ${path.basename(String(args.Path))}` : verb;
  } else if (name === 'search_web') {
    kind = 'search';
    title = args.query ? `Search: ${args.query}` : 'Web search';
  } else if (name === 'invoke_subagent') {
    kind = 'agent';
    title = args.Role || args.TypeName || 'Subagent';
  } else if (name === 'ask_question') {
    kind = 'question';
    const qs = parseAskQuestionList(args.questions);
    if (qs.length === 1) {
      const qText = qs[0].question;
      title = qText.length > 68 ? `Asked: ${qText.slice(0, 68)}…` : `Asked: ${qText}`;
    } else if (qs.length > 1) {
      title = `Asked ${qs.length} questions`;
    } else {
      title = 'Asked a question';
    }
  }
  return { name, kind, title, args };
}

export function getTranscriptPath(conversationId) {
  return path.join(AGY_BRAIN_DIR, conversationId, '.system_generated', 'logs', 'transcript.jsonl');
}

function getFullTranscriptPath(conversationId) {
  return path.join(AGY_BRAIN_DIR, conversationId, '.system_generated', 'logs', 'transcript_full.jsonl');
}

const FULL_TRANSCRIPT_TAIL_BYTES = 6 * 1024 * 1024;
const FULL_CALLS_FIRST_CHUNK_BYTES = 256 * 1024;
const TRANSCRIPT_TAIL_BYTES = 900_000;
const TRANSCRIPT_TAIL_STEPS = 250;

// Each entry holds up to TRANSCRIPT_TAIL_BYTES of text, so only the conversations being looked at are kept
const transcriptTails = new BoundedMap(12); // conversationId -> JsonlTail of entries, see parseTranscriptLine

function isTextTruncated(step) {
  if (step.type !== 'PLANNER_RESPONSE' && step.type !== 'USER_INPUT') return false;
  if (typeof step.step_index !== 'number') return false;
  if (Array.isArray(step.truncated_fields) && step.truncated_fields.some((f) => f !== 'tool_calls')) return true;
  return [step.content, step.thinking].some((v) => typeof v === 'string' && v.includes('<truncated '));
}

function hasTruncatedToolCalls(step) {
  if (step.type !== 'PLANNER_RESPONSE' || !Number.isInteger(step.step_index) || step.step_index < 0) return false;
  if (!Array.isArray(step.tool_calls) || step.tool_calls.length === 0) return false;
  return Array.isArray(step.truncated_fields) && step.truncated_fields.includes('tool_calls');
}

/**
 * An entry keeps its raw step only while the untruncated text is still to be found. `offset` is its place in the file.
 * `tag` tells the steps of another conversation from those of the fork that has inherited them.
 */
function parseTranscriptLine(text, offset, tag = '') {
  const step = parseStep(text);
  if (!step) return null;
  // step_index repeats after a rewind; the position in the append-only file never changes or repeats
  const uid = `step-${step.step_index}${tag}-${offset.toString(36)}`;
  const truncatedText = isTextTruncated(step);
  const fullCallsKey = hasTruncatedToolCalls(step) ? stepKey(step.step_index, step.created_at) : null;
  return {
    uid,
    offset,
    stepIndex: step.step_index,
    at: Date.parse(step.created_at),
    truncatedStep: truncatedText ? step : null,
    part: truncatedText ? null : digestStep(step, uid),
    fullCallsKey,
    fullCallsIndex: fullCallsKey ? step.step_index : null,
    fullCalls: null,
    fullCallsTriedSig: '',
  };
}

/** Names a step in both transcript files. After a rewind its index is used again, but at another time. */
const stepKey = (index, createdAt) => `${index}@${createdAt || ''}`;

/** Replaces truncated text with the original from transcript_full.jsonl, reading that file only for new steps. */
function hydrateTruncatedSteps(conversationId, entries, { wholeFile = false } = {}) {
  const truncated = entries.filter((entry) => entry.truncatedStep);
  if (truncated.length === 0) return;
  const wanted = new Map(truncated.map(({ truncatedStep: step }) => [stepKey(step.step_index, step.created_at), step.step_index]));
  const found = loadFullSteps(conversationId, wanted, wholeFile);
  for (const entry of truncated) {
    const step = entry.truncatedStep;
    const full = found.get(stepKey(step.step_index, step.created_at));
    entry.part = digestStep({ ...step, ...full }, entry.uid);
    // Without an answer yet the next refresh tries again
    if (full !== undefined) entry.truncatedStep = null;
  }
}

/**
 * Maps the keys of `wanted` (step key -> step index) to their full text fields, or to null when they are out of
 * reach for good. Only the end of the file is searched unless `wholeFile` is set.
 */
function loadFullSteps(conversationId, wanted, wholeFile) {
  const found = new Map();
  const filePath = getFullTranscriptPath(conversationId);
  let oldestSeen = Infinity;
  try {
    let end = fs.statSync(filePath).size;
    do {
      const lines = readLinesBefore(filePath, end, { maxBytes: FULL_TRANSCRIPT_TAIL_BYTES });
      for (const { text } of lines.reverse()) {
        const index = text.match(/"step_index"\s*:\s*(\d+)/)?.[1];
        if (index === undefined) continue;
        oldestSeen = Math.min(oldestSeen, Number(index));
        const key = stepKey(index, text.match(/"created_at"\s*:\s*"([^"]*)"/)?.[1]);
        if (!wanted.has(key) || found.has(key)) continue;
        try {
          const { content, thinking } = JSON.parse(text);
          found.set(key, {
            ...(typeof content === 'string' && { content }),
            ...(typeof thinking === 'string' && { thinking }),
          });
        } catch {
          // Still being written; the next refresh retries it
        }
      }
      end = lines.at(-1)?.offset ?? 0; // The oldest one, they are reversed
    } while (wholeFile && end > 0 && found.size < wanted.size);
  } catch {
    return found; // The full transcript is optional; the truncated text stays visible
  }
  // Steps older than the tail will never be found, so do not reread megabytes for them on every update
  for (const [key, index] of wanted) {
    if (!found.has(key) && index < oldestSeen) found.set(key, null);
  }
  return found;
}

/** Everything about a step that does not depend on its neighbours, or null when it shows nothing. */
function digestStep(step, uid) {
  const createdAt = step.created_at || '';
  const content = typeof step.content === 'string' ? step.content : '';
  if (step.type === 'USER_INPUT' && step.source === 'USER_EXPLICIT') {
    return { kind: 'user', createdAt, text: stripUserRequestTags(content), typed: readUserRequest(content), attachmentPaths: findAttachmentPaths(content) };
  }
  if (step.type === 'PLANNER_RESPONSE') {
    const toolCalls = Array.isArray(step.tool_calls) ? step.tool_calls : [];
    return {
      kind: 'assistant',
      createdAt,
      text: content.trim(),
      thinking: (step.thinking || '').trim(),
      model: step.model || '',
      toolCalls: toolCalls.map((tc, idx) => ({
        id: `${uid}-tc-${idx}`,
        ...summarizeToolCall(tc.name || 'tool', tc.args),
      })),
      usage: step.input_tokens || step.output_tokens ? {
        inputTokens: Number(step.input_tokens || 0),
        cacheReadTokens: Number(step.cache_read_tokens || 0),
        outputTokens: Number(step.output_tokens || 0),
      } : null,
    };
  }
  if (step.type === 'GENERIC' && step.source === 'MODEL') return { kind: 'toolResult', ...digestToolResult(step, content) };
  if (step.type === 'SYSTEM_MESSAGE') {
    const end = readTaskEnd(content);
    return end && { kind: 'taskEnd', ...end };
  }
  if (step.type === 'CHECKPOINT') return { kind: 'checkpoint', createdAt };
  return null;
}

function digestToolResult(step, content) {
  const output = content.slice(0, 6000);
  const exitCode = typeof step.exit_code === 'number' ? step.exit_code : null;
  if (step.status === 'ERROR' || (exitCode !== null && exitCode !== 0)) return { output, exitCode, status: 'failed', taskId: '' };
  if (step.status !== 'RUNNING') return { output, exitCode, status: 'completed', taskId: '' };
  const task = output.match(/Tool is running as a background task with task id:\s*([0-9a-f-]+\/task-\d+)/i);
  return { output, exitCode, status: 'in_progress', taskId: task?.[1] || '' };
}

function getTranscriptEntries(conversationId) {
  let tail = transcriptTails.get(conversationId);
  if (!tail) {
    tail = new JsonlTail(getTranscriptPath(conversationId), {
      parse: parseTranscriptLine, maxBytes: TRANSCRIPT_TAIL_BYTES, maxLines: TRANSCRIPT_TAIL_STEPS,
    });
    transcriptTails.set(conversationId, tail);
  }
  const entries = tail.refresh();
  hydrateTruncatedSteps(conversationId, entries);
  return entries;
}

/** Whether a step belongs to the conversation that `segment`, one of its `readLineage`, is a part of. */
function belongsTo({ isInherited, lastStep, asOf }, index, entry) {
  if (isInherited && (!(entry.stepIndex <= lastStep) || entry.at > asOf)) return false;
  return !index.isRewound(entry, asOf);
}

/** The steps of `segment` right before the position `end`, and where the part of the file with them starts. */
function readEntriesBefore(segment, end) {
  const { conversationId, tag } = segment;
  const index = getTranscriptIndex(conversationId);
  const lines = readLinesBefore(getTranscriptPath(conversationId), end, { maxBytes: TRANSCRIPT_TAIL_BYTES, maxLines: TRANSCRIPT_TAIL_STEPS });
  const entries = lines.map(({ text, offset }) => parseTranscriptLine(text, offset, tag))
    .filter((entry) => entry && belongsTo(segment, index, entry));
  hydrateTruncatedSteps(conversationId, entries, { wholeFile: true });
  return { entries, start: lines[0]?.offset ?? 0 };
}

/** The end of the first transcript from `number` on that still exists, as a place to read backwards from; or null. */
function endOfSegment(lineage, number) {
  for (let i = number; i < lineage.length; i++) {
    const { conversationId, asOf } = lineage[i];
    const size = conversationId && fs.statSync(getTranscriptPath(conversationId), { throwIfNoEntry: false })?.size;
    if (size) return { number: i, end: Math.min(size, getTranscriptIndex(conversationId).endAsOf(asOf)) };
  }
  return null;
}

/** Up to one page of steps before `place`, and the place to go on from, or null at the beginning of the conversation. */
function readPageBefore(lineage, { number, end }) {
  const { entries, start } = readEntriesBefore(lineage[number], end);
  return { entries, bytes: end - start, next: start > 0 ? { number, end: start } : endOfSegment(lineage, number + 1) };
}

const inheritedTails = new BoundedMap(12); // conversationId of a fork -> { key, entries, next }

/** The last steps that a fork has inherited. They do not change any more, unless it is rewound or loses its parent. */
function readInheritedTail(lineage) {
  const [{ conversationId }, ...ancestors] = lineage;
  const inodes = ancestors.map((segment) => fs.statSync(getTranscriptPath(segment.conversationId), { throwIfNoEntry: false })?.ino);
  const key = JSON.stringify([ancestors, inodes]);
  const known = inheritedTails.get(conversationId);
  if (known?.key === key) return known;
  const tail = { key, entries: [], next: endOfSegment(lineage, 1) };
  // Each of several forks in a row may have added only a few steps
  for (let bytes = 0; tail.next && tail.entries.length < TRANSCRIPT_TAIL_STEPS && bytes < TRANSCRIPT_TAIL_BYTES;) {
    const page = readPageBefore(lineage, tail.next);
    if (page.entries.length > 0) bytes += page.bytes;
    tail.entries.unshift(...page.entries);
    tail.next = page.next;
  }
  inheritedTails.set(conversationId, tail);
  return tail;
}

/** The last steps of the conversation as it is now, and whether there are more before them. */
function getCurrentEntries(conversationId) {
  const all = getTranscriptEntries(conversationId);
  const index = getTranscriptIndex(conversationId);
  const lineage = readLineage(conversationId);
  let page = { entries: all.filter((entry) => !index.isRewound(entry)), start: all[0]?.offset ?? 0 };
  // A rewind can take back more than the part of the file that is usually looked at
  while (page.entries.length === 0 && page.start > 0) page = readEntriesBefore(lineage[0], page.start);
  if (page.start > 0) return { entries: page.entries, hasMore: true };
  if (lineage.length === 1) return { entries: page.entries, hasMore: false };
  const inherited = readInheritedTail(lineage);
  const room = Math.max(0, TRANSCRIPT_TAIL_STEPS - page.entries.length);
  const shown = inherited.entries.slice(Math.max(0, inherited.entries.length - room));
  return { entries: [...shown, ...page.entries], hasMore: shown.length < inherited.entries.length || inherited.next !== null };
}

/** The id of the conversation that this one was forked from, '' when agy names it in an unknown way, or null for no fork. */
export function getForkParent(conversationId) {
  return readLineage(conversationId)[1]?.conversationId ?? null;
}

function finishToolCalls(toolCalls) {
  for (const tc of toolCalls) {
    if (tc.status === 'in_progress') tc.status = 'completed';
  }
}

function applyToolResult(target, { output, exitCode, status }) {
  Object.assign(target, { output, exitCode, status });
  if (target.name !== 'ask_question') return;
  const answers = parseAskQuestionAnswers(output);
  const questions = parseAskQuestionList(target.args?.questions);
  if (questions.length > 0) {
    target.qaPairs = questions.map((q, idx) => ({ question: q.question, answer: answers.get(idx + 1) || '' }));
  }
}

/** Whether the conversation began before the part of it that `readTranscriptMessages` returns. */
export function hasEarlierMessages(conversationId) {
  return getCurrentEntries(conversationId).hasMore;
}

function loadFullToolCalls(filePath, wantedKey, wantedIndex) {
  const indexRe = new RegExp(`"step_index"\\s*:\\s*${wantedIndex}(?!\\d)`);
  try {
    const size = fs.statSync(filePath).size;
    let end = size;
    let chunk = FULL_CALLS_FIRST_CHUNK_BYTES;
    while (end > 0 && size - end < FULL_TRANSCRIPT_TAIL_BYTES) {
      const lines = readLinesBefore(filePath, end, { maxBytes: chunk });
      for (let i = lines.length - 1; i >= 0; i--) {
        const { text } = lines[i];
        if (!indexRe.test(text)) continue;
        try {
          const step = JSON.parse(text);
          if (stepKey(step.step_index, step.created_at) !== wantedKey) continue;
          return Array.isArray(step.tool_calls) ? step.tool_calls : null;
        } catch {
          // Still being written; the next call retries once the file grows
        }
      }
      const nextEnd = lines[0]?.offset ?? 0;
      if (nextEnd >= end) break;
      end = nextEnd;
      chunk = FULL_TRANSCRIPT_TAIL_BYTES;
    }
  } catch {
    return null;
  }
  return null;
}

function loadEntryFullCalls(conversationId, entry) {
  if (entry.fullCalls) return entry.fullCalls;
  const filePath = getFullTranscriptPath(conversationId);
  const sig = fileSignature(filePath);
  if (!sig || sig === entry.fullCallsTriedSig) return null;
  const rawCalls = loadFullToolCalls(filePath, entry.fullCallsKey, entry.fullCallsIndex);
  if (!rawCalls) {
    entry.fullCallsTriedSig = sig;
    return null;
  }
  // transcript_full.jsonl already stores native argument types; JSON-parsing them would turn JSON file content into objects
  entry.fullCalls = rawCalls.map((tc, idx) => ({
    id: `${entry.uid}-tc-${idx}`,
    name: tc.name || 'tool',
    args: tc.args && typeof tc.args === 'object' && !Array.isArray(tc.args) ? { ...tc.args } : {},
  }));
  entry.fullCallsTriedSig = '';
  return entry.fullCalls;
}

/**
 * Tool calls from the latest calling step that do not have a recorded result yet, with untruncated arguments.
 * Results are appended in call order without ids, so every result after the step consumes its leading call.
 */
export function readWaitingCalls(conversationId) {
  const entries = getTranscriptEntries(conversationId);
  let results = 0;
  for (let i = entries.length - 1; i >= 0; i--) {
    const entry = entries[i];
    const { part } = entry;
    if (!part) continue;
    if (part.kind === 'toolResult') {
      results++;
      continue;
    }
    if (part.kind === 'user') return [];
    if (part.kind !== 'assistant' || part.toolCalls.length === 0) continue;
    if (results >= part.toolCalls.length) return [];
    if (!entry.fullCallsKey) {
      return part.toolCalls.slice(results).map(({ id, name, args }) => ({ id, name, args }));
    }
    const calls = loadEntryFullCalls(conversationId, entry);
    return calls ? calls.slice(results).map(({ id, name, args }) => ({ id, name, args })) : [];
  }
  return [];
}

/** The last messages of the conversation, without those that a rewind has taken back. */
export function readTranscriptMessages(conversationId, { isRunning = null } = {}) {
  if (isRunning === false) noticeRewind(conversationId);
  return joinEntries(getCurrentEntries(conversationId).entries, isRunning);
}

/** Where the message with this id is, or null when the conversation does not contain it (any more). See parseTranscriptLine. */
function placeOf(lineage, messageId) {
  const [, tag = '', offset] = String(messageId).match(/^step-[^.]*(\.[0-9a-f]{8})?-([0-9a-z]+)$/) ?? [];
  const number = lineage.findIndex((segment) => segment.tag === tag);
  const end = parseInt(offset, 36);
  if (number < 0 || !Number.isSafeInteger(end)) return null;
  const filePath = getTranscriptPath(lineage[number].conversationId);
  return fs.existsSync(filePath) && isLineStart(filePath, end) ? { number, end } : null;
}

/**
 * The messages right before the one with the id `messageId`, about as many as `readTranscriptMessages` returns.
 * Returns null when the transcript does not contain that message (any more).
 */
export function readEarlierMessages(conversationId, messageId) {
  const lineage = readLineage(conversationId);
  let place = placeOf(lineage, messageId);
  if (!place) return null;
  for (;;) {
    const { entries, next } = readPageBefore(lineage, place);
    const messages = joinEntries(entries, false);
    // Steps that show nothing must not look like the beginning of the conversation
    if (messages.length > 0 || !next) return { messages, hasEarlierMessages: next !== null };
    place = next;
  }
}

// What one jump to an older message may cost in memory and on the way to the phone
const MAX_JUMP_BYTES = 6 * 1024 * 1024;

/**
 * All messages from the one with the id `untilId` up to the one before `messageId`. When that is too much for one
 * answer, `truncated` is set, and the next one can go on from there.
 */
export async function readMessagesUntil(conversationId, messageId, untilId) {
  const lineage = readLineage(conversationId);
  const [from, until] = [placeOf(lineage, messageId), placeOf(lineage, untilId)];
  if (!from || !until) return null;
  const isReached = (place) => !place || place.number > until.number || (place.number === until.number && place.end <= until.end);
  if (isReached(from)) return { ...readEarlierMessages(conversationId, messageId), truncated: false };
  const pages = [];
  let bytes = 0;
  let next = from;
  while (!isReached(next) && (bytes < MAX_JUMP_BYTES || pages.every((page) => page.length === 0))) {
    if (pages.length > 0) await nextTurn();
    const page = readPageBefore(lineage, next);
    pages.unshift(page.entries);
    if (page.entries.length > 0) bytes += page.bytes;
    next = page.next;
  }
  return { messages: joinEntries(pages.flat(), false), hasEarlierMessages: next !== null, truncated: !isReached(next) };
}

/** The step with this id, and where it is; null when a rewind has taken it back or the conversation does not have it. */
function findStep(conversationId, messageId) {
  const lineage = readLineage(conversationId);
  const place = placeOf(lineage, messageId);
  if (!place) return null;
  const segment = lineage[place.number];
  const entry = parseTranscriptLine(readLineAt(getTranscriptPath(segment.conversationId), place.end), place.end, segment.tag);
  if (entry?.uid !== messageId || !belongsTo(segment, getTranscriptIndex(segment.conversationId), entry)) return null;
  hydrateTruncatedSteps(segment.conversationId, [entry], { wholeFile: true });
  return { lineage, place, entry };
}

/** Whether `end` is behind `place` in the conversation, whose newest part has the number 0. */
const isBehind = (place, { number, end }) => number < place.number || (number === place.number && end > place.end);

/** The steps of the conversation that are behind `place`, page by page and the newest first. */
async function* readPagesBehind(lineage, place) {
  for (let next = endOfSegment(lineage, 0); next && isBehind(place, next);) {
    const { number } = next;
    const page = readPageBefore(lineage, next);
    yield { segment: lineage[number], entries: page.entries.filter(({ offset }) => isBehind(place, { number, end: offset })) };
    next = page.next;
    await nextTurn();
  }
}

/**
 * The message with this id as a point to fork from: `role`, `text`, `stepIndex` and, with `withTurnEnd`, the number of
 * steps up to the end of its turn. Null when a rewind has taken it back or the conversation does not have it.
 */
export async function findForkPoint(conversationId, messageId, { withTurnEnd = false } = {}) {
  const found = findStep(conversationId, messageId);
  if (!found) return null;
  const { stepIndex, part } = found.entry;
  if (part?.kind !== 'user' && part?.kind !== 'assistant') return null;
  let turnEnd = null;
  if (withTurnEnd) {
    turnEnd = countSteps(conversationId);
    for await (const { entries } of readPagesBehind(found.lineage, found.place)) {
      const prompts = entries.filter((step) => step.part?.kind === 'user' && step.stepIndex > stepIndex);
      if (prompts.length > 0) turnEnd = prompts[0].stepIndex;
    }
  }
  return { role: part.kind, text: part.text, stepIndex, turnEnd };
}

/**
 * The message of the user with this id as one to rewind to, or null when it is not, or no longer, part of both the
 * transcript and agy's own database. `typed` is the text as agy has it, `text` as the phone shows it. `userSteps` are the
 * indexes of all messages of the user. agy cannot restore files from before a fork, so `canRestoreFiles` is false for what
 * a fork has inherited.
 */
export function findRewindTarget(conversationId, messageId) {
  const found = findStep(conversationId, messageId);
  if (found?.entry.part?.kind !== 'user') return null;
  const userSteps = listUserSteps(conversationId);
  const { stepIndex, part } = found.entry;
  if (!userSteps?.includes(stepIndex)) return null;
  const { isInherited } = found.lineage[found.place.number];
  return { stepIndex, text: part.text, typed: part.typed, userSteps, canRestoreFiles: !isInherited, startsNewSession: userSteps[0] === stepIndex };
}

const FILE_TOOLS = new Set(['write_file', 'edit_file']);

/** The files that the agent itself has written since one of its steps, as far as the calls name them. */
function listWrittenFiles(messages, entries, conversationId) {
  const paths = messages.flatMap(({ toolCalls = [] }) => toolCalls)
    .filter(({ name, status }) => FILE_TOOLS.has(name) && status !== 'failed')
    .map(({ id, args }) => {
      const entry = entries.find(({ uid, fullCallsKey }) => fullCallsKey && id.startsWith(`${uid}-tc-`));
      const full = entry && loadEntryFullCalls(conversationId, entry)?.find((call) => call.id === id);
      return full?.args.Path ?? args.Path;
    });
  return paths.filter((filePath) => typeof filePath === 'string' && filePath);
}

/**
 * What a rewind to the message with this id takes back: how many messages after it, and which `files` the agent has written
 * since, the latest first. What commands and subagents have changed is not among them, and agy does not restore it either.
 */
export async function previewRewind(conversationId, messageId) {
  const target = findRewindTarget(conversationId, messageId);
  if (!target) return null;
  const { lineage, place } = findStep(conversationId, messageId);
  let removedMessages = 0;
  const files = new Set();
  for await (const { segment, entries } of readPagesBehind(lineage, place)) {
    const messages = joinEntries(entries, false);
    removedMessages += messages.filter(({ role, text }) => role === 'user' || text).length;
    for (const file of listWrittenFiles(messages, entries, segment.conversationId).reverse()) files.add(file);
  }
  const { startsNewSession, canRestoreFiles } = target;
  return { removedMessages, files: [...files], startsNewSession, canRestoreFiles };
}

/**
 * The transcripts of a conversation for `searchTranscript`, the newest first. `read(line, offset)` returns what a line
 * says as `{ id, role, text, createdAt, key }`, or null if it is not part of the conversation as it is now or shows no
 * text. `key` is only set when agy has cut the text off: then `readFull(line)` finds the rest in the file `fullPath`.
 */
export async function openTranscriptsForSearch(conversationId, { isRunning = null } = {}) {
  if (isRunning === false) noticeRewind(conversationId);
  const parts = [];
  for (const segment of readLineage(conversationId)) {
    const filePath = getTranscriptPath(segment.conversationId);
    if (!segment.conversationId || !fs.existsSync(filePath)) continue;
    const index = await openTranscriptIndex(segment.conversationId).refreshInSteps();
    parts.push({
      filePath,
      fullPath: getFullTranscriptPath(segment.conversationId),
      end: index.endAsOf(segment.asOf),
      read(line, offset) {
        const step = parseStep(line);
        const message = step && textOf(step);
        if (!message || !belongsTo(segment, index, { offset, stepIndex: step.step_index, at: Date.parse(step.created_at) })) return null;
        return { id: `step-${step.step_index}${segment.tag}-${offset.toString(36)}`, ...message };
      },
      readFull(line) {
        const step = parseStep(line);
        return step && { key: stepKey(step.step_index, step.created_at), text: textOf(step)?.text ?? '' };
      },
    });
  }
  return parts;
}

function parseStep(line) {
  try {
    const step = JSON.parse(line);
    return step && typeof step === 'object' ? step : null;
  } catch {
    return null; // Being written
  }
}

/** What the phone shows of a step as text, apart from thoughts and tools. */
function textOf(step) {
  const content = typeof step.content === 'string' ? step.content : '';
  const isUser = step.type === 'USER_INPUT' && step.source === 'USER_EXPLICIT';
  if (!isUser && step.type !== 'PLANNER_RESPONSE') return null;
  const text = isUser ? stripUserRequestTags(content) : content.trim();
  const key = isTextTruncated(step) ? stepKey(step.step_index, step.created_at) : '';
  return text ? { role: isUser ? 'user' : 'assistant', text, createdAt: step.created_at || '', key } : null;
}

/** Joins the already parsed steps into fresh message objects; only this cheap part runs on every update. */
function joinEntries(entries, isRunning) {
  const messages = [];
  const allToolCalls = [];
  let pendingToolCards = [];
  const runningTaskCards = new Map(); // taskId -> toolCall ref

  for (const { uid, part } of entries) {
    if (part?.kind === 'user') {
      // Any earlier in-progress tool without a live task finishes when a new user turn starts
      finishToolCalls(allToolCalls);
      pendingToolCards = [];
      const attachments = part.attachmentPaths.filter((filePath) => fs.existsSync(filePath));
      if (part.text || attachments.length > 0) {
        messages.push({
          id: uid,
          role: 'user',
          text: part.text,
          createdAt: part.createdAt,
          attachments,
          imageCount: attachments.length,
        });
      }
    } else if (part?.kind === 'assistant') {
      // Any earlier unmatched tool calls from a previous planner step are already done once the model moved on
      finishToolCalls(pendingToolCards);
      const { text, thinking, model, createdAt, usage } = part;
      const toolCalls = part.toolCalls.map((tc) => ({ ...tc, status: 'in_progress', output: '', exitCode: null }));
      messages.push({ id: uid, role: 'assistant', text, thinking, model, createdAt, toolCalls, usage });
      pendingToolCards = [...toolCalls];
      allToolCalls.push(...toolCalls);
    } else if (part?.kind === 'toolResult') {
      const target = pendingToolCards.shift();
      if (!target) continue;
      applyToolResult(target, part);
      if (part.taskId) runningTaskCards.set(part.taskId, target);
    } else if (part?.kind === 'taskEnd') {
      const target = runningTaskCards.get(part.taskId);
      if (!target) continue;
      target.status = part.status;
      target.exitCode = part.exitCode;
      runningTaskCards.delete(part.taskId);
    } else if (part?.kind === 'checkpoint') {
      messages.push({ id: uid, role: 'system', text: 'Conversation compacted', createdAt: part.createdAt });
    }
  }

  // If the conversation itself is idle, no historical tool call can still be running
  if (isRunning === false) finishToolCalls(allToolCalls);
  return messages;
}

export function extractLastContextUsage(messages) {
  for (let i = messages.length - 1; i >= 0; i--) {
    const u = messages[i]?.usage;
    if (u && (u.inputTokens > 0 || u.cacheReadTokens > 0)) {
      return {
        used: Number(u.inputTokens || 0) + Number(u.cacheReadTokens || 0),
        size: 1_048_576,
      };
    }
  }
  return null;
}

export function extractLastModel(messages) {
  for (let i = messages.length - 1; i >= 0; i--) {
    const m = messages[i]?.model;
    if (m && typeof m === 'string') return m;
  }
  return '';
}

export function extractLatestPlan(messages) {
  for (let i = messages.length - 1; i >= 0; i--) {
    const msg = messages[i];
    if (!Array.isArray(msg?.toolCalls)) continue;
    for (let j = msg.toolCalls.length - 1; j >= 0; j--) {
      const plan = planFromToolCall(msg.toolCalls[j]);
      if (plan) return plan;
    }
  }
  return [];
}

function formatRunningToolLabel(tc) {
  if (!tc) return 'Working...';
  const name = tc.name || '';
  const title = tc.title || name;
  if (name === 'run_command') {
    const summary = tc.args?.toolSummary ? String(tc.args.toolSummary).trim() : '';
    return summary ? `Running command · ${summary}` : 'Running command...';
  }
  if (name === 'read_file') {
    const base = tc.args?.Path ? path.basename(String(tc.args.Path)) : '';
    return base ? `Reading ${base}...` : 'Reading file...';
  }
  if (name === 'edit_file' || name === 'write_file') {
    const base = tc.args?.Path ? path.basename(String(tc.args.Path)) : '';
    return base ? `Editing ${base}...` : 'Editing file...';
  }
  if (name === 'search_web') {
    return tc.args?.query ? `Searching · ${tc.args.query}` : 'Searching web...';
  }
  if (name === 'invoke_subagent') {
    const role = tc.args?.Role || tc.args?.TypeName || '';
    return role ? `Running subagent · ${role}` : 'Running subagent...';
  }
  if (name === 'update_steps') {
    return 'Updating plan...';
  }
  if (name === 'ask_question') {
    return 'Waiting for your answer...';
  }
  return title ? `${title}...` : 'Working...';
}

export function extractPendingQuestion(messages, isRunning, sessionId = '') {
  if (!isRunning || !Array.isArray(messages) || messages.length === 0) return null;
  for (let i = messages.length - 1; i >= 0; i--) {
    const msg = messages[i];
    if (msg.role === 'user') return null;
    if (msg.role === 'assistant' && Array.isArray(msg.toolCalls) && msg.toolCalls.length > 0) {
      for (let j = msg.toolCalls.length - 1; j >= 0; j--) {
        const tc = msg.toolCalls[j];
        if (tc.name === 'ask_question' && (tc.status === 'in_progress' || tc.status === 'pending') && !tc.output) {
          const questions = parseAskQuestionList(tc.args?.questions);
          if (questions.length > 0) {
            return {
              requestId: `term-q-${tc.id}`,
              sessionId,
              source: 'terminal',
              questions,
              createdAt: msg.createdAt || new Date().toISOString(),
            };
          }
        }
      }
      return null;
    }
  }
  return null;
}

export function extractLiveActivity(messages, isRunning) {
  if (!isRunning) return '';
  for (let i = messages.length - 1; i >= 0; i--) {
    const msg = messages[i];
    if (msg.role === 'user') return 'Thinking...';
    if (msg.role === 'assistant') {
      if (Array.isArray(msg.toolCalls) && msg.toolCalls.length > 0) {
        const running = msg.toolCalls.find((tc) => tc.status === 'in_progress' || tc.status === 'pending');
        if (running) return formatRunningToolLabel(running);
        // All tool calls in the latest planner step already finished -> model is thinking about the next step
        return 'Thinking...';
      }
      return 'Thinking...';
    }
  }
  return 'Thinking...';
}

/** `alwaysProceed`: agy asks for no approval at all, whatever the mode of a session is. */
export function readAgyDefaultSettings() {
  const settingsPath = path.join(path.dirname(AGY_DB_PATH), 'settings.json');
  const unknown = { defaultMode: 'default', defaultModel: '', alwaysProceed: false };
  try {
    if (!fs.existsSync(settingsPath)) return unknown;
    const data = JSON.parse(fs.readFileSync(settingsPath, 'utf8'));
    const perm = data.toolPermission || '';
    const defaultMode = perm === 'always-proceed'
      ? 'auto'
      : perm === 'proceed-in-sandbox'
        ? 'accept-edits'
        : 'default';
    return {
      defaultMode,
      defaultModel: typeof data.model === 'string' ? data.model : '',
      alwaysProceed: perm === 'always-proceed',
    };
  } catch {
    return unknown;
  }
}

const WATCH_INTERVAL_MS = 550;
const UNUSED_WATCH_GRACE_MS = 60_000;

export class TranscriptWatcher {
  #watches = new Map(); // conversationId -> watch state

  constructor({ onUpdate, onTurnEnd, onRunningTick, intervalMs = WATCH_INTERVAL_MS }) {
    this.handlers = { onUpdate, onTurnEnd, onRunningTick };
    this.intervalMs = intervalMs;
  }

  watch(conversationId) {
    const existing = this.#watches.get(conversationId);
    if (existing) {
      existing.lastNeededAt = Date.now();
      return;
    }
    const watch = {
      conversationId,
      fileSignature: fileSignature(getTranscriptPath(conversationId)),
      end: transcriptIndexes.get(conversationId)?.end ?? '',
      running: null, // Unknown until the database has been read once
      lastNeededAt: Date.now(),
      failing: false,
      busy: false,
    };
    watch.timer = setInterval(() => this.#tick(watch), this.intervalMs);
    watch.timer.unref();
    this.#watches.set(conversationId, watch);
  }

  /** One failing conversation must not take the daemon down or stop the other watches. */
  async #tick(watch) {
    if (watch.busy) return; // Updates must go out in order
    watch.busy = true;
    try {
      await this.#check(watch);
      watch.failing = false;
    } catch (err) {
      if (!watch.failing) console.error(`[grawd-daemon] watching ${watch.conversationId} failed: ${err.message}`);
      watch.failing = true;
    } finally {
      watch.busy = false;
    }
  }

  async #check(watch) {
    const { conversationId } = watch;
    // Read before any state changes: when the database is locked the next tick must see the same transition
    const meta = getConversationMeta(conversationId, null, null, null, { busyTimeoutMs: WATCHER_BUSY_TIMEOUT_MS });
    const running = meta?.status === 'running';
    const signature = fileSignature(getTranscriptPath(conversationId));

    const wasRunning = watch.running ?? running;
    // After a rewind the transcript stays as it is until the next message
    const end = running ? watch.end : noticeRewind(conversationId);
    const changed = signature !== watch.fileSignature || running !== wasRunning || end !== watch.end;
    watch.running = running;
    watch.fileSignature = signature;
    watch.end = end;

    if (!changed) {
      if (running) await this.handlers.onRunningTick?.(conversationId);
      return;
    }
    const messages = readTranscriptMessages(conversationId, { isRunning: running });
    await this.handlers.onUpdate(conversationId, messages, running);
    if (wasRunning && !running) {
      // A turn that was denied or stopped can end without a reply; an earlier one would be mistaken for it
      const lastSaid = messages.findLast((m) => m.role === 'user' || (m.role === 'assistant' && m.text));
      await this.handlers.onTurnEnd?.(conversationId, {
        title: meta?.title || 'Antigravity',
        finalText: lastSaid?.role === 'assistant' ? lastSaid.text : '',
      });
    }
  }

  /** Drops watches nobody has asked for lately; a running turn is kept so its end is still announced. */
  prune(graceMs = UNUSED_WATCH_GRACE_MS) {
    const now = Date.now();
    for (const [conversationId, watch] of this.#watches) {
      if (!watch.running && now - watch.lastNeededAt > graceMs) this.unwatch(conversationId);
    }
  }

  isWatching(conversationId) {
    return this.#watches.has(conversationId);
  }

  unwatch(conversationId) {
    clearInterval(this.#watches.get(conversationId)?.timer);
    this.#watches.delete(conversationId);
  }

  closeAll() {
    for (const conversationId of [...this.#watches.keys()]) this.unwatch(conversationId);
  }
}

function fileSignature(filePath) {
  const st = fs.statSync(filePath, { throwIfNoEntry: false });
  return st ? `${st.size}:${st.mtimeMs}` : '';
}

/** Forgets everything remembered about a deleted conversation. */
export function forgetConversation(conversationId) {
  transcriptIndexes.delete(conversationId);
  transcriptTails.delete(conversationId);
  lastStepErrorCache.delete(conversationId);
  inheritedTails.delete(conversationId);
  cancelledSteps.delete(conversationId);
  forgetLineage(conversationId);
}
