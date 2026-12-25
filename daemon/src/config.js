import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { loadOrCreateTlsIdentity } from './tls-identity.js';

export const DEFAULT_PORT = 7337;
export const CONFIG_DIR = path.join(os.homedir(), '.config', 'grawd');
export const CONFIG_PATH = path.join(CONFIG_DIR, 'config.json');
export const TLS_DIR = path.join(CONFIG_DIR, 'tls');
export const AGY_DATA_DIR = path.join(os.homedir(), '.gemini', 'antigravity-cli');
export const AGY_DB_PATH = path.join(AGY_DATA_DIR, 'conversation_summaries.db');
export const AGY_BRAIN_DIR = path.join(AGY_DATA_DIR, 'brain');
export const AGY_CONVERSATIONS_DIR = path.join(AGY_DATA_DIR, 'conversations');
export const AGY_PRESENCE_DIR = path.join(AGY_DATA_DIR, 'presence');
export const TERMINALS_DIR = path.join(CONFIG_DIR, 'terminals');

// Version 1 configs were served over plain HTTP, so their token must be treated as exposed.
const SECURITY_VERSION = 2;
const MIN_TOKEN_LENGTH = 32;

export function generateToken() {
  return crypto.randomBytes(32).toString('hex');
}

export function readStoredConfig() {
  let raw;
  try {
    raw = fs.readFileSync(CONFIG_PATH, 'utf8');
  } catch (err) {
    if (err.code === 'ENOENT') return null;
    throw err;
  }
  try {
    return JSON.parse(raw);
  } catch (err) {
    throw new Error(`${CONFIG_PATH} is not valid JSON; fix it or delete it to start over`, { cause: err });
  }
}

function writeStoredConfig(stored) {
  fs.mkdirSync(CONFIG_DIR, { recursive: true, mode: 0o700 });
  const tmpPath = `${CONFIG_PATH}.${process.pid}.tmp`;
  fs.writeFileSync(tmpPath, JSON.stringify(stored, null, 2) + '\n', { mode: 0o600 });
  fs.renameSync(tmpPath, CONFIG_PATH);
}

/** Replaces only the token so hand-edited settings such as host or port survive a rotation. */
export function persistToken(token) {
  writeStoredConfig({
    ...readStoredConfig(),
    token,
    tokenIssuedAt: new Date().toISOString(),
    securityVersion: SECURITY_VERSION,
  });
}

function hasUsableToken(stored) {
  return stored?.securityVersion >= SECURITY_VERSION
    && typeof stored.token === 'string'
    && stored.token.length >= MIN_TOKEN_LENGTH;
}

// macOS reports its Bonjour name ("Someones-MacBook.local"); the suffix is noise in the app
function defaultMachineName() {
  return os.hostname().replace(/\.local$/, '');
}

export function loadOrCreateConfig() {
  let stored = readStoredConfig();
  if (!hasUsableToken(stored)) {
    writeStoredConfig({ port: DEFAULT_PORT, host: '0.0.0.0', machineName: defaultMachineName(), ...stored });
    persistToken(generateToken());
    stored = readStoredConfig();
  }
  return {
    port: Number(process.env.GRAWD_PORT || stored.port || DEFAULT_PORT),
    host: process.env.GRAWD_HOST || stored.host || '0.0.0.0',
    machineName: stored.machineName || defaultMachineName(),
    token: stored.token,
    tls: loadOrCreateTlsIdentity(TLS_DIR),
  };
}
