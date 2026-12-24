// On its own: every session that other tests had left watched would wait for the lock as well, one after the other,
// and together they would keep the daemon from answering for longer than the test waits.
import './helpers/env.js';
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { DatabaseSync } from 'node:sqlite';
import { addConversation, appendSteps, createDatabase, resetAgy, startDaemon } from './helpers/harness.js';

const { AGY_DB_PATH } = await import('../src/config.js');

let daemon;
before(async () => {
  createDatabase();
  resetAgy();
  daemon = await startDaemon();
});
after(() => daemon.close());

const reply = (i, content) => ({ step_index: i, type: 'PLANNER_RESPONSE', content, created_at: 't' });

test('a snapshot that could not be read follows with the next change', async (t) => {
  t.mock.method(console, 'error', () => {});
  const phone = await daemon.connect();
  t.after(() => phone.ws.terminate());
  const id = addConversation({ running: true });
  appendSteps(id, [reply(1, 'one')]);
  const blocker = new DatabaseSync(AGY_DB_PATH);
  try {
    blocker.exec('BEGIN EXCLUSIVE');
    phone.ws.send(JSON.stringify({ type: 'watch', sessionId: id, delta: true }));
    phone.ws.send(JSON.stringify({ type: 'ping' }));
    await phone.next('pong');
    await sleep(1200);
    assert.equal(phone.of('transcript_updated').length, 0);
  } finally {
    blocker.close(); // Gives up the lock
  }
  appendSteps(id, [reply(2, 'two')]);
  const { messages } = await phone.next('transcript_updated');
  assert.deepEqual(messages.map((m) => m.text), ['one', 'two']);
});
