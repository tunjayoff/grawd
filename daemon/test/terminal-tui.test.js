import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test, { after } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';

// Both have to be set before the modules below work out their paths
const home = fs.mkdtempSync(path.join(os.tmpdir(), 'grawd-tui-'));
process.env.HOME = home;
process.env.USERPROFILE = home;

const isWindows = process.platform === 'win32';
const { TerminalBridge } = await import('../src/terminal-bridge.js');
const { TerminalApprovals } = await import('../src/terminal-approvals.js');
const { configureTerminal } = await import('../src/terminal-config.js');
const { rewindInTerminal } = await import('../src/terminal-rewind.js');
const { readInputBox } = await import('../src/terminal-screen.js');
const file = (rel) => path.resolve(import.meta.dirname, rel);

const MODELS = [{ modelId: 'model-a', name: 'Model A (High)' }, { modelId: 'model-b', name: 'Model B (Low)' }];
const bridge = new TerminalBridge();
const running = new Set(); // Ways to end terminals that a failed test has left open

after(() => {
  for (const kill of running) kill();
  setTimeout(() => {
    fs.rmSync(home, { recursive: true, force: true, maxRetries: 5 });
    if (isWindows) process.exit(); // node-pty keeps its worker threads alive
  }, 500);
});

async function waitFor(check, what, timeoutMs = 20_000) {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const value = await check();
    if (value) return value;
    if (Date.now() > deadline) throw new Error(`Timed out waiting for ${what}`);
    await sleep(50);
  }
}

/** agy-tui.js in the terminal bridge of this platform. */
async function openTerminal(requests = [], messages) {
  const recordFile = path.join(home, `${openTerminal.paths.length}.jsonl`);
  fs.writeFileSync(recordFile, '');
  const agy = [process.execPath, file('fixtures/agy-tui.js'), recordFile, JSON.stringify(requests), ...(messages ? [JSON.stringify(messages)] : [])];
  let kill;
  let hasEnded = false;
  const onEnd = () => {
    hasEnded = true;
    running.delete(kill);
  };
  if (isWindows) {
    const { default: pty } = await import('../../windows/node_modules/node-pty/lib/index.js');
    const terminal = pty.spawn(process.execPath, [file('../../windows/grawd-bridge.js'), ...agy], { cols: 120, rows: 40, cwd: home, useConptyDll: true });
    // ConPTY asks the terminal what it is and waits 3 s for the answer every real terminal gives
    terminal.onData((data) => { if (!hasEnded && data.includes('\x1b[c')) terminal.write('\x1b[?61;6;7;22;23;24;28;32;42c'); });
    terminal.onExit(onEnd);
    kill = () => terminal.kill();
  } else {
    const child = spawn('python3', [file('../../scripts/grawd-bridge.py'), ...agy], { cwd: home, stdio: ['pipe', 'ignore', 'inherit'] });
    child.on('exit', onEnd);
    kill = () => child.kill('SIGKILL');
  }
  running.add(kill);
  const known = new Set(openTerminal.paths);
  const find = async () => (await bridge.listSyncedTerminals()).find((t) => !known.has(t.sockPath) && t.screen?.some((line) => line.includes('Model A')));
  const { sockPath } = await waitFor(find, 'the terminal');
  openTerminal.paths.push(sockPath);
  const records = () => fs.readFileSync(recordFile, 'utf8').split('\n').filter(Boolean).map((line) => JSON.parse(line));
  const term = async () => (await bridge.listSyncedTerminals()).find((t) => t.sockPath === sockPath);
  const stop = async () => {
    await bridge.sendRawKeysToSocket(sockPath, '\x04');
    await waitFor(() => hasEnded, 'the end of the terminal');
  };
  return { sockPath, records, term, stop };
}
openTerminal.paths = [];

test('mode and model are changed with the keys of agy', async () => {
  const { sockPath, records, term, stop } = await openTerminal();
  const configure = (change) => configureTerminal({ sockPath, bridge, models: MODELS, sleep, ...change });
  for (const modeId of ['plan', 'accept-edits', 'default', 'auto']) {
    assert.deepEqual(await configure({ modeId }), { modeId, modelId: 'model-a' });
  }
  assert.deepEqual(await configure({ modelId: 'model-b', modeId: 'plan' }), { modeId: 'plan', modelId: 'model-b' });

  await bridge.sendRawKeysToSocket(sockPath, 'draft ü');
  await waitFor(async () => (await term()).screen.some((line) => line.startsWith('> draft ü')), 'the draft');
  await assert.rejects(configure({ modelId: 'model-a' }), { code: 'terminal_draft' });
  await waitFor(async () => (await term()).screen.some((line) => line === '> draft ü'), 'the draft on its own');
  assert.deepEqual(records(), []);
  await stop();
});

test('a mode that agy does not offer leaves the one that was', async () => {
  process.env.WITHOUT_MODE = 'auto';
  const { sockPath, term, stop } = await openTerminal();
  delete process.env.WITHOUT_MODE;
  await assert.rejects(configureTerminal({ sockPath, bridge, models: MODELS, sleep, modeId: 'auto' }), { code: 'mode_not_offered' });
  assert.match((await term()).screen.findLast((line) => line), /plan · Model A · high$/);
  await stop();
});

test('a conversation is rewound through either list, and the input box is empty again', async () => {
  const long = Array.from({ length: 30 }, (_, i) => `satır ${i}`).join('\n');
  const texts = ['begin', ...Array(11).fill('devam et'), long, 'last'];
  const { sockPath, records, term, stop } = await openTerminal([], texts.map((text, i) => ({ text, step: 2 * i })));
  const readUserSteps = () => {
    const end = Math.min(...records().map(({ rewoundTo }) => rewoundTo));
    return texts.map((_, i) => 2 * i).filter((step) => !(step >= end));
  };
  const rewind = (stepIndex, scope) => rewindInTerminal({
    scope, target: { stepIndex, typed: texts[stepIndex / 2], text: texts[stepIndex / 2], userSteps: readUserSteps() },
    readUserSteps, requireIdle: () => {}, sockPath, bridge, sleep,
  });
  const done = { startsNewSession: false, isBoxClear: true };
  assert.deepEqual(await rewind(24, 'conversation_and_files'), done);
  assert.deepEqual(await rewind(8, 'conversation'), done);
  assert.deepEqual(records(), [{ rewoundTo: 24, withFiles: true }, { rewoundTo: 8, withFiles: false }]);
  assert.equal(readInputBox((await term()).screen).text, '');
  assert.deepEqual(await rewind(0, 'conversation'), { startsNewSession: true, isBoxClear: true });
  await stop();
});

test('approvals are shown in full, answered, and never answered twice', async () => {
  const long = `cat <<'EOF' > çok.txt\n${Array.from({ length: 30 }, (_, i) => `row ${i}`).join('\n')}\nEOF`;
  const wide = `echo ${'a word '.repeat(40)}`.trim();
  const agent = { agentId: '5322df2f-59b0-4313-a86a-a5baabcf0cef', command: 'echo from a subagent' };
  const commands = [long, wide, 'touch a', 'echo a', 'echo b'];
  const { records, term, stop } = await openTerminal([...commands.map((command) => ({ command })), agent, { ...agent, command: 'echo again' }]);

  const events = [];
  const call = (command, i) => ({ id: `c${i}`, name: 'run_command', args: { CommandLine: command, toolSummary: 'x' } });
  const approvals = new TerminalApprovals({
    bridge, sleep, broadcast: (event) => events.push(event),
    readCalls: (_, isSubagent) => (isSubagent
      ? [agent.command, 'echo again'].map((command, i) => ({ ...call(command, `s${i}`), agentId: agent.agentId, agentTitle: 'Runner' }))
      : commands.map(call)),
  });
  const next = () => waitFor(async () => {
    approvals.sync('session', await term());
    return approvals.find('session');
  }, 'an approval');

  for (const [command, kind] of [[long, 'allow_once'], [wide, 'reject_once'], ['touch a', 'allow_always']]) {
    const request = await next();
    assert.deepEqual([request.rawInput.CommandLine, request.isVerified, request.options.length], [command, true, 4]);
    await approvals.respond(request.requestId, request.options.find((o) => o.kind === kind).optionId);
    await assert.rejects(approvals.respond(request.requestId, '1'), { code: 'permission_not_pending' });
  }

  // Somebody at the PC is faster: the answer of the phone must not reach the next dialog
  const outrun = await next();
  assert.equal(outrun.rawInput.CommandLine, 'echo a');
  await bridge.sendRawKeysToSocket((await term()).sockPath, '1');
  await waitFor(async () => (await term()).screen.some((line) => line.trim() === 'echo b'), 'the next dialog');
  await assert.rejects(approvals.respond(outrun.requestId, '1'), { code: 'permission_not_pending' });
  const follower = await next();
  assert.equal(follower.rawInput.CommandLine, 'echo b');
  await approvals.respond(follower.requestId, null, true);

  const fromAgent = await next();
  assert.deepEqual([fromAgent.title, fromAgent.rawInput.CommandLine], ['Runner: Bash', agent.command]);
  await approvals.respond(fromAgent.requestId, '1');
  const again = await next();
  await approvals.respond(again.requestId, '2');
  await waitFor(async () => (await term()).screen.some((line) => line === '>'), 'the way back from the page of the subagent');

  assert.deepEqual(records(), [
    { command: long, key: '1' }, { command: wide, key: '4' }, { command: 'touch a', key: '2' }, { command: 'echo a', key: '1' },
    { command: 'echo b', key: '4' }, { command: agent.command, key: '\x0b' }, { command: 'echo again', key: '2' },
  ]);
  assert.equal(events.filter((e) => e.type === 'permission_request').length, 7);
  assert.equal(events.filter((e) => e.type === 'permission_resolved').length, 7);
  await stop();
});
