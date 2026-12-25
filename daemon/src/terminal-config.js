import { HttpError } from './errors.js';
import { isOrchestrator, readInputBox, readModelReply, readRenameReply, readStatusRow, squash } from './terminal-screen.js';

const SHIFT_TAB = '\x1b[Z';
const BACKSPACE = '\x7f';
const POLL_MS = 70;
const PATIENCE_MS = 8000; // A busy PC can take seconds to draw

const unconfirmed = () => new HttpError(409, 'The terminal did not confirm the change; check it on the PC.', {
  code: 'config_unconfirmed',
});
export const isBusy = () => new HttpError(409, 'The terminal is in use right now. Try again in a moment.', { code: 'terminal_busy' });

const graphemes = new Intl.Segmenter(undefined, { granularity: 'grapheme' });

/** The input box of an agy that runs in a terminal. Every key is only typed while the box looks as it did a moment ago. */
export function terminalInput({ sockPath, bridge, models = [], sleep }) {
  /** What the terminal shows once `check` accepts it, or null. A redraw can be half done, so it has to look the same twice. */
  async function waitFor(check) {
    let before = '';
    for (const end = Date.now() + PATIENCE_MS; Date.now() < end;) {
      const lines = (await bridge.readScreen(sockPath))?.lines ?? [];
      const seen = { status: readStatusRow(lines, models), box: readInputBox(lines), lines };
      const now = JSON.stringify([seen.status, seen.box?.lines]);
      if (now === before && check(seen)) return seen;
      before = now;
      await sleep(POLL_MS);
    }
    return null;
  }

  async function press(keys, box) {
    const sent = await bridge.sendRawKeysToSocket(sockPath, keys, { expect: box.lines }).catch(() => ({ ok: false }));
    if (sent.ok) return;
    if (sent.reason === 'screen_changed') throw isBusy();
    throw new HttpError(502, 'The terminal did not respond; check it on the PC.', { code: 'terminal_no_response' });
  }

  /**
   * Sends a command such as "/model x" and waits until `isDone` tells from the screen that it has worked. Unsent text in
   * the input box is left as it is, and nothing is sent then.
   */
  async function typeCommand(command, isDone) {
    const empty = await waitFor(({ box }) => box);
    if (!empty) throw unconfirmed();
    // agy offers files while a line ends in "@name", and Enter would pick one of them. A space closes that list
    const text = command.includes('@') ? `${command} ` : command;
    await press(`\x1b[200~${text}\x1b[201~`, empty.box);
    const typed = await waitFor(({ box }) => box && box.text !== empty.box.text && squash(box.text).includes(squash(command)));
    if (!typed) throw unconfirmed();
    const isAlone = squash(typed.box.text) === squash(command) && typed.box.lines[1].startsWith('> /');
    if (!isAlone) {
      // agy takes away a whole sign with each of these, however many characters it consists of
      await press(BACKSPACE.repeat([...graphemes.segment(text)].length), typed.box);
      throw new HttpError(409, 'There is unsent text in the input box of the terminal. Send or clear it there first.', {
        code: 'terminal_draft',
      });
    }
    await press('\r', typed.box);
    if (!await waitFor(isDone)) throw unconfirmed();
  }

  return { waitFor, press, typeCommand };
}

/**
 * Changes mode and model of an agy that runs in a terminal the way a person does there: Shift+Tab goes to the next
 * mode, "/model <id>" sets the model.
 */
export async function configureTerminal({ sockPath, bridge, models, modeId, modelId, sleep }) {
  const { waitFor, press, typeCommand } = terminalInput({ sockPath, bridge, models, sleep });

  async function read() {
    const seen = await waitFor(({ status, box }) => status && box);
    if (!seen) throw unconfirmed();
    return seen;
  }

  async function setMode() {
    let first = '';
    for (;;) {
      const { status, box } = await read();
      if (status.modeId === modeId) return;
      if (status.modeId === first) {
        // Back where it began. Auto, for example, only exists for personal Google accounts
        throw new HttpError(409, 'This session does not offer that mode.', { code: 'mode_not_offered' });
      }
      first ||= status.modeId;
      await press(SHIFT_TAB, box);
      if (!await waitFor((now) => now.status && now.status.modeId !== status.modeId)) throw unconfirmed();
    }
  }

  async function setModel() {
    const model = models.find((m) => m.modelId === modelId);
    const isSet = ({ status, lines }) => {
      if (!isOrchestrator(model)) return status?.modelId === modelId;
      return isOrchestrator(models.find((m) => m.modelId === status?.modelId)) && readModelReply(lines) === model.name;
    };
    if (!isSet(await read())) await typeCommand(`/model ${modelId}`, isSet);
  }

  // It is typed into a terminal
  if (modelId && !/^[\w.:/-]+$/.test(modelId)) throw new HttpError(400, 'Unknown model');
  if (modeId) await setMode();
  if (modelId) await setModel();
  return (await read()).status;
}

/**
 * Renames the conversation that is open in a terminal with "/rename". `title` must be a single line without control
 * characters, and `readTitle` returns the title that agy has in its database.
 */
export async function renameInTerminal({ sockPath, bridge, title, readTitle, sleep }) {
  const isTitle = (shown) => squash(shown) === squash(title);
  const { typeCommand } = terminalInput({ sockPath, bridge, sleep });
  await typeCommand(`/rename ${title}`, ({ lines }) => isTitle(readRenameReply(lines)) && isTitle(readTitle()));
}
