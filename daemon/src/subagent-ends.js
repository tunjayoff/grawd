import fs from 'node:fs';
import path from 'node:path';
import { BoundedMap } from './bounded-map.js';
import { AGY_BRAIN_DIR } from './config.js';
import { readLinesBefore } from './jsonl-reader.js';

/**
 * How the work of a subagent ended. agy's database only marks those that the main agent has killed, so what tells about
 * the others are the messages that agy leaves for the main agent: one JSON file each, written at once.
 */

const ABOUT_ONE = /^Subagent "?([0-9a-f-]{36})"? has (gone idle|been explicitly canceled by the user)\b/;
const ABOUT_ALL = /^\[Notice\] All your subagents and background tasks have been stopped\b/;
const TASK_START = /^(?:Created At:.*\n)?Tool is running as a background task with task id:\s*([0-9a-f-]+\/task-\d+)/i;
const TAIL_BYTES = 64 * 1024;
const MTIME_STEP_MS = 50; // Of two files that are added at nearly the same time, the second may leave the time of the folder as it is
const LATE_MS = 5000; // What was at work when it was stopped can still write a last step

const mailboxes = new BoundedMap(64); // conversationId -> { signature, notes: Map of file name -> note }
const openWork = new BoundedMap(256); // transcript path -> { signature, isOpen }

/** What a message says about subagents, as { at, id, isCancelled }; `id` is '' if it is about all of them. */
function readNote(filePath) {
  const { sender, content, timestamp } = JSON.parse(fs.readFileSync(filePath, 'utf8'));
  if (sender !== 'system') return null; // Subagents write to the main agent as well, whatever they like
  const at = Date.parse(timestamp) || 0;
  const [, id, what] = String(content).match(ABOUT_ONE) ?? [];
  if (id) return { at, id, isCancelled: what !== 'gone idle' };
  return ABOUT_ALL.test(content) ? { at, id: '', isCancelled: true } : null;
}

function readNotes(conversationId) {
  const dir = path.join(AGY_BRAIN_DIR, conversationId, '.system_generated', 'messages');
  const stat = fs.statSync(dir, { throwIfNoEntry: false });
  if (!stat) return [];
  const known = mailboxes.get(conversationId);
  const signature = `${stat.ino}:${stat.mtimeMs}`;
  if (known?.signature === signature) return [...known.notes.values()];
  const notes = new Map();
  let isComplete = Date.now() - stat.mtimeMs > MTIME_STEP_MS;
  for (const name of fs.readdirSync(dir)) {
    if (!name.endsWith('.json') || name === 'read.json') continue;
    try {
      notes.set(name, known?.notes.has(name) ? known.notes.get(name) : readNote(path.join(dir, name)));
    } catch {
      isComplete = false; // Being written right now: looked at again next time
    }
  }
  mailboxes.set(conversationId, { signature: isComplete ? signature : '', notes });
  return [...notes.values()];
}

/** Whether a conversation breaks off: without an answer at its end, or with a background task that never came back. */
function hasOpenWork(transcriptPath) {
  const stat = fs.statSync(transcriptPath, { throwIfNoEntry: false });
  if (!stat?.size) return false;
  const signature = `${stat.ino}:${stat.size}:${stat.mtimeMs}`;
  const known = openWork.get(transcriptPath);
  if (known?.signature === signature) return known.isOpen;
  const tasks = new Set();
  let last = null;
  for (const { text } of readLinesBefore(transcriptPath, stat.size, { maxBytes: TAIL_BYTES })) {
    let step;
    try {
      step = JSON.parse(text);
    } catch {
      continue;
    }
    last = step;
    const content = String(step.content ?? '');
    const started = step.type === 'GENERIC' && content.match(TASK_START)?.[1];
    if (started) tasks.add(started);
    const kills = (step.tool_calls ?? []).filter((call) => call.name === 'manage_task' && /kill/.test(call.args?.Action));
    for (const id of tasks) {
      const isBack = step.type === 'SYSTEM_MESSAGE' && content.includes(`sender=${id} `);
      if (isBack || kills.some((call) => String(call.args.TaskId).includes(id))) tasks.delete(id);
    }
  }
  const isAnswered = last?.type === 'PLANNER_RESPONSE' && !last.tool_calls?.length;
  const isOpen = Boolean(last) && (!isAnswered || tasks.size > 0);
  openWork.set(transcriptPath, { signature, isOpen });
  return isOpen;
}

const latest = (notes) => notes.reduce((a, b) => (a && a.at > b.at ? a : b), null);

/**
 * Whether a subagent that no longer works was stopped before it was done. The main agent also kills subagents that have
 * delivered long ago, just to tidy up, and stopping everything at once does not say who was still at work: there, only
 * what is left unfinished counts. `modifiedAt` is when the subagent has last done something, in epoch ms.
 */
export function wasStopped({ id, parentId, transcriptPath, isKilled, modifiedAt }) {
  try {
    const notes = readNotes(parentId).filter((note) => note && (note.id === id || note.id === ''));
    if (latest(notes.filter((note) => note.id === id))?.isCancelled) return true; // Whatever it has done since would have ended with another note
    const isCutOff = isKilled || notes.some((note) => note.id === '' && note.at >= modifiedAt - LATE_MS);
    return isCutOff && hasOpenWork(transcriptPath);
  } catch {
    return false; // Unreadable files tell nothing
  }
}

/**
 * Whether a person has stopped a subagent that agy still marks as waiting: it does so as long as one that this subagent
 * has started goes on, which stopping it does not change. If it was sent on since, it has done something after the note.
 */
export function wasStoppedWhileWaiting({ id, parentId, modifiedAt }) {
  try {
    const own = latest(readNotes(parentId).filter((note) => note?.id === id));
    return Boolean(own?.isCancelled) && own.at >= modifiedAt - LATE_MS;
  } catch {
    return false; // Unreadable files tell nothing
  }
}
