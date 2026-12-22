// Uses an installed daemon the way the phone does. Usage: node smoke.mjs <folder of a session>
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

process.env.NODE_TLS_REJECT_UNAUTHORIZED = '0';
const folder = fs.realpathSync.native(process.argv[2]);
const { token } = JSON.parse(fs.readFileSync(path.join(os.homedir(), '.config', 'grawd', 'config.json'), 'utf8'));
const call = async (route, body, auth = `Bearer ${token}`) => {
  const res = await fetch(`https://127.0.0.1:7337${route}`, {
    headers: { authorization: auth, 'content-type': 'application/json' },
    ...(body && { method: 'POST', body: JSON.stringify(body) }),
  });
  const text = await res.text();
  let json;
  try { json = JSON.parse(text); } catch { json = text; }
  return { status: res.status, body: json };
};
const step = async (name, run) => { try { console.log('ok  ', name, (await run()) ?? ''); } catch (err) { console.log('FAIL', name, err.message); process.exitCode = 1; } };

await step('a wrong token is refused', async () => assert.equal((await call('/api/status', null, 'Bearer x')).status, 401));
await step('status', async () => {
  const { status, body } = await call('/api/status');
  assert.equal(status, 200);
  return `${body.machineName}, ${body.endpoints.ordered.join(' ')}`;
});
let sessionId;
await step('a session starts agy', async () => {
  const { status, body } = await call('/api/sessions', { cwd: folder });
  assert.equal(status, 201, JSON.stringify(body));
  sessionId = body.session.sessionId;
});
await step('a prompt reaches it', async () => {
  const { status, body } = await call(`/api/sessions/${sessionId}/prompt`, { text: 'hello ü' });
  assert.equal(status, 202, JSON.stringify(body));
  await new Promise((r) => { setTimeout(r, 1000); });
  assert.match(fs.readFileSync(path.join(os.homedir(), 'agy-log.jsonl'), 'utf8'), /"text":"hello ü"/);
});
await step('Git changes', async () => {
  const git = (...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.invalid', ...args], { cwd: folder });
  git('init', '-q');
  fs.writeFileSync(path.join(folder, 'ığü.txt'), 'one\n');
  git('add', '.');
  const { status, body } = await call(`/api/sessions/${sessionId}/git`);
  assert.equal(status, 200, JSON.stringify(body));
  assert.match(body.diff, /b\/ığü\.txt[\s\S]*\+one/);
});
await step('file preview and folder browser', async () => {
  const file = await call(`/api/file?path=${encodeURIComponent(path.join(folder, 'ığü.txt'))}`);
  assert.deepEqual([file.status, file.body], [200, 'one\n']);
  const dir = await call(`/api/fs?path=${encodeURIComponent(path.dirname(folder))}`);
  assert.ok(dir.body.entries.some((e) => e.path === folder), JSON.stringify(dir.body).slice(0, 300));
  const outside = process.platform === 'win32' ? 'C:\\Windows\\win.ini' : '/etc/hosts';
  assert.equal((await call(`/api/file?path=${encodeURIComponent(outside)}`)).status, 403);
});
