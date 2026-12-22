import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { rotateLog } from '../src/log-file.js';

test('an oversized log is moved aside while its writer keeps appending', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'grawd-log-'));
  const file = path.join(dir, 'daemon.log');
  rotateLog(file, 10); // a missing log is not an error
  const writer = fs.openSync(file, 'a'); // launchd holds it like this
  try {
    fs.writeSync(writer, '0123456789');
    rotateLog(file, 10);
    assert.equal(fs.existsSync(`${file}.1`), false);

    fs.writeSync(writer, 'x');
    rotateLog(file, 10);
    fs.writeSync(writer, 'new');
    assert.equal(fs.readFileSync(`${file}.1`, 'utf8'), '0123456789x');
    assert.equal(fs.readFileSync(file, 'utf8'), 'new');
  } finally {
    fs.closeSync(writer);
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
