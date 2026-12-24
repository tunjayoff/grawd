// Runs every suite that fits this platform; extra arguments are passed on to `node --test`.
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

// The others need Unix sockets, Python, bash or a scripted `agy` that starts through its shebang line
const WINDOWS_SUITES = new Set([
  'approval-content.test.js', 'conversation-db.test.js', 'jsonl-tail.test.js', 'network.test.js', 'platform.test.js',
  'profile-line.test.js', 'session-revisions.test.js', 'terminal-screen.test.js', 'terminal-tui.test.js', 'tls-identity.test.js',
  'tui-queue.test.js', 'waiting-calls.test.js', 'windows-bridge.test.js',
]);

const dir = import.meta.dirname;
const all = fs.readdirSync(dir).filter((name) => name.endsWith('.test.js'));
const suites = process.platform === 'win32' ? all.filter((name) => WINDOWS_SUITES.has(name)) : all;
if (suites.length < all.length) {
  console.log(`Skipped, Unix only: ${all.filter((name) => !suites.includes(name)).join(', ')}\n`);
}
// A stuck suite fails instead of blocking the run; the slowest one takes seconds, minutes only under heavy load
const args = ['--test', '--test-timeout=180000', ...process.argv.slice(2), ...suites.map((name) => path.join(dir, name))];
process.exit(spawnSync(process.execPath, args, { stdio: 'inherit' }).status ?? 1);
