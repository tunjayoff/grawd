import fs from 'node:fs';
import path from 'node:path';

export const isWindows = process.platform === 'win32';

function pathApi(platform) {
  return platform === 'win32' ? path.win32 : path.posix;
}

/**
 * Resolves the `agy` executable. Linux and macOS rely on PATH lookup. On Windows the official installer
 * drops agy.exe in %LOCALAPPDATA%\agy\bin, which may be missing from the PATH of a process started
 * at logon, so that location is probed explicitly.
 */
export function resolveAgyBinary({ platform = process.platform, env = process.env, exists = fs.existsSync } = {}) {
  if (env.GRAWD_AGY_BIN) return env.GRAWD_AGY_BIN;
  if (platform !== 'win32') return 'agy';
  const dirs = String(env.PATH || env.Path || '')
    .split(';')
    .map((dir) => dir.trim().replace(/^"|"$/g, ''))
    .filter(Boolean);
  if (env.LOCALAPPDATA) dirs.push(path.win32.join(env.LOCALAPPDATA, 'agy', 'bin'));
  for (const dir of dirs) {
    const candidate = path.win32.join(dir, 'agy.exe');
    if (exists(candidate)) return candidate;
  }
  return 'agy';
}

export function isPidAlive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (err) {
    // EPERM means the process exists but belongs to someone else
    return err?.code === 'EPERM';
  }
}

function safeDecode(value) {
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}

/** Normalizes `/c:/x`, `c:/x` and `c:\x` to `C:\x`. */
function normalizeWindowsPath(value) {
  const withoutSlash = value.replace(/^[\\/]+(?=[A-Za-z]:(?:[\\/]|$))/, '');
  return path.win32.normalize(withoutSlash).replace(/^[a-z](?=:)/, (drive) => drive.toUpperCase());
}

/** Converts a `file://` URI (or an already plain path) into a native filesystem path. */
export function fileUriToPath(value, platform = process.platform) {
  const isUri = value.startsWith('file://');
  const raw = isUri ? safeDecode(value.slice(7)) : value;
  if (platform !== 'win32') return raw;
  // file:///C:/x is a local path, file://server/share is a UNC path
  const isUncUri = isUri && raw !== '' && !/^[\\/]/.test(raw) && !/^[A-Za-z]:/.test(raw);
  return normalizeWindowsPath(isUncUri ? `//${raw}` : raw);
}

/** True when `target` is `parent` itself or lives below it (case-insensitive on Windows). */
export function isInsideDirectory(parent, target, platform = process.platform) {
  const api = pathApi(platform);
  const rel = api.relative(parent, target);
  return rel === '' || (rel !== '..' && !rel.startsWith(`..${api.sep}`) && !api.isAbsolute(rel));
}

const WINDOWS_RESERVED_NAME = /^(?:con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\..*)?$/i;

export function isValidFolderName(name, platform = process.platform) {
  if (!name || name === '.' || name === '..' || /[\\/\0]/.test(name) || name.length > 120) return false;
  if (platform !== 'win32') return true;
  return !/[<>:"|?*\x01-\x1f]/.test(name) && !/[. ]$/.test(name) && !WINDOWS_RESERVED_NAME.test(name);
}
