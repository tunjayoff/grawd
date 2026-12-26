import fs from 'node:fs';
import { HttpError } from './errors.js';
import { isBusy, terminalInput } from './terminal-config.js';
import { DOWN, ENTER, ESCAPE, UP, isShownAs, terminalPanel } from './terminal-panel.js';
import { RANGE, asksYesOrNo, readInputBox, readPanel, readTerminalState } from './terminal-screen.js';

/**
 * Stops one background task or one subagent of an agy that runs in a terminal, the way a person does there. agy opens
 * /tasks and /agents at once, also while a turn is running, and stops what is selected without asking again.
 */

const STOP_TASK = 'k';
const STOP_AGENT = 'K'; // On the page of a subagent, the only place that names its id
const MOVED_MS = 1500;
const MAX_STEPS = 150;
const MAX_PAGES = 40;
const ESCAPES = 4;

const TASKS = 'Tasks';
const AGENTS = 'Create New Agents';
const LIST_END = /^\s*(?:Tip: |Keyboard: )/;
const AGENT_FILES = /^\s*(?:Workspace|Global): /;
const TASK_ROW = /^[> ] \S \[(\d\d):(\d\d):(\d\d)\] (.+?) {2,}(\S+(?: \S+)*)$/;
const AGENT_ROW = /^[> ] +\|_ \S+ Agent\((.+?)\)(?: · | {2,})/;
const FOLDED_AGENTS = /^[> ] ▸ .*\(\d+ running\b/;
const ENDED_AGENT = / {2,}(?:Killed|Done|Failed)(?: · [^│]*)?$/; // At work, it says there what the agent does, such as "Failed tests rerun · 14s"
const PAGE_ID = /^\s*ID: ([0-9a-f-]{36})$/;
const ENDED = /\b(?:done|killed|failed)\b/i;

const DAY_S = 86_400;
const CLOCK_SLACK_S = 2;
const LONGEST_START_S = 600; // Of tools called together, each one starts after the wait for those before it

export const notRunning = () => new HttpError(409, 'This has already ended.', { code: 'task_not_running' });
export const unconfirmed = () => new HttpError(409, 'agy did not confirm that this has stopped. Check it on the PC.', {
  code: 'stop_unconfirmed',
});
const ambiguous = () => new HttpError(409, 'The terminal shows nothing that is certain to be this one. Nothing was stopped; stop it on the PC.', {
  code: 'stop_ambiguous',
});

/** A list in a panel: the entries in view with their numbers, headings among them, and how many there are in all. */
function readList(lines, title) {
  const block = readPanel(lines, title);
  if (!block) return null;
  const end = block.findIndex((line) => RANGE.test(line) || LIST_END.test(line));
  const rows = block.slice(1, end < 0 ? undefined : end).filter((line) => line.trim() && !AGENT_FILES.test(line));
  const range = block[end]?.match(RANGE)?.slice(1).map(Number);
  const [first, last, total] = range ?? [1, rows.length, rows.length];
  const items = rows.slice(-(last - first + 1)).map((text, i) => ({ text, index: first + i, isSelected: text.startsWith('>') }));
  if (items.length !== last - first + 1) return null; // Half drawn
  return { block, items, total, selected: items.find((item) => item.isSelected) };
}

/** `terminalPanel` for the lists that `readList` reads. */
function listPanel(terminal) {
  const panel = terminalPanel(terminal);
  const { waitFor, press } = panel;

  /**
   * Moves the cursor one row up (-1) or down (1); false when it cannot go there. Never by more at once: a key that is
   * still on its way would move the cursor on after it has been looked at.
   */
  async function step(title, direction) {
    let before;
    await press(direction < 0 ? UP : DOWN, (lines) => {
      before = readList(lines, title);
      return before?.selected && before.block;
    });
    return Boolean(await waitFor((lines) => {
      const list = readList(lines, title);
      return list?.selected && list.selected.index !== before.selected.index;
    }, MOVED_MS));
  }

  /** The whole list as number -> row without the cursor. A long one only shows the rows around the cursor. */
  async function readAll(title) {
    const all = new Map();
    for (let i = 0; i < MAX_STEPS; i++) {
      const list = await waitFor((lines) => readList(lines, title));
      if (!list) throw isBusy();
      for (const { index, text } of list.items) all.set(index, ` ${text.slice(1)}`);
      let missing = 1;
      while (all.has(missing)) missing++;
      if (missing > list.total) return all;
      if (!list.selected) throw ambiguous();
      if (!await step(title, missing - list.selected.index)) all.set(missing, ''); // A heading, which the cursor leaves out
    }
    throw ambiguous();
  }

  async function select(title, index) {
    for (let i = 0; i < MAX_STEPS; i++) {
      const list = await waitFor((lines) => readList(lines, title));
      if (!list?.selected) throw isBusy();
      if (list.selected.index === index) return;
      if (!await step(title, index - list.selected.index)) throw isBusy();
    }
    throw isBusy();
  }

  return { ...panel, readAll, select };
}

/**
 * Opens a panel with its command, does something there, and closes it again, whatever comes of it. `isOwn` finds the
 * lines of a screen that this has opened; Escape goes nowhere else.
 */
async function inPanel({ command, title, sockPath, bridge, sleep, isOwn = () => null }, task) {
  const panel = listPanel({ sockPath, bridge, sleep });
  const findOwn = (lines) => readPanel(lines, title) ?? isOwn(lines);
  try {
    await terminalInput({ sockPath, bridge, sleep }).typeCommand(command, ({ lines }) => readPanel(lines, title));
    return await task(panel);
  } finally {
    for (let i = 0; i < ESCAPES; i++) {
      const own = findOwn(await panel.readLines());
      if (!own) break;
      const isSent = await panel.press(ESCAPE, findOwn).then(() => true, () => false);
      if (isSent) await panel.waitFor((lines) => findOwn(lines)?.[0] !== own[0], MOVED_MS);
    }
  }
}

/** When agy can have started the task, in seconds of the day as the terminal shows them. */
function startOf({ createdAt, logPath }) {
  const created = new Date(createdAt);
  if (Number.isNaN(created.getTime())) return null;
  // The log is created once the command has run for as long as the agent wanted to wait for it
  const logged = logPath ? fs.statSync(logPath, { throwIfNoEntry: false })?.birthtimeMs ?? 0 : 0;
  const lasts = logged >= created.getTime() ? (logged - created.getTime()) / 1000 : LONGEST_START_S;
  return { from: created.getHours() * 3600 + created.getMinutes() * 60 + created.getSeconds(), lasts };
}

function readTaskRow(text) {
  const match = text.match(TASK_ROW);
  if (!match) return null;
  const [hours, minutes, seconds] = match.slice(1, 4).map(Number);
  return { startedAt: hours * 3600 + minutes * 60 + seconds, command: match[4], status: match[5] };
}

/** `task` is one of `listBackgroundTasks()`; `isRunning()` tells whether agy's own files still say so. */
export async function stopTaskInTerminal({ task, isRunning, ...terminal }) {
  const start = startOf(task);
  if (!task.command || !start) throw ambiguous();
  const isTask = (row) => {
    if (!row || !isShownAs(row.command, task.command)) return false;
    const after = (row.startedAt - start.from + CLOCK_SLACK_S + DAY_S) % DAY_S;
    return after <= start.lasts + 2 * CLOCK_SLACK_S;
  };

  await inPanel({ command: '/tasks', title: TASKS, ...terminal }, async ({ waitFor, press, readAll, select }) => {
    const rows = [...await readAll(TASKS)].map(([index, text]) => ({ index, row: readTaskRow(text) }));
    const found = rows.filter(({ row }) => isTask(row) && row.status === 'running');
    if (found.length > 1) throw ambiguous();
    if (found.length === 0) {
      // Something runs that looks like it, but not since the time that it should
      const isSimilar = ({ row }) => row?.status === 'running' && isShownAs(row.command, task.command);
      throw rows.some(isSimilar) ? ambiguous() : notRunning();
    }
    const [{ index }] = found;
    await select(TASKS, index);
    await press(STOP_TASK, (lines) => {
      const list = readList(lines, TASKS);
      const row = list?.selected && readTaskRow(list.selected.text);
      return isTask(row) && row.status === 'running' ? list.block : null;
    });
    const ended = await waitFor((lines) => {
      const row = readTaskRow(readList(lines, TASKS)?.items.find((item) => item.index === index)?.text ?? '');
      return isTask(row) && row.status !== 'running' && row.status;
    });
    if (!ended && isRunning()) throw unconfirmed();
    if (ended && !/^cancell?ed\b/i.test(ended)) throw notRunning(); // It was faster
  });
}

/** The page of a subagent: its id, and the lines there that stay as they are while it works. Null if one is only quoted. */
function readPage(lines) {
  if (readTerminalState(lines).kind !== 'panel' || readInputBox(lines)) return null;
  const row = lines.findLastIndex((line) => PAGE_ID.test(line));
  return row < 0 ? null : { id: lines[row].match(PAGE_ID)[1], isEnded: ENDED.test(lines[row - 1] ?? ''), fixed: lines.slice(row, row + 3) };
}

/** `agent` is one of `listSubagents()`. */
export async function stopAgentInTerminal({ agent, isRunning, ...terminal }) {
  const label = `${agent.agentName}: ${agent.title}`;
  const readLabel = (text) => text.match(AGENT_ROW)?.[1] ?? '';
  const isOwn = (lines) => (asksYesOrNo(lines) ? null : readPage(lines)?.fixed);

  await inPanel({ command: '/agents', title: AGENTS, isOwn, ...terminal }, async ({ waitFor, press, readAll, select }) => {
    const all = [...await readAll(AGENTS)].sort(([a], [b]) => a - b);
    const rows = all.filter(([, text]) => readLabel(text) && !ENDED_AGENT.test(text));
    // The name leads to the right one at once, mostly. What decides is the id, which only the page behind it shows
    const isNamed = ([, text]) => isShownAs(readLabel(text), label);
    const candidates = [...rows.filter(isNamed), ...rows.filter((row) => !isNamed(row))].slice(0, MAX_PAGES);
    for (const [index, text] of candidates) {
      await select(AGENTS, index);
      await press(ENTER, (lines) => {
        const list = readList(lines, AGENTS);
        return list?.selected?.index === index && readLabel(list.selected.text) === readLabel(text) ? list.block : null;
      });
      const page = await waitFor(readPage);
      if (!page) throw unconfirmed();
      if (page.id === agent.id) {
        if (page.isEnded) throw notRunning();
        await press(STOP_AGENT, (lines) => {
          const now = asksYesOrNo(lines) ? null : readPage(lines);
          return now?.id === agent.id && !now.isEnded ? now.fixed : null;
        });
        if (!await waitFor(() => !isRunning())) throw unconfirmed();
        return;
      }
      await press(ESCAPE, isOwn);
      if (!await waitFor((lines) => readList(lines, AGENTS))) throw isBusy();
    }
    if (rows.length > MAX_PAGES || all.some(([, text]) => FOLDED_AGENTS.test(text))) throw ambiguous();
    throw notRunning();
  });
}
