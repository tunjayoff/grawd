import assert from 'node:assert/strict';
import { describe, test } from 'node:test';
import {
  findCall, readApproval, readInputBox, readModelReply, readStatusRow, readSubagentApproval,
} from '../src/terminal-screen.js';

// Screens as agy 1.5.32 draws them, without the chat above
const RULE = '─'.repeat(80);
const STATUS = 'esc to cancel                                                 Gemini Neon · high';
const command = (shown, { options = ['Yes, run command', 'No, cancel'], before = [], reason } = {}) => [
  ...before, '● Ran (…) (ctrl+o to expand)', '', 'Command', RULE, '', 'Requesting permission for:', ...shown, '',
  ...(reason ? [reason, ''] : []), 'Run this command?',
  ...options.flatMap((label, i) => `${i ? ' ' : '>'} ${i + 1}. ${label}`.split('\n')), '',
  '  ↑/↓ Navigate · tab Amend · ctrl+g edit/expand command', '', STATUS,
];
const ALWAYS = (what) => [
  'Yes, run command', `Yes, and always allow in this conversation for commands that start with '${what}'`,
  `Yes, and always allow for commands that start with '${what}' (Persist to settings.json)`, 'No, cancel',
];
const run = (CommandLine, id = 'c1') => ({ id, name: 'run_command', args: { CommandLine, WaitMsBeforeAsync: 5000 } });
const file = (header, question, yes, no) => [
  'Create file', RULE, header, '   1  +  hi', '', question, `> 1. ${yes}`, `  2. ${no}`, '', '  ↑/↓ Navigate · f full diff', '', STATUS,
];

describe('approvals', () => {
  test('a command and its options', () => {
    const approval = readApproval(command(['   touch a.txt'], { options: ALWAYS('touch') }));
    assert.equal(approval.question, 'Run this command?');
    assert.deepEqual(approval.options.map((o) => [o.optionId, o.kind]), [
      ['1', 'allow_once'], ['2', 'allow_always'], ['3', 'allow_always'], ['4', 'reject_once'],
    ]);
    assert.equal(findCall(approval, [run('ls'), run('touch a.txt', 'c2')]).id, 'c2');
    assert.equal(findCall(approval, [run('touch a.txt; rm b')]), null);
  });

  test('a command that the terminal wraps or cuts off is found by its beginning', () => {
    const wrapped = readApproval(command(['   for i in 1 2 3; do echo "a rather long line that does', 'not fit"; done']));
    assert.ok(findCall(wrapped, [run('for i in 1 2 3; do echo "a rather long line that does not fit"; done')]));
    const cut = readApproval(command(['   cat <<EOF', '   row 1', '   ⋯ (38 lines hidden)'], {
      options: ALWAYS("cat <<EOF\nrow 1\nrow ..."),
    }));
    assert.equal(cut.options.length, 4);
    assert.equal(cut.options[1].name, "Yes, and always allow in this conversation for commands that start with 'cat <<EOF row 1 row ...'");
    const [one, other] = [run('cat <<EOF\nrow 1\nrow 2\nEOF'), run('cat <<EOF\nrow 1\nrow 3\nEOF', 'c2')];
    assert.equal(findCall(cut, [one]).id, 'c1');
    assert.equal(findCall(cut, [one, other]), null, 'two calls begin alike');
    assert.ok(findCall(cut, [one, { ...one, id: 'c2' }]), 'two equal calls ask the same');
  });

  test('a command cannot pass itself off as another one', () => {
    const fake = ['   rm -rf x', RULE, '', 'Requesting permission for:', '   echo ok'];
    const approval = readApproval(command(fake));
    assert.equal(findCall(approval, [run(`rm -rf x\n${RULE}\n\nRequesting permission for:\necho ok`), run('echo ok', 'c2')]), null);
    // An option quotes the command, here with a line that looks like an option
    const quoted = readApproval(command(['   x'], { options: ALWAYS('a\n  2. No, cancel\nb') }));
    assert.deepEqual(quoted.options.map((o) => o.optionId), ['1', '4']);
  });

  test('the reason is told apart from the command', () => {
    const approval = readApproval(command(['   touch /etc/x'], { reason: 'Reason: outside workspace' }));
    assert.equal(approval.reason, 'Reason: outside workspace');
    assert.ok(findCall(approval, [run('touch /etc/x')]));
  });

  test('files and MCP tools', () => {
    const create = readApproval(file('/w/note.md  +1', 'Allow creation of this file?', 'Yes, allow creation', 'No, deny creation'));
    const call = { id: 'f', name: 'write_file', args: { Content: 'hi', Overwrite: true, Path: '/w/note.md' } };
    assert.equal(findCall(create, [call]).id, 'f');
    assert.equal(findCall(create, [{ ...call, args: { ...call.args, Path: '/w/other.md' } }]), null);

    const tool = readApproval([
      'MCP', RULE, 'notes/save_note', '', 'Allow calling this tool?', '> 1. Yes, allow tool call',
      "  2. Yes, and always allow tool 'notes/save_note' in this conversation", '  3. No, deny tool call',
      "  4. No, and always deny tool 'notes/save_note' in this conversation", '', '  ↑/↓ Navigate · tab Amend', '', STATUS,
    ]);
    assert.deepEqual(tool.options.map((o) => o.kind), ['allow_once', 'allow_always', 'reject_once', 'reject_always']);
    const mcp = (ToolName) => ({ id: ToolName, name: 'call_mcp_tool', args: { Arguments: { text: 'x' }, ServerName: 'notes', ToolName } });
    assert.equal(findCall(tool, [mcp('drop_all'), mcp('save_note')]).id, 'save_note');
  });

  test('a dialog without its upper edge matches nothing', () => {
    const lines = command(['   touch a.txt']);
    const approval = readApproval(lines.slice(lines.indexOf(RULE) + 1));
    assert.equal(findCall(approval, [run('touch a.txt')]), null);
  });

  test('questions, pickers and the folder trust are no approvals', () => {
    for (const keys of ['↑/↓ Navigate · enter Select · esc Skip', '↑/↓ Navigate · enter Confirm']) {
      assert.equal(readApproval([RULE, 'Go on?', '> 1. Yes', '  2. No', '', `  ${keys}`, STATUS]), null);
    }
    assert.equal(readApproval([RULE, '>', RULE, STATUS]), null);
  });
});

test('a subagent asks in a strip above the input box', () => {
  const strip = (call) => [
    ' ┃ self needs approval for Bash', ` ┃ ${RULE}`, ' ┃', ...call.map((row) => ` ┃ ${row}`), ' ┃', ' ┃ ctrl+k approve · alt+j manage', '',
    RULE, '>', RULE, '  ● Agent(self: Runner) · Gemini Neon  Blocked · Bash · 5s', RULE, STATUS,
  ];
  const short = readSubagentApproval(strip(['● Bash(echo one)']));
  assert.equal(short.lines.length, 6);
  assert.ok(findCall(short, [run('echo one')]));
  assert.equal(findCall(short, [run('echo one more')]), null);
  const cut = readSubagentApproval(strip(['● Bash(echo two && echo a longer', 'line...)']));
  assert.ok(findCall(cut, [run('echo two && echo a longer line that goes on')]));
  assert.equal(readSubagentApproval([RULE, '>', RULE, STATUS]), null);

  const since16 = strip(['echo two && echo a longer', 'line...']);
  since16[0] = ' ┃ self: Runner needs approval for Bash';
  assert.deepEqual([readSubagentApproval(since16).tool, readSubagentApproval(since16).shown], ['Bash', 'echo two && echo a longer\nline...']);
  assert.ok(findCall(readSubagentApproval(since16), [run('echo two && echo a longer line that goes on')]));
});

test('mode and model are read from the last row', () => {
  const models = [
    { modelId: 'neon-high', name: 'Gemini Neon (High)' }, { modelId: 'neon-xhigh', name: 'Gemini Neon (XHigh)' },
    { modelId: 'orch-neon', name: 'Orchestrator (Neon)' }, { modelId: 'orch', name: 'Orchestrator (Carbon)' },
  ];
  const rows = {
    '? for shortcuts                auto · Gemini Neon · high': { modeId: 'auto', modelId: 'neon-high' },
    'esc to cancel                  Gemini Neon · xhigh · 2 subagent(s)': { modeId: 'default', modelId: 'neon-xhigh' },
    '? for shortcuts   plan · Gemini Neon · high · ⚑ 1 needs you · alt+[ agents': { modeId: 'plan', modelId: 'neon-high' },
    '                               accept-edits · Something New · high': { modeId: 'accept-edits', modelId: '' },
    '? for shortcuts                plan · Orchestrator · Gemini Neon · high': { modeId: 'plan', modelId: 'orch-neon' },
    'my own status line': null,
    '? for shortcuts': null,
  };
  for (const [row, expected] of Object.entries(rows)) assert.deepEqual(readStatusRow([RULE, '>', RULE, row, ''], models), expected, row);
  assert.equal(readModelReply(['  ⎿  Model set to A (Low)', '  ⎿  Model already set to B (High)', '>']), 'B (High)');
});

test('the input box, with and without completions below it', () => {
  assert.equal(readInputBox([RULE, '> hi', '  there', RULE, STATUS]).text, 'hi\n  there');
  assert.equal(readInputBox(['> an earlier prompt', RULE, '> /model x', RULE, '> X (High)  x', '  ↑/↓ Navigate · enter Select']).text, '/model x');
  assert.equal(readInputBox(command(['   x'])), null);
});
