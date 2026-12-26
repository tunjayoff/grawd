import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import { Screen } from '../../windows/screen.js';
import { readTerminalState } from '../src/terminal-screen.js';
import { closeMention, extractQueued, isDialogOpen, isKeyboardTaken, showsLines } from '../../windows/tui-queue.js';
import { PANELS } from './fixtures/panels.js';

// Output as agy 1.5.32 writes it to a terminal of 24 x 80
const [ROWS, COLS] = [24, 80];
const RULE = '─'.repeat(60);
const HINT = ' (alt+m to send immediately)';
const COMPOSER = `${RULE}\r\n>\r\n${RULE}\r\n`;
const RUNNING = 'esc to cancel';
const IDLE = '? for shortcuts';
const EDIT = '  Press up to edit queued messages';

const working = (...queue) => `⣯  Generating...\r\n${queue.map((row) => `${row}\r\n`).join('')}${COMPOSER}`;
// Draws a second message below the first. The marker of the first row stays, only the cursor passes over it
const SECOND_QUEUED = `\x1b[5A\r⣟\r\n\x1b[2C\x1b[38;2;154;160;166mfirst\x1b[m\x1b[K\r\n▸ second${HINT}\x1b[K\r\n${COMPOSER}${EDIT}`;
// The same for two rows, where a bare line feed also keeps the column
const THIRD_QUEUED = `\x1b[6A\r⣷\r\n\x1b[2Cfirst\n\x1b[5Dsecond\x1b[K\r\n▸ third${HINT}\x1b[K\r\n${COMPOSER}${EDIT}`;
const SPINNER = '\x1b[?25l\r\x1b[5A⣽\x1b[5B\x1b[?25h';

const KEYS = `\r\n\r\n  ↑/↓ Navigate · tab Amend\r\n\r\n${RUNNING}`;
const COMMAND = `Command\r\n${RULE}\r\nRequesting permission for:\r\n   touch a.txt\r\nRun this command?\r\n> 1. Yes, run command\r\n  2. No, cancel${KEYS}`;
const TURN_GOES_ON = `\r\x1b[11A\x1b[J⣟  Running command...\r\n\r\n${COMPOSER}${RUNNING}`;

// agy leaves the input box on the screen and draws its panels below
const panel = (title, keys) => `● Done\r\n${COMPOSER}\r\n${title}\r\n\r\n> first\r\n  second\r\n\r\n${keys}\r\n`;

const SCREENS = {
  empty: ['', [], false],
  'nothing queued': [working() + RUNNING, [], false],
  'one message': [working(`▸ first${HINT}`) + EDIT, ['first'], false],
  'two messages, only the change is drawn': [working(`▸ first${HINT}`) + EDIT + SECOND_QUEUED, ['first', 'second'], false],
  'three messages, only the change is drawn': [
    working(`▸ first${HINT}`) + EDIT + SECOND_QUEUED + THIRD_QUEUED, ['first', 'second', 'third'], false,
  ],
  'the queue is still there after a long wait': [working(`▸ first${HINT}`) + EDIT + SPINNER.repeat(3000), ['first'], false],
  'equal messages are two messages': [working('▸ same', `▸ same${HINT}`) + EDIT, ['same', 'same'], false],
  'a thought above the queue': [`▸ Thought for 3s\r\n\r\n${working(`▸ next${HINT}`)}${EDIT}`, ['next'], false],
  'sent now, but agy finishes its step first': [working('▸ one', '▸ two', '  ⎿  Sending to agent...') + EDIT, ['one', 'two'], false],
  'the queue is sent': [`${working(`▸ first${HINT}`)}${EDIT}\r\x1b[4A\x1b[J${COMPOSER}${RUNNING}`, [], false],
  'renamed or rebound shortcut': [working('▸ one', '▸ two (ctrl+x to send immediately)') + EDIT, ['one', 'two'], false],
  'command approval': [working() + RUNNING + `\r\x1b[4A\x1b[J${COMMAND}`, [], true],
  'file approval': ['Allow creation of this file?\r\n> 1. Yes, allow creation\r\n  2. No, deny creation\r\n\r\n  ↑/↓ Navigate · f full diff', [], true],
  question: [`${RULE}\r\nQuestion 1/1: Tea or coffee?\r\n> 1. Tea\r\n  2. Coffee\r\n  ↑/↓ Navigate · enter Select · esc Skip`, [], true],
  'a written answer': [`Question 2/2: Tea?\r\n  1. [x] Milk\r\n> 2. Write-in...\r\n  Your answer:\r\n  enter Submit All · esc Back\r\n\r\n${RUNNING}`, [], true],
  'folder trust': ['Do you trust the contents of this project?\r\n> Yes, I trust this folder\r\n  No, exit\r\n\r\n  ↑/↓ Navigate · enter Confirm', [], true],
  'the cursor moved on': [`${COMMAND}\x1b[5A\r  1.\r\n> 2.\x1b[4B`, [], true],
  'answered, the turn goes on': [COMMAND + TURN_GOES_ON, [], false],
  'answered, the turn is over': [`${COMMAND}\r\x1b[11A\x1b[J  ⎿  Interrupted\r\n${COMPOSER}${IDLE}`, [], false],
  'a second dialog after the first': [`${COMMAND}${TURN_GOES_ON}\r\x1b[5A\x1b[J${COMMAND}`, [], true],
  'the keys quoted in a reply': [`  ↑/↓ Navigate · enter Select\r\n${COMPOSER}${IDLE}`, [], false],
  ...Object.fromEntries(Object.entries(PANELS).map(([name, [title, keys]]) => [`the panel of /${name}`, [panel(title, keys), [], true]])),
  'the panel of a subagent': ['  ID: 1\r\n  > 1. Yes, approve\r\n    2. No, deny\r\n\r\n  ↑/↓ navigate · enter confirm · esc cancel', [], true],
  'a panel is closed again': [`${panel(...PANELS.tasks)}\x1b[2J\x1b[H> /tasks\r\n  ⎿  Exited /tasks command\r\n${COMPOSER}${IDLE}`, [], false],
  'the keys of panels quoted in a reply': [
    `${Object.values(PANELS).slice(0, 14).map(([, keys]) => keys).join('\r\n')}\r\n${COMPOSER}${IDLE}`, [], false,
  ],
  'words that only begin like the keys': [`${COMPOSER}  Keyboard shortcuts\r\n  ↑/↓ Scrolling`, [], false],
  'a task below the input box': [`${COMPOSER}\r\n  ● [21:24:33] sleep 602 running\r\n${RULE}\r\n${IDLE}`, [], false],
  'the list of agents beside the chat': [`\x1b[23;1H                    │ ${RULE.slice(0, 40)}\r\n ? all keys · alt+] chat     │ ? for shortcuts`, [], true],
  'text above that scrolled away': [`${'line\r\n'.repeat(100)}${working(`▸ first${HINT}`)}${EDIT}`, ['first'], false],
};

function draw(chunks) {
  const screen = new Screen(ROWS, COLS);
  for (const chunk of chunks) {
    if (Array.isArray(chunk)) screen.resize(...chunk);
    else screen.feed(chunk);
  }
  return screen;
}
const show = (chunks) => draw(chunks).lines();

test('queued messages and open dialogs are read from the screen', () => {
  for (const [name, [output, queued, dialog]] of Object.entries(SCREENS)) {
    const lines = show([output]);
    assert.deepEqual([extractQueued(lines), isDialogOpen(lines)], [queued, dialog], `${name}:\n${lines.join('\n').trimEnd()}`);
    assert.deepEqual(show([...output]), lines, `${name}, one character at a time`);
  }
});

test('the daemon reads the same from the screen as the bridges', () => {
  for (const [name, [output, , dialog]] of Object.entries(SCREENS)) {
    const { kind } = readTerminalState(show([output]));
    assert.equal(['approval', 'question', 'panel'].includes(kind), dialog, `${name}: ${kind}`);
  }
});

const VIM = '\x1b[?1049h\x1b[2J\x1b[H{\r\n  "ctrl+k": "approve"\r\n}\r\n~\r\n~\r\n"keybindings.json" 3L, 24B';
const EDITORS = {
  'an editor covers the input box': [[working() + RUNNING, VIM], true],
  'the editor is closed again': [[working() + RUNNING, VIM, '\x1b[?1049l'], false],
  'agy itself uses the whole screen': [[`\x1b[?1049h\x1b[2J\x1b[H● Hi\r\n${COMPOSER}${IDLE}`], false],
  'agy is still starting': [['Loading...'], false],
  'a panel': [[panel(...PANELS.rewind)], true],
};

test('an editor that agy has started takes the keyboard', () => {
  for (const [name, [chunks, expected]] of Object.entries(EDITORS)) {
    assert.equal(isKeyboardTaken(draw(chunks)), expected, name);
  }
});

test('a mention at the end of a prompt is closed with a space', () => {
  for (const text of ['@a', 'see @src/a.txt', 'see\n@çalışma.txt', '@src/', '@']) assert.equal(closeMention(text), `${text} `, text);
  for (const text of ['see @a.txt please', 'me@example.com', '', 'a @b\nc']) assert.equal(closeMention(text), text);
});

const CURSOR = {
  'a full line wraps only when more follows': [['x'.repeat(COLS), '\r\ny'], ['x'.repeat(COLS), 'y']],
  'wide characters take two cells': [['日本\x1b[3Gx'], ['日x']],
  'erase, delete and insert': [['abcdef\x1b[3G\x1b[2X\x1b[1P\x1b[1@'], ['ab  ef'.trimEnd()]],
  'a full-screen program leaves the screen as it was': [['main\x1b[?1049h\x1b[2J\x1b[Heditor', '\x1b[?1049l!'], ['main!']],
  'tabs back and forth': [['a\tb\x1b[2Zc'], ['c       b']],
  'only a part of the screen scrolls': [['1\r\n2\r\n3\r\n4\r\n5\x1b[2;4r\x1b[4;1H\x1b[1S\x1b[;r\x1b[4;1Hx'], ['1', '3', '4', 'x', '5']],
  'a line feed at the end of that part': [['1\r\n2\r\n3\r\n4\x1b[1;3r\x1b[3;1H\ny\x1b[1;1H\x1bM'], ['', '2', '3', '4']],
  'a character is repeated': [['=\x1b[11b a\x1b[11b'], [`${'='.repeat(12)} ${'a'.repeat(12)}`]],
  'once without a number, and with a zero': [['x\x1b[b.\x1b[0b'], ['xx..']],
  'in another colour, and in the next output': [['▀\x1b[m \x1b[3b\x1b[1mA', '\x1b[2', 'b'], ['▀    AAA']],
  'only up to the end of the row, however often': [['ab\x1b[99999999999999999999b', '\x1b[5b\r\nc'], [`a${'b'.repeat(COLS - 1)}`, 'c']],
  'wide characters and accents': [['日\x1b[2bx', '\r\n', 'e\u0301\x1b[2b'], ['日日日x', 'eee']],
  'nothing to repeat': [['\x1b[5bx\x1bc\x1b[5b'], ['']],
  'a smaller window keeps the cursor row': [['1\r\n2\r\n3', [2, COLS]], ['2', '3']],
};

test('the screen follows the cursor', () => {
  for (const [name, [chunks, expected]] of Object.entries(CURSOR)) {
    assert.deepEqual(show(chunks).slice(0, expected.length), expected, name);
  }
});

/** Reproducible nonsense: text, control characters, cursor movements and resizes. */
function randomOutput(seed) {
  let state = seed;
  const random = (n) => { state = (state * 48271) % 2147483647; return state % n; };
  const pieces = ['a', 'bc ', '> ', '▸ x', '─'.repeat(12), '日本', '😀', 'e\u0301', '\n', '\r', '\b', '\t', '\x1bM', '\x1bD', '\x1bE',
    '\x1b7', '\x1b8', '\x1bc', '\x1b[?1049h', '\x1b[?1049l', '\x1b[', '\x1b]0;t', '\x07', '\x1b[;H', '\x1b[38:2:1m'];
  return Array.from({ length: 60 }, () => {
    if (random(20) === 0) return [1 + random(12), 1 + random(30)];
    return Array.from({ length: 5 }, () => (random(2) ? pieces[random(pieces.length)]
      : `\x1b[${random(15)}${random(3) ? '' : `;${random(26)}`}${'ABCDEFGHJKLMPSTXZ@dfsu`aerrbb'[random(29)]}`)).join('');
  });
}

// The screen, the lines that are expected, and whether they are found without and with the cursor
const LIST = ['Tasks', '  first', '> second  ', '  third', ''];
const EXPECTED = {
  'the same': [LIST, LIST, true, true],
  'spaces at the end': [LIST, ['Tasks   ', '  first', '> second'], true, true],
  'the cursor is elsewhere': [LIST, ['Tasks', '> first', '  second'], true, false],
  'a row that the cursor was expected on': [LIST, ['> third'], true, false],
  'a row without the cursor that has it': [LIST, ['  second'], true, false],
  'another text': [LIST, ['  first', '> third'], false, false],
  'another order': [LIST, ['> second', '  first'], false, false],
  'beyond the end': [LIST, ['  third', '', ''], false, false],
  'the space behind the cursor': [LIST, ['>  second'], false, false],
  'an empty row and a lone cursor': [['', '>'], ['>', ''], false, false],
  'a lone cursor': [['>'], [' '], false, false],
  'nothing expected': [LIST, [], true, true],
  'nothing expected of an empty screen': [[], [], true, true],
  'something expected of an empty screen': [[], [''], false, false],
};

test('expected lines are compared with or without the cursor of a list', () => {
  for (const [name, [lines, wanted, loose, exact]] of Object.entries(EXPECTED)) {
    assert.deepEqual([showsLines(lines, wanted), showsLines(lines, wanted, true)], [loose, exact], name);
  }
});

test('Windows and Unix bridges see the same', { skip: process.platform === 'win32' && 'grawd-bridge.py needs a Unix Python' }, () => {
  const script = `
import importlib.util, json, sys
sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("bridge", sys.argv[1])
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)
def show(chunks):
    screen = bridge.Screen(${ROWS}, ${COLS})
    for chunk in chunks:
        screen.resize(*chunk) if isinstance(chunk, list) else screen.feed(chunk)
    lines = screen.lines()
    return [lines, bridge.extract_queued(lines), bridge.is_dialog_open(lines), bridge.is_keyboard_taken(screen)]
given = json.load(sys.stdin)
found = [[bridge.shows_lines(lines, wanted), bridge.shows_lines(lines, wanted, True)] for lines, wanted, *_ in given["expected"]]
print(json.dumps([bridge.PROTOCOL_VERSION, found, [show(chunks) for chunks in given["outputs"]]]))`;
  const bridge = fileURLToPath(new URL('../../scripts/grawd-bridge.py', import.meta.url));
  const outputs = [...Object.values(SCREENS).map(([output]) => [output]), ...Object.values(EDITORS).map(([chunks]) => chunks),
    ...Object.values(CURSOR).map(([chunks]) => chunks), ...Array.from({ length: 200 }, (_, i) => randomOutput(i + 1))];
  const input = JSON.stringify({ outputs, expected: Object.values(EXPECTED) });
  const [protocol, found, fromPython] = JSON.parse(execFileSync('python3', ['-c', script, bridge], { input, maxBuffer: 64 * 1024 * 1024 }));
  const onWindows = fs.readFileSync(new URL('../../windows/grawd-bridge.js', import.meta.url), 'utf8');
  assert.equal(Number(onWindows.match(/PROTOCOL_VERSION = (\d+)/)[1]), protocol);
  assert.deepEqual(found, Object.values(EXPECTED).map(([, , loose, exact]) => [loose, exact]));
  outputs.forEach((chunks, i) => {
    const screen = draw(chunks);
    const lines = screen.lines();
    assert.deepEqual([lines, extractQueued(lines), isDialogOpen(lines), isKeyboardTaken(screen)], fromPython[i], `output ${i}`);
  });
});
