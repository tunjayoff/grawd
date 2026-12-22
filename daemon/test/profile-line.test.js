import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const COMMON = fileURLToPath(new URL('../../windows/common.ps1', import.meta.url));
const shell = ['powershell', 'pwsh'].find((name) => spawnSync(name, ['-NoProfile', '-Command', 'exit 0']).status === 0);

test('installing and removing the profile line keeps every other byte', { skip: !shell && 'needs PowerShell', timeout: 60_000 }, (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'grawd-profile-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  fs.mkdirSync(path.join(dir, 'Documents'));
  const text = 'cd "C:\\Özgür"\r\n';
  const profiles = {
    ansi: Buffer.from(text, 'latin1'), // The same bytes as in Windows-1252 and 1254
    utf8: Buffer.from(text),
    bom: Buffer.from(`\ufeff${text}`),
    utf16: Buffer.from(`\ufeff${text}`, 'utf16le'),
    empty: Buffer.alloc(0),
  };
  const run = (command) => {
    const env = { ...process.env, HOME: dir, XDG_CONFIG_HOME: path.join(dir, '.config'), POWERSHELL_TELEMETRY_OPTOUT: '1' };
    const script = `$ErrorActionPreference = 'Stop'; . '${COMMON}'; Get-ChildItem '${dir}' -Filter *.ps1 | ForEach-Object { ${command} }`;
    const res = spawnSync(shell, ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', script], { env, encoding: 'utf8' });
    assert.equal(res.status, 0, res.stderr);
  };
  const read = (name) => fs.readFileSync(path.join(dir, name));
  for (const [name, bytes] of Object.entries(profiles)) fs.writeFileSync(path.join(dir, `${name}.ps1`), bytes);

  run('Update-ProfileLine $_.FullName -Add; Update-ProfileLine $_.FullName -Add');
  for (const [name, bytes] of Object.entries(profiles)) {
    const installed = read(`${name}.ps1`);
    assert.deepEqual(installed.subarray(0, bytes.length), bytes, name);
    assert.match(installed.toString(name === 'utf16' ? 'utf16le' : 'latin1'), /grawd-shell\.ps1" # grawd live terminal sync\r\n$/);
    assert.deepEqual(read(`${name}.ps1.grawd.bak`), bytes, `${name} is backed up`);
    assert.equal(fs.existsSync(path.join(dir, `${name}.ps1.grawd.1.bak`)), false, 'installing again changes nothing');
  }
  run('Update-ProfileLine $_.FullName');
  for (const [name, bytes] of Object.entries(profiles)) {
    assert.deepEqual(read(`${name}.ps1`), bytes, name);
    assert.deepEqual(read(`${name}.ps1.grawd.bak`), bytes, 'the first backup is never overwritten');
  }
});
