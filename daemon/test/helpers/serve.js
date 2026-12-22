// Runs the daemon in a temporary home with the scripted agy, for the Android end-to-end test.
// Prints one JSON line and stops when stdin closes.
import { home } from './env.js';
import { addConversation, createDatabase, startDaemon } from './harness.js';

createDatabase();
const sessionId = addConversation({ title: 'Merhaba dünya', cwd: home });
const daemon = await startDaemon();
const params = new URLSearchParams({
  name: 'test pc',
  token: daemon.config.token,
  pin: daemon.config.tls.pin,
  endpoints: `https://127.0.0.1:${daemon.port}`,
});
console.log(JSON.stringify({ link: `grawd://pair?${params}`, home, sessionId }));
process.stdin.on('end', () => process.exit(0));
process.stdin.resume();
