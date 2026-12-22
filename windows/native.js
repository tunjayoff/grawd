/**
 * Win32 lookups that have no Node API. Together they replace what the Linux side reads from /proc:
 * which process holds a presence lock, its command line, and its ancestry.
 */
import fs from 'node:fs';
import path from 'node:path';
import koffi from 'koffi';

const kernel32 = koffi.load('kernel32.dll');
const ntdll = koffi.load('ntdll.dll');

const PROCESSENTRY32W = koffi.struct('PROCESSENTRY32W', {
  dwSize: 'uint32',
  cntUsage: 'uint32',
  th32ProcessID: 'uint32',
  th32DefaultHeapID: 'uintptr',
  th32ModuleID: 'uint32',
  cntThreads: 'uint32',
  th32ParentProcessID: 'uint32',
  pcPriClassBase: 'int32',
  dwFlags: 'uint32',
  szExeFile: koffi.array('char16_t', 260, 'String'),
});

const CreateFileW = kernel32.func('intptr __stdcall CreateFileW(str16 name, uint32 access, uint32 share, void *security, uint32 disposition, uint32 flags, intptr template)');
const CloseHandle = kernel32.func('int __stdcall CloseHandle(intptr handle)');
const OpenProcess = kernel32.func('intptr __stdcall OpenProcess(uint32 access, int inherit, uint32 pid)');
const CreateToolhelp32Snapshot = kernel32.func('intptr __stdcall CreateToolhelp32Snapshot(uint32 flags, uint32 pid)');
const Process32FirstW = kernel32.func('int __stdcall Process32FirstW(intptr snapshot, _Inout_ PROCESSENTRY32W *entry)');
const Process32NextW = kernel32.func('int __stdcall Process32NextW(intptr snapshot, _Inout_ PROCESSENTRY32W *entry)');
const GetStdHandle = kernel32.func('intptr __stdcall GetStdHandle(int32 id)');
const GetConsoleMode = kernel32.func('int __stdcall GetConsoleMode(intptr handle, _Out_ uint32 *mode)');
const SetConsoleMode = kernel32.func('int __stdcall SetConsoleMode(intptr handle, uint32 mode)');
const NtQueryInformationFile = ntdll.func('int32 __stdcall NtQueryInformationFile(intptr handle, _Out_ uint8 *status, _Out_ uint8 *info, uint32 length, int32 infoClass)');
const NtQueryInformationProcess = ntdll.func('int32 __stdcall NtQueryInformationProcess(intptr handle, int32 infoClass, _Out_ uint8 *info, uint32 length, _Out_ uint32 *returned)');

const INVALID_HANDLE = -1;
const FILE_READ_ATTRIBUTES = 0x80;
const FILE_SHARE_ALL = 0x7;
const OPEN_EXISTING = 3;
const PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;
const TH32CS_SNAPPROCESS = 0x2;
const STD_INPUT_HANDLE = -10;
const ENABLE_VIRTUAL_TERMINAL_INPUT = 0x200;
const FILE_PROCESS_IDS_USING_FILE_INFORMATION = 47;
const PROCESS_COMMAND_LINE_INFORMATION = 60;
const LOCK_SCAN_CONCURRENCY = 4;

/** PIDs that currently have `filePath` open. Opening for attributes only never conflicts with the owner's lock. */
export function listFileHolders(filePath) {
  const handle = Number(CreateFileW(filePath, FILE_READ_ATTRIBUTES, FILE_SHARE_ALL, null, OPEN_EXISTING, 0, 0));
  if (handle === INVALID_HANDLE) return [];
  try {
    const status = Buffer.alloc(16);
    const info = Buffer.alloc(8 + 8 * 64); // ULONG count, padding, ULONG_PTR pids[]
    if (NtQueryInformationFile(handle, status, info, info.length, FILE_PROCESS_IDS_USING_FILE_INFORMATION) < 0) return [];
    const pids = [];
    for (let i = 0; i < info.readUInt32LE(0); i++) {
      const pid = Number(info.readBigUInt64LE(8 + 8 * i));
      if (pid !== process.pid) pids.push(pid);
    }
    return pids;
  } finally {
    CloseHandle(handle);
  }
}

/**
 * Whether some process holds agy's lock on `filePath`. agy locks the first byte with LockFileEx, so reading
 * it fails; unlike probing with a lock of our own, this can never get in agy's way.
 */
export async function isLockHeld(filePath) {
  let file;
  try {
    file = await fs.promises.open(filePath, 'r');
    await file.read(Buffer.alloc(1), 0, 1, 0);
    return false;
  } catch (err) {
    return err.code === 'EBUSY';
  } finally {
    await file?.close();
  }
}

/**
 * Every held `<conversationId>.lock` in `presenceDir` with the PIDs using it, most recently touched first.
 * agy never deletes these files, so there can be thousands; asking for the PIDs costs milliseconds per
 * file and is done for the few held ones only.
 */
export async function listHeldLocks(presenceDir) {
  const names = await fs.promises.readdir(presenceDir).catch(() => []);
  const files = names.filter((name) => name.endsWith('.lock')).map((name) => path.join(presenceDir, name));
  const held = [];
  async function scan() {
    for (let filePath = files.pop(); filePath; filePath = files.pop()) {
      if (!(await isLockHeld(filePath))) continue;
      const mtimeMs = fs.statSync(filePath, { throwIfNoEntry: false })?.mtimeMs ?? 0;
      held.push({ conversationId: path.basename(filePath, '.lock'), pids: listFileHolders(filePath), mtimeMs });
    }
  }
  await Promise.all(Array.from({ length: LOCK_SCAN_CONCURRENCY }, scan));
  return held.sort((a, b) => b.mtimeMs - a.mtimeMs);
}

export function getProcessCommandLine(pid) {
  const handle = Number(OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid));
  if (!handle) return '';
  try {
    // UNICODE_STRING { USHORT Length; USHORT MaximumLength; PWSTR Buffer; } followed by the text itself
    const info = Buffer.alloc(16 + 65536 + 2);
    if (NtQueryInformationProcess(handle, PROCESS_COMMAND_LINE_INFORMATION, info, info.length, [0]) < 0) return '';
    return info.toString('utf16le', 16, 16 + info.readUInt16LE(0)).trim();
  } finally {
    CloseHandle(handle);
  }
}

export function listProcesses() {
  const snapshot = Number(CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0));
  if (snapshot === INVALID_HANDLE) return [];
  try {
    const processes = [];
    const entry = { dwSize: koffi.sizeof(PROCESSENTRY32W) };
    for (let ok = Process32FirstW(snapshot, entry); ok; ok = Process32NextW(snapshot, entry)) {
      processes.push({ pid: entry.th32ProcessID, parentPid: entry.th32ParentProcessID, name: entry.szExeFile });
    }
    return processes;
  } finally {
    CloseHandle(snapshot);
  }
}

/** `rootPid` and all of its descendants; package-manager shims start the real agy.exe as a child. */
export function listProcessTree(rootPid, processes = listProcesses()) {
  const tree = new Set([rootPid]);
  for (const pid of tree) {
    for (const child of processes) if (child.parentPid === pid) tree.add(child.pid);
  }
  return tree;
}

/** Windows has no SIGTERM: ends a process together with the children it started. */
export function killProcessTree(rootPid) {
  for (const pid of listProcessTree(rootPid)) {
    try {
      process.kill(pid);
    } catch {
      // Already gone
    }
  }
}

/**
 * Makes the console deliver VT sequences (bracketed paste, focus events, modified keys) instead of the
 * reduced key set libuv synthesizes. Recent Node versions already do this in raw mode; older ones do not.
 */
export function enableVirtualTerminalInput() {
  const handle = GetStdHandle(STD_INPUT_HANDLE);
  const mode = [0];
  if (!GetConsoleMode(handle, mode)) return false;
  return Boolean(SetConsoleMode(handle, mode[0] | ENABLE_VIRTUAL_TERMINAL_INPUT));
}
