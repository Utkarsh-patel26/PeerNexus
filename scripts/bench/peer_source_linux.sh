#!/usr/bin/env bash
# sudo bash scripts/bench/peer_source_linux.sh [Maven output directory]
set -euo pipefail
uid=${2:-${SUDO_UID:-}}
gid=${3:-${SUDO_GID:-}}
if [[ $EUID != 0 || ! $uid =~ ^[1-9][0-9]*$ || ! $gid =~ ^[1-9][0-9]*$ ]]; then
  echo "Provide an unprivileged uid and gid via sudo or after the build directory" >&2
  exit 2
fi
exec unshare --net --fork env -i PATH=/usr/sbin:/usr/bin:/sbin:/bin LANG=C.UTF-8 \
  python3 -I - "${1:-target}" "$uid" "$gid" <<'PY'
import os
from pathlib import Path
import queue
import subprocess
import sys
import tempfile
import threading

build = Path(sys.argv[1]).resolve()
uid, gid = sys.argv[2:]


def ip(*args):
    subprocess.run(["ip", *args], check=True)


def watch(stream, events):
    for line in stream:
        if line.startswith(("STEP ", "PASS ")):
            events.put(line.strip())
        elif "Exception in thread" in line or "AssertionError" in line:
            print(line.strip(), flush=True)
    events.put("EOF")


ip("link", "set", "lo", "up")
ip("link", "add", "backup", "type", "dummy")
ip("addr", "add", "198.51.100.2/32", "dev", "backup")
ip("link", "set", "backup", "up")
ip("route", "add", "default", "dev", "backup")
for mode in ("off", "on"):
    with tempfile.TemporaryDirectory(prefix="peer-source-") as work:
        os.chown(work, int(uid), int(gid))
        env = dict(os.environ, HOME=work, PEERNEXUS_DATA_DIR=work, PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1",
                   PEERNEXUS_PEER_TCP_SOURCE="192.0.2.9", PEERNEXUS_DIRECT_RECEIVE=mode)
        if mode == "on":
            env["PEERNEXUS_PEER_TCP_INTERFACE"] = "pn0"
        command = ["setpriv", "--reuid=" + uid, "--regid=" + gid, "--clear-groups", "--no-new-privs",
                   "java", "-Djava.io.tmpdir=" + work, "-Duser.home=" + work, "-XX:ActiveProcessorCount=4",
                   "-cp", str(build / "test-classes") + ":" + str(build / "peernexus.jar"),
                   "com.example.jtorrent.core.PeerSourceTrace"]
        process = subprocess.Popen(command, env=env, cwd=work, stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        events = queue.Queue()
        threading.Thread(target=watch, args=(process.stdout, events), daemon=True).start()
        try:
            for phase in ("add", "discovery-loss", "cooldown", "cooldown-loss", "selection",
                          "move", "return", "remove", "restore"):
                event = events.get(timeout=45)
                if event != "STEP " + phase:
                    raise RuntimeError("Expected " + phase + ", got " + event)
                print(mode, event, flush=True)
                if phase in ("move", "return"):
                    old, new = ("pn0", "backup") if phase == "move" else ("backup", "pn0")
                    ip("addr", "del", "192.0.2.9/32", "dev", old)
                    ip("addr", "add", "192.0.2.9/32", "dev", new)
                elif phase in ("remove", "discovery-loss", "cooldown-loss"):
                    ip("link", "del", "pn0")
                else:
                    ip("link", "add", "pn0", "type", "dummy")
                    ip("link", "set", "pn0", "up")
                    ip("addr", "add", "192.0.2.9/32", "dev", "pn0")
                process.stdin.write("y")
                process.stdin.flush()
            result = events.get(timeout=45)
            if not result.startswith("PASS ") or process.wait(timeout=30) != 0:
                raise RuntimeError("Trace failed: " + result)
            print(mode, result, flush=True)
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()
        ip("link", "del", "pn0")
PY
