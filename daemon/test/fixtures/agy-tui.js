/**
 * Draws what agy 1.5.32 draws and reacts to the same keys, inside a real terminal bridge on every platform.
 * Usage: node agy-tui.js <record file> <JSON list of requests: { command } or { agentId, command }> [<JSON list of messages
 * that can be rewound to: { text, step }>]
 */
import fs from 'node:fs';
import { AgyRewind } from '../helpers/agy-rewind.js';

const [recordFile, requestList, messageList] = process.argv.slice(2);
const requests = JSON.parse(requestList);
const [cols, rows] = [process.stdout.columns || 120, process.stdout.rows || 40];
const RULE = '─'.repeat(cols);
// Without a personal Google account there is no auto mode
const MODES = ['auto', 'plan', 'default', 'accept-edits'].filter((name) => name !== process.env.WITHOUT_MODE);
const MODELS = { 'model-a': 'Model A (High)', 'model-b': 'Model B (Low)' };

let [mode] = MODES;
let model = 'model-a';
let input = '';
let page = null; // The subagent whose page is open
const chat = ['● Ready'];

const record = (entry) => fs.appendFileSync(recordFile, `${JSON.stringify(entry)}\n`);
const chatWithMessages = messageList && new AgyRewind({
  messages: JSON.parse(messageList), cols, onRewind: ({ step, withFiles }) => record({ rewoundTo: step, withFiles }),
});
const right = (text) => `? for shortcuts${' '.repeat(cols - 15 - text.length)}${text}`;

function status() {
  const [, name, effort] = MODELS[model].match(/^(.+) \((.+)\)$/);
  return right([mode === 'default' ? '' : mode, name, effort.toLowerCase()].filter(Boolean).join(' · '));
}

/** agy leaves the wrapping of long lines to its own layout, so that no line is wider than the terminal. */
const wrap = (text) => text.match(new RegExp(`.{1,${cols}}`, 'gu')) ?? [''];

function dialog({ command }) {
  const lines = command.split('\n');
  const shown = lines.length > 3 ? [...lines.slice(0, 3), `⋯ (${lines.length - 3} lines hidden)`] : lines;
  const start = command.split(' ')[0];
  return [
    'Command', RULE, '', 'Requesting permission for:', ...shown.flatMap((line) => wrap(`   ${line}`)), '', 'Run this command?',
    '> 1. Yes, run command',
    ...wrap(`  2. Yes, and always allow in this conversation for commands that start with '${start}'`),
    ...wrap(`  3. Yes, and always allow for commands that start with '${start}' (Persist to settings.json)`),
    '  4. No, cancel', '', '  ↑/↓ Navigate · tab Amend · ctrl+g edit/expand command', '', status(),
  ];
}

function screen() {
  const [request] = requests;
  if (chatWithMessages) return chatWithMessages.screen;
  if (page) {
    return [
      '  main › self', '  ● running', `  ID: ${page.agentId}`, '  ⚠ Approval Required', `      ${page.command}`,
      '      > 1. Yes, approve', '        2. No, deny', '', '  ↑/↓ navigate · enter confirm · esc cancel', status(),
    ];
  }
  if (request && !request.agentId) return [...chat, ...dialog(request)];
  const strip = request ? [
    ' ┃ self needs approval for Bash', ` ┃ ${'─'.repeat(cols - 6)}`, ' ┃', ` ┃ ● Bash(${request.command})`, ' ┃', ' ┃ ctrl+k approve · alt+j manage',
  ] : [];
  return [...chat, ...strip, RULE, `> ${input}`.trimEnd(), RULE, status()];
}

function draw() {
  process.stdout.write(`\x1b[?25l\x1b[H${screen().slice(-rows).map((line) => `\x1b[2K${line}`).join('\r\n')}${screen().length < rows ? '\r\n\x1b[J' : ''}\x1b[?25h`);
}

function answer(key) {
  const request = requests.shift();
  record({ command: request.command, key });
  chat.push(`● Ran (${request.command.slice(0, 20)})`);
}

function press(key) {
  const [request] = requests;
  if (page) {
    if (key === '2') {
      answer(key);
      // Takes the answered request away the way agy does: only a part of the screen scrolls
      process.stdout.write('\x1b[4;8r\x1b[8;1H\x1b[4S\x1b[;r');
      page.isAnswered = true;
      return false;
    }
    if (key === '\x1b') page = null;
    else record({ ignored: key });
  } else if (request && !request.agentId) {
    if (/^[1-4]$/.test(key)) answer(key);
    else record({ ignored: key });
  } else if (request && key === '\x0b') answer(key);
  else if (request && key === '\x1bj') page = { ...request };
  else if (key === '\x1b[Z') mode = MODES[(MODES.indexOf(mode) + 1) % MODES.length];
  else if (key === '\x7f') input = input.slice(0, -1);
  else if (key === '\r') {
    const id = input.match(/^\/model (.+)$/)?.[1];
    if (MODELS[id]) {
      model = id;
      chat.push(`  ⎿  Model set to ${MODELS[id]}`);
    } else record({ prompt: input });
    input = '';
  } else if (key === '\x1b') record({ escape: true });
  else input += key;
  return true;
}

process.stdin.setRawMode?.(true);
process.stdin.setEncoding('utf8');
process.stdin.on('data', (data) => {
  if (data.includes('\x04')) process.exit(0);
  if (chatWithMessages) {
    // eslint-disable-next-line no-control-regex
    const typed = data.replace(/\x1b\[20[01]~/g, '').match(/\x1b\[[A-Z]|[\x15\x7f]+|[^\x00-\x1f\x7f]+|[\s\S]/gu) ?? [];
    // eslint-disable-next-line no-control-regex
    for (const keys of typed) chatWithMessages.press(/^[^\x00-\x1f\x7f]/.test(keys) ? `\x1b[200~${keys}\x1b[201~` : keys);
    draw();
    return;
  }
  // eslint-disable-next-line no-control-regex
  const keys = data.replace(/\x1b\[20[01]~/g, '').match(/\x1b\[[0-9;]*[A-Za-z]|\x1b[a-z]|\x1b|[\s\S]/gu) ?? [];
  if (keys.map(press).at(-1)) draw();
});
draw();
