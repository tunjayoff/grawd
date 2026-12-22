import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { beforeEach, describe, test } from 'node:test';
import { fileURLToPath } from 'node:url';

// A copy, because the installer writes into the checkout it belongs to
const checkout = path.join(home, 'check out');
const installer = path.join(checkout, 'scripts', 'install-daemon.sh');
const daemonBin = path.join(checkout, 'daemon', 'bin', 'grawd-daemon');
fs.mkdirSync(path.join(checkout, 'daemon'), { recursive: true });
fs.cpSync(fileURLToPath(new URL('../../scripts/install-daemon.sh', import.meta.url)), installer);

const stubBin = path.join(home, 'stub-bin');
const callLog = path.join(home, 'calls.log');
const unit = path.join(home, '.config/systemd/user/grawd-daemon.service');

function stub(name, body = '') {
  fs.mkdirSync(stubBin, { recursive: true });
  fs.writeFileSync(path.join(stubBin, name), `#!/bin/sh\n${name === 'uname' ? '' : `echo "${name} $*" >> "${callLog}"`}\n${body}\n`, { mode: 0o755 });
}

/** Runs the installer with stubbed npm and systemctl, so nothing outside the temporary home is touched. */
function install(...args) {
  const env = { ...process.env, PATH: `${stubBin}:${process.env.PATH}` };
  const res = spawnSync('bash', [installer, ...args], { env, encoding: 'utf8' });
  return { ...res, calls: fs.existsSync(callLog) ? fs.readFileSync(callLog, 'utf8') : '' };
}

describe('install-daemon.sh (O9)', () => {
  beforeEach(() => {
    for (const p of [stubBin, callLog, path.dirname(unit)]) fs.rmSync(p, { recursive: true, force: true });
    stub('npm');
    stub('uname', 'echo Linux');
    stub('systemctl', 'case "$*" in *is-active*) exit 3;; esac');
  });

  test('refuses unknown arguments before changing anything', () => {
    for (const args of [['--typo'], ['--uninstall', 'extra'], ['uninstall']]) {
      const res = install(...args);
      assert.equal(res.status, 1);
      assert.match(res.stderr, /unknown arguments/);
      assert.equal(res.calls, '');
    }
  });

  test('uninstalls the service and nothing else', () => {
    assert.equal(install('--uninstall').status, 0);
    assert.equal(fs.existsSync(callLog), false, 'nothing to remove');
    assert.equal(install().status, 0);
    fs.rmSync(callLog);
    const removed = install('--uninstall');
    assert.equal(removed.status, 0, removed.stderr);
    assert.deepEqual(removed.calls.trim().split('\n'), [
      'systemctl --user disable --now grawd-daemon.service', 'systemctl --user daemon-reload',
    ]);
    assert.equal(fs.existsSync(unit), false);
  });

  test('installs locked dependencies and creates the unit', () => {
    const res = install();
    assert.equal(res.status, 0, res.stderr);
    assert.match(res.calls, /npm ci --omit=dev/);
    assert.match(res.calls, /systemctl --user enable --now grawd-daemon\.service/);
    const text = fs.readFileSync(unit, 'utf8');
    assert.ok(text.includes(`ExecStart="${daemonBin}" "${checkout}/daemon/src/index.js"\n`), text);
    for (const line of ['Nice=-10', 'IOSchedulingClass=best-effort', 'IOSchedulingPriority=0', 'CPUWeight=500', 'IOWeight=500']) {
      assert.ok(text.includes(`\n${line}\n`), line);
    }
  });

  test('runs node under the name of the daemon, so that rules for "node" do not apply to it', () => {
    assert.equal(install().status, 0);
    assert.equal(fs.readlinkSync(daemonBin), process.execPath);
    assert.equal(spawnSync(daemonBin, ['-p', 'process.argv0'], { encoding: 'utf8' }).stdout.trim(), daemonBin);
  });

  test('gives the service the folders of agy and node, and stops without agy', () => {
    assert.equal(install().status, 0);
    const folders = fs.readFileSync(unit, 'utf8').match(/^Environment="PATH=(.*)"$/m)[1].split(':');
    assert.equal(folders[0], path.join(import.meta.dirname, 'fixtures', 'bin'), 'where this agy is found');
    assert.ok(folders.includes(path.dirname(process.execPath)));
    assert.equal(new Set(folders).size, folders.length);

    fs.rmSync(callLog);
    const { PATH } = process.env;
    // Every tool but agy, which may well be installed in /usr/bin
    for (const tool of ['bash', 'dirname', 'node']) stub(tool, `exec ${spawnSync('sh', ['-c', `command -v ${tool}`], { encoding: 'utf8' }).stdout.trim()} "$@"`);
    process.env.PATH = '';
    try {
      const res = install();
      assert.equal(res.status, 1);
      assert.match(res.stderr, /agy is not in PATH/);
      assert.doesNotMatch(res.calls, /^npm|^systemctl/m);
    } finally {
      process.env.PATH = PATH;
    }
  });

  test('replaces the unit of an earlier name and leaves unrelated units alone', () => {
    const dir = path.dirname(unit);
    fs.mkdirSync(dir, { recursive: true });
    const earlier = `[Service]\nExecStart=/usr/bin/node ${checkout}/daemon/src/index.js\n`;
    fs.writeFileSync(path.join(dir, 'earlier-name.service'), earlier);
    fs.writeFileSync(path.join(dir, 'other.service'), '[Service]\nExecStart=/usr/bin/node /srv/daemon/src/index.js\n');
    const res = install();
    assert.equal(res.status, 0, res.stderr);
    assert.deepEqual(fs.readdirSync(dir).sort(), ['earlier-name.service.bak', 'grawd-daemon.service', 'other.service']);
    assert.equal(fs.readFileSync(path.join(dir, 'earlier-name.service.bak'), 'utf8'), earlier);
    assert.ok(res.calls.indexOf('disable --now earlier-name.service') < res.calls.indexOf('enable --now grawd-daemon.service'));
    assert.doesNotMatch(res.calls, /other\.service/);
  });

  test('keeps a customised unit unless forced, and then backs it up', () => {
    fs.mkdirSync(path.dirname(unit), { recursive: true });
    fs.writeFileSync(unit, '[Service]\nNice=-10\n');
    assert.equal(install().status, 0);
    assert.equal(fs.readFileSync(unit, 'utf8'), '[Service]\nNice=-10\n');
    assert.equal(install('--force').status, 0);
    assert.match(fs.readFileSync(unit, 'utf8'), /ExecStart=/);
    const backup = fs.readdirSync(path.dirname(unit)).find((f) => f.endsWith('.bak'));
    assert.equal(fs.readFileSync(path.join(path.dirname(unit), backup), 'utf8'), '[Service]\nNice=-10\n');
  });

  test('stops before changing anything when a requirement is missing', () => {
    // node:sqlite exists in 22.13, but the daemon needs the busy timeout added in 22.16
    stub('node', 'case "$1" in --version) echo v22.13.0;; *) exit 1;; esac');
    const res = install();
    assert.equal(res.status, 1);
    assert.match(res.stderr, /v22\.13\.0 is not supported/);
    assert.ok(!fs.existsSync(unit));
    assert.doesNotMatch(res.calls, /npm|systemctl/);
  });

  test('never restarts a running service on its own', () => {
    stub('systemctl');
    const res = install();
    assert.match(res.stdout, /systemctl --user restart/);
    assert.doesNotMatch(res.calls, /restart/);
  });
});

test('deploy-phone.sh forwards the configured port', () => {
  const script = path.join(checkout, 'scripts', 'deploy-phone.sh');
  fs.cpSync(fileURLToPath(new URL('../../scripts/deploy-phone.sh', import.meta.url)), script);
  fs.symlinkSync(fileURLToPath(new URL('../src', import.meta.url)), path.join(checkout, 'daemon', 'src'));
  fs.mkdirSync(path.join(checkout, 'android'));
  fs.writeFileSync(path.join(checkout, 'android', 'gradlew'), '#!/bin/sh\n', { mode: 0o755 });
  fs.mkdirSync(path.join(home, '.config', 'grawd'), { recursive: true });
  fs.writeFileSync(path.join(home, '.config', 'grawd', 'config.json'), '{"port":7444}');
  fs.rmSync(callLog, { force: true });
  stub('uname', 'echo Linux');
  stub('adb');
  const env = { ...process.env, PATH: `${stubBin}:${process.env.PATH}` };
  const res = spawnSync('bash', [script], { env, encoding: 'utf8' });
  assert.equal(res.status, 0, res.stderr);
  assert.match(fs.readFileSync(callLog, 'utf8'), /^adb reverse tcp:7444 tcp:7444$/m);
});
