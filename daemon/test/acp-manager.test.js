import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import { after, beforeEach, test } from 'node:test';
import { agyLog, liveAgents, resetAgy, setAgyBehavior, waitFor } from './helpers/harness.js';

const { AcpManager } = await import('../src/acp-manager.js');

const managers = [];
let acp;

beforeEach(() => {
  acp?.closeAll();
  resetAgy();
  acp = new AcpManager(() => {});
  managers.push(acp);
});
after(() => managers.forEach((manager) => manager.closeAll()));

const starts = () => agyLog('start').length;

test('concurrent attaches share one agent', async () => {
  const [a, b] = await Promise.all([
    acp.ensureAttached('conv', home),
    acp.ensureAttached('conv', home, { preferredModeId: 'auto' }),
  ]);
  assert.equal(a, b);
  assert.equal(await acp.ensureAttached('conv', home), a);
  assert.equal(starts(), 1);
  await acp.ensureAttached('other', home);
  assert.equal(starts(), 2);
});

test('a failed attach stops its agent and does not block the next attempt', async () => {
  setAgyBehavior({ 'session/resume': 'cannot resume' });
  const attempts = [acp.ensureAttached('conv', home), acp.ensureAttached('conv', home)];
  for (const result of await Promise.allSettled(attempts)) assert.match(result.reason?.message, /cannot resume/);
  assert.deepEqual(liveAgents(), []);
  setAgyBehavior({});
  await acp.ensureAttached('conv', home);
  assert.equal(starts(), 2);
});

test('the late exit of a replaced agent does not detach its successor', async () => {
  const { worker: old } = await acp.ensureAttached('conv', home);
  const oldExit = old.kill();
  const current = await acp.ensureAttached('conv', home);
  assert.notEqual(current.worker, old);
  await oldExit;
  assert.equal(await acp.ensureAttached('conv', home), current);
  assert.equal(starts(), 2);
});

test('a turn that dies with its agent leaves no idle timer behind', async () => {
  await acp.sendPrompt('conv', { cwd: home, text: 'SLOW' });
  const state = acp.sessions.get('conv');
  const { exited } = state.worker;
  process.kill(liveAgents()[0].pid, 'SIGKILL');
  await exited;
  await waitFor(() => !acp.sessions.has('conv'), 'the session to be forgotten');
  assert.equal(state.idleTimer, null);
});
