#!/usr/bin/env python3
"""Stand-in for the agy TUI: holds a presence lock, floods output, then records what is typed into its tty.

Usage: fake-agy.py <conversation-id> <input-log> [screen]
Exits with status 7 once it reads "quit".
"""
import fcntl
import os
import sys
import tty

conversation_id, input_log = sys.argv[1:3]
presence_dir = os.path.expanduser("~/.gemini/antigravity-cli/presence")
os.makedirs(presence_dir, exist_ok=True)
lock = open(os.path.join(presence_dir, conversation_id + ".lock"), "w")
fcntl.flock(lock, fcntl.LOCK_EX)  # as the real agy does
if os.isatty(0):
    tty.setraw(0)

os.write(1, "".join(sys.argv[3:]).encode())
with open(input_log, "wb", buffering=0) as log:
    received = b""
    while b"quit" not in received:
        data = os.read(0, 512)
        if not data:
            break
        # Writing while more input is queued deadlocks a bridge that blocks on its own tty write
        os.write(1, b"." * 4096)
        log.write(data)
        received += data

os.write(1, b"bye")
sys.exit(7)
