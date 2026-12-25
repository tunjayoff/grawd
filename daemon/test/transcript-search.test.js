import { home } from './helpers/env.js';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { after, before, describe, test } from 'node:test';
import { writeConversation } from './helpers/agy-files.js';
import { addConversation, appendSteps, createDatabase, letSettle, resetAgy, startDaemon, transcriptPath, writeStepsDb } from './helpers/harness.js';

const { AGY_CONVERSATIONS_DIR } = await import('../src/config.js');
const store = await import('../src/store.js');
const { searchTranscript } = await import('../src/transcript-search.js');

let daemon;
before(async () => {
  createDatabase();
  resetAgy();
  daemon = await startDaemon();
});
after(() => daemon.close());

const user = (i, text, extra) => ({
  step_index: i, type: 'USER_INPUT', source: 'USER_EXPLICIT', content: `<USER_REQUEST>${text}</USER_REQUEST>`, ...extra,
});
const reply = (i, text, extra) => ({ step_index: i, type: 'PLANNER_RESPONSE', content: text, ...extra });
const conversation = (...steps) => {
  const id = addConversation({ cwd: home });
  appendSteps(id, steps);
  return id;
};
const snippets = async (id, query, options) => (await searchTranscript(id, query, options)).matches.map((m) => m.snippet);

describe('search in a chat', () => {
  test('finds messages of both sides under the ids the phone knows', async () => {
    const id = conversation(
      user(0, 'where is the token?', { created_at: '2026-12-25T10:00:00Z' }), reply(1, 'In the config.'), reply(2, 'The Token is in `config.json`.'),
    );
    const { matches, truncated } = await searchTranscript(id, 'token');
    assert.equal(truncated, false);
    assert.deepEqual(matches.map((m) => [m.role, m.snippet, m.createdAt]), [
      ['user', 'where is the token?', '2026-12-25T10:00:00Z'], ['assistant', 'The Token is in `config.json`.', ''],
    ]);
    const known = store.readTranscriptMessages(id).filter((m) => /token/i.test(m.text)).map((m) => m.id);
    assert.deepEqual(matches.map((m) => m.messageId), known);
  });

  test('not in thoughts, tools or what agy adds to a prompt', async () => {
    const id = conversation(
      { ...user(0, 'hi'), content: '<USER_REQUEST>hi</USER_REQUEST><ADDITIONAL_METADATA>secret</ADDITIONAL_METADATA>' },
      reply(1, '', { thinking: 'secret', tool_calls: [{ name: 'run_command', args: { CommandLine: '"secret"' } }] }),
      { step_index: 2, type: 'GENERIC', source: 'MODEL', content: 'secret' },
      { step_index: 3, type: 'SYSTEM_MESSAGE', content: 'secret' },
    );
    assert.deepEqual(await snippets(id, 'secret'), []);
  });

  test('the four Turkish letters i, accents and white space make no difference', async () => {
    const id = conversation(user(0, 'IŞIK'), reply(1, 'ışık'), user(2, 'İSTANBUL\n  çalışması'), reply(3, 'istanbul c\u0327alıs\u0327ması'), user(4, 'isik'));
    for (const query of ['ışık', 'IŞIK', 'isik', 'İşİk']) assert.equal((await snippets(id, query)).length, 3, query);
    for (const query of ['istanbul çalışması', 'ISTANBUL CALISMASI', '  İstanbul \n calısması ']) assert.equal((await snippets(id, query)).length, 2, query);
  });

  test('nothing in the query has a special meaning', async () => {
    const id = conversation(user(0, 'a.*b (x|y) [z] $1 \\d+ 100%_'), user(1, 'aXXb 5'));
    for (const query of ['.*', '(x|y)', '[z]', '$1', '\\d+', '%_', 'a.*b']) assert.equal((await snippets(id, query)).length, 1, query);
    for (const query of ['a.b', '^a', '(', 'x|z', '"a']) assert.equal((await snippets(id, query)).length, query === '(' ? 1 : 0, query);
    for (const query of ['', '  \n', undefined, null]) assert.deepEqual(await searchTranscript(id, query), { matches: [], truncated: false });
  });

  test('messages that a rewind has taken back are not found', async () => {
    const id = conversation(user(0, 'apple one'), reply(1, 'apple two'), user(2, 'apple three'), user(2, 'pear'), reply(3, 'apple four'));
    assert.deepEqual(await snippets(id, 'apple'), ['apple one', 'apple two', 'apple four']);
    // Nor when nothing has been said since
    writeStepsDb(id, 1);
    letSettle(id);
    assert.deepEqual(await snippets(id, 'apple', { isRunning: false }), ['apple one']);
  });

  test('those that a fork has inherited are, but not what its parent said later', async () => {
    const parent = conversation(user(0, 'apple one'), reply(1, 'apple two'), user(2, 'apple three'), reply(3, 'apple four'));
    const fork = conversation(user(2, 'apple five'));
    writeConversation(AGY_CONVERSATIONS_DIR, fork, { stepCount: 3, references: [{ conversationId: parent, lastStep: 1 }] });
    assert.deepEqual(await snippets(fork, 'apple'), ['apple one', 'apple two', 'apple five']);
    assert.deepEqual(await snippets(fork, 'apple', { limit: 2 }), ['apple two', 'apple five']);
    const { matches: [first] } = await searchTranscript(fork, 'one');
    assert.equal(first.messageId, store.readTranscriptMessages(fork)[0].id);
  });

  test('text that agy has cut off is searched in full', async () => {
    const [cut, whole] = ['the start <truncated 900 bytes>', `the start ${'x'.repeat(900)} needle`];
    const times = { created_at: '2026-12-25T10:00:00Z' };
    const id = conversation(user(0, 'needle first'), reply(1, cut, times), reply(2, 'needle last'), reply(3, cut, { created_at: '2026-12-25T11:00:00Z' }));
    fs.writeFileSync(path.join(path.dirname(transcriptPath(id)), 'transcript_full.jsonl'), `${JSON.stringify(reply(1, whole, times))}\n`);
    const { matches } = await searchTranscript(id, 'needle');
    assert.deepEqual(matches.map((m) => m.messageId.split('-')[1]), ['0', '1', '2']);
    assert.equal((await searchTranscript(id, 'the start')).matches.length, 2, 'what is left of the other one counts too');
  });

  test('of too many matches the latest are kept, in their order', async () => {
    const id = conversation(...Array.from({ length: 150 }, (_, i) => reply(i, `hit ${i}`)));
    const { matches, truncated } = await searchTranscript(id, 'hit', { limit: 3 });
    assert.deepEqual([matches.map((m) => m.snippet), truncated], [['hit 147', 'hit 148', 'hit 149'], true]);
    assert.equal((await searchTranscript(id, 'hit')).matches.length, 100);
    assert.equal((await searchTranscript(id, 'hit', { limit: 150 })).truncated, false);
  });

  test('a snippet shows the place, and never half a sign', async () => {
    const id = conversation(user(0, `${'🙂'.repeat(100)} İĞNE ${'🙂'.repeat(100)}`));
    const [snippet] = await snippets(id, 'iğne');
    assert.match(snippet, /^….*İĞNE.*…$/);
    assert.ok(snippet.length < 170);
    assert.ok(snippet.isWellFormed());
  });

  test('a huge transcript does not hold up the daemon', async () => {
    const id = addConversation();
    const filler = 'lorem ipsum dolor sit amet '.repeat(150);
    const lines = Array.from({ length: 12_000 }, (_, i) => `${JSON.stringify(reply(i, i === 5 ? 'needle' : filler))}\n`);
    fs.mkdirSync(path.dirname(transcriptPath(id)), { recursive: true });
    fs.writeFileSync(transcriptPath(id), lines.join('')); // About 50 MB
    let longest = 0;
    let last = performance.now();
    const timer = setInterval(() => {
      longest = Math.max(longest, performance.now() - last);
      last = performance.now();
    }, 1);
    const startedAt = performance.now();
    const { matches } = await searchTranscript(id, 'needle');
    const took = performance.now() - startedAt;
    clearInterval(timer);
    assert.equal(matches.length, 1);
    assert.ok(longest < took / 5, `blocked for ${Math.round(longest)} of ${Math.round(took)} ms`);

    let looks = 0;
    await searchTranscript(id, 'needle', { isCancelled: () => ++looks > 3 });
    assert.ok(looks < 10, 'nobody waits for it any more');
  });
});

describe('over HTTP', () => {
  const get = (id, rest) => daemon.get(`/api/sessions/${id}/${rest}`);

  test('a match is loaded together with everything after it, in one request', async () => {
    const id = conversation(user(0, 'the needle'), ...Array.from({ length: 1500 }, (_, i) => reply(i + 1, `r${i + 1}`)));
    const { body } = await get(id, 'search?q=NEEDLE&limit=5');
    assert.equal(body.matches.length, 1);
    const [{ messageId }] = body.matches;
    const { messages } = (await daemon.get(`/api/sessions/${id}`)).body;
    assert.ok(!messages.some((m) => m.id === messageId));

    const jump = (await get(id, `earlier?before=${messages[0].id}&until=${messageId}`)).body;
    assert.equal(jump.messages[0].id, messageId);
    assert.deepEqual([jump.hasEarlierMessages, jump.truncated], [false, false]);
    assert.equal(jump.messages.length + messages.length, 1501);
    // Not older than what is there: the usual page
    const page = (await get(id, `earlier?before=${messages[0].id}&until=${messages[0].id}`)).body;
    assert.deepEqual([page.messages.length, page.truncated], [250, false]);
    assert.equal((await get(id, `earlier?before=${messages[0].id}&until=step-0-zzz`)).status, 409);
  });

  test('a jump that is too far comes in parts', async () => {
    const id = conversation(user(0, 'needle'), ...Array.from({ length: 3000 }, (_, i) => reply(i + 1, 'x'.repeat(5000))));
    const { matches: [{ messageId }] } = (await get(id, 'search?q=needle')).body;
    let [oldest] = (await daemon.get(`/api/sessions/${id}`)).body.messages;
    let requests = 0;
    for (let isTruncated = true; isTruncated; requests++) {
      const { raw, body } = await get(id, `earlier?before=${oldest.id}&until=${messageId}`);
      assert.ok(raw.length < 9_000_000);
      assert.ok(body.messages.length > 0);
      [oldest] = body.messages;
      isTruncated = body.truncated;
    }
    assert.equal(oldest.id, messageId);
    assert.ok(requests > 1 && requests < 5);
  });
});
