#!/usr/bin/env python3
"""Runs the engine and records what it does when it is still running a second after its last piece (Linux).

  LATE_END_DIR=late python scripts/bench/late_end.py ./peernexus download ...

Give a small script that calls this to loopback.py as --peernexus. The output and the exit code are the engine's own. An
engine that ends late leaves a CPU profile and the stacks of all threads in LATE_END_DIR (perf from $PERF, and gdb).
"""
import os
import subprocess
import sys
import threading

GRACE_SECONDS = 1.0


def record(proc, folder):
    os.makedirs(folder, exist_ok=True)
    base = os.path.join(folder, str(proc.pid))
    commands = {
        "threads": ["top", "-H", "-b", "-n", "1", "-p", str(proc.pid)],
        "perf": [os.environ.get("PERF", "perf"), "record", "-F", "499", "-g", "-o", base + ".data", "-p", str(proc.pid),
                 "--", "sleep", "0.7"],
        "stacks": ["sudo", "gdb", "-p", str(proc.pid), "-batch", "-ex", "set pagination off", "-ex", "thread apply all bt 40"],
    }
    for name, command in commands.items():
        with open(f"{base}.{name}.txt", "wb") as out:
            try:
                subprocess.run(command, stdout=out, stderr=subprocess.STDOUT, timeout=60, check=False)
            except (OSError, subprocess.TimeoutExpired) as problem:
                out.write(str(problem).encode())


def main():
    proc = subprocess.Popen(sys.argv[1:], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    timer = threading.Timer(GRACE_SECONDS, record, (proc, os.environ.get("LATE_END_DIR", "late-end")))
    armed = False
    with proc.stdout:
        for line in proc.stdout:
            sys.stdout.buffer.write(line)
            sys.stdout.buffer.flush()
            if not armed and b"Download complete" in line:
                armed = True
                timer.start()
    code = proc.wait()
    timer.cancel()
    if armed:
        timer.join()
    return code


if __name__ == "__main__":
    sys.exit(main())
