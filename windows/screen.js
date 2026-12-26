/**
 * What the terminal shows. agy only draws the cells that change, so its output cannot be read without this.
 * Covers what agy and ConPTY use, not every terminal feature. JavaScript counterpart of Screen in
 * scripts/grawd-bridge.py; daemon/test/tui-queue.test.js feeds both the same output.
 */
// eslint-disable-next-line no-control-regex
const TOKEN = /\x1b\[([0-9:;<=>?]*)([ -/]*)([@-~])|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|\x1b[PX^_][^\x1b]*\x1b\\|\x1b[ -/]*([0-OQ-WYZ\\`-~])|([\x00-\x1a\x1c-\x1f\x7f])|([^\x00-\x1f\x7f]+)/uy;
const MAX_PENDING_SEQUENCE = 4096;
const ZERO_WIDTH = /^[\p{Mn}\p{Me}\u200d]$/u;
const WIDE = /^(?:\p{Emoji_Presentation}|[\u1100-\u115f\u2e80-\u303e\u3041-\ua4cf\ua960-\ua97f\uac00-\ud7a3\uf900-\ufaff\ufe30-\ufe6f\uff01-\uff60\uffe0-\uffe6]|[\u{17000}-\u{18cff}\u{1b000}-\u{1b2ff}\u{20000}-\u{3fffd}])$/u;

const widthOf = (char) => (char > '\x7f' && WIDE.test(char) ? 2 : 1);
const clamp = (value, max) => Math.max(0, Math.min(value, max));

export class Screen {
  constructor(rows, cols) {
    this.rows = Math.max(1, rows);
    this.cols = Math.max(1, cols);
    this.cells = this.#blanks(this.rows);
    this.row = 0;
    this.col = 0;
    this.saved = [0, 0];
    this.lastChar = ''; // What CSI b repeats
    [this.top, this.bottom] = [0, this.rows]; // The rows that scroll, without the last of these two
    this.mainCells = null; // The normal screen while a full-screen program covers it
    this.pending = '';
    this.reportsKeys = false; // Whether agy asked for the keyboard protocol of kitty
  }

  #blanks(count) {
    return Array.from({ length: count }, () => Array(this.cols).fill(' '));
  }

  lines() {
    return this.cells.map((row) => row.join('').trimEnd());
  }

  resize(rows, cols) {
    const surplus = Math.max(0, this.row + 1 - Math.max(1, rows));
    this.rows = Math.max(1, rows);
    this.cols = Math.max(1, cols);
    [this.top, this.bottom] = [0, this.rows];
    const fit = (cells) => [
      ...cells.slice(surplus).map((row) => [...row, ...Array(this.cols).fill(' ')].slice(0, this.cols)),
      ...this.#blanks(this.rows),
    ].slice(0, this.rows);
    this.cells = fit(this.cells);
    this.mainCells &&= fit(this.mainCells);
    this.row -= surplus;
    this.col = Math.min(this.col, this.cols - 1);
  }

  feed(data) {
    const text = this.pending + data;
    this.pending = '';
    let pos = 0;
    while (pos < text.length) {
      TOKEN.lastIndex = pos;
      const token = TOKEN.exec(text);
      if (!token) {
        if (text.length - pos <= MAX_PENDING_SEQUENCE) {
          this.pending = text.slice(pos); // The rest of the sequence comes with the next output
          return;
        }
        pos += 1;
        continue;
      }
      pos = TOKEN.lastIndex;
      const [, params, intermediate, final, escape, control, printable] = token;
      if (printable) this.#print(printable);
      else if (control) this.#control(control);
      else if (final && !intermediate) this.#csi(params, final);
      else if (escape) this.#escape(escape);
    }
  }

  #lineFeed() {
    if (this.row === this.bottom - 1) this.#scroll(this.top, 1);
    else if (this.row < this.rows - 1) this.row += 1;
  }

  /** Moves the rows from `top` to the end of the scrolling area up, or down if `count` is negative. */
  #scroll(top, count) {
    const area = this.cells.slice(top, this.bottom);
    const blanks = this.#blanks(Math.min(Math.abs(count), area.length));
    const kept = area.length - blanks.length;
    this.cells.splice(top, area.length, ...(count > 0 ? [...area.slice(blanks.length), ...blanks] : [...blanks, ...area.slice(0, kept)]));
  }

  #print(text) {
    for (const char of text) {
      if (char > '\x7f' && (ZERO_WIDTH.test(char) || char === '\ufe0e' || char === '\ufe0f')) continue;
      const width = Math.min(widthOf(char), this.cols);
      // The cursor stays behind the last column until something else is printed
      if (this.col + width > this.cols) {
        this.col = 0;
        this.#lineFeed();
      }
      this.cells[this.row].splice(this.col, width, ...[char, ''].slice(0, width));
      this.col += width;
      this.lastChar = char;
    }
  }

  /** Prints the last character again, like tmux only up to the end of the row. agy uses this for TERM=tmux-256color. */
  #repeat(count) {
    if (this.lastChar) this.#print(this.lastChar.repeat(Math.min(count, Math.floor((this.cols - this.col) / widthOf(this.lastChar)))));
  }

  #control(char) {
    if (char === '\n') {
      this.col = Math.min(this.col, this.cols - 1);
      this.#lineFeed();
    } else if (char === '\r') {
      this.col = 0;
    } else if (char === '\b') {
      this.col = Math.max(0, Math.min(this.col, this.cols - 1) - 1);
    } else if (char === '\t') {
      this.col = Math.min(this.cols - 1, (Math.floor(this.col / 8) + 1) * 8);
    }
  }

  #escape(final) {
    if (final === 'M') {
      if (this.row === this.top) this.#scroll(this.top, -1);
      else if (this.row > 0) this.row -= 1;
    } else if (final === 'D') {
      this.#lineFeed();
    } else if (final === 'E') {
      this.col = 0;
      this.#lineFeed();
    } else if (final === '7') {
      this.saved = [this.row, this.col];
    } else if (final === '8') {
      this.#move(...this.saved);
    } else if (final === 'c') {
      this.cells = this.#blanks(this.rows);
      this.mainCells = null;
      this.saved = [0, 0];
      this.lastChar = '';
      [this.top, this.bottom] = [0, this.rows];
      this.#move(0, 0);
    }
  }

  #move(row, col) {
    this.row = clamp(row, this.rows - 1);
    this.col = clamp(col, this.cols - 1);
  }

  #csi(params, final) {
    if (/^[?<=>]/.test(params)) {
      if (['?1049', '?1047', '?47'].includes(params) && 'hl'.includes(final)) this.#fullScreen(final === 'h');
      else if (final === 'u' && /^[<>]/.test(params)) this.reportsKeys = params.startsWith('>');
      return;
    }
    const numbers = params.split(';').map((n) => (/^\d+$/.test(n) ? Number(n) : 0));
    const [first] = numbers;
    const count = Math.max(1, first);
    const { row, cells, cols } = this;
    const col = Math.min(this.col, cols - 1);
    const line = cells[row];
    if (final === 'A') this.#move(row - count, col);
    else if ('Be'.includes(final)) this.#move(row + count, col);
    else if ('Ca'.includes(final)) this.#move(row, col + count);
    else if (final === 'D') this.#move(row, col - count);
    else if (final === 'E') this.#move(row + count, 0);
    else if (final === 'F') this.#move(row - count, 0);
    else if ('G`'.includes(final)) this.#move(row, count - 1);
    else if (final === 'd') this.#move(count - 1, col);
    else if ('Hf'.includes(final)) this.#move(count - 1, Math.max(1, numbers[1] ?? 1) - 1);
    else if (final === 'Z') this.#move(row, Math.max(0, (Math.floor((col + 7) / 8) - count) * 8));
    else if (final === 's') this.saved = [row, col];
    else if (final === 'u') this.#move(...this.saved);
    else if (final === 'J') {
      if (first === 0) {
        line.fill(' ', col);
        cells.splice(row + 1, Infinity, ...this.#blanks(this.rows - row - 1));
      } else if (first === 1) {
        line.fill(' ', 0, col + 1);
        cells.splice(0, row, ...this.#blanks(row));
      } else if (first === 2) {
        this.cells = this.#blanks(this.rows);
      }
    } else if (final === 'b') {
      this.#repeat(count);
    } else if (final === 'K') {
      if (first === 1) line.fill(' ', 0, col + 1);
      else line.fill(' ', first === 2 ? 0 : col);
    } else if (final === 'X') {
      line.fill(' ', col, Math.min(cols, col + count));
    } else if (final === 'P') {
      cells[row] = [...line.slice(0, col), ...line.slice(col + count), ...Array(cols).fill(' ')].slice(0, cols);
    } else if (final === '@') {
      cells[row] = [...line.slice(0, col), ...Array(Math.min(count, cols)).fill(' '), ...line.slice(col)].slice(0, cols);
    } else if ('ST'.includes(final)) {
      this.#scroll(this.top, final === 'S' ? count : -count);
    } else if ('LM'.includes(final)) {
      if (row >= this.top && row < this.bottom) this.#scroll(row, final === 'M' ? count : -count);
    } else if (final === 'r') {
      const [top, bottom] = [count - 1, Math.min(numbers[1] || this.rows, this.rows)];
      if (bottom - top > 1) {
        [this.top, this.bottom] = [top, bottom];
        this.#move(0, 0);
      }
    }
  }

  #fullScreen(on) {
    if (on && !this.mainCells) {
      this.mainCells = this.cells;
      this.saved = [this.row, this.col];
      this.cells = this.#blanks(this.rows);
    } else if (!on && this.mainCells) {
      this.cells = this.mainCells;
      this.mainCells = null;
      this.#move(...this.saved);
    }
  }
}
