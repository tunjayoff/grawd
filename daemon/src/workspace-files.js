import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { BoundedMap } from './bounded-map.js';
import { isInsideDirectory } from './platform.js';
import { isSecretPath, realPath, runGit, secretLocations } from './system.js';

export const MAX_RESULTS = 30;
const MAX_QUERY_CHARS = 200;
const LISTING_TTL_MS = 15_000; // Typing one name asks many times
const GIT_TIMEOUT_MS = 3000; // Shorter than for a diff: somebody is typing
const GIT_LIST_MAX_BYTES = 8 * 1024 * 1024;
const MAX_LISTED = 50_000;
const MAX_CHANGED = 500;
const WALK_MAX_DEPTH = 6;
const WALK_MAX_ENTRIES = 20_000;
const WALK_BUDGET_MS = 1500;
// Matches that turn out to be deleted, secret or outside are passed over, but not without end
const MAX_CHECKED = 2000;
const CHECKED_AT_ONCE = 50;

const listings = new BoundedMap(4); // real path of a working folder -> { at, listing: Promise<{ entries, truncated }> }
const changes = new BoundedMap(4); // the same -> { at, listing: Promise<paths> }

const toPosix = (relativePath, platform = process.platform) =>
  (platform === 'win32' ? relativePath.replaceAll('\\', '/') : relativePath);

/**
 * What names are compared by. macOS may store "ü" as two characters, and nobody types the accents of a file name on
 * purpose; Turkish has four letters i that lower case alone does not bring together.
 */
const fold = (text) => text.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replaceAll('ı', 'i');

/** `relativePath` with "/" as its separator; a folder ends with one. */
function toEntry(relativePath) {
  const isDirectory = relativePath.endsWith('/');
  const folded = fold(relativePath);
  const end = isDirectory ? folded.length - 1 : folded.length;
  return {
    path: relativePath,
    folded,
    name: folded.slice(folded.lastIndexOf('/', end - 1) + 1, end),
    depth: folded.slice(0, end).split('/').length,
  };
}

/** Git only lists files. */
function withFolders(files) {
  const folders = new Set();
  for (const file of files) {
    for (let end = file.lastIndexOf('/', file.length - 2); end > 0; end = file.lastIndexOf('/', end - 1)) {
      const folder = file.slice(0, end + 1);
      if (folders.has(folder)) break;
      folders.add(folder);
    }
  }
  return [...new Set([...folders, ...files])];
}

async function gitPaths(root, args) {
  const { stdout, truncated } = await runGit(root, args, GIT_LIST_MAX_BYTES, { timeoutMs: GIT_TIMEOUT_MS });
  // Every name ends with a zero byte, so what follows the last one is empty, or a name that was cut off
  const paths = stdout.split('\0').slice(0, -1).filter(Boolean);
  return { paths, truncated };
}

async function listWithGit(root) {
  const { paths, truncated } = await gitPaths(root, ['ls-files', '-z', '--cached', '--others', '--exclude-standard']);
  // An unmerged file is listed once for every side
  const files = [...new Set(paths)];
  return { paths: withFolders(files.slice(0, MAX_LISTED)), truncated: truncated || files.length > MAX_LISTED };
}

/** Breadth first, so that whatever a limit cuts off lies deep. Links are listed, but never followed. */
async function walk(root, maxDepth) {
  const paths = [];
  const deadline = Date.now() + WALK_BUDGET_MS;
  let folders = [''];
  let seen = 0;
  for (let depth = 1; folders.length > 0 && depth <= maxDepth; depth++) {
    const deeper = [];
    for (const folder of folders) {
      try {
        for await (const entry of await fs.promises.opendir(path.join(root, folder))) {
          if (++seen > WALK_MAX_ENTRIES || Date.now() > deadline) return { paths, truncated: true };
          if (!entry.isDirectory()) {
            paths.push(folder + entry.name);
          } else if (!entry.name.startsWith('.') && entry.name !== 'node_modules') {
            paths.push(`${folder}${entry.name}/`);
            deeper.push(`${folder}${entry.name}/`);
          }
        }
      } catch {
        // Not ours to read, or deleted since
      }
    }
    folders = deeper;
  }
  return { paths, truncated: false };
}

async function listFolder(root) {
  // Home, or a folder around it, holds everything the user has and no project
  const maxDepth = isInsideDirectory(root, realPath(os.homedir())) ? 1 : WALK_MAX_DEPTH;
  let found = { paths: [], truncated: false };
  try {
    found = await listWithGit(root);
  } catch {
    // No repository, no git, or too slow
  }
  // A folder that its repository ignores is empty for git
  if (found.paths.length === 0) found = await walk(root, maxDepth);
  return { entries: found.paths.map(toEntry), truncated: found.truncated };
}

/** The files that differ from the last commit, last touched first. */
async function listChanged(root) {
  const lists = await Promise.allSettled([
    gitPaths(root, ['ls-files', '-z', '--modified', '--others', '--exclude-standard']),
    gitPaths(root, ['diff', '--cached', '--name-only', '--relative', '--no-ext-diff', '--ignore-submodules=dirty', '-z']),
  ]);
  const files = [...new Set(lists.flatMap((list) => list.value?.paths ?? []))].slice(0, MAX_CHANGED);
  const touched = await Promise.all(files.map(async (file) => {
    const stat = await fs.promises.lstat(path.join(root, file)).catch(() => null); // Deleted
    return { file, at: stat?.mtimeMs ?? 0 };
  }));
  return touched.filter(({ at }) => at > 0).sort((a, b) => b.at - a.at).map(({ file }) => file);
}

/** Concurrent callers share one listing. */
function cached(cache, root, read) {
  const known = cache.get(root);
  if (known && Date.now() - known.at < LISTING_TTL_MS) return known.listing;
  const listing = read(root);
  cache.set(root, { at: Date.now(), listing });
  listing.catch(() => cache.delete(root));
  return listing;
}

function isSubsequence(query, text) {
  let at = -1;
  for (const char of query) {
    at = text.indexOf(char, at + 1);
    if (at < 0) return false;
  }
  return true;
}

/** How well an entry fits, 0 being best, or -1. */
function rank(query, { folded, name }) {
  // With a folder in it, the query is the beginning of a path, not of a name
  if (query.includes('/')) {
    if (folded === query) return -1; // The folder that is being looked into
    if (folded.startsWith(query)) return 0;
    if (folded.includes(`/${query}`)) return 1;
  } else {
    if (name.startsWith(query)) return 0;
    if (name.includes(query)) return 1;
  }
  if (folded.includes(query)) return 2;
  return isSubsequence(query, folded) ? 3 : -1;
}

const byPosition = (a, b) => a.depth - b.depth || a.folded.length - b.folded.length || (a.folded < b.folded ? -1 : 1);

/** All matches, best first. Among equals, what lies closest to the working folder comes first. */
export function rankEntries(query, entries) {
  const ranked = [[], [], [], []];
  for (const entry of entries) {
    const fit = rank(query, entry);
    if (fit >= 0) ranked[fit].push(entry);
  }
  return ranked.flatMap((group) => group.sort(byPosition));
}

export function normalizeQuery(query, platform = process.platform) {
  return fold(toPosix(String(query || ''), platform)).replace(/^(?:\.\/)+/, '').slice(0, MAX_QUERY_CHARS);
}

/**
 * A path inside the real folder `root` with what it is, or null: deleted, neither a file nor a folder, a link that leads
 * out of it, or a place for credentials.
 */
async function inspect(root, relativePath, secrets) {
  const target = path.resolve(root, relativePath);
  if (!isInsideDirectory(root, target) || isSecretPath(target, secrets)) return null;
  try {
    const real = await fs.promises.realpath(target);
    if (!isInsideDirectory(root, real) || isSecretPath(real, secrets)) return null;
    const stat = await fs.promises.stat(real);
    if (stat.isDirectory()) return { target, kind: 'directory' };
    return stat.isFile() ? { target, kind: 'file' } : null;
  } catch {
    return null;
  }
}

/** The real path of a working folder, or '' when it is gone. */
function findRoot(cwd) {
  try {
    const root = cwd ? realPath(cwd) : '';
    return root && fs.statSync(root).isDirectory() ? root : '';
  } catch {
    return '';
  }
}

/**
 * Files and folders below `cwd` for a name that is being typed. `cwd` must come from the session, never from the
 * client. Paths are relative and use "/"; null when the folder does not exist.
 */
export async function searchWorkspaceFiles(cwd, rawQuery, rawLimit = MAX_RESULTS) {
  const root = findRoot(cwd);
  if (!root) return null;
  const limit = Math.min(MAX_RESULTS, Math.max(1, Number.parseInt(rawLimit, 10) || MAX_RESULTS));
  const query = normalizeQuery(rawQuery);
  const { entries, truncated } = await cached(listings, root, listFolder);
  let candidates;
  if (query) {
    candidates = rankEntries(query, entries);
  } else {
    const changed = await cached(changes, root, listChanged);
    const isChanged = new Set(changed);
    const topLevel = entries.filter((entry) => entry.depth === 1 && !isChanged.has(entry.path)).sort(byPosition);
    candidates = [...changed.map((file) => ({ path: file })), ...topLevel];
  }

  const secrets = secretLocations();
  const files = [];
  const checked = Math.min(candidates.length, MAX_CHECKED);
  for (let from = 0; from < checked; from += CHECKED_AT_ONCE) {
    const batch = candidates.slice(from, Math.min(from + CHECKED_AT_ONCE, checked));
    const results = await Promise.all(batch.map((candidate) => inspect(root, candidate.path, secrets)));
    for (const [i, found] of results.entries()) {
      if (!found) continue;
      if (files.length === limit) return { files, truncated: true };
      // A link to a folder and a submodule are listed like files
      const name = batch[i].path.replace(/\/$/, '');
      files.push({ path: found.kind === 'directory' ? `${name}/` : name, kind: found.kind });
    }
  }
  return { files, truncated: truncated || candidates.length > MAX_CHECKED };
}

const MAX_MENTIONS = 20;
const MAX_WORDS_IN_PATH = 12;
const MAX_MENTION_CHARS = 1000;
const MENTION = /(?<!\S)@(?=\S)/g;
const BRACKETED = /^\[([^\]]+)\]/;
const CLOSING_PUNCTUATION = /[.,;:!?)\]}'"]+$/;

/** A path may contain spaces, and nothing marks where it ends: every length is tried, the longest first. */
function possiblePaths(rest) {
  const words = rest.split(/(\s+)/, MAX_WORDS_IN_PATH * 2 - 1);
  const paths = [];
  for (let count = words.length; count > 0; count -= 2) {
    const candidate = words.slice(0, count).join('');
    paths.push(candidate, candidate.replace(CLOSING_PUNCTUATION, ''));
  }
  return paths;
}

/**
 * The files and folders in `cwd` that `text` mentions as "@src/a.txt" or "@src/", as links for `agy acp`: unlike the
 * terminal, it does not look for them itself. A folder needs its "/", as in the terminal.
 */
export async function findMentionedFiles(cwd, text) {
  if (!text.includes('@')) return [];
  const root = findRoot(cwd);
  if (!root) return [];
  const secrets = secretLocations();
  const links = new Map();
  for (const { index } of text.matchAll(MENTION).take(MAX_MENTIONS)) {
    const [rest] = text.slice(index + 1, index + 1 + MAX_MENTION_CHARS).split('\n', 1);
    const bracketed = rest.match(BRACKETED)?.[1];
    for (const candidate of bracketed ? [bracketed] : possiblePaths(rest)) {
      const name = toPosix(candidate).replace(/^\.\//, '');
      // Written in a roundabout way, it could not be recognized in the transcript again
      if (!name || path.isAbsolute(name) || path.posix.normalize(name) !== name) continue;
      const found = await inspect(root, name, secrets);
      if (!found || found.target === root || (found.kind === 'directory' && !name.endsWith('/'))) continue;
      links.set(found.target, { uri: pathToFileURL(found.target).href, name });
      break;
    }
  }
  return [...links.values()];
}
