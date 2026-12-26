// Runs the daemon in a temporary home with the scripted agy, for the Android end-to-end test.
// Prints one JSON line and stops when stdin closes. A line "panel" on stdin opens /tasks in the terminal of `terminalId`.
import { home } from './env.js';
import path from 'node:path';
import { writeConversation } from './agy-files.js';
import { AgyPanels } from './agy-panels.js';
import { AgyRewind } from './agy-rewind.js';
import { addConversation, appendSteps, createDatabase, openFakeTerminal, setStepStatus, startDaemon, writeStepsDb } from './harness.js';

createDatabase();
const sessionId = addConversation({ title: 'Merhaba dünya', cwd: home });
const threeTurnsId = addConversation({ title: 'Üç tur', cwd: home });
const turns = ['bir', 'IŞIK nerede', 'üç'];
appendSteps(threeTurnsId, turns.flatMap((content, i) => [
  { step_index: 2 * i, type: 'USER_INPUT', source: 'USER_EXPLICIT', content },
  { step_index: 2 * i + 1, type: 'PLANNER_RESPONSE', content: `yanıt ${i + 1}` },
]));
const { AGY_CONVERSATIONS_DIR } = await import('../../src/config.js');
writeConversation(AGY_CONVERSATIONS_DIR, threeTurnsId, { stepCount: 6, prompts: [0, 2, 4] });

const terminalId = addConversation({ title: 'Terminal', cwd: home });
const startedAt = new Date();
appendSteps(terminalId, [
  { step_index: 1, type: 'PLANNER_RESPONSE', tool_calls: [{ name: 'run_command', args: { CommandLine: '"npm run dev"', toolSummary: '"Dev server"' } }] },
  {
    step_index: 2, type: 'GENERIC', source: 'MODEL', created_at: startedAt.toISOString(),
    content: `Tool is running as a background task with task id: ${terminalId}/task-2\nTask Description: npm run dev`,
  },
]);
writeStepsDb(terminalId, 3);
const tui = new AgyPanels({ tasks: [{ command: 'npm run dev', startedAt, status: 'running' }], onStop: () => setStepStatus(terminalId, 2, 6) });
const terminal = await openFakeTerminal(terminalId, {
  screen: tui.screen, protocol: 4, onKeys: (t) => tui.press(t.keys.at(-1)), onPrompt: () => { tui.attached = 0; },
  reply: ({ action, attachments }) => {
    if (action !== 'stage_attachments') return undefined;
    tui.attached += attachments.length;
    return { ok: true, staged: true };
  },
});
Object.defineProperty(terminal, 'screen', { get: () => tui.screen });

// A session with three messages that can be rewound. After a rewind to the first one, the next message begins `nextId`
const nextId = addConversation({ title: 'Sonraki', cwd: home });
const rewindId = addConversation({ title: 'Geri sar', cwd: home });
const messages = ['başla', 'devam et', 'son\nmesaj'].map((text, i) => ({ text, step: 2 * i }));
appendSteps(rewindId, messages.flatMap(({ text, step }) => [
  { step_index: step, type: 'USER_INPUT', source: 'USER_EXPLICIT', content: `<USER_REQUEST>\n${text}\n</USER_REQUEST>` },
  {
    step_index: step + 1, type: 'PLANNER_RESPONSE', content: 'tamam',
    ...(step === 4 && { tool_calls: [{ name: 'write_file', args: { Path: JSON.stringify(path.join(home, 'çıktı.txt')), Content: '"x"' } }] }),
  },
]));
writeConversation(AGY_CONVERSATIONS_DIR, rewindId, { stepCount: 6, prompts: messages.map(({ step }) => step), wal: true });
const chat = new AgyRewind({ messages, onRewind: ({ step }) => writeStepsDb(rewindId, step) });
const second = await openFakeTerminal(rewindId, {
  screen: chat.screen, protocol: 4, pid: process.ppid, onKeys: (t) => chat.press(t.keys.at(-1)),
  onPrompt: (t) => { if (chat.isReset) t.conversationId = nextId; },
});
Object.defineProperty(second, 'screen', { get: () => chat.screen });

const daemon = await startDaemon();
const params = new URLSearchParams({
  name: 'test pc',
  token: daemon.config.token,
  pin: daemon.config.tls.pin,
  endpoints: `https://127.0.0.1:${daemon.port}`,
});
console.log(JSON.stringify({ link: `grawd://pair?${params}`, home, sessionId, threeTurnsId, terminalId, rewindId, nextId }));
process.stdin.on('data', (data) => {
  if (!String(data).includes('panel')) return;
  for (const keys of ['\x1b[200~/tasks\x1b[201~', '\r']) tui.press(keys);
});
process.stdin.on('end', () => process.exit(0));
