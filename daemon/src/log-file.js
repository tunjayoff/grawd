import fs from 'node:fs';

const MAX_LOG_BYTES = 5 * 1024 * 1024;
const CHECK_INTERVAL_MS = 10 * 60 * 1000;

/** Moves an oversized log to `<file>.1`, replacing the previous one. */
export function rotateLog(file, maxBytes = MAX_LOG_BYTES) {
  try {
    if (fs.statSync(file).size <= maxBytes) return;
    // launchd keeps the file open in append mode, so empty it in place: a rename would keep growing the old one
    fs.copyFileSync(file, `${file}.1`);
    fs.truncateSync(file, 0);
  } catch (err) {
    if (err?.code !== 'ENOENT') console.error(`[grawd-daemon] log rotation failed: ${err?.message || err}`);
  }
}

export function keepLogBounded(file) {
  rotateLog(file);
  setInterval(() => rotateLog(file), CHECK_INTERVAL_MS).unref();
}
