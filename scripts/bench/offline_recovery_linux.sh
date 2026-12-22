#!/usr/bin/env bash
# sudo bash scripts/bench/offline_recovery_linux.sh [Maven output directory]
set -euo pipefail
uid=${2:-${SUDO_UID:-}}
gid=${3:-${SUDO_GID:-}}
if [[ $EUID != 0 || ! $uid =~ ^[1-9][0-9]*$ || ! $gid =~ ^[1-9][0-9]*$ ]]; then
  echo "Provide an unprivileged uid and gid via sudo or after the build directory" >&2
  exit 2
fi
mode=${4:-roam}
if [[ $mode != roam && $mode != silent ]]; then
  echo "Expected roam or silent as the fourth argument" >&2
  exit 2
fi
exec unshare --net --fork env -i PATH="/usr/sbin:/usr/bin:/sbin:/bin" LANG=C.UTF-8 \
  python3 -I - "${1:-target}" "$uid" "$gid" "$mode" <<'PY'
import os
from pathlib import Path
import queue
import signal
from contextlib import ExitStack
import subprocess as sp
import sys
import tempfile
import threading
import time

build = Path(sys.argv[1]).resolve()
uid, gid, mode = sys.argv[2:]
drop = ["setpriv", "--reuid=" + uid, "--regid=" + gid, "--clear-groups", "--no-new-privs"]


def run(*args, data=None):
    return sp.check_output(args, input=data, text=True, timeout=10).strip()


def watch(stream, events):
    for line in stream:
        if line.startswith(("STEP ", "PASS ")):
            events.put(line.strip())
        elif "Exception in thread" in line or "AssertionError" in line:
            print(line.strip(), flush=True)
    events.put("EOF")


def launch(stack, namespace, *args):
    home = stack.enter_context(tempfile.TemporaryDirectory(prefix="pn-recovery-"))
    os.chown(home, int(uid), int(gid))
    cp = str(build / "test-classes") + ":" + str(build / "peernexus.jar")
    env = dict(os.environ, HOME=home, PEERNEXUS_DATA_DIR=home, PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1")
    process = sp.Popen([*namespace, *drop, "java", "-Duser.home=" + home, "-Djava.io.tmpdir=" + home,
                        "-XX:ActiveProcessorCount=4", "-cp", cp, "com.example.jtorrent.core.OfflineRecoveryTrace",
                        *args], stdin=sp.PIPE, stdout=sp.PIPE, stderr=sp.STDOUT, cwd=home, env=env, text=True)

    def cleanup():
        if process.poll() is None:
            process.kill()
        process.wait()

    stack.callback(cleanup)
    events = queue.Queue()
    threading.Thread(target=watch, args=(process.stdout, events), daemon=True).start()
    return process, events


def expect(events, prefix):
    line = events.get(timeout=110)
    if not line.startswith(prefix):
        raise RuntimeError("Expected " + prefix + ", got " + line)
    print(line, flush=True)
    return line[len(prefix):]


def proceed(process):
    process.stdin.write("y")
    process.stdin.flush()


run("ip", "link", "set", "lo", "up")
run("ip", "addr", "add", "192.0.2.1/32", "dev", "lo")
run("ip", "link", "add", "router", "type", "veth", "peer", "name", "client")
run("ip", "addr", "add", "192.0.2.254/24", "dev", "router")
run("ip", "link", "set", "router", "up")
holder = sp.Popen(["unshare", "--net", "sleep", "440"])
try:
    pid = str(holder.pid)
    for _ in range(100):
        if os.readlink("/proc/" + pid + "/ns/net") != os.readlink("/proc/self/ns/net"):
            break
        time.sleep(.02)
    else:
        raise RuntimeError("Inner namespace unavailable")
    ns = ["nsenter", "-t", pid, "-n", "--"]
    run("ip", "link", "set", "client", "netns", pid)
    run(*ns, "ip", "link", "set", "lo", "up")
    run(*ns, "ip", "link", "set", "client", "up")

    def connect(address):
        run(*ns, "ip", "addr", "add", address + "/32", "dev", "client")
        run(*ns, "ip", "route", "add", "192.0.2.254/32", "dev", "client")
        run(*ns, "ip", "route", "add", "default", "via", "192.0.2.254")

    connect("192.0.2.2")
    with ExitStack() as stack:
        server, signals = launch(stack, [], mode)
        ports = expect(signals, "STEP ").split()
        if len(ports) != 2 or not all(p.isdecimal() for p in ports):
            raise RuntimeError("Tracker ports missing")
        client, events = launch(stack, ns, *ports)
        expect(events, "STEP interrupt")
        if mode == "silent":
            # The remote peer cannot send a FIN. Keep the client link and address up.
            run(*ns, "ip", "route", "del", "default")
            run("ip", "route", "add", "blackhole", "192.0.2.2/32")
        proceed(server)
        expect(signals, "STEP offline")
        if mode == "roam":
            run(*ns, "ip", "route", "del", "default")
            run("ip", "link", "set", "router", "down")
            run(*ns, "ip", "route", "del", "192.0.2.254/32")
            run(*ns, "ip", "addr", "del", "192.0.2.2/32", "dev", "client")
        proceed(client)
        expect(events, "STEP waiting")
        start = time.monotonic()
        time.sleep(45)
        # Suspend only the disposable client process. No host sleep or changes to the host clock.
        client.send_signal(signal.SIGSTOP)
        time.sleep(20)
        client.send_signal(signal.SIGCONT)
        time.sleep(60)
        proceed(client)
        expect(events, "STEP restore")
        proceed(server)
        expect(signals, "STEP ready")
        if mode == "roam":
            run("ip", "link", "set", "router", "up")
            connect("192.0.2.3")
        else:
            run("ip", "route", "del", "blackhole", "192.0.2.2/32")
            run(*ns, "ip", "route", "add", "default", "via", "192.0.2.254")
        print("offline_seconds=%.2f suspended_seconds=20" % (time.monotonic() - start), flush=True)
        proceed(client)
        expect(events, "PASS ")
        proceed(server)
        expect(signals, "PASS ")
        if client.wait(timeout=20) or server.wait(timeout=20):
            raise RuntimeError("Trace cleanup failed")
finally:
    holder.terminate()
    holder.wait()
PY
