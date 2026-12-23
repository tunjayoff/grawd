/**
 * Reads agy's terminal UI from the lines of its screen, as the bridge reports them: approvals, and the row at the
 * bottom that names mode and model. The samples in daemon/test/terminal-screen.test.js come from agy 1.5.32 and 1.6.3.
 */
const RULE = /^─{10,}$/;
// Only approvals have a list of keys without Enter: questions and pickers name it
const APPROVAL_KEYS = /^\s*↑\/↓ Navigate\b(?!.*\benter\b)/;
const OPTION = /^[> ] (\d{1,2})\. (.+)$/;
const HIDDEN_LINES = /^\s*⋯ \(\d+ lines? hidden\)$/;
const COMMAND_INTRO = 'Requesting permission for:';
const STRIP = /^\s*┃ ?(.*)$/;
const STRIP_KEYS = 'ctrl+k approve · alt+j manage';

const MODES = ['auto', 'accept-edits', 'plan'];
const ORCHESTRATOR = 'Orchestrator';
const MODEL_SET = /⎿\s+Model (?:already )?set to (.+)$/;

const collapse = (text) => text.replace(/\s+/g, ' ').trim();
/** The terminal breaks long lines anywhere, so texts are only compared without their white space. */
const squash = (text) => String(text ?? '').replace(/\s+/g, '');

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
  let reason = '';
  if (body.length > 1 && /^Reason: /.test(body.at(-1)) && !body.at(-2).trim()) reason = body.pop().trim();
  const isCommand = body[0]?.trim() === COMMAND_INTRO;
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

function matches(approval, { args = {}, name }) {
  const shown = approval.shown;
  if (approval.isCommand) {
    if (typeof args.CommandLine !== 'string') return false;
    const isCut = HIDDEN_LINES.test(shown.at(-1) ?? '');
    const text = squash((isCut ? shown.slice(0, -1) : shown).join(''));
    if (!text) return false;
    return isCut ? squash(args.CommandLine).startsWith(text) : squash(args.CommandLine) === text;
  }
  const text = squash(shown.join(''));
  if (name === 'call_mcp_tool') return text === squash(`${args.ServerName}/${args.ToolName}`);
  // The path or address comes first; a changed file is followed by its difference
  return Object.entries(args).some(([key, value]) => (
    PATH_KEY.test(key) && typeof value === 'string' && /[/\\]/.test(value) && text.startsWith(squash(value))
  ));
}

function matchesSubagent({ shown }, { args = {} }) {
  const cut = shown.match(/^([\s\S]+?)(?:\.\.\.|…)$/)?.[1];
  const targets = Object.entries(args)
    .filter(([key, value]) => typeof value === 'string' && value && (key === 'CommandLine' || PATH_KEY.test(key)))
    .map(([, value]) => squash(value));
  return targets.some((target) => target === squash(shown) || (cut !== undefined && target.startsWith(squash(cut))));
}

/**
 * The tool call that an approval is about, out of those the agent has made last; null when that is not certain.
 * What the phone shows must come from the call: the terminal cuts long ones off, and a command can contain text
 * that looks like a dialog of its own.
 */
export function findCall(approval, calls) {
  const drawsRules = calls.some(({ args }) => JSON.stringify(args ?? {}).includes('─'.repeat(10)));
  if (drawsRules) return null;
  const found = calls.filter((call) => (approval.tool ? matchesSubagent(approval, call) : matches(approval, call)));
  const distinct = new Set(found.map((call) => JSON.stringify([call.agentId, call.name, call.args])));
  return distinct.size === 1 ? found[0] : null;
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

/**
 * The input box: its rows including the lower edge, and the text in it. Null when it is not on the screen, for example
 * because a dialog has taken its place. The hint in an empty box counts as text.
 */
export function readInputBox(lines) {
  for (let top = lines.length - 1; top > 0; top--) {
    if (!lines[top].startsWith('>') || !RULE.test(lines[top - 1])) continue;
    const height = lines.slice(top).findIndex((line) => RULE.test(line));
    if (height < 0) continue; // A list of completions, which begins right below the box
    const rows = lines.slice(top, top + height);
    return { text: rows.join('\n').slice(1).trim(), lines: lines.slice(top - 1, top + height + 1) };
  }
  return null;
}
