/**
 * Exits with 0 once the daemon answers on 127.0.0.1:<port> with its own certificate, or with 1 after 20 seconds.
 * Used by scripts/install-daemon.ps1.
 */
import fs from 'node:fs';
import https from 'node:https';
import path from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';
import { TLS_DIR } from '../daemon/src/config.js';

const TIMEOUT_MS = Number(process.argv[3] || 20_000);
const port = Number(process.argv[2]);

function isHealthy() {
  return new Promise((resolve) => {
    // The daemon creates its certificate on the first start, so it may not exist yet
    const ca = fs.readFileSync(path.join(TLS_DIR, 'cert.pem'));
    // The certificate is trusted by itself, whatever address it is reached at
    https.get({ host: '127.0.0.1', port, path: '/healthz', ca, checkServerIdentity: () => undefined, timeout: 2000 }, (res) => {
      res.resume();
      resolve(res.statusCode === 200);
    }).on('timeout', function abort() { this.destroy(); }).on('error', () => resolve(false));
  }).catch(() => false);
}

const deadline = Date.now() + TIMEOUT_MS;
while (!(await isHealthy())) {
  if (Date.now() > deadline) process.exit(1);
  await sleep(500);
}
process.exit(0);
