// Runs the daemon in a temporary home with the scripted agy, for the Android end-to-end test.
// Prints one JSON line and stops when stdin closes.
import { home } from './env.js';
import { writeConversation } from './agy-files.js';
import { addConversation, appendSteps, createDatabase, startDaemon } from './harness.js';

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
const daemon = await startDaemon();
const params = new URLSearchParams({
  name: 'test pc',
  token: daemon.config.token,
  pin: daemon.config.tls.pin,
  endpoints: `https://127.0.0.1:${daemon.port}`,
});
console.log(JSON.stringify({ link: `grawd://pair?${params}`, home, sessionId, threeTurnsId }));
process.stdin.on('end', () => process.exit(0));
process.stdin.resume();
