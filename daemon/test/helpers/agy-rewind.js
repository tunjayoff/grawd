/**
 * Draws the chat, the input box and the two lists for rewinding the way agy 1.5.32 does, and reacts to the same keys. What
 * it shows and does was recorded from the real one, in a sandbox without a network.
 */
const ENTER = '\r';
const ESCAPE = '\x1b';
const PREVIEW_CHARS = 80;
const BOX_LINES = 22;
export const CLEARED = "cleared to save space, can't rewind here";

const cut = (text) => (text.length > PREVIEW_CHARS ? `${text.slice(0, PREVIEW_CHARS - 3)}...` : text);
const graphemes = new Intl.Segmenter(undefined, { granularity: 'grapheme' });

export class AgyRewind {
  /**
   * `messages`: { text, step, note, isCleared }, the oldest first. `onRewind({ step, withFiles })` is told what the
   * conversation loses, but not of a rewind to the first message: that leaves it alone, and the next one begins another.
   */
  constructor({ messages, onRewind = () => {}, cols = 130, window = 9, draft = '', isRunning = false } = {}) {
    Object.assign(this, { messages: [...messages], onRewind, cols, window, isRunning, input: draft });
    // `list`: { withFiles, selected }. `undrawn`: how the list looked before a key that agy has not reacted to on the screen yet
    Object.assign(this, { list: null, hasHint: false, dialog: null, strip: [], stray: [], rewound: [], undrawn: null });
    // What can go wrong: the wrong list opens, or the text comes back without a rewind
    Object.assign(this, { opensWrongList: false, failsSilently: false, isVim: false });
    this.rule = '─'.repeat(cols);
  }

  get #rows() {
    return [...this.messages, { text: '(current)', isCurrent: true }];
  }

  #drawList({ withFiles, selected }) {
    const rows = this.#rows;
    const first = Math.max(0, Math.min(selected - this.window + 1, rows.length - this.window));
    const shown = rows.slice(first, first + this.window).flatMap(({ text, note, isCleared, isCurrent }, i) => {
      const row = `${first + i === selected ? '>' : ' '} ${isCurrent ? text : cut(text.replace(/\n/g, ' ')) || '(empty message)'}`;
      return isCurrent ? [row] : [row, `    ${isCleared ? CLEARED : ['(just now)', note].filter(Boolean).join(' · ')}`, ''];
    });
    if (rows.length > this.window) shown.push(`  [${first + 1}-${first + this.window} of ${rows.length} items]`);
    const title = withFiles ? ['Rewind Conversation', ''] : ['Rewind Conversation (chat only)', 'Workspace and artifact files are left untouched.', ''];
    return [...title, ...shown, '', 'Keyboard: ↑/↓ Navigate  enter Select  esc Cancel', ''];
  }

  #drawBox() {
    const lines = this.input.split('\n');
    const hidden = lines.length - BOX_LINES;
    const shown = hidden > 0 ? [`↑ ${hidden + 1} more lines`, ...lines.slice(hidden + 1)] : lines;
    return [this.rule, ...shown.map((line, i) => `${i === 0 ? '>' : ' '} ${line}`.trimEnd()), this.rule];
  }

  get screen() {
    if (this.dialog) return this.dialog;
    const list = this.undrawn ?? this.list;
    const chat = this.messages.flatMap(({ text }) => ['─'.repeat(60), ...text.split('\n').map((line, i) => `${i ? ' ' : '>'} ${line}`), '', '  ok', '']);
    const keys = this.isRunning ? 'esc to cancel' : this.input || list ? '' : `${this.isVim ? '-- INSERT -- ' : ''}? for shortcuts`;
    return [
      '  Antigravity CLI 1.5.32', '', ...(this.isReset ? [] : chat), ...this.strip, ...this.#drawBox(),
      ...(this.hasHint ? ['  press esc again to rewind'] : []), ...(list ? this.#drawList(list) : []), `${keys.padEnd(40)}Model A`,
    ].map((line) => line.slice(0, this.cols)); // Whatever is wider is cut off at the edge, without a sign
  }

  #open(withFiles) {
    this.list = { withFiles: withFiles !== this.opensWrongList, selected: this.messages.length };
  }

  #move(by) {
    let next = this.list.selected + by;
    while (this.#rows[next]?.isCleared) next += by;
    if (this.#rows[next]) this.list.selected = next;
  }

  #choose() {
    const { selected, withFiles } = this.list;
    this.list = null;
    const message = this.messages[selected];
    if (!message) return;
    this.input = message.text;
    if (this.failsSilently) return;
    this.rewound.push({ step: message.step, withFiles });
    if (selected === 0) this.isReset = true;
    else {
      this.messages.length = selected;
      this.onRewind({ step: message.step, withFiles });
    }
  }

  /** Ctrl+U empties the last line, Backspace takes the last sign. In Vim mode, neither does. */
  #edit(keys) {
    for (const key of this.isVim ? '' : keys) {
      if (key === '\x15') this.input = this.input.slice(0, this.input.lastIndexOf('\n') + 1);
      else this.input = [...graphemes.segment(this.input)].slice(0, -1).map(({ segment }) => segment).join('');
    }
  }

  /** `keys` as the daemon types them: one key, a paste, or several keys that take text out of the input box. */
  press(keys) {
    const hadHint = this.hasHint;
    this.hasHint = false;
    this.undrawn = null;
    if (this.dialog) this.stray.push(keys);
    else if (this.list) {
      if (keys === ESCAPE) this.list = null;
      else if (keys === '\x1b[A') this.#move(-1);
      else if (keys === '\x1b[B') this.#move(1);
      else if (keys === ENTER) this.#choose();
      else this.stray.push(keys);
    } else if (keys === ESCAPE && !this.input && !this.isRunning) {
      if (hadHint) this.#open(false);
      else this.hasHint = true;
    } else if (keys.startsWith('\x1b[200~')) this.input += keys.slice(6, -6);
    // eslint-disable-next-line no-control-regex
    else if (/^[\x15\x7f]+$/.test(keys)) this.#edit(keys);
    else if (keys === ENTER && this.input === '/rewind') {
      this.input = '';
      this.#open(true);
    } else this.stray.push(keys);
  }

  /** A key that somebody presses at the PC, and which agy takes before it draws anything. */
  pressUndrawn(keys) {
    const before = { ...this.list };
    this.press(keys);
    this.undrawn = before;
  }
}
