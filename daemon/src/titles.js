import fs from 'node:fs';
import path from 'node:path';
import { fold } from './fold.js';

const MAX_TITLE_CHARS = 120;

/**
 * A title as it may be typed into a terminal: one line, without control characters and without the invisible ones that
 * change how the text around them is shown. Only the joiner that emoji are put together with stays.
 */
export function cleanTitle(value) {
  const line = String(value ?? '').toWellFormed()
    .replace(/[\r\n\t\u2028\u2029]+/g, ' ')
    .replace(/(?!\u200d)[\p{Cc}\p{Cf}]/gu, '')
    .replace(/\s+/g, ' ')
    .trim();
  return [...line].slice(0, MAX_TITLE_CHARS).join('').trim();
}

/**
 * Titles given on the phone to sessions that are not open in a terminal: agy offers no way to rename those, and its files
 * are never written to. Such a title holds until agy itself has a new one.
 */
export class LocalTitles {
  #filePath;
  #titles = new Map(); // conversationId -> { title, agyTitleAtRename }

  constructor(filePath) {
    this.#filePath = filePath;
    try {
      for (const [id, entry] of Object.entries(JSON.parse(fs.readFileSync(filePath, 'utf8')))) {
        if (typeof entry?.title !== 'string' || !entry.title) continue;
        this.#titles.set(id, { title: entry.title, agyTitleAtRename: String(entry.agyTitleAtRename ?? '') });
      }
    } catch {
      // No session has been renamed yet
    }
  }

  /** The title that replaces `agyTitle`, or ''. */
  resolve(conversationId, agyTitle) {
    const entry = this.#titles.get(conversationId);
    return entry?.agyTitleAtRename === agyTitle ? entry.title : '';
  }

  /** The same, given what agy's database says right now: a title that agy has replaced does not come back. */
  settle(conversationId, agyTitle) {
    const title = this.resolve(conversationId, agyTitle);
    if (!title && this.#titles.has(conversationId)) this.delete(conversationId);
    return title;
  }

  /** The title as far as it is known without asking what agy says. */
  get(conversationId) {
    return this.#titles.get(conversationId)?.title ?? '';
  }

  /** The conversations whose title contains all of `terms`. */
  search(terms) {
    const wanted = terms.map(fold);
    return [...this.#titles].filter(([, { title }]) => {
      const folded = fold(title);
      return wanted.every((term) => folded.includes(term));
    }).map(([id]) => id);
  }

  /** Throws when it cannot be saved: the title would be gone after the next restart. */
  set(conversationId, title, agyTitleAtRename) {
    const before = this.#titles.get(conversationId);
    this.#titles.set(conversationId, { title, agyTitleAtRename });
    try {
      this.#save();
    } catch (err) {
      if (before) this.#titles.set(conversationId, before);
      else this.#titles.delete(conversationId);
      throw err;
    }
  }

  delete(conversationId) {
    if (!this.#titles.delete(conversationId)) return;
    try {
      this.#save();
    } catch {
      // Left behind, it is dropped again as soon as the conversation is looked at
    }
  }

  #save() {
    fs.mkdirSync(path.dirname(this.#filePath), { recursive: true, mode: 0o700 });
    const tmpPath = `${this.#filePath}.${process.pid}.tmp`;
    fs.writeFileSync(tmpPath, `${JSON.stringify(Object.fromEntries(this.#titles), null, 2)}\n`, { mode: 0o600 });
    fs.renameSync(tmpPath, this.#filePath);
  }
}
