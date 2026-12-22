"""Stands in for `agy` behind grawd-bridge.py: records every byte that reaches the terminal."""
import os
import sys
import time
import tty

record_path = sys.argv[1]
tty.setraw(0)
print("ready", flush=True)
time.sleep(0.5)  # A busy TUI does not read its input right away, which is when large pastes used to jam
with open(record_path, "wb", buffering=0) as record:
    while True:
        data = os.read(0, 4096)
        if not data or b"\x04" in data:
            break
        record.write(data)
        os.write(1, data)
