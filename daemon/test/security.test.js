import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { execFileSync, spawn, spawnSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import path from 'node:path';
import { after, before, beforeEach, describe, test } from 'node:test';
import tls from 'node:tls';
import { fileURLToPath } from 'node:url';
import { addConversation, createDatabase, resetAgy, startDaemon, waitFor } from './helpers/harness.js';

const { CONFIG_PATH, TLS_DIR, loadOrCreateConfig, persistToken } = await import('../src/config.js');
const { CredentialStore } = await import('../src/credentials.js');
const { computePublicKeyPin } = await import('../src/tls-identity.js');
const cli = fileURLToPath(new URL('../src/index.js', import.meta.url));

const runCli = (...args) => execFileSync(process.execPath, [cli, ...args], { encoding: 'utf8' });

describe('pairing secrets', () => {
  beforeEach(() => fs.rmSync(path.dirname(CONFIG_PATH), { recursive: true, force: true }));

  test('are created once and stay private to the user', () => {
    const first = loadOrCreateConfig();
    const second = loadOrCreateConfig();
    assert.equal(first.token.length, 64);
    assert.equal(second.token, first.token);
    assert.equal(second.tls.pin, first.tls.pin);
    assert.equal(fs.statSync(CONFIG_PATH).mode & 0o777, 0o600);
    assert.equal(fs.statSync(path.join(TLS_DIR, 'key.pem')).mode & 0o777, 0o600);
  });

  test('a token that was used over plain HTTP is replaced, other settings survive', () => {
    const exposed = 'a'.repeat(64);
    fs.mkdirSync(path.dirname(CONFIG_PATH), { recursive: true });
    fs.writeFileSync(CONFIG_PATH, JSON.stringify({ port: 7444, host: '100.64.0.1', machineName: 'desk', token: exposed }));
    const config = loadOrCreateConfig();
    assert.notEqual(config.token, exposed);
    assert.deepEqual([config.port, config.host, config.machineName], [7444, '100.64.0.1', 'desk']);
    assert.equal(loadOrCreateConfig().token, config.token);
  });

  test('a corrupt config is reported instead of silently unpairing the phone', () => {
    fs.mkdirSync(path.dirname(CONFIG_PATH), { recursive: true });
    fs.writeFileSync(CONFIG_PATH, '{broken');
    assert.throws(() => loadOrCreateConfig(), /not valid JSON/);
    assert.equal(fs.readFileSync(CONFIG_PATH, 'utf8'), '{broken');
  });

  test('the pairing link carries the fingerprint and only https endpoints', () => {
    const link = new URL(runCli('--pair', '--uri-only').trim());
    const config = loadOrCreateConfig();
    assert.equal(link.protocol, 'grawd:');
    assert.equal(link.searchParams.get('pin'), config.tls.pin);
    assert.equal(link.searchParams.get('token'), config.token);
    for (const endpoint of link.searchParams.get('endpoints').split(',')) assert.match(endpoint, /^https:\/\//);
  });

  test('--rotate-token replaces the token and keeps the TLS identity', () => {
    const before = loadOrCreateConfig();
    runCli('--rotate-token');
    const after = loadOrCreateConfig();
    assert.notEqual(after.token, before.token);
    assert.equal(after.tls.pin, before.tls.pin);
  });
});

test('a rotated token replaces the old one only when it is first used', () => {
  const saved = [];
  let revocations = 0;
  const store = new CredentialStore('old-token', { persist: (t) => saved.push(t), onRevoked: () => { revocations++; } });
  const next = store.beginRotation();
  assert.ok(store.verify('Bearer old-token'), 'a lost response must not lock the phone out');
  assert.deepEqual(saved, []);
  assert.ok(store.verify(`Bearer ${next}`));
  assert.deepEqual(saved, [next]);
  assert.equal(revocations, 1);
  assert.equal(store.verify('Bearer old-token'), false);
  for (const header of [undefined, '', 'Bearer ', next, `Basic ${next}`]) assert.equal(store.verify(header), false);
});

describe('network surface', () => {
  let daemon;
  before(async () => {
    createDatabase();
    resetAgy();
    daemon = await startDaemon();
  });
  after(() => daemon.close());

  const rawTls = () => new Promise((resolve, reject) => {
    const socket = tls.connect({ host: '127.0.0.1', port: daemon.port, rejectUnauthorized: false }, () => resolve(socket));
    socket.on('error', reject);
  });
  const isAlive = async () => assert.equal((await daemon.get('/healthz', { auth: false })).status, 200);

  test('presents the certificate whose fingerprint was paired', async () => {
    const socket = await rawTls();
    const spki = crypto.createHash('sha256').update(socket.getPeerX509Certificate().publicKey.export({ type: 'spki', format: 'der' }));
    assert.equal(spki.digest('base64url'), daemon.config.tls.pin);
    assert.equal(computePublicKeyPin(daemon.config.tls.cert), daemon.config.tls.pin);
    socket.destroy();
  });

  test('does not answer plain HTTP', async () => {
    await assert.rejects(new Promise((resolve, reject) => {
      http.get({ host: '127.0.0.1', port: daemon.port, path: '/healthz' }, resolve).on('error', reject);
    }));
    await isAlive();
  });

  test('requires the bearer header and ignores tokens in URLs', async () => {
    assert.equal((await daemon.get('/api/sessions', { auth: false })).status, 401);
    assert.equal((await daemon.get(`/api/sessions?token=${daemon.token}`, { auth: false })).status, 401);
    assert.equal((await daemon.get('/api/sessions')).status, 200);
    await assert.rejects(daemon.connect({ bearer: 'wrong' }), /401/);
  });

  test('survives unauthenticated upgrade requests with an unparsable target (Y1)', async () => {
    for (const target of ['//', 'http://[', '/ws']) {
      const socket = await rawTls();
      const closed = new Promise((resolve) => { socket.once('close', resolve); });
      const reply = new Promise((resolve) => { socket.once('data', (d) => resolve(d.toString())); });
      socket.write(`GET ${target} HTTP/1.1\r\nHost: x\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n`
        + 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n');
      assert.match(await reply, /^HTTP\/1\.1 401/);
      await closed;
    }
    await isAlive();
  });

  test('survives malformed and oversized WebSocket frames (Y5)', async () => {
    const malformed = await daemon.connect();
    malformed.ws.on('error', () => {});
    malformed.ws._socket.write(Buffer.from([0xff, 0xff, 0xff, 0xff]));
    await waitFor(() => malformed.ws.readyState === malformed.ws.CLOSED, 'malformed client to be dropped');
    const oversized = await daemon.connect();
    oversized.ws.on('error', () => {});
    oversized.ws.send('x'.repeat(100_000));
    await waitFor(() => oversized.ws.readyState === oversized.ws.CLOSED, 'oversized client to be dropped');
    await isAlive();
  });

  test('ignores watch requests that are not conversation ids', async () => {
    const client = await daemon.connect();
    client.ws.send(JSON.stringify({ type: 'watch', sessionId: '../../../etc' }));
    client.ws.send('null');
    client.ws.send(JSON.stringify({ type: 'ping' }));
    await client.next('pong');
    assert.equal(daemon.bridge.watcher.isWatching('../../../etc'), false);
    client.ws.close();
  });

  test('rejects malformed input with a client error', async () => {
    assert.equal((await daemon.post('/api/sessions', '{nope')).status, 400);
    assert.equal((await daemon.post('/api/sessions', 'null')).status, 400);
    assert.equal((await daemon.get('/api/file?path=file:///%E0%A4%A')).status, 404);
  });

  test('an oversized request leaves its connection usable', async (t) => {
    const agent = new https.Agent({ keepAlive: true, maxSockets: 1, rejectUnauthorized: false });
    t.after(() => agent.destroy());
    const send = (method, route, body) => new Promise((resolve, reject) => {
      const req = https.request({
        host: '127.0.0.1', port: daemon.port, method, path: route, agent, timeout: 5000, headers: { Authorization: `Bearer ${daemon.token}` },
      }, (res) => {
        let text = '';
        res.on('data', (d) => { text += d; });
        res.on('end', () => resolve({ status: res.statusCode, body: JSON.parse(text), reused: req.reusedSocket }));
      });
      req.on('timeout', () => req.destroy(new Error(`${route} got no answer`)));
      req.on('error', reject);
      req.end(body);
    });
    const refused = await send('POST', '/api/sessions', Buffer.alloc(17 * 1024 * 1024, 'a'));
    assert.deepEqual([refused.status, refused.body.code], [413, 'request_too_large']);
    const next = await send('GET', '/api/workspaces');
    assert.deepEqual([next.status, next.reused], [200, true]);
  });

  test('rotating from one phone signs every other connection out', async () => {
    const other = await daemon.connect();
    const closed = new Promise((resolve) => { other.ws.once('close', resolve); });
    const oldToken = daemon.token;
    const { body } = await daemon.post('/api/auth/rotate');
    assert.equal((await daemon.get('/api/workspaces')).status, 200, 'old token works until the new one is confirmed');
    daemon.token = body.token;
    assert.equal((await daemon.get('/api/workspaces')).status, 200);
    assert.equal(await closed, 4001);
    assert.equal((await daemon.get('/api/workspaces', { bearer: oldToken })).status, 401);
    assert.equal(loadOrCreateConfig().token, body.token, 'survives a restart');
  });

  test('a token rotated on the command line reaches the running daemon', async () => {
    const oldToken = daemon.token;
    const newToken = crypto.randomBytes(32).toString('hex');
    persistToken(newToken);
    await waitFor(async () => (await daemon.get('/api/workspaces', { bearer: newToken })).status === 200, 'new token', 8000);
    assert.equal((await daemon.get('/api/workspaces', { bearer: oldToken })).status, 401);
    daemon.token = newToken;
  });
});

describe('file preview', () => {
  let daemon;
  const file = (p, opts) => daemon.get(`/api/file?path=${encodeURIComponent(p)}`, opts);
  before(async () => {
    createDatabase();
    daemon = await startDaemon();
    fs.writeFileSync(path.join(home, 'log.txt'), '0123456789');
    fs.writeFileSync(path.join(home, 'empty.txt'), '');
  });
  after(() => daemon.close());

  test('serves whole files, ranges and tails', async () => {
    assert.equal((await file('~/log.txt')).raw.toString(), '0123456789');
    const ranged = async (range) => {
      const res = await file('~/log.txt', { headers: { Range: range } });
      return [res.status, res.raw.toString(), res.headers['content-range']];
    };
    assert.deepEqual(await ranged('bytes=2-4'), [206, '234', 'bytes 2-4/10']);
    assert.deepEqual(await ranged('bytes=7-'), [206, '789', 'bytes 7-9/10']);
    assert.deepEqual(await ranged('bytes=-3'), [206, '789', 'bytes 7-9/10']);
    assert.deepEqual(await ranged('bytes=-99'), [206, '0123456789', 'bytes 0-9/10']);
    assert.equal((await ranged('bytes=50-'))[0], 416);
    assert.equal((await file('~/empty.txt', { headers: { Range: 'bytes=-3' } })).status, 200);
  });

  test('finds names with a "#" and still ignores anchors', async () => {
    fs.mkdirSync(path.join(home, 'C#'));
    fs.writeFileSync(path.join(home, 'C#', 'a.txt'), 'sharp');
    for (const p of ['~/C#/a.txt', '~/C#/a.txt#L1-L2', `file://${home}/C%23/a.txt#L3`]) {
      assert.equal((await file(p)).raw.toString(), 'sharp', p);
    }
    assert.equal((await file('~/log.txt#L10')).status, 200);
  });

  test('an unreadable file is an error response, not a crash (Y5)', { skip: process.getuid() === 0 }, async () => {
    const locked = path.join(home, 'locked.txt');
    fs.writeFileSync(locked, 'x', { mode: 0o000 });
    assert.equal((await file(locked)).status, 403);
    assert.equal((await daemon.get('/healthz')).status, 200);
  });

  test('shows the folders of sessions outside the home directory, but nothing else there', async (t) => {
    const outside = fs.mkdtempSync(path.join(path.dirname(home), 'grawd-outside-'));
    t.after(() => fs.rmSync(outside, { recursive: true, force: true }));
    const project = path.join(outside, 'project');
    fs.mkdirSync(path.join(project, 'img'), { recursive: true });
    fs.writeFileSync(path.join(project, 'img', 'a.png'), 'pixels');
    fs.writeFileSync(path.join(outside, 'other.txt'), 'x');
    fs.symlinkSync('/etc/hosts', path.join(project, 'escape.txt'));
    const image = path.join(project, 'img', 'a.png');
    const refused = await file(image);
    assert.deepEqual([refused.status, refused.body.code], [403, 'outside_accessible_folders']);

    addConversation({ cwd: project });
    addConversation({ cwd: '/' });
    addConversation({ cwd: path.dirname(home) });
    assert.equal((await file(image)).raw.toString(), 'pixels');
    assert.equal((await daemon.get(`/api/file-meta?path=img/a.png&cwd=${encodeURIComponent(project)}`)).status, 200);
    for (const p of [path.join(outside, 'other.txt'), path.join(project, 'escape.txt'), '/etc/hosts']) {
      assert.equal((await file(p)).status, 403, p);
    }
    const browse = async (p) => (await daemon.get(`/api/fs?path=${encodeURIComponent(p)}`));
    assert.deepEqual([(await browse(project)).body.parent, (await browse(path.join(project, 'img'))).body.parent], [null, project]);
    assert.equal((await browse(outside)).status, 403);
  });

  test('a folder created in one of a session outside the home directory is reported as such', async (t) => {
    const project = fs.realpathSync.native(fs.mkdtempSync(path.join(path.dirname(home), 'grawd-project-')));
    t.after(() => fs.rmSync(project, { recursive: true, force: true }));
    addConversation({ cwd: project });
    const mkdir = (parentPath) => daemon.post('/api/fs/mkdir', { parentPath, name: 'new', gitInit: true });
    const { status, body } = await mkdir(project);
    const created = path.join(project, 'new');
    assert.deepEqual([status, body.path, body.isGitRepo, body.listing?.current], [201, created, true, created], JSON.stringify(body));
    assert.equal(body.listing.parent, project);
    assert.equal((await mkdir(path.dirname(project))).body.code, 'outside_accessible_folders');
    assert.equal(fs.existsSync(path.join(path.dirname(project), 'new')), false);
  });

  const meta = (p, cwd = '') => daemon.get(`/api/file-meta?path=${encodeURIComponent(p)}&cwd=${encodeURIComponent(cwd)}`);
  const listed = ({ body }) => body.entries.map((entry) => entry.name);

  test('a folder is described by what is in it', async () => {
    const dir = path.join(home, 'çıktı 4');
    fs.mkdirSync(path.join(dir, 'Zeta'), { recursive: true });
    fs.mkdirSync(path.join(dir, 'alt'));
    for (const name of ['ses10.WAV', 'Ses2.mp3', 'a.rs', 'b.png', 'c.mp4', 'd.bin', 'e#1 ']) fs.writeFileSync(path.join(dir, name), 'four');
    const { status, body } = await meta(`file://${encodeURI(dir)}`);
    assert.equal(status, 200);
    const { entries, ...folder } = body;
    assert.deepEqual(folder, {
      resolvedPath: dir, name: 'çıktı 4', ext: '', size: 0, mimeType: 'inode/directory', kind: 'directory', truncated: false,
    });
    const at = (name) => path.join(dir, name);
    const asFile = (name, ext, kind) => ({ name, path: at(name), isDirectory: false, size: 4, ext, kind });
    assert.deepEqual(entries, [
      { name: 'alt', path: at('alt'), isDirectory: true, size: 0, ext: '', kind: 'directory' },
      { name: 'Zeta', path: at('Zeta'), isDirectory: true, size: 0, ext: '', kind: 'directory' },
      asFile('a.rs', '.rs', 'text'), asFile('b.png', '.png', 'image'), asFile('c.mp4', '.mp4', 'video'), asFile('d.bin', '.bin', 'other'),
      asFile('e#1 ', '', 'other'), asFile('Ses2.mp3', '.mp3', 'audio'), asFile('ses10.WAV', '.wav', 'audio'),
    ]);
    for (const entry of entries) assert.equal((await meta(entry.path)).body.kind, entry.kind, entry.name);
    assert.deepEqual((await meta(at('alt'))).body.entries, []);
    assert.deepEqual((await meta('çıktı 4/alt/', home)).body.resolvedPath, at('alt'));
  });

  test('a folder is never sent as a file', async () => {
    fs.mkdirSync(path.join(home, 'folder.txt'));
    const refused = await file('~/folder.txt');
    assert.deepEqual([refused.status, refused.body.error], [404, 'File not found']);
    assert.equal((await daemon.get('/healthz')).status, 200);
  });

  test('a large folder is cut, but only when something is left that may be seen', async () => {
    const dir = path.join(home, 'many');
    fs.mkdirSync(dir);
    for (let i = 1; i <= 250; i++) fs.writeFileSync(path.join(dir, `${i}.txt`), '');
    fs.symlinkSync('/etc/hosts', path.join(dir, 'z-escape.txt'));
    const full = await meta(dir);
    assert.deepEqual([full.body.truncated, full.body.entries.length, listed(full).at(-1)], [false, 250, '250.txt']);
    fs.writeFileSync(path.join(dir, '251.txt'), '');
    const cut = await meta(dir);
    assert.deepEqual([cut.body.truncated, cut.body.entries.length, listed(cut).at(-1)], [true, 250, '250.txt']);
  });

  test('a folder lists no credentials and nothing that leads out', async (t) => {
    const outside = fs.realpathSync.native(fs.mkdtempSync(path.join(path.dirname(home), 'grawd-outside-')));
    t.after(() => fs.rmSync(outside, { recursive: true, force: true }));
    const dir = path.join(home, 'links');
    fs.mkdirSync(path.join(dir, 'real'), { recursive: true });
    fs.mkdirSync(path.join(home, '.config', 'gh'), { recursive: true });
    fs.mkdirSync(path.join(home, '.kube'));
    fs.writeFileSync(path.join(home, '.kube', 'config'), 'secret');
    fs.writeFileSync(path.join(home, '.netrc'), 'secret');
    fs.writeFileSync(path.join(outside, 'x.txt'), 'x');
    const links = {
      'to-file': path.join(home, 'log.txt'), 'to-folder': path.join(dir, 'real'), broken: '/nowhere', loop: path.join(dir, 'loop'),
      etc: '/etc', 'hosts.txt': '/etc/hosts', outside, 'kube.txt': path.join(home, '.kube', 'config'), kube: path.join(home, '.kube'),
    };
    for (const [name, target] of Object.entries(links)) fs.symlinkSync(target, path.join(dir, name));
    const res = await meta(dir);
    assert.deepEqual([listed(res), res.body.truncated], [['real', 'to-folder', 'to-file'], false]);
    assert.equal((await meta(path.join(dir, 'to-folder'))).body.kind, 'directory');

    const atHome = listed(await meta('~/'));
    assert.ok(atHome.includes('links') && atHome.includes('.config'), atHome.join());
    for (const secret of ['.kube', '.netrc']) assert.ok(!atHome.includes(secret), secret);
    const config = listed(await meta('~/.config'));
    for (const secret of ['gh', 'grawd']) assert.ok(!config.includes(secret), secret);
    for (const p of ['~/.kube', path.join(dir, 'kube'), outside, path.join(dir, 'outside'), '/etc']) {
      const refused = await meta(p);
      assert.deepEqual([refused.status, refused.body.entries], [403, undefined], p);
    }

    // The folder of a session counts, also through a link
    addConversation({ cwd: outside });
    assert.deepEqual(listed(await meta(outside)), ['x.txt']);
    assert.ok(listed(await meta(dir)).includes('outside'));
  });

  test('an unreadable folder is an error response', { skip: process.getuid() === 0 }, async (t) => {
    const locked = path.join(home, 'locked');
    fs.mkdirSync(locked, { mode: 0o000 });
    t.after(() => fs.chmodSync(locked, 0o700));
    assert.equal((await meta(locked)).status, 403);
  });

  test('does not follow symlinks out of the home directory or into credentials', async () => {
    fs.symlinkSync('/etc/hosts', path.join(home, 'escape.txt'));
    fs.mkdirSync(path.join(home, '.ssh'));
    fs.writeFileSync(path.join(home, '.ssh', 'id_test'), 'secret');
    fs.symlinkSync(path.join(home, '.ssh', 'id_test'), path.join(home, 'innocent.txt'));
    fs.symlinkSync('/etc', path.join(home, 'etc-link'));
    for (const p of ['/etc/hosts', '~/escape.txt', '~/.ssh/id_test', '~/innocent.txt', '~/.config/grawd/config.json']) {
      assert.equal((await file(p)).status, 403, p);
    }
    assert.equal((await file('~/missing.txt')).status, 404);
    // Credentials that are links themselves, or belong to a sandboxed browser
    fs.mkdirSync(path.join(home, 'dotfiles', 'aws'), { recursive: true });
    fs.writeFileSync(path.join(home, 'dotfiles', 'aws', 'credentials'), 'secret');
    fs.symlinkSync(path.join(home, 'dotfiles', 'aws'), path.join(home, '.aws'));
    const snapProfile = path.join(home, 'snap', 'firefox', 'common', '.mozilla');
    fs.mkdirSync(snapProfile, { recursive: true });
    fs.writeFileSync(path.join(snapProfile, 'logins.json'), '{}');
    for (const p of ['~/.aws/credentials', '~/dotfiles/aws/credentials', path.join(snapProfile, 'logins.json')]) {
      assert.equal((await file(p)).status, 403, p);
    }
    assert.equal((await daemon.get(`/api/fs?path=${encodeURIComponent(path.join(home, 'etc-link'))}`)).status, 403);
    assert.equal((await daemon.post('/api/fs/mkdir', { parentPath: path.join(home, 'etc-link'), name: 'x' })).status, 403);
  });
});

test('a broken config file is reported in one readable line', (t) => {
  const broken = fs.mkdtempSync(path.join(path.dirname(home), 'grawd-broken-'));
  t.after(() => fs.rmSync(broken, { recursive: true, force: true }));
  fs.mkdirSync(path.join(broken, '.config', 'grawd'), { recursive: true });
  fs.writeFileSync(path.join(broken, '.config', 'grawd', 'config.json'), '{oops');
  const { status, stderr } = spawnSync(process.execPath, ['--no-warnings', cli], { env: { ...process.env, HOME: broken }, encoding: 'utf8' });
  assert.equal(status, 1);
  assert.match(stderr, /^\[grawd-daemon\] .*config\.json is not valid JSON; fix it or delete it to start over\n$/);
});

test('a port that is taken is reported in one readable line', async (t) => {
  const other = http.createServer().listen(0, '127.0.0.1');
  t.after(() => other.close());
  await new Promise((resolve) => { other.once('listening', resolve); });
  const { port } = other.address();
  const proc = spawn(process.execPath, [cli], { env: { ...process.env, GRAWD_PORT: String(port), GRAWD_HOST: '127.0.0.1' } });
  t.after(() => proc.kill('SIGKILL'));
  let errors = '';
  proc.stderr.on('data', (d) => { errors += d; });
  assert.equal(await new Promise((resolve) => { proc.once('close', resolve); }), 1);
  assert.doesNotMatch(errors, /^\s+at /m);
  assert.match(errors, new RegExp(`^\\[grawd-daemon\\] cannot listen on 127\\.0\\.0\\.1:${port}: port ${port} is already in use.*\\n$`, 'm'));
});

test('the daemon process starts, serves TLS and stops cleanly', async (t) => {
  const proc = spawn(process.execPath, [cli], { env: { ...process.env, GRAWD_PORT: '0', GRAWD_HOST: '127.0.0.1' } });
  t.after(() => proc.kill('SIGKILL')); // A daemon left behind would keep this file from ever finishing
  let output = '';
  proc.stdout.on('data', (d) => { output += d; });
  proc.stderr.on('data', (d) => { output += d; });
  await waitFor(() => output.includes('listening on https://127.0.0.1'), 'startup', 20_000);
  const exited = new Promise((resolve) => { proc.once('exit', resolve); });
  proc.kill('SIGTERM');
  assert.equal(await exited, 0);
});
