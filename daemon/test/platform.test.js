import assert from 'node:assert/strict';
import test from 'node:test';
import { fileUriToPath, isInsideDirectory, isValidFolderName, resolveAgyBinary } from '../src/platform.js';
import { findAttachmentPaths, parseTaskLogPath, parseWorkspaceUri, stripUserRequestTags } from '../src/store.js';
import { createLockScanner, isInteractiveAgy, scanWithWindowsNative, splitWindowsCommandLine } from '../src/process-info.js';
import { getNetworkEndpoints } from '../src/system.js';
import { detectModeFromCmdline } from '../src/terminal-bridge.js';

const ipv4 = (address) => [{ family: 'IPv4', internal: false, address }];

test('file URIs become native paths', () => {
  assert.equal(fileUriToPath('file:///home/me/my%20app', 'linux'), '/home/me/my app');
  assert.equal(fileUriToPath('/home/me/app', 'linux'), '/home/me/app');
  assert.equal(fileUriToPath('file:///c%3A/Users/me/my%20app', 'win32'), 'C:\\Users\\me\\my app');
  assert.equal(fileUriToPath('file:///C:/Users/me', 'win32'), 'C:\\Users\\me');
  assert.equal(fileUriToPath('file://C:\\Users\\me', 'win32'), 'C:\\Users\\me');
  assert.equal(fileUriToPath('/C:/Users/me/a.txt', 'win32'), 'C:\\Users\\me\\a.txt');
  assert.equal(fileUriToPath('file://server/share/app', 'win32'), '\\\\server\\share\\app');
  assert.equal(fileUriToPath('file:///C:/100%/a.txt', 'win32'), 'C:\\100%\\a.txt');
  assert.equal(fileUriToPath('src/a.txt', 'win32'), 'src\\a.txt');
});

test('workspace URIs from the conversation database', () => {
  assert.equal(parseWorkspaceUri('["file:///home/me/app"]', 'linux'), '/home/me/app');
  assert.equal(parseWorkspaceUri('["file:///C:/Users/me/app"]', 'win32'), 'C:\\Users\\me\\app');
  assert.equal(parseWorkspaceUri('file:///d:/work', 'win32'), 'D:\\work');
  assert.equal(parseWorkspaceUri('[]', 'win32'), '');
  assert.equal(parseWorkspaceUri('', 'win32'), '');
});

test('home containment check', () => {
  assert.ok(isInsideDirectory('/home/me', '/home/me', 'linux'));
  assert.ok(isInsideDirectory('/home/me', '/home/me/..app', 'linux'));
  assert.ok(!isInsideDirectory('/home/me', '/home/me2', 'linux'));
  assert.ok(!isInsideDirectory('/home/me', '/home/ME/app', 'linux'));
  assert.ok(!isInsideDirectory('/home/me', '/', 'linux'));
  assert.ok(isInsideDirectory('C:\\Users\\Me', 'c:\\users\\me\\app', 'win32'));
  for (const outside of ['C:\\Users\\Me2', 'C:\\', 'D:\\Users\\Me', '\\\\server\\share', '\\\\?\\C:\\Windows']) {
    assert.ok(!isInsideDirectory('C:\\Users\\Me', outside, 'win32'), outside);
  }
});

test('folder names are validated per platform', () => {
  for (const platform of ['linux', 'win32']) {
    assert.ok(isValidFolderName('my app', platform));
    for (const bad of ['', '.', '..', 'a/b', 'a\\b', 'x'.repeat(121)]) assert.ok(!isValidFolderName(bad, platform), bad);
  }
  for (const name of ['a:b', 'what?', 'CON', 'nul.txt', 'trailing.', 'com1']) {
    assert.ok(isValidFolderName(name, 'linux'), name);
    assert.ok(!isValidFolderName(name, 'win32'), name);
  }
});

test('agy executable lookup', () => {
  const installed = 'C:\\Users\\me\\AppData\\Local\\agy\\bin\\agy.exe';
  const env = { Path: 'C:\\Windows;"C:\\Tools"', LOCALAPPDATA: 'C:\\Users\\me\\AppData\\Local' };
  assert.equal(resolveAgyBinary({ platform: 'linux', env: {} }), 'agy');
  assert.equal(resolveAgyBinary({ platform: 'win32', env, exists: (p) => p === installed }), installed);
  assert.equal(resolveAgyBinary({ platform: 'win32', env, exists: (p) => p.startsWith('C:\\Tools') }), 'C:\\Tools\\agy.exe');
  assert.equal(resolveAgyBinary({ platform: 'win32', env, exists: () => false }), 'agy');
  assert.equal(resolveAgyBinary({ platform: 'win32', env: { ...env, GRAWD_AGY_BIN: 'D:\\agy.exe' } }), 'D:\\agy.exe');
});

test('phone uploads are recognised in transcripts and hidden from the message', () => {
  const linux = '/home/me/.gemini/antigravity-cli/brain/c1/.user_uploaded/mobile_1_0.jpg';
  const windows = 'C:\\Users\\Ada Lovelace\\.gemini\\antigravity-cli\\brain\\c1\\.user_uploaded\\mobile_1_0.jpg';
  for (const [platform, upload] of [['linux', linux], ['win32', windows]]) {
    const text = `<USER_REQUEST>\n${upload} what is this?\n</USER_REQUEST>\nThe user has uploaded 1 image(s):\n- ${upload}\nYou can embed`;
    assert.equal(stripUserRequestTags(text, platform), 'what is this?');
    assert.deepEqual(findAttachmentPaths(text, platform), [upload]);
  }
  assert.equal(stripUserRequestTags(`compare C:\\a.txt with ${windows}`, 'win32'), 'compare C:\\a.txt with');
});

test('background task log paths', () => {
  const line = (uri) => `Task logs are available at: ${uri}\nmore`;
  assert.equal(parseTaskLogPath(line('file:///home/me/task-1.log'), 'linux'), '/home/me/task-1.log');
  assert.equal(parseTaskLogPath(line('file:///C:/Users/Ada Lovelace/task-1.log'), 'win32'), 'C:\\Users\\Ada Lovelace\\task-1.log');
  assert.equal(parseTaskLogPath('nothing here', 'win32'), '');
});

test('LAN endpoint selection skips virtual adapters', () => {
  const linux = getNetworkEndpoints(1, { docker0: ipv4('172.17.0.1'), wlan0: ipv4('192.168.1.5'), tailscale0: ipv4('100.1.2.3') }, 'linux');
  assert.deepEqual(linux.ordered, ['https://192.168.1.5:1', 'https://100.1.2.3:1', 'https://127.0.0.1:1']);

  const windows = getNetworkEndpoints(1, {
    'vEthernet (WSL (Hyper-V firewall))': ipv4('172.20.0.1'),
    'VirtualBox Host-Only Network': ipv4('192.168.56.1'),
    'Ethernet 2': ipv4('169.254.3.4'),
    'Wi-Fi': ipv4('192.168.1.5'),
    Tailscale: ipv4('100.1.2.3'),
  }, 'win32');
  assert.deepEqual(windows.ordered, ['https://192.168.1.5:1', 'https://100.1.2.3:1', 'https://127.0.0.1:1']);

  const external = getNetworkEndpoints(1, { 'vEthernet (Default Switch)': ipv4('172.1.0.1'), 'vEthernet (LAN)': ipv4('192.168.1.6') }, 'win32');
  assert.equal(external.lan, 'https://192.168.1.6:1');
});

test('Windows command lines are split and classified', () => {
  assert.deepEqual(
    splitWindowsCommandLine('"C:\\Program Files\\agy\\agy.exe" --add-dir "C:\\a b" -i "say \\"hi\\""'),
    ['C:\\Program Files\\agy\\agy.exe', '--add-dir', 'C:\\a b', '-i', 'say "hi"'],
  );
  const interactive = (cmdline) => isInteractiveAgy(splitWindowsCommandLine(cmdline));
  for (const cmd of ['agy.exe', '"C:\\Users\\me\\agy\\bin\\agy.exe" --mode plan', 'agy.exe -i "why does agy -p fail"']) {
    assert.ok(interactive(cmd), cmd);
  }
  for (const cmd of [
    '"C:\\Program Files\\agy\\agy.exe" acp', 'C:\\agy\\bin\\agy.exe acp --dangerously-skip-permissions',
    'agy.exe --add-dir "C:\\a b" -p hi',
  ]) {
    assert.ok(!interactive(cmd), cmd);
  }
  assert.equal(detectModeFromCmdline('"C:\\agy.exe" --mode plan'), 'plan');
});

/** Stands in for windows/native.js: one bridged terminal (10 -> 11), a plain one, our own worker and a stranger. */
const fakeNative = {
  listProcesses: () => [
    { pid: 10, parentPid: 1, name: 'node.exe' }, { pid: 11, parentPid: 10, name: 'agy.exe' },
    { pid: 20, parentPid: 1, name: 'AGY.EXE' }, { pid: 30, parentPid: 1, name: 'agy.exe' }, { pid: 40, parentPid: 1, name: 'agy.exe' },
  ],
  listProcessTree: (pid) => new Set(pid === 10 ? [10, 11] : [pid]),
  getProcessCommandLine: (pid) => ({ 11: 'agy.exe', 20: '"C:\\agy.exe" --mode plan', 30: 'agy.exe acp' })[pid] || '',
  listHeldLocks: async () => [
    { conversationId: 'bridged', pids: [11] }, { conversationId: 'plain', pids: [20] }, { conversationId: 'worker', pids: [30] },
  ],
};

test('the Windows scan finds terminals opened without the bridge', async () => {
  const locks = await scanWithWindowsNative(fakeNative, [10]);
  assert.deepEqual([...locks], [['plain', { pid: 20, cwd: '', cmdline: '"C:\\agy.exe" --mode plan' }]]);
});

test('a Windows scan without answers is reported as incomplete, and logged once', async (t) => {
  const log = t.mock.method(console, 'error', () => {});
  const scan = createLockScanner((syncedPids) => scanWithWindowsNative({ ...fakeNative, listProcesses: () => [] }, syncedPids));
  assert.equal((await scan()).complete, false);
  assert.equal((await scan()).complete, false);
  assert.equal(log.mock.callCount(), 1);
});
