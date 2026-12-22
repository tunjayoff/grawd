// Import this before anything from ../src: the daemon derives every path from HOME at load time.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const fixtureBin = fileURLToPath(new URL('../fixtures/bin', import.meta.url));

// Not os.tmpdir() on Unix: macOS limits socket paths to 103 bytes and its per-user temp dir uses up half of that
const tmpRoot = process.platform === 'win32' ? os.tmpdir() : '/tmp';
export const home = fs.realpathSync.native(fs.mkdtempSync(path.join(tmpRoot, 'grawd-')));
process.env.HOME = home;
process.env.USERPROFILE = home; // what os.homedir() reads on Windows
process.env.PATH = `${fixtureBin}${path.delimiter}${process.env.PATH}`;
delete process.env.GRAWD_PORT;
delete process.env.GRAWD_HOST;
if (os.homedir() !== home) throw new Error('Refusing to run: tests would touch the real home directory');

process.on('exit', () => {
  try {
    fs.rmSync(home, { recursive: true, force: true, maxRetries: 10, retryDelay: 50 });
  } catch {
    // A child that is still shutting down may write once more; leftovers in /tmp are no test result
  }
});
