// Opt-in: talks to the installed `agy` and spends a little real quota.
//   GRAWD_LIVE_TEST=1 npm test
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { deleteConversation } from '../src/system.js';
import { AcpManager } from '../src/acp-manager.js';

const skip = process.env.GRAWD_LIVE_TEST ? false : 'set GRAWD_LIVE_TEST=1 to run against the real agy';

test('a real turn completes, also after leaving bypass mode', { skip, timeout: 120_000 }, async () => {
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'grawd-live-'));
  const waiting = [];
  const acp = new AcpManager((event) => {
    if (event.type === 'turn_completed' || event.type === 'turn_error') waiting.shift()?.(event);
  });
  let sessionId;
  const ask = async (text) => {
    const finished = new Promise((resolve) => { waiting.push(resolve); });
    await acp.sendPrompt(sessionId, { cwd, text });
    return finished;
  };
  try {
    ({ sessionId } = await acp.createSession({ cwd, modeId: 'bypass' }));
    assert.match((await ask('Reply with only the word READY.')).finalText || '', /READY/i);
    await acp.setMode(sessionId, 'default');
    assert.match((await ask('Reply with only the word AGAIN.')).finalText || '', /AGAIN/i);
  } finally {
    if (sessionId) {
      await acp.close(sessionId);
      await deleteConversation(sessionId);
    }
    acp.closeAll();
    fs.rmSync(cwd, { recursive: true, force: true });
  }
});
