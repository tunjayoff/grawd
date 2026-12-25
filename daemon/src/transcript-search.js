import fs from 'node:fs';
import { fold } from './fold.js';
import { readLinesBefore } from './jsonl-reader.js';
import { openTranscriptsForSearch } from './store.js';

const MAX_QUERY_CHARS = 200;
const DEFAULT_MATCHES = 100;
const MAX_MATCHES = 200;
const CHUNK_BYTES = 256 * 1024; // Read and compared at once, while everybody else waits
const SNIPPET_BEFORE = 40;
const SNIPPET_CHARS = 160;

const collapse = (text) => text.replace(/\s+/g, ' ').trim();
const toComparable = (text) => fold(collapse(text));

const nextTurn = () => new Promise((resolve) => { setImmediate(resolve); });

/** The surroundings of the first place where `wanted` occurs. Folding changes the length of a text, so it is done sign by sign. */
function snippetOf(text, wanted) {
  const shown = collapse(text);
  let folded = '';
  const origins = []; // For each character of `folded`, where it comes from in `shown`
  let at = 0;
  for (const sign of shown) {
    const part = fold(sign);
    for (let i = 0; i < part.length; i++) origins.push(at);
    folded += part;
    at += sign.length;
  }
  const hit = origins[folded.indexOf(wanted)] ?? 0;
  const start = hit <= SNIPPET_BEFORE ? 0 : hit - SNIPPET_BEFORE;
  const end = Math.min(shown.length, start + SNIPPET_CHARS);
  // Half of a sign that takes two characters may be left at either edge
  const cut = shown.slice(start, end).replace(/^[\udc00-\udfff]|[\ud800-\udbff]$/g, '');
  return `${start > 0 ? '…' : ''}${cut}${end < shown.length ? '…' : ''}`;
}

/** Calls `onLine` for every line before `end`, the last one first, until it returns false. */
async function readBackwards(filePath, end, isCancelled, onLine) {
  for (let position = end; position > 0;) {
    const lines = readLinesBefore(filePath, position, { maxBytes: CHUNK_BYTES });
    for (const { text, offset } of lines.reverse()) if (onLine(text, offset) === false) return;
    position = lines.at(-1)?.offset ?? 0; // They are reversed
    await nextTurn();
    if (isCancelled()) return;
  }
}

/** Up to `max` matches in one transcript, the newest first. */
async function searchPart(part, wanted, max, isCancelled) {
  const contains = (text) => toComparable(text).includes(wanted);
  const found = []; // { offset, message }
  const cutOff = new Map(); // key -> { offset, message } of the messages whose text goes on elsewhere
  await readBackwards(part.filePath, part.end, isCancelled, (line, offset) => {
    const message = part.read(line, offset);
    if (message?.key) cutOff.set(message.key, { offset, message });
    else if (message && contains(message.text)) found.push({ offset, message });
    return found.length < max;
  });
  if (cutOff.size > 0) {
    const { size = 0 } = fs.statSync(part.fullPath, { throwIfNoEntry: false }) ?? {};
    await readBackwards(part.fullPath, size, isCancelled, (line) => {
      const full = part.readFull(line);
      const match = full && cutOff.get(full.key);
      if (!match) return true;
      match.message.text = full.text;
      match.isComplete = true;
      return [...cutOff.values()].some(({ isComplete }) => !isComplete);
    });
    found.push(...[...cutOff.values()].filter(({ message }) => contains(message.text)));
    found.sort((a, b) => b.offset - a.offset);
  }
  return found.slice(0, max).map(({ message }) => message);
}

/**
 * The messages of a conversation as it is now that contain `query`, in their order. Nothing in it has a special meaning;
 * case, accents and the kind of white space make no difference. Of more than `limit` matches, the latest are returned.
 */
export async function searchTranscript(conversationId, query, { limit, isRunning = null, isCancelled = () => false } = {}) {
  const max = Math.min(Math.max(Math.trunc(Number(limit)) || DEFAULT_MATCHES, 1), MAX_MATCHES);
  const wanted = toComparable(String(query ?? '').slice(0, MAX_QUERY_CHARS));
  if (!wanted) return { matches: [], truncated: false };
  const found = [];
  for (const part of await openTranscriptsForSearch(conversationId, { isRunning })) {
    if (found.length > max || isCancelled()) break;
    found.push(...await searchPart(part, wanted, max + 1 - found.length, isCancelled));
  }
  const matches = found.slice(0, max).reverse().map(({ id, role, text, createdAt }) => (
    { messageId: id, role, snippet: snippetOf(text, wanted), createdAt }
  ));
  return { matches, truncated: found.length > max };
}
