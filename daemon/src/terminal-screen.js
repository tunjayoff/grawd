/**
 * Reads agy's terminal UI from the lines of its screen, as the bridge reports them: approvals, what the keyboard
 * belongs to, and the row at the bottom that names mode and model. The samples in daemon/test/terminal-screen.test.js come from agy 1.5.32 and 1.6.3.
 */
import crypto from 'node:crypto';

const RULE = /^─{10,}$/;
// Only approvals have a list of keys without Enter: questions and pickers name it
const APPROVAL_KEYS = /^\s*↑\/↓ Navigate\b(?!.*\benter\b)/;
const OPTION = /^[> ] (\d{1,2})\. (.+)$/;
const HIDDEN_LINES = /^\s*⋯ \((\d+) lines? hidden\)$/;
// The last row of everything that takes the keyboard, and those of panels among them. The bridge has the same rule, but
// one that was started before an update only knows part of it
const DIALOG_KEYS = /^\s*(?:Keyboard: |↑\/↓ (?:[Nn]avigate|[Ss]croll)\b|←\/→ switch view\b|enter Submit(?: All)? · esc Back)/;
const PANEL_KEYS = /^\s*(?:Keyboard: |↑\/↓ [Ss]croll\b|←\/→ switch view\b)/;
const QUESTION_KEYS = /^\s*enter Submit\b|\besc Skip\b/;
const CONFIRM_KEYS = /^(?!.*\benter\b)|\benter Confirm\b/; // An approval that readApproval cannot read, or the folder trust
const YES_OR_NO = /^\s*>?\s*\d{1,2}\. (?:Yes|No)\b/;
const QUESTION_TITLE = /^\s*Question \d+\/\d+\b/;
const AGENTS_VIEW = /alt\+\] chat\s+│/;
const COMMAND_INTRO = 'Requesting permission for:';
const STRIP = /^\s*┃ ?(.*)$/;
const STRIP_KEYS = 'ctrl+k approve · alt+j manage';

const MODES = ['auto', 'accept-edits', 'plan'];
const ORCHESTRATOR = 'Orchestrator';
const RENAMED = /^Conversation renamed to: (.*)$/;
const MODEL_SET = /⎿\s+Model (?:already )?set to (.+)$/;

const collapse = (text) => text.replace(/\s+/g, ' ').trim();
/** Texts are only compared without white space, since long lines break anywhere, and without signs that the bridge gives no cell. */
export const squash = (text) => String(text ?? '').replace(/[\s\p{Mn}\p{Me}\u200d]+/gu, '');

const trimBlank = (lines) => {
  const from = lines.findIndex((line) => line.trim());
  return from < 0 ? [] : lines.slice(from, lines.findLastIndex((line) => line.trim()) + 1);
};

function kindOf(label) {
  const isLasting = /\b(?:always|for this conversation|for this task)\b/i.test(label);
  if (/^No\b/.test(label)) return isLasting ? 'reject_always' : 'reject_once';
  return isLasting ? 'allow_always' : 'allow_once';
}

/** The numbered options above row `end`. They are read upwards: what comes before them is written by the agent. */
function readOptions(lines, end) {
  const rows = [];
  for (let i = 0; i < end; i++) {
    const match = lines[i].match(OPTION);
    if (match) rows.push({ row: i, number: Number(match[1]) });
  }
  const chosen = [];
  for (let i = rows.length - 1; i >= 0; i--) {
    const next = chosen[0];
    if (!next || rows[i].number === next.number - 1) chosen.unshift(rows[i]);
    if (chosen[0].number === 1) break;
  }
  if (chosen.length < 2 || chosen[0].number !== 1) return null;
  const options = chosen.map(({ row, number }, i) => {
    const label = collapse(lines.slice(row, chosen[i + 1]?.row ?? end).join(' ')).replace(/^>? ?\d+\. /, '');
    return { optionId: String(number), name: label, kind: kindOf(label) };
  });
  if (!options[0].name.startsWith('Yes') || !options.at(-1).name.startsWith('No')) return null;
  // An option quotes the command. If that contains something like an option itself, only the outer two are certain
  const isAmbiguous = rows.filter(({ row }) => row >= chosen[0].row).length !== chosen.length;
  return { firstRow: chosen[0].row, options: isAmbiguous ? [options[0], options.at(-1)] : options };
}

/** The approval that agy shows in place of its input box, or null. */
export function readApproval(lines) {
  const end = lines.findLastIndex((line) => APPROVAL_KEYS.test(line));
  const list = end < 0 ? null : readOptions(lines, end);
  if (!list) return null;
  const questionRow = lines.slice(0, list.firstRow).findLastIndex((line) => line.trim());
  const question = lines[questionRow]?.trim() ?? '';
  if (!question.endsWith('?')) return null;

  const rule = lines.slice(0, questionRow).findLastIndex((line) => RULE.test(line));
  const body = trimBlank(lines.slice(rule + 1, questionRow));
  const isCommand = body[0]?.trim() === COMMAND_INTRO;
  let reason = '';
  // Only a command can have a line of its own that begins like that; agy sets the reason apart from it
  if (body.length > 1 && /^Reason: /.test(body.at(-1)) && !(isCommand && body.at(-2).trim())) reason = body.pop().trim();
  const shown = trimBlank(isCommand ? body.slice(1) : body);
  return {
    question,
    reason,
    isCommand,
    shown: rule < 0 ? [] : shown, // Without its upper edge, nobody knows what has scrolled away
    options: list.options,
    lines: lines.slice(Math.max(rule, 0), end + 1),
  };
}

/** The strip above the input box in which a subagent asks for approval, or null. */
export function readSubagentApproval(lines) {
  const end = lines.findLastIndex((line) => line.match(STRIP)?.[1].trim() === STRIP_KEYS);
  if (end < 0) return null;
  let start = end;
  while (start > 0 && STRIP.test(lines[start - 1])) start--;
  const rows = lines.slice(start, end).map((line) => line.match(STRIP)[1].trimEnd());
  const title = rows.findIndex((row) => / needs approval for \S/.test(row));
  if (title < 0) return null;
  const tool = rows[title].match(/ needs approval for (\S+)/)[1];
  const call = trimBlank(rows.slice(title + 1).filter((row) => !RULE.test(row.trim()))).join('\n');
  // agy 1.5 writes "● Bash(ls)", 1.6 only "ls"
  const shown = call.startsWith(`● ${tool}(`) && call.endsWith(')') ? call.slice(tool.length + 3, -1) : call;
  return shown.trim() ? { tool, shown, lines: lines.slice(start, end + 1) } : null;
}

const PATH_KEY = /path|file|dir|url|uri/i;
const EDIT_QUESTION = 'Accept this file edit?';
const AUTO_APPROVE = '  shift+tab to auto-approve file edits';
const MORE_ROWS = /^ {2}… (\d+) more lines? \(f for full diff\)$/;
const HIDDEN_CONTEXT = /^(\d+) lines? hidden @@$/;

/** A line break at the end begins no further line. */
function linesOf(text) {
  const lines = text.split('\n');
  if (!lines.at(-1)) lines.pop();
  return lines;
}

/** The lines that a call takes away and puts in, place by place; none when it does not name them in a form known here. */
function editsOf({ name, args }) {
  const edits = name === 'write_file' ? [{ Target: '', Replacement: args.Content }] : args.Edits ?? [args];
  const isKnown = Array.isArray(edits) && edits.every((edit) => typeof edit?.Target === 'string' && typeof edit.Replacement === 'string');
  return isKnown ? edits.map(({ Target, Replacement }) => ({ before: linesOf(Target), after: linesOf(Replacement) })) : [];
}

/** The rows of a drawn difference, "  12  +  text", in which a wrapped line goes on below its text; none when they look otherwise. */
function readDiff(rows) {
  const edge = rows.find((row) => /^ +\d/.test(row))?.match(/^ +\d+/)[0].length; // The numbers are aligned to the right
  const diff = [];
  for (const row of edge ? rows : []) {
    const [number, sign, text] = [row.slice(0, edge).trim(), row.slice(edge, edge + 5).trim(), row.slice(edge + 5)];
    if (number || sign) diff.push({ number: Number(number), sign, text });
    else if (text && diff.length > 0) diff.at(-1).text += text;
    else return [];
  }
  return diff;
}

const isSameLine = (line, text) => line !== undefined && squash(line) === squash(text);

/** Whether the rows of a difference, as far as they are drawn, are what these edits do. */
function isDiffOf(edits, diff, isCut) {
  const rest = [...edits];
  let { before, after } = rest.shift();
  let [first, old, now] = [1, 0, 0]; // The number of the first line of this edit, and how many of its lines are done
  /** Passes lines that are left out of the difference because they stay as they are. */
  const skip = (count) => {
    if (!(count >= 0)) return false;
    const [left, right] = [before.slice(old, old + count), after.slice(now, now + count)];
    old += count;
    now += count;
    return left.length === count && right.length === count && left.every((line, i) => line === right[i]);
  };
  const isComplete = () => before.length - old === after.length - now && skip(before.length - old);

  for (const { number, sign, text } of diff) {
    if (sign === '···') {
      if (text || rest.length === 0 || !isComplete()) return false;
      first += Math.max(before.length, after.length);
      ({ before, after } = rest.shift());
      [old, now] = [0, 0];
    } else if (sign === '@@') {
      if (!skip(Number(text.match(HIDDEN_CONTEXT)?.[1]))) return false;
    } else {
      // Nothing is drawn for lines left out before the first change and after the last one
      if (old + now === 0 && !skip(number - first)) return false;
      if (!['', '+', '-'].includes(sign) || number !== first + (sign === '-' ? old : now)) return false;
      if (sign !== '+' && !isSameLine(before[old++], text)) return false;
      if (sign !== '-' && !isSameLine(after[now++], text)) return false;
    }
  }
  return isCut || (rest.length === 0 && isComplete());
}

/** A new or changed file: its path with the number of added and removed lines, then the difference. */
function matchesChange({ question, shown: [header = '', ...body], lines }, call) {
  if ((call.name === 'edit_file') !== (question === EDIT_QUESTION)) return false;
  const path = call.args.Path;
  const rows = trimBlank(body.at(-1) === AUTO_APPROVE ? body.slice(0, -1) : body);
  const more = rows.at(-1)?.match(MORE_ROWS);
  const isCut = Boolean(more);
  const diff = readDiff(isCut ? rows.slice(0, -1) : rows);
  const edits = editsOf(call);
  if (typeof path !== 'string' || diff.length === 0 || edits.length === 0 || !isDiffOf(edits, diff, isCut)) return false;

  // agy cuts a long header off at the edge of the terminal, where the rule above it ends
  const headerOf = (added, removed) => (
    `${path}  ${[added && `+${added}`, removed && `-${removed}`].filter(Boolean).join(' ')}`.slice(0, lines[0].length).trimEnd()
  );
  const drawn = (sign) => diff.filter((row) => row.sign === sign).length;
  const total = edits.reduce((sum, { after }) => sum + after.length, 0);
  const growth = edits.reduce((sum, { before, after }) => sum + after.length - before.length, 0);
  // A written file has all its lines added, so those that are not drawn are known by number
  if (isCut && call.name === 'write_file' && drawn('+') + Number(more[1]) !== total) return false;
  // Below a difference that is cut off, any further line can be a changed one: agy does not look for the fewest changes
  const least = Math.max(drawn('+'), drawn('-') + growth);
  const most = isCut ? total : least;
  for (let added = least; added <= most; added++) {
    if (header === headerOf(added, added - growth)) return true;
  }
  return false;
}

/** Whether a changed file's header shows where its path ends: only the first sign behind it tells that no more of it is cut off. */
const isPathComplete = ({ shown: [header] }, { args }) => header.length > args.Path.length + 2;

function matchesCommand({ shown }, { CommandLine }) {
  if (typeof CommandLine !== 'string') return false;
  // Lines are hidden as the call has them, however many rows the terminal needs for one
  const hidden = Number(shown.at(-1)?.match(HIDDEN_LINES)?.[1] ?? 0);
  const text = squash((hidden ? shown.slice(0, -1) : shown).join(''));
  const source = CommandLine.split('\n');
  return text !== '' && hidden < source.length && squash(source.slice(0, source.length - hidden).join('')) === text;
}

const isChange = (approval, { name }) => !approval.tool && !approval.isCommand && (name === 'write_file' || name === 'edit_file');

function matches(approval, { args = {}, name }) {
  if (approval.isCommand) return matchesCommand(approval, args);
  if (isChange(approval, { name })) return matchesChange(approval, { args, name });
  const text = squash(approval.shown.join(''));
  if (name === 'call_mcp_tool') return text === squash(`${args.ServerName}/${args.ToolName}`);
  return Object.entries(args).some(([key, value]) => (
    PATH_KEY.test(key) && typeof value === 'string' && /[/\\]/.test(value) && text === squash(value)
  ));
}

/** The arguments that agy shows without numbering their lines. */
const plainArguments = (args) => Object.entries(args ?? {})
  .filter(([key, value]) => typeof value === 'string' && value && (key === 'CommandLine' || PATH_KEY.test(key)))
  .map(([, value]) => squash(value));

function matchesSubagent({ shown }, { args }) {
  if (plainArguments(args).includes(squash(shown))) return true;
  // The strip has nothing else to tell what a command that is cut off goes on with. A path has to be there in full
  const start = squash(shown.match(/^([\s\S]+?)(?:\.\.\.|…)$/)?.[1]);
  return start !== '' && squash(args?.CommandLine).startsWith(start);
}

/** Ten of these in a row can pass for the edge of a dialog. agy leaves control characters out, and with them what they hide. */
const DRAWS_RULE = /─{10}|\p{Cc}/u;

/**
 * The tool call that an approval is about, out of those that still wait for their result; null when that is not certain.
 * What the phone shows must come from the call: the terminal cuts long ones off, and a command can contain text
 * that looks like a dialog of its own. The lines of a file cannot, because agy numbers them.
 */
export function findCall(approval, calls) {
  if (calls.some(({ args }) => plainArguments(args).some((text) => DRAWS_RULE.test(text)))) return null;
  const found = calls.filter((call) => (approval.tool ? matchesSubagent(approval, call) : matches(approval, call)));
  const distinct = new Set(found.map((call) => JSON.stringify([call.agentId, call.name, call.args])));
  if (distinct.size !== 1) return null;
  // Calls whose path is cut off are dropped only here, since one of them makes another call with the same header uncertain
  return !isChange(approval, found[0]) || isPathComplete(approval, found[0]) ? found[0] : null;
}

/**
 * Mode and model from the row below the input box, for example "auto · Gemini Neon · high"; null when the row is not
 * agy's own. The default mode is not named there, so then only a known model tells that the row was understood.
 */
export function readStatusRow(lines, models) {
  const row = lines.findLast((line) => line.trim());
  const parts = (row?.trim().split(/\s{2,}/).at(-1) ?? '').split(' · ').map((part) => part.trim());
  const modeId = MODES.includes(parts[0]) ? parts.shift() : '';
  const [name = '', effort] = parts;
  const sameName = (label) => models.find((m) => m.name.toLowerCase() === label.toLowerCase());
  const model = name === ORCHESTRATOR
    ? models.find(isOrchestrator)
    : (effort && sameName(`${name} (${effort})`)) || sameName(name);
  return modeId || model ? { modeId: modeId || 'default', modelId: model?.modelId ?? '' } : null;
}

/** The row names only the first of several Orchestrators: agy shows them all alike. */
export const isOrchestrator = (model) => Boolean(model?.name.startsWith(ORCHESTRATOR));

/** The model that agy has last reported as set in reply to "/model", if that is still on the screen. */
export function readModelReply(lines) {
  return lines.findLast((line) => MODEL_SET.test(line))?.match(MODEL_SET)[1].trim() ?? '';
}

/** The title that agy has last confirmed in reply to "/rename", if that is still on the screen. A long one goes on below. */
export function readRenameReply(lines) {
  const start = lines.findLastIndex((line) => /⎿\s+Conversation\b/.test(line));
  if (start < 0) return '';
  const rest = lines.slice(start + 1);
  const end = rest.findIndex((line) => !/^ {4,}\S/.test(line));
  const reply = collapse([lines[start].replace(/^.*?⎿/, ''), ...rest.slice(0, end < 0 ? rest.length : end)].join(' '));
  return reply.match(RENAMED)?.[1] ?? '';
}

/**
 * The input box: its rows including the lower edge, and the text in it. Null when it is not on the screen, for example
 * because a dialog has taken its place. The hint in an empty box counts as text. `lastRow` is that of the lower edge.
 * It begins with "!" instead of ">" while agy takes what is typed for a shell command.
 */
export function readInputBox(lines) {
  for (let top = lines.length - 1; top > 0; top--) {
    if (!/^[>!]/.test(lines[top]) || !RULE.test(lines[top - 1])) continue;
    const height = lines.slice(top).findIndex((line) => RULE.test(line));
    if (height < 0) continue; // A list of completions, which begins right below the box
    const rows = lines.slice(top, top + height);
    return { text: rows.join('\n').slice(1).trim(), lines: lines.slice(top - 1, top + height + 1), lastRow: top + height };
  }
  return null;
}

/** Pictures in a message that was sent are "image(s)" instead, so only what still waits for its message looks like this. */
const ATTACHED = /^\s*[▸▾] \S+ (\d+) (?:media|Media\(s\)) attached\b(?:\s*\((.*))?/;
const ATTACHED_ITEM = /^\s*\d+\. (.+)$/;
const COLLAPSE_HINT = /^\s*\(\S+ to coll/;

/** "file, 95 KB, image/png" without the first word, which agy writes for everything, and without a part that is cut off. */
function describeMedia(text, isComplete) {
  const parts = text.split(/, | · /).map((part) => part.trim());
  return (isComplete ? parts : parts.slice(0, -1)).filter((part) => part && part !== 'file').join(', ');
}

/**
 * What is attached to the message in the input box, as { count, summary }, or null: agy says so in the rows right above the
 * box. It describes a single one, and several once Ctrl+O has expanded the list; otherwise `summary` is empty.
 */
export function readTerminalAttachments(lines) {
  const box = readInputBox(lines);
  if (!box) return null;
  const above = lines.slice(0, box.lastRow - box.lines.length + 1);
  const width = box.lines[0].length;
  if (COLLAPSE_HINT.test(above.at(-1) ?? '')) above.pop();
  const items = [];
  while (ATTACHED_ITEM.test(above.at(-1) ?? '')) items.unshift(above.pop());
  const [, count, details = ''] = above.at(-1)?.match(ATTACHED) ?? [];
  if (!Number(count)) return null;
  const end = details.indexOf(')');
  const single = /^\S+ to /.test(details) ? '' : describeMedia(end < 0 ? details : details.slice(0, end), end >= 0);
  const listed = items.map((item) => describeMedia(item.match(ATTACHED_ITEM)[1], item.length < width));
  return { count: Number(count), summary: single || listed.filter(Boolean).join('; ') };
}

/** What agy 1.5.32 writes into the empty box after Shift+Tab. It cuts the end off where the terminal is too narrow. */
const MODE_HINTS = [
  'Auto mode: edits & safe commands auto-approved (shift+tab to cycle)',
  'Accept-edits mode: file edits auto-approved (shift+tab to cycle)',
  'Plan mode: research & plan only (shift+tab to cycle)',
  'Best-of-N mode: parallel arms, /model to pick models (shift+tab to cycle)',
];
const ANY_MODE_HINT = /^\S+ mode: .+ \(\S+ to cycle\)$/; // Worded differently, or with another key
const CUT_OFF = /^(\S+ mode: .*)\.\.\.$/;
/** In the last row, and only as long as nothing is typed. While a turn is running, that row says something else. */
const EMPTY_BOX_KEYS = /^\s*(?:-- \w+ -- )?\? for shortcuts\b/;

function isModeHint(text) {
  const start = text.match(CUT_OFF)?.[1];
  return ANY_MODE_HINT.test(text) || (start !== undefined && MODE_HINTS.some((hint) => hint.startsWith(start)));
}

/**
 * Whether the input box has unsent text, which anything typed now would be added to. That can also be a message that agy
 * has put there itself, such as the one that a rewind goes back to. The hints in an empty box are no text.
 */
export function hasDraft(lines) {
  const { kind, footer } = readOpen(lines);
  // The list of commands or files completes what is in the box; other panels have the keyboard to themselves
  if (kind !== 'composer' && !(kind === 'panel' && COMPLETION_KEYS.test(footer))) return false;
  const box = readInputBox(lines);
  if (!box) return false;
  if (isShellInput(lines)) return true; // Even without text: the message would run as a command
  const lastRow = lines.findLast((line) => line.trim()) ?? '';
  return box.text !== '' && !isModeHint(box.text) && !EMPTY_BOX_KEYS.test(lastRow);
}

/** Whether what is typed into the input box is part of a shell command. */
export const isShellInput = (lines) => Boolean(readInputBox(lines)?.lines[1].startsWith('!'));

/** `readTerminalState` together with `block`: the rows of what is open, from its title to its keys. */
function readOpen(lines) {
  const box = readInputBox(lines);
  const lastRow = lines.findLast((line) => line.trim())?.trim() ?? '';
  if (isAgentsView(lines)) return { kind: 'panel', title: 'Agents', footer: lastRow, block: trimBlank(lines) };
  const end = lines.findLastIndex((line) => DIALOG_KEYS.test(line));
  // Panels are drawn below the input box, dialogs in its place. Above it, the keys are only quoted in the chat
  if (box && end <= box.lastRow) return { kind: 'composer', title: '', footer: '', block: box.lines };
  if (end < 0) return { kind: 'unknown', title: '', footer: lastRow, block: trimBlank(lines) };

  const keys = lines[end];
  const footer = keys.trim();
  const approval = APPROVAL_KEYS.test(keys) ? readApproval(lines) : null;
  if (approval) return { kind: 'approval', title: approval.question, footer, block: approval.lines };
  const start = box ? box.lastRow + 1 : lines.slice(0, end).findLastIndex((line) => RULE.test(line)) + 1;
  const shown = trimBlank(lines.slice(start, end));
  const [first = ''] = shown;
  const block = trimBlank(lines.slice(start, end + 1));
  // The entry of a list, such as the completions of the input box, is no title
  const heading = first.startsWith('>') ? '' : collapse(first).replace(/^└ /, '');
  const title = HELP_TABS.test(heading) ? 'Help' : heading;
  if (PANEL_KEYS.test(keys)) return { kind: 'panel', title, footer, block };
  const question = shown.findLast((line) => QUESTION_TITLE.test(line));
  if (question || QUESTION_KEYS.test(keys)) return { kind: 'question', title: question?.trim() ?? title, footer, block };
  const isApproval = CONFIRM_KEYS.test(keys) || asksYesOrNo(shown);
  return { kind: isApproval ? 'approval' : 'panel', title, footer, block };
}

/** The panel of /help begins with the names of its tabs, where others have a title. In a narrow terminal, only those are there. */
const HELP_TABS = /^(?:Antigravity CLI )?general commands shortcuts\b/;

const isAgentsView = (lines) => lines.slice(-2).some((line) => AGENTS_VIEW.test(line));

/**
 * What typed text would reach: the input box ("composer"), an "approval", a "question", a "panel" such as that of /tasks,
 * or something "unknown", for example an editor. `title` and `footer` are the first and the last row of what is open.
 */
export function readTerminalState(lines) {
  const { kind, title, footer } = readOpen(lines);
  return { kind, title, footer };
}

/** The rows of the panel with this title, from the title to the keys, or null when something else is open. */
export function readPanel(lines, title) {
  const open = readOpen(lines);
  return open.kind === 'panel' && open.title === title ? open.block : null;
}

/** Below a list that is longer than its panel. */
export const RANGE = /^\s*\[(\d+)-(\d+) of (\d+) items\]\s*$/;
const REWIND_TITLE = /^Rewind Conversation\b/;
const REWIND_ROW = /^[> ] \S/;

/**
 * agy's list for rewinding, or null when it is not open or only half drawn. `title` tells whether the files are rewound as
 * well. Each of its `items` has a `text`, a message of the user, and a `note` below that, such as "(just now)"; the last
 * one is the conversation as it is now. A long list only shows the items around the cursor; `index` counts all from 1.
 */
export function readRewindList(lines) {
  const { kind, title, block } = readOpen(lines);
  if (kind !== 'panel' || !REWIND_TITLE.test(title)) return null;
  const rows = block.slice(1, -1).filter((line) => line.trim());
  const range = rows.at(-1)?.match(RANGE)?.slice(1).map(Number);
  if (range) rows.pop();
  const items = [];
  for (const row of rows) {
    if (REWIND_ROW.test(row)) items.push({ text: row.slice(2), note: '', isSelected: row.startsWith('>') });
    else if (items.length > 0) items.at(-1).note = `${items.at(-1).note} ${row.trim()}`.trim();
  }
  const [first, last, total] = range ?? [1, items.length, items.length];
  items.forEach((item, i) => { item.index = first + i; });
  const selected = items.filter((item) => item.isSelected);
  if (items.length !== last - first + 1 || selected.length !== 1) return null;
  return { title, block, items, total, selected: selected[0] };
}

const MORE_ABOVE = /^[↑↓] \d+ more lines?$/;

/** The text in the input box, as far as it is shown: of a long one, agy only draws the part around the cursor. */
export const readBoxText = (box) => box.text.split('\n').filter((line) => !MORE_ABOVE.test(line.trim())).join('\n');

/** Whether the chat above the input box is empty: agy begins every message of the user with ">", below a line. */
export function isChatEmpty(lines) {
  const box = readInputBox(lines);
  return box !== null && !lines.slice(0, box.lastRow - box.lines.length + 1).some((line) => line.startsWith('>') || RULE.test(line));
}

const REWIND_HINT = /^\s*press \S+ again to rewind\b/;
const RUNNING_KEYS = /\besc to cancel\b/;
const VIM_MODE = /^\s*-- [A-Z -]+ --/;

/**
 * Where Escape leads to the list for rewinding: the input box, if it is empty and no turn is running. In Vim mode, the key
 * belongs to the editor. `hint` is set once agy has announced what the next Escape does.
 */
export function readRewindKey(lines) {
  const { kind } = readOpen(lines);
  const box = readInputBox(lines);
  const lastRow = lines.findLast((line) => line.trim()) ?? '';
  if (kind !== 'composer' || !box || hasDraft(lines) || RUNNING_KEYS.test(lastRow) || VIM_MODE.test(lastRow)) return null;
  const below = lines[box.lastRow + 1] ?? '';
  const hint = REWIND_HINT.test(below);
  return { hint, block: hint ? [...box.lines, below] : box.lines };
}

export const asksYesOrNo = (lines) => lines.some((line) => YES_OR_NO.test(line));

/** If a panel is taller than the terminal, its first row can be anything. */
const MAX_TITLE_CHARS = 80;
const COMPLETION_KEYS = /\btab Complete\b/;
/** The keys of panels that only show text, which can grow while the agent works. */
const VIEWER_KEYS = /^↑\/↓ [Ss]croll\b/;
/** Durations, counts and spinners: they change all by themselves. */
const CLOCK = /\b\d+[dhms](?: ?\d+[hms])*\b|\b\d+ steps?\b|\bjust now\b|[\u2800-\u28ff]/g;

/** What tells one screen from another. Two of them with the same id take a key in the same way. */
function screenIdOf({ kind, title, footer, block }) {
  const firstRule = block.findIndex((line) => RULE.test(line.trim()));
  const stable = kind === 'panel' && VIEWER_KEYS.test(footer) && firstRule > 0 ? block.slice(0, firstRule) : block;
  const rows = stable.map((line) => collapse(line.replace(CLOCK, '#')));
  return crypto.createHash('sha256').update(JSON.stringify([kind, title, footer, rows])).digest('hex');
}

/**
 * The same for a phone that wants to look at the terminal: `keys` names what it may press there. That is Escape in a
 * panel, and nothing anywhere else: in an approval or a question a key is an answer, in the input box Escape stops the
 * turn, and nobody knows what another program does with it. `block` is what a bridge has to show when the key arrives.
 */
export function readTerminalView(lines) {
  const open = readOpen(lines);
  let { kind } = open;
  // Somebody at the PC is typing: the list only completes what is in the input box
  if (kind === 'panel' && COMPLETION_KEYS.test(open.footer)) kind = 'composer';
  // Anything that could be an approval counts as one here, even if only something in the chat looks like it
  if ((kind === 'panel' || kind === 'unknown') && asksYesOrNo(lines)) kind = 'approval';
  // How to leave the list of agents beside the chat has not been tried out yet
  const keys = kind === 'panel' && !isAgentsView(lines) ? ['escape'] : [];
  const title = kind === 'composer' ? '' : open.title.slice(0, MAX_TITLE_CHARS);
  return { kind, title, keys, screenId: screenIdOf({ ...open, kind }), block: open.block };
}
