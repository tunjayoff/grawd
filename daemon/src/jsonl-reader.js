import fs from 'node:fs';

const CHUNK_BYTES = 1024 * 1024;
const LINE_BYTES = 64 * 1024;
const NEWLINE = 0x0a;

function readFully(fd, position, length) {
  const buf = Buffer.allocUnsafe(length);
  let filled = 0;
  while (filled < length) {
    const n = fs.readSync(fd, buf, filled, length - filled, position + filled);
    if (n === 0) break;
    filled += n;
  }
  return buf.subarray(0, filled);
}

/**
 * The lines right before the position `end` as `{ offset, text }`, at most `maxLines` within `maxBytes`. A line that
 * alone is larger is returned nevertheless, so only the beginning of the file has nothing before it.
 */
export function readLinesBefore(filePath, end, { maxBytes, maxLines = Infinity }) {
  const fd = fs.openSync(filePath, 'r');
  try {
    for (let reach = maxBytes; ; reach *= 2) {
      const windowStart = Math.max(0, end - reach);
      // One byte earlier tells whether a line starts exactly at the window
      const start = Math.max(0, windowStart - 1);
      const data = readFully(fd, start, end - start);
      const firstNewline = windowStart === 0 ? -1 : data.indexOf(NEWLINE);
      const isInsideLine = windowStart > 0 && firstNewline === -1;
      const lines = isInsideLine ? [] : splitLines(data, start, firstNewline + 1);
      if (lines.length > 0 || windowStart === 0) return lines.slice(-maxLines);
    }
  } finally {
    fs.closeSync(fd);
  }
}

function splitLines(data, start, from) {
  const lines = [];
  let lineStart = from;
  while (lineStart < data.length) {
    const newlineAt = data.indexOf(NEWLINE, lineStart);
    const lineEnd = newlineAt === -1 ? data.length : newlineAt;
    if (lineEnd > lineStart) lines.push({ offset: start + lineStart, text: data.toString('utf8', lineStart, lineEnd) });
    lineStart = lineEnd + 1;
  }
  return lines;
}

/** Whether a line of the file starts at the position `offset`. */
export function isLineStart(filePath, offset) {
  const fd = fs.openSync(filePath, 'r');
  try {
    if (offset >= fs.fstatSync(fd).size) return false;
    return offset === 0 || readFully(fd, offset - 1, 1)[0] === NEWLINE;
  } finally {
    fs.closeSync(fd);
  }
}

/** The line that starts at the position `offset`, whether or not it has been finished yet. */
export function readLineAt(filePath, offset) {
  const fd = fs.openSync(filePath, 'r');
  try {
    for (let length = LINE_BYTES; ; length *= 4) {
      const data = readFully(fd, offset, length);
      const newlineAt = data.indexOf(NEWLINE);
      if (newlineAt >= 0 || data.length < length) return data.toString('utf8', 0, newlineAt < 0 ? data.length : newlineAt);
    }
  } finally {
    fs.closeSync(fd);
  }
}

/** Remembers its position in an append-only JSONL file so each call only parses newly completed lines. */
export class JsonlFollower {
  #offset = 0;
  #inode = 0;

  constructor(filePath) {
    this.filePath = filePath;
  }

  /** Where the next line begins that has not been read yet. */
  get position() {
    return this.#offset;
  }

  /**
   * Calls `onLine(line, offset)` for each new line. `onRestart` precedes any read that begins at the top of the file:
   * the first one, or after a replacement. Stops after about `maxBytes`, and returns whether there is more to read.
   */
  readNewLines({ onLine, onRestart, maxBytes = Infinity }) {
    const fd = fs.openSync(this.filePath, 'r');
    try {
      const { ino, size } = fs.fstatSync(fd);
      if (ino !== this.#inode || size < this.#offset) {
        this.#inode = ino;
        this.#offset = 0;
        onRestart();
      }
      let position = this.#offset;
      let carry = Buffer.alloc(0);
      while (position < size) {
        const chunk = readFully(fd, position, Math.min(CHUNK_BYTES, size - position));
        if (chunk.length === 0) break;
        position += chunk.length;
        const data = carry.length > 0 ? Buffer.concat([carry, chunk]) : chunk;
        const start = position - data.length;
        let lineStart = 0;
        let newlineAt = data.indexOf(NEWLINE);
        while (newlineAt !== -1) {
          if (newlineAt > lineStart) onLine(data.toString('utf8', lineStart, newlineAt), start + lineStart);
          lineStart = newlineAt + 1;
          newlineAt = data.indexOf(NEWLINE, lineStart);
        }
        carry = data.subarray(lineStart);
        // Only where a line has ended: the next call begins at the start of one
        const done = position - carry.length - this.#offset;
        if (done >= maxBytes) break;
      }
      this.#offset = position - carry.length;
      return position < size;
    } finally {
      fs.closeSync(fd);
    }
  }
}

const ANCHOR_BYTES = 64;

/**
 * The parsed last lines of an append-only JSONL file. Each refresh reads only what was appended since the
 * previous one. `parse(line, offset)` returns null for a line to skip; offsets are absolute file positions.
 */
export class JsonlTail {
  #parse;
  #maxBytes;
  #maxLines;
  #signature = '';
  #inode = 0;
  #size = 0;
  #position = 0; // end of the last complete line
  #anchor = Buffer.alloc(0); // the bytes right before it, to notice a file that was rewritten in place
  #lines = []; // { offset, value }
  #unfinished = null; // the last line while it has no newline yet, if it already parses

  constructor(filePath, { parse, maxBytes, maxLines }) {
    this.filePath = filePath;
    this.#parse = parse;
    this.#maxBytes = maxBytes;
    this.#maxLines = maxLines;
  }

  refresh() {
    const stat = fs.statSync(this.filePath, { throwIfNoEntry: false });
    if (!stat) this.#reset();
    else if (signatureOf(stat) !== this.#signature) this.#read();
    const lines = this.#unfinished ? [...this.#lines, this.#unfinished] : this.#lines;
    return lines.slice(-this.#maxLines).map((line) => line.value);
  }

  #reset() {
    this.#signature = '';
    this.#inode = 0;
    this.#size = 0;
    this.#position = 0;
    this.#anchor = Buffer.alloc(0);
    this.#lines = [];
    this.#unfinished = null;
  }

  #read() {
    const fd = fs.openSync(this.filePath, 'r');
    try {
      const stat = fs.fstatSync(fd);
      const appended = stat.ino === this.#inode && stat.size > this.#size && stat.size - this.#position <= this.#maxBytes;
      if (!appended || !this.#readAppended(fd, stat.size)) {
        this.#reset();
        this.#readTail(fd, stat.size);
      }
      const windowStart = stat.size - this.#maxBytes;
      const firstKept = this.#lines.findIndex((line) => line.offset >= windowStart);
      this.#lines = firstKept < 0 ? [] : this.#lines.slice(Math.max(firstKept, this.#lines.length - this.#maxLines));
      this.#inode = stat.ino;
      this.#size = stat.size;
      this.#signature = signatureOf(stat);
    } finally {
      fs.closeSync(fd);
    }
  }

  /** Returns false when the file no longer continues what was read before. */
  #readAppended(fd, size) {
    const start = this.#position - this.#anchor.length;
    const data = readFully(fd, start, size - start);
    if (!data.subarray(0, this.#anchor.length).equals(this.#anchor)) return false;
    this.#consume(data, start, this.#anchor.length);
    return true;
  }

  #readTail(fd, size) {
    const windowStart = Math.max(0, size - this.#maxBytes);
    // One byte earlier tells whether a line starts exactly at the window
    const start = Math.max(0, windowStart - 1);
    const data = readFully(fd, start, size - start);
    const firstNewline = windowStart === 0 ? -1 : data.indexOf(NEWLINE);
    if (windowStart > 0 && firstNewline === -1) return; // a single line larger than the window
    this.#consume(data, start, firstNewline + 1);
  }

  #consume(data, start, from) {
    let lineStart = from;
    let newlineAt = data.indexOf(NEWLINE, lineStart);
    while (newlineAt !== -1) {
      const line = this.#parseLine(data, start, lineStart, newlineAt);
      if (line) this.#lines.push(line);
      lineStart = newlineAt + 1;
      newlineAt = data.indexOf(NEWLINE, lineStart);
    }
    this.#unfinished = this.#parseLine(data, start, lineStart, data.length);
    this.#position = start + lineStart;
    this.#anchor = Buffer.from(data.subarray(Math.max(0, lineStart - ANCHOR_BYTES), lineStart));
  }

  #parseLine(data, start, from, to) {
    if (to <= from) return null;
    const offset = start + from;
    const value = this.#parse(data.toString('utf8', from, to), offset);
    return value === null ? null : { offset, value };
  }
}

function signatureOf({ ino, size, mtimeMs }) {
  return `${ino}:${size}:${mtimeMs}`;
}
