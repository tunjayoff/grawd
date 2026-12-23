import { HttpError } from './errors.js';
import { isOrchestrator, readInputBox, readModelReply, readStatusRow } from './terminal-screen.js';

const SHIFT_TAB = '\x1b[Z';
const BACKSPACE = '\x7f';
const POLL_MS = 70;
const PATIENCE_MS = 8000; // A busy PC can take seconds to draw

const unconfirmed = () => new HttpError(409, 'The terminal did not confirm the change; check it on the PC.', {
  code: 'config_unconfirmed',
});
const isBusy = () => new HttpError(409, 'The terminal is in use right now. Try again in a moment.', { code: 'terminal_busy' });

/**
 * Changes mode and model of an agy that runs in a terminal the way a person does there: Shift+Tab goes to the next
 * mode, "/model <id>" sets the model. Every key is only typed while the input box looks as it did a moment ago.
 */
export async function configureTerminal({ sockPath, bridge, models, modeId, modelId, sleep }) {
  /** What the terminal shows once `check` accepts it, or null. A redraw can be half done, so it has to look the same twice. */
  async function waitFor(check) {
    let before = '';
    for (const end = Date.now() + PATIENCE_MS; Date.now() < end;) {
      const lines = (await bridge.readScreen(sockPath))?.lines ?? [];
      const seen = { status: readStatusRow(lines, models), box: readInputBox(lines), reply: readModelReply(lines) };
      const now = JSON.stringify([seen.status, seen.box?.lines]);
      if (now === before && check(seen)) return seen;
      before = now;
      await sleep(POLL_MS);
    }
    return null;
  }

  async function read() {
    const seen = await waitFor(({ status, box }) => status && box);
    if (!seen) throw unconfirmed();
    return seen;
  }

  async function press(keys, box) {
    const sent = await bridge.sendRawKeysToSocket(sockPath, keys, { expect: box.lines }).catch(() => ({ ok: false }));
    if (sent.ok) return;
    if (sent.reason === 'screen_changed') throw isBusy();
    throw new HttpError(502, 'The terminal did not respond; check it on the PC.', { code: 'terminal_no_response' });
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
    const isSet = ({ status, reply }) => {
      if (!isOrchestrator(model)) return status?.modelId === modelId;
      return isOrchestrator(models.find((m) => m.modelId === status?.modelId)) && reply === model.name;
    };
    const seen = await read();
    if (isSet(seen)) return;
    const command = `/model ${modelId}`;
    await press(`\x1b[200~${command}\x1b[201~`, seen.box);
    const typed = await waitFor(({ box }) => box && box.text !== seen.box.text && box.text.replace(/\s+/g, ' ').includes(command));
    if (!typed) throw unconfirmed();
    if (typed.box.text !== command) {
      await press(BACKSPACE.repeat(command.length), typed.box);
      throw new HttpError(409, 'There is unsent text in the input box of the terminal. Send or clear it there first.', {
        code: 'terminal_draft',
      });
    }
    await press('\r', typed.box);
    if (!await waitFor(isSet)) throw unconfirmed();
  }

  // It is typed into a terminal
  if (modelId && !/^[\w.:/-]+$/.test(modelId)) throw new HttpError(400, 'Unknown model');
  if (modeId) await setMode();
  if (modelId) await setModel();
  return (await read()).status;
}
