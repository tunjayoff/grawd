import assert from 'node:assert/strict';
import { test } from 'node:test';
import { SessionRevisions } from '../src/session-revisions.js';

const msg = (id, text = id) => ({ id, text });

test('describes a change by the messages that differ', () => {
  const revisions = new SessionRevisions();
  const first = revisions.commit('s', { messages: [msg('a'), msg('b'), msg('c')], isRunning: true });
  assert.ok(Number.isInteger(first.rev) && first.rev > 0 && first.rev < 2 ** 31);
  assert.equal(first.delta, null, 'nothing to compare with yet');

  const same = revisions.commit('s', { messages: [msg('a'), msg('b'), msg('c')], isRunning: true });
  assert.deepEqual(same, first, 'an equal state keeps its number');

  const { rev, delta } = revisions.commit('s', { messages: [msg('b'), msg('c', 'edited'), msg('d')], isRunning: true });
  assert.ok(rev > first.rev);
  assert.deepEqual(delta, {
    baseRev: first.rev,
    rev,
    payload: {
      sessionId: 's', rev, upserts: [msg('c', 'edited'), msg('d')], removedIds: ['a'], messageOrder: ['b', 'c', 'd'], isRunning: true,
    },
  });
  const flag = revisions.commit('s', { messages: [msg('b'), msg('c', 'edited'), msg('d')], isRunning: false });
  assert.deepEqual([flag.delta.payload.upserts, flag.delta.payload.isRunning], [[], false]);
});

test('sessions are independent and a forgotten one starts over with a new number', () => {
  const revisions = new SessionRevisions();
  const { rev } = revisions.commit('s', { messages: [msg('a')] });
  assert.notEqual(revisions.commit('t', { messages: [msg('a')] }).rev, rev);
  revisions.forget('s');
  const again = revisions.commit('s', { messages: [msg('a')] });
  assert.ok(again.rev > rev);
  assert.equal(again.delta, null);
});
