/**
 * Stand-in for the interactive agy TUI: holds a presence lock, records every byte typed into it and
 * shows a queued message on request. Usage: node fake-agy.js <presence.lock> <record file> [agy flags]
 */
import fs from 'node:fs';
import koffi from '../../windows/node_modules/koffi/index.js';

const [lockFile, recordFile] = process.argv.slice(2);
fs.closeSync(fs.openSync(lockFile, 'a'));
lockLikeAgy(lockFile);

/** What agy.exe does: an exclusive LockFileEx on the first byte, held until the process ends. */
function lockLikeAgy(filePath) {
  const kernel32 = koffi.load('kernel32.dll');
  const CreateFileW = kernel32.func('intptr __stdcall CreateFileW(str16, uint32, uint32, void *, uint32, uint32, intptr)');
  const LockFileEx = kernel32.func('int __stdcall LockFileEx(intptr, uint32, uint32, uint32, uint32, _Inout_ uint8 *)');
  const [GENERIC_READ_WRITE, SHARE_READ_WRITE, OPEN_EXISTING, EXCLUSIVE_NO_WAIT] = [0xc0000000, 3, 3, 3];
  const handle = CreateFileW(filePath, GENERIC_READ_WRITE, SHARE_READ_WRITE, null, OPEN_EXISTING, 0, 0);
  if (!LockFileEx(handle, EXCLUSIVE_NO_WAIT, 0, 1, 0, Buffer.alloc(32))) throw new Error('lock is already held');
}

/** As agy does: a line feed only moves the cursor down. Node would write a carriage return as well. */
function keepLineFeeds() {
  const kernel32 = koffi.load('kernel32.dll');
  const handle = kernel32.func('intptr __stdcall GetStdHandle(int32)')(-11);
  const mode = [0];
  kernel32.func('int __stdcall GetConsoleMode(intptr, _Out_ uint32 *)')(handle, mode);
  kernel32.func('int __stdcall SetConsoleMode(intptr, uint32)')(handle, mode[0] | 0x4 | 0x8);
}

const record = (entry) => fs.appendFileSync(recordFile, `${JSON.stringify(entry)}\n`);
process.stdin.setRawMode(true);
keepLineFeeds();
process.stdout.write('\x1b[?2004h\x1b[?1004hfake agy ready\r\n');
record({ size: [process.stdout.columns, process.stdout.rows] });
process.stdout.on('resize', () => record({ size: [process.stdout.columns, process.stdout.rows] }));
process.stdin.setEncoding('utf8');
process.stdin.on('data', (input) => {
  record({ input });
  if (input.includes('queue')) process.stdout.write('\r\n▸ queued message (alt+m to send immediately)\r\n');
  if (input.includes('stairs')) fs.writeSync(1, '\r\none\ntwo\x1b[1A\r\nup\r\n');
  if (input.includes('\x04')) process.exit(7);
});
