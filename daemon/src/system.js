import { execFile, execFileSync, spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { promisify } from 'node:util';
import { BoundedMap } from './bounded-map.js';
import { AGY_BRAIN_DIR } from './config.js';
import { HttpError } from './errors.js';
import {
  fileUriToPath, isInsideDirectory, isValidFolderName, isWindows, resolveAgyBinary,
} from './platform.js';
import { isConversationId } from './ids.js';

const execFilePromise = promisify(execFile);

// windowsHide: the daemon has no console on Windows, so every child would otherwise flash a window
function execFileAsync(file, args, options) {
  return execFilePromise(file, args, { windowsHide: true, ...options });
}

let cachedModels = null;
let cachedModelsAt = 0;
let cachedUsage = null;
let cachedUsageAt = 0;

const MODELS_TTL_MS = 10 * 60 * 1000;
const USAGE_TTL_MS = 60 * 1000;

// macOS: VPN tunnels, VM networks and peer-to-peer Wi-Fi are not reachable from the phone's LAN
const DARWIN_NON_LAN_IFACE = /^(utun|ipsec|ppp|vmenet|vmnet|feth|awdl|llw|ap|anpi)\d/;
const DARWIN_VM_IFACE = /^(vmenet|vmnet|feth)\d/;

export function parseBridgeMembers(ifconfigOutput) {
  return [...ifconfigOutput.matchAll(/^\s*member:\s*(\S+)/gm)].map((m) => m[1]);
}

function readBridgeMembers(name) {
  try {
    return parseBridgeMembers(execFileSync('/sbin/ifconfig', [name], {
      encoding: 'utf8', timeout: 1000, stdio: ['ignore', 'pipe', 'ignore'],
    }));
  } catch {
    return [];
  }
}

// macOS uses bridgeN both for Internet Sharing and for VM networks, whose subnet is configurable.
// Their members tell them apart: Internet Sharing bridges a real interface, a VM network only virtual ones.
function isSharedBridge(name, getMembers) {
  return getMembers(name).some((member) => !DARWIN_VM_IFACE.test(member));
}

// Hypervisor/WSL switches the phone can never reach. A Hyper-V *external* switch ("vEthernet (<name>)")
// carries the real LAN address, so other vEthernet adapters are only used when nothing better exists.
const WINDOWS_VIRTUAL_ADAPTER = /virtualbox|vmware|loopback|bluetooth|vethernet \((?:wsl|default switch|nat|docker)/i;

export function getNetworkEndpoints(
  port,
  ifaces = os.networkInterfaces(),
  platform = process.platform,
  getMembers = readBridgeMembers,
) {
  let lan = null;
  let tailscale = null;
  let lanFallback = null;
  let shared = null; // the network this Mac offers through Internet Sharing

  for (const [name, addrs] of Object.entries(ifaces)) {
    if (!addrs) continue;
    for (const addr of addrs) {
      if (addr.family !== 'IPv4' || addr.internal) continue;
      if (name.toLowerCase().startsWith('tailscale') || addr.address.startsWith('100.')) {
        tailscale = `https://${addr.address}:${port}`;
      } else if (platform === 'win32' && (WINDOWS_VIRTUAL_ADAPTER.test(name) || addr.address.startsWith('169.254.'))) {
        continue;
      } else if (platform === 'win32' && /^vethernet/i.test(name)) {
        lanFallback ??= `https://${addr.address}:${port}`;
      } else if (platform === 'darwin' && /^bridge\d/.test(name)) {
        if (!shared && !addr.address.startsWith('169.254.') && isSharedBridge(name, getMembers)) {
          shared = `https://${addr.address}:${port}`;
        }
      } else if (
        !name.startsWith('docker') &&
        !name.startsWith('br-') &&
        !name.startsWith('veth') &&
        !(platform === 'darwin' && (DARWIN_NON_LAN_IFACE.test(name) || addr.address.startsWith('169.254.'))) &&
        !lan
      ) {
        lan = `https://${addr.address}:${port}`;
      }
    }
  }

  lan ??= lanFallback;
  const usb = `https://127.0.0.1:${port}`;
  return {
    lan: lan || shared,
    tailscale,
    usb,
    ordered: [lan, shared, tailscale, usb].filter(Boolean),
  };
}

let refreshingModels = false;
let refreshingUsage = false;
let refreshingVersion = false;
let cachedVersion = '';
let cachedVersionAt = 0;

/** The version of the installed agy, or '' until it is known. */
export function getAgyVersion(force = false) {
  if ((force || Date.now() - cachedVersionAt >= MODELS_TTL_MS) && !refreshingVersion) {
    refreshingVersion = true;
    execFileAsync(resolveAgyBinary(), ['--version'], { timeout: 15_000 })
      .then(({ stdout }) => { cachedVersion = stdout.match(/\d+\.\d+\.\d+/)?.[0] ?? ''; })
      .catch(() => {})
      .finally(() => {
        cachedVersionAt = Date.now();
        refreshingVersion = false;
      });
  }
  return cachedVersion;
}

export function getAgyModels(force = false) {
  const stale = !cachedModels || Date.now() - cachedModelsAt >= MODELS_TTL_MS;
  if ((force || stale) && !refreshingModels) {
    refreshingModels = true;
    execFileAsync(resolveAgyBinary(), ['models'], { timeout: 15_000 })
      .then(({ stdout }) => {
        const models = stdout
          .replace(/\r[^\n]*\r/g, '\n')
          .split('\n')
          .map((line) => line.trim())
          .filter((line) => line && !line.includes('Fetching'))
          .map((line) => {
            const match = line.match(/^(\S+)\s+(.+)$/);
            if (!match) return null;
            return { modelId: match[1], name: match[2].trim() };
          })
          .filter(Boolean);
        if (models.length > 0) {
          cachedModels = models;
          cachedModelsAt = Date.now();
        }
      })
      .catch(() => {})
      .finally(() => {
        refreshingModels = false;
      });
  }
  return cachedModels || [];
}

let usageRefreshPromise = null;

function runUsageRefresh() {
  if (usageRefreshPromise) return usageRefreshPromise;
  refreshingUsage = true;
  usageRefreshPromise = execFileAsync(resolveAgyBinary(), ['usage'], { timeout: 15_000 })
    .then(({ stdout }) => {
      const items = stdout
        .split('\n')
        .map((line) => line.trim())
        .filter(Boolean)
        .map((line) => {
          const parts = line.split('\t').map((p) => p.trim());
          if (parts.length < 3) return null;
          const pct = Number.parseInt(parts[2].replace('%', ''), 10);
          return {
            group: parts[0],
            window: parts[1],
            remainingPercent: Number.isNaN(pct) ? 0 : pct,
            resetAt: parts[3] || '',
          };
        })
        .filter(Boolean);
      cachedUsage = { items, fetchedAt: new Date().toISOString() };
      cachedUsageAt = Date.now();
      return cachedUsage;
    })
    .catch(() => cachedUsage || { items: [], fetchedAt: new Date().toISOString() })
    .finally(() => {
      refreshingUsage = false;
      usageRefreshPromise = null;
    });
  return usageRefreshPromise;
}

export function getAgyUsage(force = false) {
  const stale = !cachedUsage || Date.now() - cachedUsageAt >= USAGE_TTL_MS;
  if ((force || stale) && !refreshingUsage) {
    runUsageRefresh();
  }
  return cachedUsage || { items: [], fetchedAt: new Date().toISOString() };
}

export async function getAgyUsageFresh() {
  return runUsageRefresh();
}

export function warmSystemCaches() {
  getAgyModels(true);
  getAgyUsage(true);
  getAgyVersion(true);
}

/** Takes away what agy keeps in its folder "brain": the transcripts, artifacts, uploaded images and logs of a conversation. */
async function removeBrain(conversationId) {
  const target = path.join(AGY_BRAIN_DIR, conversationId);
  if (!isConversationId(conversationId) || !isInsideDirectory(AGY_BRAIN_DIR, target)) return;
  await fs.promises.rm(target, { recursive: true, force: true, maxRetries: 3 });
}

/**
 * Deletes a conversation for good. agy deletes its subagents along with it, but of all of them it leaves the files in
 * "brain" behind, so `subagentIds` has to be asked for beforehand.
 */
export async function deleteConversation(conversationId, subagentIds = []) {
  if (!isConversationId(conversationId)) throw new HttpError(400, 'Invalid conversation ID');
  await execFileAsync(resolveAgyBinary(), ['conversations', 'clean', '--yes', conversationId], { timeout: 20_000 });
  for (const id of [conversationId, ...subagentIds]) await removeBrain(id);
}

const GIT_TIMEOUT_MS = 8000;
const GIT_STATUS_MAX_BYTES = 4 * 1024 * 1024;
const GIT_DIFF_MAX_BYTES = 80_000;
const MAX_LISTED_FILES = 100;

// Looking at a repository must not run what its own configuration names: a monitor, a hook or a transport
const GIT_SAFE_CONFIG = ['core.fsmonitor=false', `core.hooksPath=${os.devNull}`];
// Without it a diff shows "\303\274" instead of "ü" in file names
const GIT_OUTPUT_CONFIG = ['core.quotePath=false'];
const GIT_SAFE_ENV = { GIT_ALLOW_PROTOCOL: '' };
// A submodule brings a configuration of its own; only its commit is compared
const SKIP_SUBMODULE_FILES = '--ignore-submodules=dirty';
const GIT_USER_SCOPES = new Set(['system', 'global', 'command']);

/**
 * Overrides for the content filters and hooks a repository configures itself, included files and worktree
 * settings among them. A filter goes back to what the user configured, such as git-lfs, or to nothing at all.
 */
export function configOverrides(configOutput) {
  const fields = configOutput.split('\0');
  const usersOwn = new Map();
  const overrides = new Map();
  for (let i = 0; i + 1 < fields.length; i += 2) {
    const [key] = fields[i + 1].split('\n', 1);
    const section = key.slice(0, key.lastIndexOf('.'));
    if (GIT_USER_SCOPES.has(fields[i])) usersOwn.set(key, fields[i + 1] === key ? 'true' : fields[i + 1].slice(key.length + 1));
    else if (section.startsWith('hook.')) overrides.set(`${section}.enabled`, 'false');
    else if (/\.(?:clean|process)$/.test(key)) overrides.set(key, '');
    else if (key.endsWith('.required')) overrides.set(key, 'false');
  }
  return [...overrides].map(([key, disabled]) => {
    // `-c` ends the name at the first "=", so this one could not be overridden
    if (key.includes('=')) throw new Error(`unsupported configuration name: ${key}`);
    return `${key}=${key.startsWith('filter.') ? usersOwn.get(key) ?? disabled : disabled}`;
  });
}

async function readConfigOverrides(cwd, timeoutMs) {
  const args = ['config', '-z', '--show-scope', '--get-regexp', '^(filter|hook)\\..*\\.'];
  const { stdout, truncated } = await spawnGit(cwd, args, GIT_STATUS_MAX_BYTES, { emptyExitCode: 1, timeoutMs });
  if (truncated) throw new Error('too much git configuration to check');
  return configOverrides(stdout);
}

/** Runs git without letting the repository choose any command to execute. */
export async function runGit(cwd, args, maxBytes, { timeoutMs = GIT_TIMEOUT_MS } = {}) {
  const config = [...GIT_SAFE_CONFIG, ...GIT_OUTPUT_CONFIG, ...await readConfigOverrides(cwd, timeoutMs)];
  return spawnGit(cwd, [...config.flatMap((entry) => ['-c', entry]), ...args], maxBytes, { timeoutMs });
}

/** Keeps at most `maxBytes` of output, so an oversized result is cut instead of lost. */
function spawnGit(cwd, args, maxBytes, { emptyExitCode = 0, timeoutMs = GIT_TIMEOUT_MS } = {}) {
  return new Promise((resolve, reject) => {
    // The agent and the user run git here too; a viewer must never take the index lock
    const proc = spawn('git', ['--no-optional-locks', ...args], {
      cwd,
      env: { ...process.env, ...GIT_SAFE_ENV },
      timeout: timeoutMs,
      stdio: ['ignore', 'pipe', 'ignore'],
      windowsHide: true,
    });
    const chunks = [];
    let total = 0;
    proc.stdout.on('data', (chunk) => {
      total += chunk.length;
      chunks.push(chunk);
      if (total > maxBytes) proc.kill();
    });
    proc.on('error', reject);
    proc.on('close', (code) => {
      const truncated = total > maxBytes;
      if (code !== 0 && code !== emptyExitCode && !truncated) {
        reject(new Error(`git ${args.join(' ')} failed (${code})`));
        return;
      }
      resolve({ stdout: Buffer.concat(chunks).subarray(0, maxBytes).toString('utf8'), truncated });
    });
  });
}

// How many space-separated fields precede the path in each kind of porcelain v2 entry
const GIT_FIELDS_BEFORE_PATH = { 1: 8, 2: 9, u: 10 };

/** Parses `git status --porcelain=v2 --branch -z`; unlike the line format it never escapes or quotes file names. */
export function parseGitStatus(output) {
  const entries = output.split('\0');
  const files = [];
  let branch = 'HEAD';
  for (let i = 0; i < entries.length; i++) {
    const entry = entries[i];
    const kind = entry[0];
    if (kind === '#') {
      const head = entry.match(/^# branch\.head (.+)$/)?.[1];
      if (head && head !== '(detached)') branch = head;
    } else if (kind === '?') {
      files.push({ status: '??', path: entry.slice(2) });
    } else if (GIT_FIELDS_BEFORE_PATH[kind]) {
      const fields = entry.split(' ');
      files.push({ status: fields[1].replaceAll('.', ''), path: fields.slice(GIT_FIELDS_BEFORE_PATH[kind]).join(' ') });
      // Renames and copies are followed by their original path
      if (kind === '2') i++;
    }
  }
  return { branch, files };
}

const gitSummaryCache = new BoundedMap(32); // cwd -> { ts, data }
const gitSummaryInFlight = new Map(); // cwd -> Promise<summary>
const GIT_SUMMARY_TTL_MS = 5000;
// Older than this, an outdated answer is worse than a short wait
const GIT_SUMMARY_MAX_STALE_MS = 60_000;

/**
 * A summary past its TTL is still returned at once while a new one is fetched for the next caller.
 * `fresh` waits for that new one instead.
 */
export async function getGitSummary(cwd, { fresh = false } = {}) {
  if (!cwd || !fs.existsSync(cwd)) return { isRepo: false };
  const cached = gitSummaryCache.get(cwd);
  const age = cached ? Date.now() - cached.ts : Infinity;
  if (age < GIT_SUMMARY_TTL_MS) return cached.data;
  const refresh = refreshGitSummary(cwd);
  return !fresh && age < GIT_SUMMARY_MAX_STALE_MS ? cached.data : refresh;
}

/** Concurrent callers share one `git status`. Never rejects. */
function refreshGitSummary(cwd) {
  let refresh = gitSummaryInFlight.get(cwd);
  if (!refresh) {
    refresh = readGitSummary(cwd).finally(() => gitSummaryInFlight.delete(cwd));
    gitSummaryInFlight.set(cwd, refresh);
  }
  return refresh;
}

async function readGitSummary(cwd) {
  try {
    // Counting commits ahead of the upstream can take long in a large repository and is not shown anywhere
    const args = ['status', '--porcelain=v2', '--branch', '--no-ahead-behind', SKIP_SUBMODULE_FILES, '-z'];
    const { branch, files } = parseGitStatus((await runGit(cwd, args, GIT_STATUS_MAX_BYTES)).stdout);
    const data = {
      isRepo: true,
      branch,
      dirty: files.length > 0,
      changedCount: files.length,
      files: files.slice(0, MAX_LISTED_FILES),
    };
    gitSummaryCache.set(cwd, { ts: Date.now(), data });
    return data;
  } catch {
    gitSummaryCache.delete(cwd);
    return { isRepo: false };
  }
}

/** Every uncommitted change, staged or not, compared with the last commit. */
export async function getGitDiff(cwd, filePath = '') {
  if (!cwd || !fs.existsSync(cwd)) return { diff: '' };
  // Status paths are relative to the repository root even when the session runs in a subfolder
  const pathspec = filePath ? ['--', `:(top,literal)${filePath}`] : [];
  const diff = (...args) => runGit(
    cwd,
    ['diff', '--no-color', '--no-ext-diff', '--no-textconv', SKIP_SUBMODULE_FILES, '--submodule=short', ...args, ...pathspec],
    GIT_DIFF_MAX_BYTES,
  );
  const results = [];
  try {
    results.push(await diff('HEAD'));
  } catch {
    // Without a first commit there is no HEAD to compare with
    for (const args of [['--cached'], []]) {
      try {
        results.push(await diff(...args));
      } catch {
        return { diff: '' };
      }
    }
  }
  const text = results.map((r) => r.stdout).join('');
  return { diff: results.some((r) => r.truncated) ? `${text}\n… (diff truncated)` : text };
}

// The native variant also returns the real spelling where file names ignore case, or have 8.3 aliases
export const realPath = (target) => fs.realpathSync.native(target);

/** Resolves symlinks before comparing, so a link inside the home directory cannot lead out of it. */
/**
 * The real path of `target` and the folder that makes it accessible: home, or the working folder of a session,
 * where the agent reads and writes anyway. `sessionFolders` is a function, because only few paths need the answer.
 */
function resolveAccessible(target, sessionFolders) {
  const home = realPath(os.homedir());
  const real = realPath(target);
  if (isInsideDirectory(home, real)) return { real, root: home };
  for (const folder of sessionFolders()) {
    let root;
    try {
      root = realPath(folder);
    } catch {
      continue; // Deleted since
    }
    // A session in "/" or "/home" is no reason to show the whole computer
    if (isInsideDirectory(root, real) && !isInsideDirectory(root, home)) return { real, root };
  }
  throw new HttpError(403, 'This is outside the home folder and the folders of your sessions.', { code: 'outside_accessible_folders' });
}

export function browseDirectories(targetPath, sessionFolders = () => []) {
  const home = realPath(os.homedir());
  const requested = path.resolve(targetPath || home);
  if (!fs.statSync(requested, { throwIfNoEntry: false })?.isDirectory()) {
    throw new HttpError(404, 'Directory not found');
  }
  const { real: resolved, root } = resolveAccessible(requested, sessionFolders);
  const entries = fs.readdirSync(resolved, { withFileTypes: true })
    .filter((d) => d.isDirectory() && !d.name.startsWith('.') && !(isWindows && d.name === 'AppData'))
    .map((d) => {
      const fullPath = path.join(resolved, d.name);
      return {
        name: d.name,
        path: fullPath,
        isGitRepo: fs.existsSync(path.join(fullPath, '.git')),
      };
    })
    .sort((a, b) => Number(b.isGitRepo) - Number(a.isGitRepo) || a.name.localeCompare(b.name));

  return {
    home,
    current: resolved,
    parent: path.relative(root, resolved) === '' ? null : path.dirname(resolved),
    entries,
  };
}

export async function createDirectory(parentPath, rawName, { gitInit = false, sessionFolders = () => [] } = {}) {
  const requested = path.resolve(parentPath || os.homedir());
  if (!fs.statSync(requested, { throwIfNoEntry: false })?.isDirectory()) {
    throw new HttpError(404, 'Parent directory not found');
  }
  const { real: parent } = resolveAccessible(requested, sessionFolders);
  const name = String(rawName || '').trim();
  if (!isValidFolderName(name)) {
    throw new HttpError(400, 'Invalid folder name');
  }
  const target = path.join(parent, name);
  if (fs.existsSync(target)) throw new HttpError(409, `Folder "${name}" already exists`);
  fs.mkdirSync(target, { recursive: false });
  let isGitRepo = false;
  if (gitInit) {
    try {
      await execFileAsync('git', ['init'], { cwd: target, timeout: 8000 });
      isGitRepo = fs.existsSync(path.join(target, '.git'));
    } catch {
      // Keep created folder even if git init fails
    }
  }
  return {
    path: target,
    name,
    isGitRepo,
    listing: browseDirectories(target, sessionFolders),
  };
}

const MIME_BY_EXT = {
  '.wav': 'audio/wav',
  '.mp3': 'audio/mpeg',
  '.ogg': 'audio/ogg',
  '.flac': 'audio/flac',
  '.m4a': 'audio/mp4',
  '.aac': 'audio/aac',
  '.mp4': 'video/mp4',
  '.webm': 'video/webm',
  '.mov': 'video/quicktime',
  '.mkv': 'video/x-matroska',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.gif': 'image/gif',
  '.pdf': 'application/pdf',
  '.md': 'text/markdown; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.txt': 'text/plain; charset=utf-8',
  '.log': 'text/plain; charset=utf-8',
  '.csv': 'text/csv; charset=utf-8',
  '.py': 'text/plain; charset=utf-8',
  '.rs': 'text/plain; charset=utf-8',
  '.kt': 'text/plain; charset=utf-8',
  '.kts': 'text/plain; charset=utf-8',
  '.js': 'text/plain; charset=utf-8',
  '.ts': 'text/plain; charset=utf-8',
  '.tsx': 'text/plain; charset=utf-8',
  '.sh': 'text/plain; charset=utf-8',
  '.toml': 'text/plain; charset=utf-8',
  '.yaml': 'text/plain; charset=utf-8',
  '.yml': 'text/plain; charset=utf-8',
  '.xml': 'text/plain; charset=utf-8',
  '.html': 'text/plain; charset=utf-8',
  '.css': 'text/plain; charset=utf-8',
};

// A preview screen has no reason to show credentials, even to an authenticated phone
const SECRET_HOME_PATHS = [
  '.ssh', '.gnupg', '.aws', '.azure', '.kube', '.docker', '.password-store', '.netrc', '.git-credentials',
  '.npmrc', '.pypirc', '.cargo/credentials', '.cargo/credentials.toml', '.local/share/keyrings',
  '.config/grawd', '.config/gh', '.config/gcloud', '.config/rclone',
  '.mozilla', '.thunderbird', '.config/mozilla', '.config/google-chrome', '.config/chromium', '.config/BraveSoftware',
  '.config/microsoft-edge', '.config/vivaldi', '.config/opera',
  // Data of snap and Flatpak apps, browser profiles included
  'snap', '.var/app',
  '.gemini/oauth_creds.json', '.gemini/antigravity-cli/antigravity-oauth-token-unified',
  // macOS
  'Library/Keychains', 'Library/Cookies', 'Library/Application Support/Google/Chrome',
  'Library/Application Support/Chromium', 'Library/Application Support/BraveSoftware',
  'Library/Application Support/Firefox',
  // Windows
  'AppData/Roaming/Microsoft/Credentials', 'AppData/Local/Microsoft/Credentials', 'AppData/Local/Microsoft/Vault',
  'AppData/Roaming/Microsoft/Protect', 'AppData/Roaming/gcloud', 'AppData/Roaming/GitHub CLI',
  'AppData/Roaming/Mozilla', 'AppData/Local/Google/Chrome', 'AppData/Local/Microsoft/Edge',
  'AppData/Local/BraveSoftware',
];

// Ignoring case everywhere is the safe side: macOS and Windows do so for file names
const comparable = (resolvedPath) => resolvedPath.normalize('NFC').toLowerCase();

/**
 * Where credentials are kept, for `isSecretPath`: look it up once to check many paths. A secret folder is often a link
 * itself, for example into a dotfiles repository; both places count.
 */
export function secretLocations() {
  const home = realPath(os.homedir());
  return SECRET_HOME_PATHS.flatMap((secret) => {
    const location = path.join(home, secret);
    try {
      return [location, realPath(location)];
    } catch {
      return [location]; // Does not exist
    }
  }).map(comparable);
}

/** `resolvedPath` has to be absolute and normalized. */
export function isSecretPath(resolvedPath, locations = secretLocations()) {
  const target = comparable(resolvedPath);
  return locations.some((secret) => target.startsWith(secret) && (target.length === secret.length || target[secret.length] === path.sep));
}

/** The existing file or folder a link points to, or ''. */
function findLinkedFile(rawPath, cwd) {
  const link = rawPath.trim();
  // `#` may be part of a name ("C#") or start an anchor such as #L10-L20
  const withoutAnchor = link.includes('#') ? [link.slice(0, link.lastIndexOf('#'))] : [];
  const home = os.homedir();
  // As it is first: a name may end in a space
  for (const variant of [rawPath, link, ...withoutAnchor]) {
    let cleaned = fileUriToPath(variant);
    if (cleaned.startsWith('~/') || (isWindows && cleaned.startsWith('~\\'))) cleaned = path.join(home, cleaned.slice(2));
    const candidate = path.isAbsolute(cleaned)
      ? path.resolve(cleaned)
      : path.resolve(cwd && fs.existsSync(cwd) ? cwd : home, cleaned);
    if (fs.existsSync(candidate)) return candidate;
  }
  return '';
}

/** What a link leads to, if the phone may see it. Null when there is nothing. */
function locateUserPath(rawPath, cwd, sessionFolders) {
  if (!rawPath || typeof rawPath !== 'string') return null;
  const candidate = findLinkedFile(rawPath, cwd);
  if (!candidate) return null;
  const { real: resolvedPath } = resolveAccessible(candidate, sessionFolders);
  if (isSecretPath(resolvedPath)) {
    throw new HttpError(403, 'This file holds credentials and cannot be previewed.', { code: 'file_is_secret' });
  }
  return { candidate, resolvedPath, stat: fs.statSync(resolvedPath) };
}

function describeType(name) {
  const ext = path.extname(name).toLowerCase();
  const mimeType = MIME_BY_EXT[ext] || 'application/octet-stream';
  const isText = mimeType.startsWith('text/') || mimeType.startsWith('application/json');
  const kind = mimeType.match(/^(audio|video|image)\//)?.[1] ?? (isText ? 'text' : 'other');
  return { ext, mimeType, kind };
}

const describeFile = ({ candidate, resolvedPath, stat }) => ({
  resolvedPath, name: path.basename(candidate), size: stat.size, ...describeType(candidate),
});

/** Null for anything but a regular file, folders included. */
export function resolveSafeUserFile(rawPath, cwd = '', sessionFolders = () => []) {
  const located = locateUserPath(rawPath, cwd, sessionFolders);
  return located?.stat.isFile() ? describeFile(located) : null;
}

const MAX_FOLDER_ENTRIES = 250;
const byName = new Intl.Collator('en', { numeric: true, sensitivity: 'base' });

/** What is in a folder that the phone may see, folders first. Whatever it may not see is left out without a word. */
function listFolder(folder, sessionFolders) {
  const secrets = secretLocations();
  let knownFolders;
  const foldersOnce = () => (knownFolders ??= sessionFolders());

  const describe = (dirent) => {
    const fullPath = path.join(folder, dirent.name);
    try {
      // Only a link can lead out of a folder that is accessible itself
      const real = dirent.isSymbolicLink() ? resolveAccessible(fullPath, foldersOnce).real : fullPath;
      if (isSecretPath(real, secrets)) return null;
      const stat = fs.statSync(real);
      if (stat.isDirectory()) return { name: dirent.name, path: fullPath, isDirectory: true, size: 0, ext: '', kind: 'directory' };
      if (!stat.isFile()) return null;
      const { ext, kind } = describeType(dirent.name);
      return { name: dirent.name, path: fullPath, isDirectory: false, size: stat.size, ext, kind };
    } catch {
      return null; // A broken link, one that leads out, or deleted meanwhile
    }
  };
  const leadsToFolder = (dirent) => {
    if (!dirent.isSymbolicLink()) return dirent.isDirectory();
    try {
      return fs.statSync(path.join(folder, dirent.name)).isDirectory();
    } catch {
      return false;
    }
  };

  // Sorted before anything else is read, so that a folder with 100,000 files does not have to be read in full
  const sorted = fs.readdirSync(folder, { withFileTypes: true })
    .map((dirent) => ({ dirent, isDirectory: leadsToFolder(dirent) }))
    .sort((a, b) => Number(b.isDirectory) - Number(a.isDirectory)
      || byName.compare(a.dirent.name, b.dirent.name) || (a.dirent.name < b.dirent.name ? -1 : 1));
  const entries = [];
  for (const { dirent } of sorted) {
    const entry = describe(dirent);
    if (!entry) continue;
    if (entries.length === MAX_FOLDER_ENTRIES) return { entries, truncated: true };
    entries.push(entry);
  }
  return { entries, truncated: false };
}

/** Like `resolveSafeUserFile`, but a folder is described by what is in it. */
export function describeSafeUserPath(rawPath, cwd = '', sessionFolders = () => []) {
  const located = locateUserPath(rawPath, cwd, sessionFolders);
  if (located?.stat.isFile()) return describeFile(located);
  if (!located?.stat.isDirectory()) return null;
  const { candidate, resolvedPath } = located;
  return {
    resolvedPath,
    name: path.basename(candidate) || resolvedPath,
    ext: '',
    size: 0,
    mimeType: 'inode/directory',
    kind: 'directory',
    ...listFolder(resolvedPath, sessionFolders),
  };
}

let cachedCustomizations = null;
let cachedCustomizationsAt = 0;
const CUSTOMIZATIONS_TTL_MS = 60_000;

export function getCustomizationsSummary() {
  if (cachedCustomizations && Date.now() - cachedCustomizationsAt < CUSTOMIZATIONS_TTL_MS) {
    return cachedCustomizations;
  }
  const home = os.homedir();
  const skills = [];
  const skillRoots = [
    path.join(home, '.gemini', 'config', 'skills'),
    path.join(home, '.agents', 'skills'),
    path.join(home, '.gemini', 'antigravity-cli', 'skills'),
  ];
  const seenSkills = new Set();
  for (const root of skillRoots) {
    if (!fs.existsSync(root)) continue;
    try {
      for (const entry of fs.readdirSync(root, { withFileTypes: true })) {
        if (!entry.isDirectory() || entry.name.startsWith('.') || seenSkills.has(entry.name)) continue;
        if (fs.existsSync(path.join(root, entry.name, 'SKILL.md'))) {
          seenSkills.add(entry.name);
          skills.push({ name: entry.name, path: path.join(root, entry.name, 'SKILL.md') });
        }
      }
    } catch {
      // Ignore
    }
  }

  const mcpServers = [];
  const seenMcp = new Set();
  const mcpPaths = [
    path.join(home, '.gemini', 'config', 'mcp_config.json'),
    path.join(home, '.gemini', 'antigravity-cli', 'mcp', 'mcp_config.json'),
    path.join(home, '.gemini', 'antigravity', 'mcp_config.json'),
  ];
  for (const mp of mcpPaths) {
    if (!fs.existsSync(mp)) continue;
    try {
      const cfg = JSON.parse(fs.readFileSync(mp, 'utf8'));
      const servers = cfg.mcpServers || {};
      for (const [name, info] of Object.entries(servers)) {
        if (seenMcp.has(name)) continue;
        seenMcp.add(name);
        mcpServers.push({
          name,
          disabled: Boolean(info?.disabled),
          transport: info?.serverUrl || info?.url ? 'http' : 'stdio',
        });
      }
    } catch {
      // Ignore
    }
  }

  cachedCustomizations = {
    skills: skills.sort((a, b) => a.name.localeCompare(b.name)),
    mcpServers,
  };
  cachedCustomizationsAt = Date.now();
  return cachedCustomizations;
}

/** Suggested on the phone. It shows its own sheet for those of SHEET_COMMANDS; TERMINAL_ONLY_COMMANDS must not be here. */
const BUILTIN_SLASH_COMMANDS = [
  { name: 'compact', description: 'Compact conversation history to free up context window' },
  { name: 'plan', description: 'Plan carefully step by step before executing' },
  { name: 'goal', description: 'Run thoroughly until the specified goal is completely finished' },
  { name: 'grill-me', description: 'Interview me to align on design decisions and a plan' },
  { name: 'boost', description: 'Deep reasoning, strategic planning, and rigorous verification' },
  { name: 'teamwork', description: 'Invoke a team of agents to tackle large projects' },
  { name: 'swarm', description: 'Run parallel agents collaborating on a shared message board' },
  { name: 'schedule', description: 'Run an instruction on a recurring schedule or one-time timer' },
  { name: 'browser', description: 'Invoke a browser agent for web tasks' },
  { name: 'learn', description: 'Capture reusable skills or rules from recent work' },
  { name: 'usage', description: 'Show session token usage and account quota' },
  { name: 'model', description: 'Switch model and reasoning effort' },
  { name: 'mode', description: 'Switch execution mode' },
  { name: 'clear', description: 'Clear conversation history and start fresh' },
  { name: 'status', description: 'Show current session status and configuration' },
  { name: 'diff', description: 'Inspect current workspace git diff' },
  { name: 'review', description: 'Review current changes before committing' },
  { name: 'tasks', description: 'View background tasks' },
  { name: 'agents', description: 'View subagents' },
  { name: 'artifact', description: 'View or manage session artifacts' },
  { name: 'export', description: 'Export conversation transcript' },
  { name: 'copy', description: 'Copy latest assistant reply' },
];

// In a terminal they open a panel or an editor that the phone does not show, or change what the terminal shows.
// `agy acp` does not know them and would pass them on to the model as plain text. For /rename and /fork the phone has
// something of its own, which does not send them as a prompt
const TERMINAL_ONLY_COMMANDS = new Set([
  'resume', 'theme', 'config', 'mcp', 'skills', 'help', 'permissions', 'keybindings', 'context', 'rewind', 'undo', 'rename', 'fork',
]);
// The same, but only on their own: "/model <id>", for example, does its work without a panel
const SHEET_COMMANDS = new Set(['model', 'mode', 'usage', 'diff', 'tasks', 'agents', 'artifact']);
const ACP_COMMANDS = new Set(['usage']); // Known to every `agy acp`, also before it has listed its commands

/**
 * The name of the command in `text` if it only works for somebody who sits at the terminal, or ''. In a session outside
 * of a terminal, that is no command which `agy acp` has listed (`offered`) or which is a skill of the user.
 */
export function findTerminalOnlyCommand(text, { isInTerminal, offered = [], cwd = '' }) {
  const [, command = '', rest] = text.match(/^\/([a-z][\w-]*)(?=\s|$)([\s\S]*)$/i) ?? [];
  const name = command.toLowerCase();
  if (!TERMINAL_ONLY_COMMANDS.has(name) && !(SHEET_COMMANDS.has(name) && !rest.trim())) return '';
  if (isInTerminal) return name;
  const isKnown = ACP_COMMANDS.has(name)
    || offered.some((c) => String(c?.name || '').toLowerCase() === name)
    || loadSlashCommands(cwd).skills.has(name);
  return isKnown ? '' : name;
}

const INTERNAL_ONLY_SKILLS = new Set([
  'swarm_monitor',
  'swarm_narrator',
  'swarm_pane',
  'native_swarm',
  'native_swarm_coordination',
  'native_swarm_sizing',
  'document_deliverables',
  'generative_ui',
  'ui-plugin-navigation',
  'permissioned-github',
]);

function readSkillFrontmatter(skillMdPath, fallbackName) {
  let name = fallbackName;
  let description = '';
  try {
    const fd = fs.openSync(skillMdPath, 'r');
    const buf = Buffer.alloc(2048);
    const bytes = fs.readSync(fd, buf, 0, buf.length, 0);
    fs.closeSync(fd);
    const text = buf.toString('utf8', 0, bytes).replace(/\r\n/g, '\n');
    const fmMatch = text.match(/^---\s*\n([\s\S]*?)\n---/);
    if (fmMatch) {
      const fm = fmMatch[1];
      const nameMatch = fm.match(/^name:\s*['"]?([^\n'"]+)['"]?/m);
      if (nameMatch?.[1]?.trim()) name = nameMatch[1].trim();
      const lines = fm.split('\n');
      for (let i = 0; i < lines.length; i++) {
        const line = lines[i];
        const descMatch = line.match(/^description:\s*(.*)$/);
        if (descMatch) {
          let val = descMatch[1].trim();
          if (val === '>' || val === '>-' || val === '|' || val === '|-') {
            const parts = [];
            for (let j = i + 1; j < lines.length; j++) {
              if (/^\s+/.test(lines[j])) parts.push(lines[j].trim());
              else break;
            }
            val = parts.join(' ');
          } else {
            val = val.replace(/^['"]|['"]$/g, '');
          }
          description = val.replace(/\s+/g, ' ').trim();
          break;
        }
      }
    }
  } catch {
    // Ignore unreadable skill file
  }
  return { name, description: description || `Run /${name} skill` };
}

function collectSkillsFromRoot(root, seen, out, skipInternal = false) {
  if (!root || !fs.existsSync(root)) return;
  try {
    const entries = fs.readdirSync(root, { withFileTypes: true });
    for (const entry of entries) {
      if (entry.name.startsWith('.')) continue;
      if (skipInternal && INTERNAL_ONLY_SKILLS.has(entry.name)) continue;
      const skillDir = path.join(root, entry.name);
      const skillMd = path.join(skillDir, 'SKILL.md');
      if (!fs.existsSync(skillMd)) continue;
      const meta = readSkillFrontmatter(skillMd, entry.name);
      const key = meta.name.toLowerCase();
      if (seen.has(key)) continue;
      seen.add(key);
      out.push(meta);
    }
  } catch {
    // Ignore unreadable directory
  }
}

const slashCommandsCache = new BoundedMap(32); // cwd -> { ts, commands, skills }
const SLASH_COMMANDS_TTL_MS = 60_000;

export function getSlashCommands(cwd = '') {
  return loadSlashCommands(cwd).commands;
}

function loadSlashCommands(cwd) {
  const cacheKey = cwd || '__global__';
  const cached = slashCommandsCache.get(cacheKey);
  if (cached && Date.now() - cached.ts < SLASH_COMMANDS_TTL_MS) {
    return cached;
  }

  const seen = new Set();

  // Workspace-specific skills walking up to git root (or home)
  const home = os.homedir();
  const wsSkills = [];
  if (cwd && fs.existsSync(cwd)) {
    let dir = path.resolve(cwd);
    for (let depth = 0; depth < 6; depth++) {
      for (const rel of ['.agents/skills', '.agent/skills', '.gemini/skills']) {
        collectSkillsFromRoot(path.join(dir, rel), seen, wsSkills);
      }
      if (fs.existsSync(path.join(dir, '.git')) || dir === home || path.dirname(dir) === dir) break;
      dir = path.dirname(dir);
    }
  }
  wsSkills.sort((a, b) => a.name.localeCompare(b.name));

  // User global + built-in skills
  const globalSkills = [];
  collectSkillsFromRoot(path.join(home, '.gemini', 'config', 'skills'), seen, globalSkills);
  collectSkillsFromRoot(path.join(home, '.agents', 'skills'), seen, globalSkills);
  collectSkillsFromRoot(path.join(home, '.gemini', 'antigravity-cli', 'skills'), seen, globalSkills);
  collectSkillsFromRoot(path.join(home, '.gemini', 'antigravity-cli', 'builtin', 'skills'), seen, globalSkills, true);
  globalSkills.sort((a, b) => a.name.localeCompare(b.name));

  const builtin = new Set(BUILTIN_SLASH_COMMANDS.map((cmd) => cmd.name));
  const commands = [...BUILTIN_SLASH_COMMANDS, ...[...wsSkills, ...globalSkills].filter((skill) => !builtin.has(skill.name.toLowerCase()))];
  const loaded = { ts: Date.now(), commands, skills: seen };
  slashCommandsCache.set(cacheKey, loaded);
  return loaded;
}
