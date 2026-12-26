#!/usr/bin/env python3
"""
Transparent PTY wrapper for interactive `agy` sessions.
Keeps the terminal TUI 100% native while exposing a local Unix socket so
grawd-daemon can inspect the active conversation ID and inject prompts
or cancel keys directly into this live terminal session.

Runs on Linux and macOS with nothing but the system Python (3.9+).
"""

import codecs
import ctypes
import fcntl
import json
import os
import pty
import re
import select
import signal
import socket
import struct
import sys
import termios
import time
import tty
import unicodedata
from collections import deque

SOCK_DIR = os.path.expanduser("~/.config/grawd/terminals")
PRESENCE_MARKER = "/antigravity-cli/presence/"
# 2: requests longer than 64 KB. 3: reports the screen, and types keys only while the expected lines are on it.
# 4: compares these lines together with the cursor of a list if they are to be "exact", and reports the width
PROTOCOL_VERSION = 4
MAX_REQUEST_BYTES = 8 * 1024 * 1024  # keep in sync with terminal-bridge.js
REQUEST_TIMEOUT_S = 1.0
ATTACHMENT_SETTLE_S = 0.16
PASTE_SETTLE_S = 0.10
BRACKETED_PASTE_START = b"\x1b[200~"
BRACKETED_PASTE_END = b"\x1b[201~"
FOCUS_ENABLE = b"\x1b[?1004h"
FOCUS_DISABLE = b"\x1b[?1004l"
FOCUS_IN = b"\x1b[I"
FOCUS_OUT = b"\x1b[O"
# The shortcut label is matched loosely: agy may name it "alt+m" or "option+m", and users can rebind it.
SEND_NOW_HINT_RE = re.compile(r"\s*\(\S+ to send immediately\)\s*$")
# After that key agy finishes the step it is in first, and the messages wait above this row
SENDING_ROW_RE = re.compile(r"^\s*⎿\s+Sending to agent")
QUEUED_ROW_RE = re.compile(r"^\s*[▸▶]\s+(.+)$")
# Every dialog of agy (approvals, questions, folder trust, pickers) ends with a row of keys: that of a list or of a text.
# So do its panels, for example those of /tasks, /resume, /context and /diff. Keep in sync with windows/tui-queue.js
DIALOG_KEYS_RE = re.compile(
    r"^\s*(?:Keyboard: |↑/↓ (?:[Nn]avigate|[Ss]croll)\b|←/→ switch view\b|enter Submit(?: All)? · esc Back)"
)
# The list of agents beside the chat (agy 1.6): the keyboard belongs to it, and this key leads back
AGENTS_VIEW_RE = re.compile(r"alt\+\] chat\s+│")
RULE_RE = re.compile(r"^\s*─{10,}\s*$")
TERMINAL_TOKEN_RE = re.compile(
    r"\x1b\[([0-9:;<=>?]*)([ -/]*)([@-~])"  # CSI
    r"|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|\x1b[PX^_][^\x1b]*\x1b\\"  # OSC and other strings
    r"|\x1b[ -/]*([0-OQ-WYZ\\`-~])"
    r"|([\x00-\x1a\x1c-\x1f\x7f])"
    r"|([^\x00-\x1f\x7f]+)"
)
MAX_PENDING_SEQUENCE = 4096
# While a file is being named at the end of the text, agy lists matches, and Enter would pick one instead of sending.
# Keep in sync with windows/tui-queue.js
ENDS_IN_MENTION_RE = re.compile(r"(?:^|\s)@\S*$")


class Screen:
    """What the terminal shows. agy only draws the cells that change, so its output cannot be read without this.

    Covers what agy uses, not every terminal feature. Keep in sync with windows/screen.js.
    """

    def __init__(self, rows: int, cols: int):
        self.rows, self.cols = max(1, rows), max(1, cols)
        self.cells = [self._blank() for _ in range(self.rows)]
        self.row = self.col = 0
        self.saved = (0, 0)
        self.last_char = ""  # What CSI b repeats
        self.top, self.bottom = 0, self.rows  # The rows that scroll, without the last of these two
        self.main_cells = None  # The normal screen while a full-screen program covers it
        self.pending = ""
        self.reports_keys = False  # Whether agy asked for the keyboard protocol of kitty

    def _blank(self) -> list[str]:
        return [" "] * self.cols

    def lines(self) -> list[str]:
        return ["".join(row).rstrip() for row in self.cells]

    def resize(self, rows: int, cols: int) -> None:
        rows, cols = max(1, rows), max(1, cols)
        surplus = max(0, self.row + 1 - rows)
        self.rows, self.cols = rows, cols
        self.top, self.bottom = 0, rows
        fit = lambda cells: ([(r + [" "] * cols)[:cols] for r in cells[surplus:]] + [self._blank() for _ in range(rows)])[:rows]
        self.cells = fit(self.cells)
        self.main_cells = self.main_cells and fit(self.main_cells)
        self.row, self.col = self.row - surplus, min(self.col, cols - 1)

    def feed(self, text: str) -> None:
        text = self.pending + text
        self.pending = ""
        pos = 0
        while pos < len(text):
            token = TERMINAL_TOKEN_RE.match(text, pos)
            if not token:
                if len(text) - pos <= MAX_PENDING_SEQUENCE:
                    self.pending = text[pos:]  # The rest of the sequence comes with the next output
                    return
                pos += 1
                continue
            pos = token.end()
            params, intermediate, final, escape, control, printable = token.groups()
            if printable:
                self._print(printable)
            elif control:
                self._control(control)
            elif final and not intermediate:
                self._csi(params, final)
            elif escape:
                self._escape(escape)

    def _line_feed(self) -> None:
        if self.row == self.bottom - 1:
            self._scroll(self.top, 1)
        elif self.row < self.rows - 1:
            self.row += 1

    def _scroll(self, top: int, count: int) -> None:
        """Moves the rows from `top` to the end of the scrolling area up, or down if `count` is negative."""
        area = self.cells[top : self.bottom]
        blanks = [self._blank() for _ in range(min(abs(count), len(area)))]
        self.cells[top : self.bottom] = area[len(blanks) :] + blanks if count > 0 else blanks + area[: len(area) - len(blanks)]

    def _print(self, text: str) -> None:
        for char in text:
            width = 0 if unicodedata.combining(char) or char in "\u200d\ufe0e\ufe0f" else 1
            if width and unicodedata.east_asian_width(char) in "WF":
                width = min(2, self.cols)
            if not width:
                continue
            # The cursor stays behind the last column until something else is printed
            if self.col + width > self.cols:
                self.col = 0
                self._line_feed()
            self.cells[self.row][self.col : self.col + width] = [char, ""][:width]
            self.col += width
            self.last_char = char

    def _repeat(self, count: int) -> None:
        """Prints the last character again, like tmux only up to the end of the row. agy uses this for TERM=tmux-256color."""
        if self.last_char:
            width = 2 if unicodedata.east_asian_width(self.last_char) in "WF" else 1
            self._print(self.last_char * min(count, (self.cols - self.col) // width))

    def _control(self, char: str) -> None:
        if char == "\n":
            self.col = min(self.col, self.cols - 1)
            self._line_feed()
        elif char == "\r":
            self.col = 0
        elif char == "\b":
            self.col = max(0, min(self.col, self.cols - 1) - 1)
        elif char == "\t":
            self.col = min(self.cols - 1, (self.col // 8 + 1) * 8)

    def _escape(self, final: str) -> None:
        if final == "M":
            if self.row == self.top:
                self._scroll(self.top, -1)
            elif self.row > 0:
                self.row -= 1
        elif final == "D":
            self._line_feed()
        elif final == "E":
            self.col = 0
            self._line_feed()
        elif final == "7":
            self.saved = (self.row, self.col)
        elif final == "8":
            self._move(*self.saved)
        elif final == "c":
            self.__init__(self.rows, self.cols)

    def _move(self, row: int, col: int) -> None:
        self.row, self.col = max(0, min(row, self.rows - 1)), max(0, min(col, self.cols - 1))

    def _csi(self, params: str, final: str) -> None:
        if params[:1] in ("?", "<", "=", ">"):
            if params in ("?1049", "?1047", "?47") and final in "hl":
                self._full_screen(final == "h")
            elif final == "u" and params[0] in "<>":
                self.reports_keys = params[0] == ">"
            return
        numbers = [int(n) if n.isdigit() else 0 for n in params.split(";")]
        first = numbers[0]
        count = max(1, first)
        row, col = self.row, min(self.col, self.cols - 1)
        line = self.cells[row]
        if final == "A":
            self._move(row - count, col)
        elif final in "Be":
            self._move(row + count, col)
        elif final in "Ca":
            self._move(row, col + count)
        elif final == "D":
            self._move(row, col - count)
        elif final == "E":
            self._move(row + count, 0)
        elif final == "F":
            self._move(row - count, 0)
        elif final in "G`":
            self._move(row, count - 1)
        elif final == "d":
            self._move(count - 1, col)
        elif final in "Hf":
            self._move(count - 1, max(1, numbers[1] if len(numbers) > 1 else 1) - 1)
        elif final == "Z":
            self._move(row, max(0, ((col + 7) // 8 - count) * 8))
        elif final == "s":
            self.saved = (row, col)
        elif final == "u":
            self._move(*self.saved)
        elif final == "J":
            if first == 0:
                line[col:] = [" "] * (self.cols - col)
                self.cells[row + 1 :] = [self._blank() for _ in range(self.rows - row - 1)]
            elif first == 1:
                line[: col + 1] = [" "] * (col + 1)
                self.cells[:row] = [self._blank() for _ in range(row)]
            elif first == 2:
                self.cells = [self._blank() for _ in range(self.rows)]
        elif final == "b":
            self._repeat(count)
        elif final == "K":
            start, end = (0, col + 1) if first == 1 else (0 if first == 2 else col, self.cols)
            line[start:end] = [" "] * (end - start)
        elif final == "X":
            end = min(self.cols, col + count)
            line[col:end] = [" "] * (end - col)
        elif final == "P":
            self.cells[row] = (line[:col] + line[col + count :] + self._blank())[: self.cols]
        elif final == "@":
            self.cells[row] = (line[:col] + [" "] * min(count, self.cols) + line[col:])[: self.cols]
        elif final in "ST":
            self._scroll(self.top, count if final == "S" else -count)
        elif final in "LM":
            if self.top <= row < self.bottom:
                self._scroll(row, count if final == "M" else -count)
        elif final == "r":
            last = numbers[1] if len(numbers) > 1 else 0
            top, bottom = count - 1, min(last or self.rows, self.rows)
            if bottom - top > 1:
                self.top, self.bottom = top, bottom
                self._move(0, 0)

    def _full_screen(self, on: bool) -> None:
        if on and self.main_cells is None:
            self.main_cells, self.saved = self.cells, (self.row, self.col)
            self.cells = [self._blank() for _ in range(self.rows)]
        elif not on and self.main_cells is not None:
            self.cells, self.main_cells = self.main_cells, None
            self._move(*self.saved)


def extract_queued(lines: list[str]) -> list[str]:
    """The messages waiting in agy's queue: the block of rows whose last one names the key that sends them now."""
    last = next((i for i in range(len(lines) - 1, -1, -1) if SEND_NOW_HINT_RE.search(lines[i]) or SENDING_ROW_RE.match(lines[i])), None)
    if last is not None and SENDING_ROW_RE.match(lines[last]):
        last -= 1
    queued = []
    while last is not None and last >= 0:
        row = QUEUED_ROW_RE.match(SEND_NOW_HINT_RE.sub("", lines[last]))
        if not row:
            break
        queued.insert(0, row.group(1).strip())
        last -= 1
    return queued


def composer_row(lines: list[str]) -> int:
    """The first row of the input box, or -1 when it is not on the screen."""
    return max((i for i, line in enumerate(lines[1:], 1) if line.startswith(">") and RULE_RE.match(lines[i - 1])), default=-1)


def is_dialog_open(lines: list[str]) -> bool:
    """Whether the keyboard belongs to something else than the input box: mostly a dialog, which Enter would confirm."""
    if any(AGENTS_VIEW_RE.search(line) for line in lines[-2:]):
        return True
    keys = max((i for i, line in enumerate(lines) if DIALOG_KEYS_RE.match(line)), default=-1)
    # An open dialog replaces the input box or is drawn below it; an input box further down means that the keys are
    # only quoted in the chat
    return keys > composer_row(lines)


def is_keyboard_taken(screen: Screen) -> bool:
    """Whether text typed now would not reach the input box: because of a dialog, or of an editor that agy has started."""
    lines = screen.lines()
    is_covered = screen.main_cells is not None and composer_row(lines) < 0
    return is_covered or is_dialog_open(lines)


def shows_lines(lines: list[str], expected: list, exact: bool = False) -> bool:
    """
    Whether these lines are on the screen, one below the other, wherever the cursor of a dialog is. With `exact`, the
    cursor has to be where it is expected as well: some keys act on the row that it is on.
    """
    def plain(line):
        line = line.rstrip(" ")
        return " " + line[1:] if line.startswith(">") and not exact else line

    screen, wanted = [plain(line) for line in lines], [plain(str(line)) for line in expected]
    return any(screen[i:i + len(wanted)] == wanted for i in range(len(screen) - len(wanted) + 1))


def _open_files_procfs(pid: int):
    fd_dir = f"/proc/{pid}/fd"
    try:
        entries = os.listdir(fd_dir)
    except OSError:
        return
    for entry in entries:
        try:
            yield os.readlink(os.path.join(fd_dir, entry))
        except OSError:
            continue


# Constants and struct sizes from <sys/proc_info.h>. macOS has no /proc, and libproc answers in
# microseconds, whereas spawning lsof on every daemon poll would stall the PTY loop.
_PROC_PIDLISTFDS = 1
_PROC_PIDFDVNODEPATHINFO = 2
_PROX_FDTYPE_VNODE = 1
_PROC_FDINFO = struct.Struct("=iI")  # struct proc_fdinfo { int32_t proc_fd; uint32_t proc_fdtype; }
_VNODE_FDINFO_SIZE = 1200  # sizeof(struct vnode_fdinfowithpath)
_VNODE_PATH_OFFSET = 176  # offsetof(struct vnode_fdinfowithpath, pvip.vip_path)

_libproc = None


def _load_libproc():
    global _libproc
    if _libproc is None:
        lib = ctypes.CDLL("/usr/lib/libproc.dylib")
        lib.proc_pidinfo.argtypes = [ctypes.c_int, ctypes.c_int, ctypes.c_uint64, ctypes.c_void_p, ctypes.c_int]
        lib.proc_pidinfo.restype = ctypes.c_int
        lib.proc_pidfdinfo.argtypes = [ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_void_p, ctypes.c_int]
        lib.proc_pidfdinfo.restype = ctypes.c_int
        _libproc = lib
    return _libproc


def _open_files_libproc(pid: int):
    lib = _load_libproc()
    needed = lib.proc_pidinfo(pid, _PROC_PIDLISTFDS, 0, None, 0)
    if needed <= 0:
        return
    # Leave headroom for descriptors opened between the two calls
    fds = ctypes.create_string_buffer(needed + 32 * _PROC_FDINFO.size)
    used = lib.proc_pidinfo(pid, _PROC_PIDLISTFDS, 0, fds, len(fds))
    if used <= 0:
        return
    info = ctypes.create_string_buffer(_VNODE_FDINFO_SIZE)
    for i in range(used // _PROC_FDINFO.size):
        fd, fd_type = _PROC_FDINFO.unpack_from(fds, i * _PROC_FDINFO.size)
        if fd_type != _PROX_FDTYPE_VNODE:
            continue
        got = lib.proc_pidfdinfo(pid, fd, _PROC_PIDFDVNODEPATHINFO, info, _VNODE_FDINFO_SIZE)
        if got < _VNODE_FDINFO_SIZE:
            continue
        yield os.fsdecode(info.raw[_VNODE_PATH_OFFSET:].split(b"\0", 1)[0])


def find_conversation_id(child_pid: int) -> str:
    open_files = _open_files_libproc if sys.platform == "darwin" else _open_files_procfs
    try:
        for target in open_files(child_pid):
            if PRESENCE_MARKER in target and target.endswith(".lock"):
                return os.path.basename(target)[:-5]
    except (OSError, AttributeError):
        # libproc unavailable: the daemon still matches this terminal by PID through its own scan
        pass
    return ""


def get_winsize(fd: int) -> bytes:
    try:
        return fcntl.ioctl(fd, termios.TIOCGWINSZ, b"\x00" * 8)
    except OSError:
        return struct.pack("HHHH", 40, 120, 0, 0)


def terminal_size(fd: int) -> tuple[int, int]:
    rows, cols = struct.unpack("HHHH", get_winsize(fd))[:2]
    return rows or 40, cols or 120


def set_winsize(fd: int, winsize: bytes) -> None:
    try:
        fcntl.ioctl(fd, termios.TIOCSWINSZ, winsize)
    except OSError:
        pass


def write_all(fd: int, data: bytes) -> None:
    view = memoryview(data)
    while view:
        written = os.write(fd, view)
        view = view[written:]


def decode_wait_status(status: int) -> int:
    if os.WIFSIGNALED(status):
        return 128 + os.WTERMSIG(status)
    return os.WEXITSTATUS(status)


def drain_output(master_fd: int, stdout_fd: int) -> None:
    """Forward whatever the child printed right before exiting, without waiting on lingering grandchildren."""
    deadline = time.monotonic() + 0.2
    while time.monotonic() < deadline:
        try:
            data = os.read(master_fd, 16384)
        except OSError:
            return
        if not data:
            return
        write_all(stdout_fd, data)


class PtyWriter:
    """Ordered, non-blocking writes to the child's terminal.

    A blocking write of a large paste deadlocks: the child stops reading while its own output waits for
    this process. Queuing also keeps keystrokes typed on the PC from landing in the middle of a paste.
    """

    def __init__(self, fd: int) -> None:
        os.set_blocking(fd, False)
        self._fd = fd
        self._queue: deque[tuple[memoryview, float]] = deque()
        self._ready_at = 0.0

    def send(self, data: bytes, settle: float = 0.0) -> None:
        """Queues `data`; `settle` is the pause the child gets before the next item is written."""
        self._queue.append((memoryview(data), settle))

    def wants_write(self) -> bool:
        return bool(self._queue) and time.monotonic() >= self._ready_at

    def flush(self) -> None:
        while self.wants_write():
            data, settle = self._queue[0]
            try:
                written = os.write(self._fd, data)
            except BlockingIOError:
                return
            if written < len(data):
                self._queue[0] = (data[written:], settle)
                return
            self._queue.popleft()
            self._ready_at = time.monotonic() + settle

    def clear(self) -> None:
        self._queue.clear()

    @property
    def idle(self) -> bool:
        return not self._queue


def read_request(conn: socket.socket) -> dict:
    """Reads one newline-terminated JSON object; raises ValueError when it is incomplete or malformed."""
    deadline = time.monotonic() + REQUEST_TIMEOUT_S
    buf = bytearray()
    while b"\n" not in buf:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise ValueError("Request timed out")
        conn.settimeout(remaining)
        chunk = conn.recv(65536)
        if not chunk:
            break
        buf.extend(chunk)
        if len(buf) > MAX_REQUEST_BYTES:
            raise ValueError("Request too large")
    request = json.loads(buf.decode("utf-8"))
    if not isinstance(request, dict):
        raise ValueError("Request must be a JSON object")
    return request


def encode_input(text: str) -> bytes:
    # JSON can carry half a surrogate pair, which has no UTF-8 form and must not end the user's terminal
    return text.encode("utf-8", errors="replace")


def encode_keys(keys: str, reports_keys: bool) -> bytes:
    # With that protocol, a bare escape character is only the beginning of a key, and agy waits for the rest
    return b"\x1b[27u" if keys == "\x1b" and reports_keys else encode_input(keys)


def bracketed_paste(text: str) -> bytes:
    # An escape sequence inside the text could end the paste and turn the remainder into live keystrokes
    return BRACKETED_PASTE_START + encode_input(text.replace("\x1b", "")) + BRACKETED_PASTE_END


def open_control_socket() -> tuple[socket.socket, str]:
    """Listen on <own pid>.sock; the daemon removes the file once that process is gone."""
    os.makedirs(SOCK_DIR, mode=0o700, exist_ok=True)
    sock_path = os.path.join(SOCK_DIR, f"{os.getpid()}.sock")
    try:
        os.unlink(sock_path)
    except FileNotFoundError:
        pass
    srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    try:
        srv.bind(sock_path)
        os.chmod(sock_path, 0o600)
        srv.listen(8)
        srv.setblocking(False)
    except OSError:
        srv.close()
        raise
    return srv, sock_path


def main() -> int:
    if len(sys.argv) < 2:
        sys.stderr.write("Usage: grawd-bridge.py <agy-binary> [args...]\n")
        return 2

    agy_bin = sys.argv[1]
    agy_args = sys.argv[1:]
    cwd = os.getcwd()

    # Before anything else is set up, so that a broken bridge still leaves the user with a working agy
    try:
        srv, sock_path = open_control_socket()
    except OSError as err:
        sys.stderr.write(f"grawd: live terminal sync is unavailable ({err}); starting agy without it\n")
        sys.stderr.flush()
        os.execv(agy_bin, agy_args)

    stdin_fd = sys.stdin.fileno()
    stdout_fd = sys.stdout.fileno()
    is_tty = os.isatty(stdin_fd) and os.isatty(stdout_fd)

    master_fd, slave_fd = pty.openpty()
    if is_tty:
        set_winsize(slave_fd, get_winsize(stdin_fd))

    child_pid = os.fork()
    if child_pid == 0:
        os.close(master_fd)
        os.setsid()
        try:
            fcntl.ioctl(slave_fd, termios.TIOCSCTTY, 0)
        except OSError:
            pass
        os.dup2(slave_fd, 0)
        os.dup2(slave_fd, 1)
        os.dup2(slave_fd, 2)
        if slave_fd > 2:
            os.close(slave_fd)
        os.execv(agy_bin, agy_args)
        os._exit(127)

    os.close(slave_fd)

    old_tty = None
    if is_tty:
        old_tty = termios.tcgetattr(stdin_fd)
        tty.setraw(stdin_fd)
        try:
            write_all(stdout_fd, FOCUS_ENABLE)
        except OSError:
            pass

    # Without a terminal the child gets no window size either; agy then assumes one of its own
    screen = Screen(*(terminal_size(stdin_fd) if is_tty else (40, 120)))
    decoder = codecs.getincrementaldecoder("utf-8")(errors="replace")

    def handle_sigwinch(_signum, _frame):
        if is_tty:
            set_winsize(master_fd, get_winsize(stdin_fd))
            try:
                os.kill(child_pid, signal.SIGWINCH)
            except OSError:
                pass

    signal.signal(signal.SIGWINCH, handle_sigwinch)

    def handle_term(signum, _frame):
        try:
            os.kill(child_pid, signum)
        except OSError:
            pass

    signal.signal(signal.SIGTERM, handle_term)
    signal.signal(signal.SIGHUP, handle_term)

    pty_writer = PtyWriter(master_fd)
    child_wants_focus = False
    is_focused = True
    last_read_at = time.time()
    exit_code = None

    try:
        while True:
            watch_fds = [master_fd, srv]
            if is_tty:
                watch_fds.append(stdin_fd)
            write_fds = [master_fd] if pty_writer.wants_write() else []

            try:
                rlist, wlist, _ = select.select(watch_fds, write_fds, [], 0.25 if pty_writer.idle else 0.05)
            except InterruptedError:
                continue

            if wlist:
                try:
                    pty_writer.flush()
                except OSError:
                    # The child closed its terminal; its last output is still waiting to be read below
                    pty_writer.clear()

            if master_fd in rlist:
                try:
                    data = os.read(master_fd, 16384)
                except BlockingIOError:
                    continue
                except OSError:
                    break
                if not data:
                    break
                if FOCUS_ENABLE in data:
                    child_wants_focus = True
                if FOCUS_DISABLE in data:
                    child_wants_focus = False
                write_all(stdout_fd, data)
                # Not in the signal handler, which could interrupt the drawing below
                if is_tty and terminal_size(stdin_fd) != (screen.rows, screen.cols):
                    screen.resize(*terminal_size(stdin_fd))
                screen.feed(decoder.decode(data))

            if is_tty and stdin_fd in rlist:
                try:
                    user_bytes = os.read(stdin_fd, 4096)
                except OSError:
                    user_bytes = b""
                if user_bytes:
                    now_wall = time.time()
                    in_pos = user_bytes.rfind(FOCUS_IN)
                    out_pos = user_bytes.rfind(FOCUS_OUT)
                    if in_pos >= 0:
                        last_read_at = now_wall
                    if in_pos > out_pos:
                        is_focused = True
                    elif out_pos >= 0:
                        is_focused = False
                    stripped = user_bytes.replace(FOCUS_IN, b"").replace(FOCUS_OUT, b"")
                    if stripped:
                        is_focused = True
                        last_read_at = now_wall
                    to_child = user_bytes if child_wants_focus else stripped
                    if to_child:
                        pty_writer.send(to_child)

            # Output goes first: in the middle of a redraw the screen looks as if the queue were empty
            if srv in rlist and master_fd not in rlist:
                try:
                    conn, _ = srv.accept()
                except OSError:
                    conn = None
                if conn is not None:
                    with conn:
                        try:
                            req = read_request(conn)
                        except (OSError, ValueError) as err:
                            try:
                                conn.sendall((json.dumps({"ok": False, "error": str(err)}) + "\n").encode("utf-8"))
                            except OSError:
                                pass
                            continue
                        action = req.get("action", "info")
                        conv_id = find_conversation_id(child_pid)
                        resp = {
                            "ok": True,
                            "protocol": PROTOCOL_VERSION,
                            "pid": child_pid,
                            "cwd": cwd,
                            "conversationId": conv_id,
                            "args": agy_args[1:],
                            "queuedMessages": extract_queued(screen.lines()),
                            "approvalOpen": is_keyboard_taken(screen),
                            "screen": screen.lines(),
                            "cols": screen.cols,
                            "focused": is_focused,
                            "lastReadAt": int(last_read_at * 1000),
                        }
                        if action == "inject_prompt":
                            text = str(req.get("text", "")).strip()
                            attachments = [str(p).strip() for p in (req.get("attachments") or []) if str(p).strip()]
                            if resp["approvalOpen"]:
                                resp["ok"] = False
                                resp["error"] = "approval_open"
                            elif text or attachments:
                                # Paste each image path in its own standalone bracketed paste so agy TUI attaches it natively
                                for img_path in attachments:
                                    pty_writer.send(bracketed_paste(img_path), settle=ATTACHMENT_SETTLE_S)
                                if ENDS_IN_MENTION_RE.search(text):
                                    text += " "
                                if text:
                                    pty_writer.send(bracketed_paste(text), settle=PASTE_SETTLE_S)
                                pty_writer.send(b"\r")
                                resp["injected"] = True
                            else:
                                resp["ok"] = False
                                resp["error"] = "Empty prompt"
                        elif action == "stage_attachments":
                            # Without Enter: what is attached waits in the input box until somebody sends a message
                            attachments = [str(p).strip() for p in (req.get("attachments") or []) if str(p).strip()]
                            if resp["approvalOpen"]:
                                resp["ok"] = False
                                resp["error"] = "approval_open"
                            elif attachments:
                                for img_path in attachments:
                                    pty_writer.send(bracketed_paste(img_path), settle=ATTACHMENT_SETTLE_S)
                                resp["staged"] = True
                            else:
                                resp["ok"] = False
                                resp["error"] = "No attachments"
                        elif action == "cancel":
                            pty_writer.send(encode_keys("\x1b", screen.reports_keys))
                            resp["cancelled"] = True
                        elif action == "send_keys":
                            raw_keys = str(req.get("keys", ""))
                            # A key pressed here may be on its way to agy and not on the screen yet
                            is_touched = req.get("lastReadAt") not in (None, resp["lastReadAt"])
                            if is_touched or not shows_lines(resp["screen"], req.get("expect") or [], req.get("exact") is True):
                                resp["ok"] = False
                                resp["error"] = "screen_changed"
                            elif raw_keys:
                                pty_writer.send(encode_keys(raw_keys, screen.reports_keys))
                        try:
                            conn.sendall((json.dumps(resp) + "\n").encode("utf-8"))
                        except OSError:
                            pass

            # Check if child exited
            try:
                wpid, status = os.waitpid(child_pid, os.WNOHANG)
                if wpid == child_pid:
                    exit_code = decode_wait_status(status)
                    drain_output(master_fd, stdout_fd)
                    break
            except ChildProcessError:
                break
    finally:
        if is_tty:
            try:
                write_all(stdout_fd, FOCUS_DISABLE)
            except OSError:
                pass
        if old_tty is not None:
            try:
                termios.tcsetattr(stdin_fd, termios.TCSADRAIN, old_tty)
            except OSError:
                pass
        try:
            srv.close()
        except OSError:
            pass
        try:
            os.unlink(sock_path)
        except OSError:
            pass
        try:
            os.close(master_fd)
        except OSError:
            pass

    if exit_code is None:
        # The PTY reached EOF before the child was reaped (the usual order on macOS)
        try:
            _, status = os.waitpid(child_pid, 0)
            exit_code = decode_wait_status(status)
        except ChildProcessError:
            exit_code = 0

    return exit_code


if __name__ == "__main__":
    sys.exit(main())
