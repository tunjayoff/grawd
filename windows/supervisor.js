/**
 * Keeps the daemon running on Windows; the equivalent of `Restart=always` in the systemd unit.
 * Started hidden at logon by the "Grawd Daemon" scheduled task.
 */
import { fork } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { CONFIG_DIR } from '../daemon/src/config.js';
import { isPidAlive } from '../daemon/src/platform.js';

const DAEMON_ENTRY = fileURLToPath(new URL('../daemon/src/index.js', import.meta.url));
const LOG_DIR = path.join(CONFIG_DIR, 'logs');
const LOG_FILE = path.join(LOG_DIR, 'daemon.log');
const MAX_LOG_BYTES = 5 * 1024 * 1024;
const MIN_RESTART_MS = 2000;
const MAX_RESTART_MS = 30_000;
const HEALTHY_AFTER_MS = 60_000;
const PARENT_CHECK_MS = 1000;

let restartDelay = MIN_RESTART_MS;

function openLog() {
  fs.mkdirSync(LOG_DIR, { recursive: true });
  if ((fs.statSync(LOG_FILE, { throwIfNoEntry: false })?.size ?? 0) > MAX_LOG_BYTES) {
    fs.renameSync(LOG_FILE, `${LOG_FILE}.1`);
  }
  return fs.openSync(LOG_FILE, 'a');
}

function start() {
  const log = openLog();
  const startedAt = Date.now();
  fs.writeSync(log, `[supervisor] ${new Date().toISOString()} starting daemon\n`);
  // The IPC channel lets the daemon notice when this process is stopped and exit with it
  const daemon = fork(DAEMON_ENTRY, [], {
    cwd: path.dirname(path.dirname(DAEMON_ENTRY)),
    stdio: ['ignore', log, log, 'ipc'],
    windowsHide: true,
  });
  daemon.on('exit', (code, signal) => {
    restartDelay = Date.now() - startedAt > HEALTHY_AFTER_MS ? MIN_RESTART_MS : Math.min(restartDelay * 2, MAX_RESTART_MS);
    fs.writeSync(log, `[supervisor] ${new Date().toISOString()} daemon exited (${code ?? signal}), restarting in ${restartDelay} ms\n`);
    fs.closeSync(log);
    setTimeout(start, restartDelay);
  });
}

// Stopping the task only ends conhost, the process it started; follow it instead of running on unnoticed
const conhostPid = process.ppid;
setInterval(() => {
  if (!isPidAlive(conhostPid)) process.exit();
}, PARENT_CHECK_MS);

start();
