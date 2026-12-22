import assert from 'node:assert/strict';
import { execFile, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import https from 'node:https';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const INSTALLER = fileURLToPath(new URL('../../scripts/install-daemon.sh', import.meta.url));

// Fake launchctl: bootstrap runs the agent exactly as described by the plist, with launchd's bare environment.
// Like the real one, bootout can fail with "in progress" while the agent lingers, and bootstrap then refuses.
const LAUNCHCTL = `#!/usr/bin/env python3
import os, plistlib, signal, subprocess, sys
state = os.path.join(os.environ["HOME"], "agent.pid")
with open(os.path.join(os.environ["HOME"], "launchctl.log"), "a") as log:
    log.write(" ".join(sys.argv[1:]) + "\\n")
cmd = sys.argv[1]
if cmd == "bootstrap":
    if os.path.exists(state):
        sys.exit("Bootstrap failed: 5: Input/output error")
    with open(sys.argv[3], "rb") as f:
        agent = plistlib.load(f)
    out = open(agent["StandardOutPath"], "ab")
    env = {"HOME": os.environ["HOME"], **agent["EnvironmentVariables"]}
    child = subprocess.Popen(agent["ProgramArguments"], cwd=agent["WorkingDirectory"], env=env,
                             stdin=subprocess.DEVNULL, stdout=out, stderr=out, start_new_session=True)
    open(state, "w").write(str(child.pid))
elif cmd in ("bootout", "print"):
    if not os.path.exists(state):
        sys.exit(113)
    if cmd == "print":
        print("agent = {\\n\\tstate = running\\n\\tpid = " + open(state).read() + "\\n}")
    else:
        try:
            os.kill(int(open(state).read()), signal.SIGTERM)
        except ProcessLookupError:
            pass  # the agent had crashed on its own
        subprocess.Popen(["/bin/sh", "-c", 'sleep 1; rm -f "$0"', state], start_new_session=True,
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        sys.exit(36)
`;

/** Stays below the range the system hands out itself, or a parallel suite could take the port before it is used. */
async function freePort() {
  for (;;) {
    const port = 15_000 + Math.floor(Math.random() * 15_000);
    const isFree = await new Promise((resolve) => {
      const srv = net.createServer().once('error', () => resolve(false));
      srv.listen(port, '127.0.0.1', () => srv.close(() => resolve(true)));
    });
    if (isFree) return port;
  }
}

/** Trusts exactly the certificate the installer generated, as the phone does. */
function getHealth(port, configDir) {
  const ca = fs.readFileSync(path.join(configDir, 'tls', 'cert.pem'));
  return new Promise((resolve, reject) => {
    https.get({ host: '127.0.0.1', port, path: '/healthz', ca, checkServerIdentity: () => undefined }, (res) => {
      let body = '';
      res.on('data', (chunk) => { body += chunk; });
      res.on('end', () => resolve(JSON.parse(body)));
    }).on('error', reject);
  });
}

test('install-daemon.sh installs, reinstalls, and removes a working launchd agent on macOS', {
  skip: process.platform === 'darwin' && 'would exercise fakes instead of the real launchd',
}, async () => {
  // Characters that need XML escaping in the plist
  const home = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'grawd <&> ')));
  const bin = path.join(home, 'bin');
  const stub = (name, body) => fs.writeFileSync(path.join(bin, name), body, { mode: 0o755 });
  fs.mkdirSync(bin);
  stub('uname', '#!/bin/sh\necho Darwin\n');
  stub('launchctl', LAUNCHCTL);
  // Must never be reached; keeps a regression in the OS check away from the developer's real service
  stub('systemctl', '#!/bin/sh\nexit 1\n');
  stub('plutil', '#!/bin/sh\npython3 -c "import plistlib,sys; plistlib.load(open(sys.argv[1],\'rb\'))" "$2"\n');
  stub('xcode-select', '#!/bin/sh\nexit 0\n');
  stub('agy', '#!/bin/sh\nexit 0\n');

  const port = await freePort();
  const configDir = path.join(home, '.config', 'grawd');
  fs.mkdirSync(configDir, { recursive: true });
  fs.writeFileSync(path.join(configDir, 'config.json'), JSON.stringify({
    port, host: '127.0.0.1', machineName: 'fake-mac',
  }));

  const env = {
    HOME: home,
    PATH: `${bin}:${path.dirname(process.execPath)}:/usr/bin:/bin`,
    SHELL: '/bin/zsh',
    https_proxy: 'http://127.0.0.1:1', // unreachable: the health check must not go through it
  };
  const runWith = (extraEnv, ...args) => new Promise((resolve) => {
    execFile('bash', [INSTALLER, ...args], { env: { ...env, ...extraEnv } }, (err, stdout, stderr) => {
      resolve({ code: err ? err.code : 0, stdout, stderr });
    });
  });
  const run = (...args) => runWith({}, ...args);
  const plist = path.join(home, 'Library', 'LaunchAgents', 'com.tunjayoff.grawd-daemon.plist');

  try {
    for (const round of ['install', 'reinstall']) {
      const res = await run();
      assert.equal(res.code, 0, `${round}: ${res.stdout}${res.stderr}`);
      const health = await getHealth(port, configDir);
      assert.equal(health.machineName, 'fake-mac');
      assert.match(res.stdout, /\.zshrc[\s\S]*grawd-shell\.sh/);
    }
    assert.ok(fs.existsSync(plist));
    assert.match(fs.readFileSync(plist, 'utf8'), /<key>GRAWD_LOG_FILE<\/key>/);

    // A port given to the installer reaches the agent, which launchd starts without this environment
    const otherPort = await freePort();
    const moved = await runWith({ GRAWD_PORT: String(otherPort) });
    assert.equal(moved.code, 0, `${moved.stdout}${moved.stderr}`);
    assert.equal((await getHealth(otherPort, configDir)).ok, true);
    assert.notEqual((await runWith({ GRAWD_PORT: 'abc' })).code, 0);

    // An agent from an earlier name is stopped and removed instead of blocking the port
    const earlier = path.join(path.dirname(plist), 'com.example.earlier.plist');
    fs.renameSync(plist, earlier);
    const renamed = await runWith({ GRAWD_PORT: String(otherPort) });
    assert.equal(renamed.code, 0, `${renamed.stdout}${renamed.stderr}`);
    assert.deepEqual(fs.readdirSync(path.dirname(plist)), [path.basename(plist)]);
    assert.match(fs.readFileSync(path.join(home, 'launchctl.log'), 'utf8'), /bootout gui\/\d+\/com\.example\.earlier/);

    // Another daemon answering on the port is not mistaken for the new agent
    const foreign = https.createServer({
      cert: fs.readFileSync(path.join(configDir, 'tls', 'cert.pem')), key: fs.readFileSync(path.join(configDir, 'tls', 'key.pem')),
    }, (_, res) => res.end('{"ok":true,"machineName":"other","pid":1}'));
    await new Promise((resolve) => foreign.listen(port, '127.0.0.1', resolve));
    const blocked = await run();
    foreign.close();
    foreign.closeAllConnections();
    assert.notEqual(blocked.code, 0);
    assert.match(blocked.stderr, /already used by another process \(pid 1\)/);

    // node:sqlite exists in Node 22.13, but the daemon needs 22.16
    stub('node', '#!/bin/sh\nif [ "$1" = -e ]; then exit 1; fi\necho v22.13.0\n');
    const outdated = await run();
    fs.unlinkSync(path.join(bin, 'node'));
    assert.notEqual(outdated.code, 0);
    assert.match(outdated.stderr, /v22\.13\.0 is not supported/);

    const removed = await run('--uninstall');
    assert.equal(removed.code, 0, removed.stderr);
    assert.equal(fs.existsSync(plist), false);
    assert.ok(fs.existsSync(path.join(configDir, 'config.json')));
    assert.equal(fs.existsSync(path.join(home, '.config', 'systemd')), false);

    assert.notEqual((await run('--bogus')).code, 0);
  } finally {
    // Exits non-zero when the agent is already gone, which is the expected case
    spawnSync(path.join(bin, 'launchctl'), ['bootout'], { env, timeout: 5000 });
    fs.rmSync(home, { recursive: true, force: true });
  }
});
