/**
 * Reads the queued messages and an open dialog of the agy TUI from the lines of its screen.
 * JavaScript counterpart of extract_queued(), is_dialog_open(), is_keyboard_taken() and shows_lines() in scripts/grawd-bridge.py;
 * daemon/test/tui-queue.test.js runs both on the same screens.
 */
// The shortcut label is matched loosely: agy may name it "alt+m" or "option+m", and users can rebind it
const SEND_NOW_HINT = /\s*\(\S+ to send immediately\)\s*$/;
// After that key agy finishes the step it is in first, and the messages wait above this row
const SENDING_ROW = /^\s*⎿\s+Sending to agent/;
const QUEUED_ROW = /^\s*[▸▶]\s+(.+)$/;
// Every dialog of agy (approvals, questions, folder trust, pickers) ends with a row of keys: that of a list or of a text.
// So do its panels, for example those of /tasks, /resume, /context and /diff. Keep in sync with scripts/grawd-bridge.py
const DIALOG_KEYS = /^\s*(?:Keyboard: |↑\/↓ (?:[Nn]avigate|[Ss]croll)\b|←\/→ switch view\b|enter Submit(?: All)? · esc Back)/;
// The list of agents beside the chat (agy 1.6): the keyboard belongs to it, and this key leads back
const AGENTS_VIEW = /alt\+\] chat\s+│/;
const RULE = /^\s*─{10,}\s*$/;
// Keep in sync with scripts/grawd-bridge.py
const ENDS_IN_MENTION = /(?:^|\s)@\S*$/;

/** The messages waiting in agy's queue: the block of rows whose last one names the key that sends them now. */
export function extractQueued(lines) {
  const queued = [];
  let last = lines.findLastIndex((line) => SEND_NOW_HINT.test(line) || SENDING_ROW.test(line));
  if (last >= 0 && SENDING_ROW.test(lines[last])) last--;
  for (let i = last; i >= 0; i--) {
    const row = lines[i].replace(SEND_NOW_HINT, '').match(QUEUED_ROW);
    if (!row) break;
    queued.unshift(row[1].trim());
  }
  return queued;
}

/** The first row of the input box, or -1 when it is not on the screen. */
const composerRow = (lines) => lines.findLastIndex((line, i) => i > 0 && line.startsWith('>') && RULE.test(lines[i - 1]));

/** Whether the keyboard belongs to something else than the input box: mostly a dialog, which Enter would confirm. */
export function isDialogOpen(lines) {
  if (lines.slice(-2).some((line) => AGENTS_VIEW.test(line))) return true;
  const keys = lines.findLastIndex((line) => DIALOG_KEYS.test(line));
  // An open dialog replaces the input box or is drawn below it; an input box further down means that the keys are
  // only quoted in the chat
  return keys > composerRow(lines);
}

/** Whether text typed now would not reach the input box: because of a dialog, or of an editor that agy has started. */
export function isKeyboardTaken(screen) {
  const lines = screen.lines();
  const isCovered = screen.mainCells !== null && composerRow(lines) < 0;
  return isCovered || isDialogOpen(lines);
}

/**
 * Whether these lines are on the screen, one below the other, wherever the cursor of a dialog is. With `exact`, the
 * cursor has to be where it is expected as well: some keys act on the row that it is on.
 */
export function showsLines(lines, expected, exact = false) {
  const plain = (line) => {
    const text = String(line).replace(/ +$/, '');
    return exact ? text : text.replace(/^>/, ' ');
  };
  const wanted = expected.map(plain);
  return wanted.length === 0 || lines.some((_, i) => wanted.every((line, j) => i + j < lines.length && plain(lines[i + j]) === line));
}

/**
 * While a file is being named at the end of the text, agy lists matches, and Enter would pick one instead of sending.
 * A space closes that list; agy drops it from the message.
 */
export const closeMention = (text) => (ENDS_IN_MENTION.test(text) ? `${text} ` : text);
