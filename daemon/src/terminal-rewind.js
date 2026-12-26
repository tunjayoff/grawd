import { HttpError } from './errors.js';
import { isBusy, terminalInput } from './terminal-config.js';
import { ENTER, ESCAPE, UP, isShownAs, terminalPanel } from './terminal-panel.js';
import { hasDraft, isChatEmpty, readBoxText, readInputBox, readRewindKey, readRewindList, squash } from './terminal-screen.js';

/**
 * Rewinds the conversation of an agy that runs in a terminal, the way a person does there. agy has two lists for that,
 * which only differ in their title: Escape twice opens the one that leaves files alone, "/rewind" the one that restores
 * them as well. Enter acts at once, without asking again, and nothing brings back what it removes. So it is only typed
 * while the right list, the right message and everything else in the panel are exactly what was read a moment ago.
 */

const TITLES = {
  conversation: 'Rewind Conversation (chat only)',
  conversation_and_files: 'Rewind Conversation',
};
export const isRewindScope = (scope) => Object.hasOwn(TITLES, scope);

const COMMAND = '/rewind';
const HINT_MS = 2000;
const ESCAPE_GAP_MS = 120; // agy must not take two of them for one key
const MOVED_MS = 1500;
const STEADY_MS = 400;
const MOVE_ALL_MS = 35_000; // The phone waits a minute for all of this
const CONFIRM_MS = 15_000; // agy may have many files to restore
const DRAFT_MS = 2000;
const ESCAPES = 4;

const CURRENT = '(current)';
const EMPTY_MESSAGE = '(empty message)';
const CLEARED = /cleared to save space/i;
/** Ctrl+U empties a line in front of the cursor, and Backspace joins it with the one above. */
const CLEAR_LINE = '\x15\x7f';
const MAX_LINES_AT_ONCE = 500;
const SPARE_LINES = 4;
const MAX_CLEARINGS = 20;

export const targetGone = () => new HttpError(409, 'This message is no longer part of the session.', { code: 'rewind_target_gone' });
export const notOffered = () => new HttpError(409, 'agy does not offer to rewind to this message here. Nothing was changed.', { code: 'rewind_not_offered' });
const unconfirmed = () => new HttpError(409, 'agy did not confirm the rewind. Check the terminal on the PC.', { code: 'rewind_unconfirmed' });

/**
 * Whether a row shows the beginning of this text and the terminal has cut off the rest, for which there is no sign: agy
 * ends long rows with "...", of which only a part is left at the edge. No sign is wider than two columns.
 */
function isCutOff(shown, text, cols) {
  const beginning = squash(shown).replace(/\.{1,3}$/, '');
  return beginning !== '' && [...shown].length * 2 >= cols - 2 && squash(text).startsWith(beginning);
}

/**
 * `target` is what `findRewindTarget()` returns. `readUserSteps()` reads the indexes of the user's messages again from agy's
 * database, or null, and `requireIdle()` throws while a turn is running. `startsNewSession` is set in the result when agy has
 * left the conversation as it is and begins another one with the next message, which it does after a rewind to the first
 * one. `isBoxClear` tells whether the message that agy puts into the input box has been taken out again.
 */
export async function rewindInTerminal({ scope, target, readUserSteps, requireIdle, ...terminal }) {
  const { readLines, waitFor, press } = terminalPanel(terminal);
  const { lastReadAt } = await terminal.bridge.readScreen(terminal.sockPath) ?? {};
  /** For the keys that lead to the rewind: whoever does anything at the PC meanwhile comes first. */
  const pressAlone = (keys, find) => press(keys, find, { lastReadAt });
  const { stepIndex, typed, text, userSteps } = target;
  const position = userSteps.indexOf(stepIndex) + 1; // In the list, which begins with the first message
  const total = userSteps.length + 1;
  const isMessage = (shown, cols) => (
    typed ? [typed, text].some((known) => isShownAs(shown, known) || isCutOff(shown, known, cols)) : shown === EMPTY_MESSAGE
  );

  /** The list for rewinding if it is the right one, with as many messages as agy's database, and the cursor at `index`. */
  function readListAt(lines, index) {
    const list = readRewindList(lines);
    return list?.title === TITLES[scope] && list.total === total && list.selected.index === index ? list : null;
  }

  async function openWithEscape() {
    if (!await waitFor(readRewindKey, STEADY_MS)) throw notOffered();
    await pressAlone(ESCAPE, (lines) => readRewindKey(lines)?.block);
    // Whoever has pressed the key at the PC a moment ago has already got the hint, and now the list
    const next = await waitFor((lines) => (readRewindList(lines) ? { isOpen: true } : readRewindKey(lines)?.hint && { isOpen: false }), HINT_MS);
    if (!next) throw notOffered();
    if (next.isOpen) return;
    await terminal.sleep(ESCAPE_GAP_MS);
    await pressAlone(ESCAPE, (lines) => {
      const key = readRewindKey(lines);
      return key?.hint ? key.block : null;
    });
  }

  async function openWithCommand() {
    try {
      await terminalInput(terminal).typeCommand(COMMAND, ({ lines }) => readRewindList(lines));
    } catch (err) {
      if (err.code !== 'config_unconfirmed') throw err;
      const isOwn = (lines) => (readInputBox(lines)?.text === COMMAND ? readInputBox(lines).lines : null);
      if (isOwn(await readLines())) await press(CLEAR_LINE, isOwn).catch(() => {});
      throw notOffered();
    }
  }

  /** Goes up row by row. Any other movement is not ours: somebody at the PC is choosing something there. */
  async function moveToTarget() {
    const end = Date.now() + MOVE_ALL_MS;
    for (let at = total; at > position;) {
      if (Date.now() > end) throw notOffered();
      if (!await waitFor((lines) => readListAt(lines, at), STEADY_MS)) throw isBusy();
      await pressAlone(UP, (lines) => readListAt(lines, at)?.block);
      const moved = await waitFor((lines) => {
        const list = readRewindList(lines);
        return list && list.selected.index !== at ? list.selected : null;
      }, MOVED_MS);
      // The cursor passes over what cannot be selected, and stays below the first message that can
      if (!moved && !readRewindList(await readLines())) throw isBusy();
      if (!moved || moved.index < position) throw notOffered();
      if (moved.index > at) throw isBusy();
      at = moved.index;
    }
  }

  const readTargetRow = (lines) => {
    const list = readListAt(lines, position);
    const { text: shown, note } = list?.selected ?? {};
    const cols = readInputBox(lines)?.lines[0].length;
    return list && isMessage(shown, cols) && !CLEARED.test(shown + note) ? list.block : null;
  };

  async function closeList() {
    for (let i = 0; i < ESCAPES; i++) {
      const find = (lines) => readRewindList(lines)?.block;
      if (!find(await readLines())) return;
      const isSent = await press(ESCAPE, find).then(() => true, () => false);
      if (isSent) await waitFor((lines) => !readRewindList(lines), MOVED_MS);
    }
  }

  /** Text in the input box proves nothing: agy also puts it there when it has failed to rewind, and does not say so. */
  function readResult(lines) {
    if (readRewindList(lines) || !readInputBox(lines)) return null;
    const left = readUserSteps();
    if (left && !left.some((index) => index >= stepIndex)) return { startsNewSession: false, isRight: left.length === position - 1 };
    const hasNewChat = position === 1 && isChatEmpty(lines) && (hasDraft(lines) || !typed);
    return hasNewChat ? { startsNewSession: true, isRight: true } : null;
  }

  const isPartOfMessage = (shown) => [typed, text].some((known) => squash(known).includes(squash(shown)));

  /**
   * Otherwise the next message would be added to it. Only the message itself is taken out: if somebody at the PC has begun
   * to edit it, it is left alone.
   */
  async function clearBox() {
    if (typed && !await waitFor(hasDraft, DRAFT_MS)) return true;
    const count = Math.min(typed.split('\n').length + SPARE_LINES, MAX_LINES_AT_ONCE);
    for (let i = 0; i < MAX_CLEARINGS; i++) {
      const lines = await waitFor((now) => readInputBox(now) && now, DRAFT_MS);
      if (!lines) return false;
      if (!hasDraft(lines)) return true;
      const before = readInputBox(lines);
      if (!isPartOfMessage(readBoxText(before))) return false;
      const isSent = await press(CLEAR_LINE.repeat(count), (now) => {
        const box = readInputBox(now);
        return box && isPartOfMessage(readBoxText(box)) ? box.lines : null;
      }).then(() => true, () => false);
      const hasChanged = await waitFor((now) => readInputBox(now)?.text !== before.text, MOVED_MS);
      if (!isSent || !hasChanged) return false;
      await waitFor((now) => !hasDraft(now), STEADY_MS); // Drawn in several steps
    }
    return false;
  }

  let isChosen = false;
  try {
    await (scope === 'conversation' ? openWithEscape() : openWithCommand());
    const list = await waitFor(readRewindList);
    if (list?.title !== TITLES[scope] || list.total !== total) throw notOffered();
    const { selected } = list;
    if (selected.index !== total || selected.text !== CURRENT) throw isBusy();
    await moveToTarget();
    if (!await waitFor(readTargetRow, STEADY_MS)) throw notOffered();
    requireIdle();
    // Asked here as well for the first bridges of protocol 4, which do not look at that themselves
    if ((await terminal.bridge.readScreen(terminal.sockPath))?.lastReadAt !== lastReadAt) throw isBusy();
    await pressAlone(ENTER, readTargetRow).catch((err) => {
      if (err.code !== 'terminal_no_response') throw err; // Only the answer may have been lost: the result tells
    });
    isChosen = true;
  } finally {
    if (!isChosen) await closeList();
  }
  const result = await waitFor(readResult, CONFIRM_MS);
  if (!result?.isRight) {
    await closeList();
    throw unconfirmed();
  }
  return { startsNewSession: result.startsNewSession, isBoxClear: await clearBox() };
}
