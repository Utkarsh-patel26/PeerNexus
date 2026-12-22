#!/usr/bin/env bash
# sudo bash scripts/bench/vpn_route_linux.sh [Maven output directory]
set -euo pipefail
uid=${2:-${SUDO_UID:-}}
gid=${3:-${SUDO_GID:-}}
if [[ $EUID != 0 || ! $uid =~ ^[1-9][0-9]*$ || ! $gid =~ ^[1-9][0-9]*$ ]]; then
  echo "Provide an unprivileged uid and gid via sudo or after the build directory" >&2
  exit 2
fi
# The outer namespace carries the encrypted packets over its private loopback.
# The inner namespace receives only the client WireGuard device and loopback.
exec unshare --net --fork env -i PATH="/usr/sbin:/usr/bin:/sbin:/bin" LANG=C.UTF-8 \
  python3 -I - "${1:-target}" "$uid" "$gid" "${4:-wg}" <<'PY'
import os
from pathlib import Path
import queue
import subprocess as sp
import sys
import tempfile
import threading
import time
import zipfile

build = Path(sys.argv[1]).resolve()
uid, gid, wg = sys.argv[2:]
drop = ["setpriv", "--reuid=" + uid, "--regid=" + gid, "--clear-groups", "--no-new-privs"]
launcher = str(Path("scripts/vpn-run.py").resolve())


def run(*args, data=None):
    return sp.check_output(args, input=data, text=True, timeout=10).strip()


def wire(name, private, peer, port, remote, allowed):
    run("ip", "link", "add", name, "type", "wireguard")
    run(wg, "set", name, "listen-port", port, "private-key", "/dev/stdin", "peer", peer,
        "allowed-ips", allowed, "endpoint", "127.0.0.1:" + remote, data=private + "\n")


def watch(stream, events):
    for line in stream:
        if line.startswith(("STEP ", "PASS ")):
            events.put(line.strip())
        elif "Exception in thread" in line or "AssertionError" in line:
            print(line.strip(), flush=True)
    events.put("EOF")


def verify(ns, work, probe, signals, port):
    home = work / "home"
    home.mkdir()
    os.chown(home, int(uid), int(gid))
    # A manifest-only test jar exercises the real launcher without modifying the engine artifact.
    jar = work / "trace.jar"
    paths = (build / "test-classes").as_uri() + "/ " + (build / "peernexus.jar").as_uri()
    with zipfile.ZipFile(jar, "w") as trace:
        trace.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n"
                       "Main-Class: com.example.jtorrent.core.PeerSourceTrace\nClass-Path: " + paths + "\n\n")
    work.chmod(0o711)
    env = dict(os.environ, HOME=str(home), PEERNEXUS_DATA_DIR=str(home),
               JAVA_TOOL_OPTIONS=f"-Duser.home={home} -Djava.io.tmpdir={home} -XX:ActiveProcessorCount=4")
    command = [*ns, *drop, "python3", "-I", launcher, "vpn0", "192.0.2.9", str(jar), "vpn", port]

    def refuse(message):
        result = sp.run(command, cwd=home, env=env, capture_output=True, text=True, timeout=10)
        if result.returncode == 0 or message not in result.stderr:
            raise RuntimeError("Missing launcher refusal: " + message)

    run(*ns, "ip", "link", "add", "backup", "type", "dummy")
    refuse("only loopback")
    run(*ns, "ip", "link", "del", "backup")
    refuse("default route")
    run(*ns, "ip", "route", "add", "default", "dev", "vpn0")
    print("PASS startup refusals", flush=True)
    child = sp.Popen(command, cwd=home, env=env, stdin=sp.PIPE, stdout=sp.PIPE, stderr=sp.STDOUT, text=True)
    events = queue.Queue()
    threading.Thread(target=watch, args=(child.stdout, events), daemon=True).start()
    try:
        for phase, action in (("remove-route", "del"), ("restore-route", "add")):
            event = events.get(timeout=40)
            if event != "STEP " + phase:
                raise RuntimeError("Expected " + phase + ", received " + event)
            if action == "del":
                if signals.get(timeout=30) != "STEP requested":
                    raise RuntimeError("No block requests over WireGuard")
            else:
                probe.stdin.write("y")
                probe.stdin.flush()
                if signals.get(timeout=30) != "STEP released":
                    raise RuntimeError("Remote seeder failed to release")
            run(*ns, "ip", "route", action, "default", "dev", "vpn0")
            child.stdin.write("y")
            child.stdin.flush()
        if not events.get(timeout=40).startswith("PASS ") or child.wait(timeout=20):
            raise RuntimeError("Recovery failed")
    finally:
        if child.poll() is None:
            child.kill()
            child.wait()


run("ip", "link", "set", "lo", "up")
client, server = run(wg, "genkey"), run(wg, "genkey")
wire("vpn0", client, run(wg, "pubkey", data=server + "\n"), "27100", "27101", "0.0.0.0/0")
wire("server0", server, run(wg, "pubkey", data=client + "\n"), "27101", "27100", "192.0.2.9/32")
run("ip", "addr", "add", "192.0.2.1/24", "dev", "server0")
run("ip", "link", "set", "server0", "up")
holder = sp.Popen(["unshare", "--net", "sleep", "160"])
try:
    pid = str(holder.pid)
    for _ in range(100):
        if os.readlink("/proc/" + pid + "/ns/net") != os.readlink("/proc/self/ns/net"):
            break
        time.sleep(.02)
    else:
        raise RuntimeError("Inner namespace unavailable")
    ns = ["nsenter", "-t", pid, "-n", "--"]
    run("ip", "link", "set", "vpn0", "netns", pid)
    run(*ns, "ip", "link", "set", "lo", "up")
    run(*ns, "ip", "addr", "add", "192.0.2.9/32", "dev", "vpn0")
    run(*ns, "ip", "link", "set", "vpn0", "up")
    with tempfile.TemporaryDirectory(prefix="pn-seeder-") as home:
        os.chown(home, int(uid), int(gid))
        server_env = dict(os.environ, HOME=home, PEERNEXUS_DATA_DIR=home, PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1")
        cp = (build / "test-classes").as_posix() + ":" + (build / "peernexus.jar").as_posix()
        probe = sp.Popen([*drop, "java", "-Duser.home=" + home, "-Djava.io.tmpdir=" + home,
                          "-XX:ActiveProcessorCount=2", "-cp", cp, "com.example.jtorrent.core.PeerSourceTrace", "seeder"],
                         cwd=home, env=server_env, stdin=sp.PIPE, stdout=sp.PIPE, stderr=sp.STDOUT, text=True)
        signals = queue.Queue()
        threading.Thread(target=watch, args=(probe.stdout, signals), daemon=True).start()
        try:
            port = signals.get(timeout=15).removeprefix("STEP ")
            if not port.isdecimal():
                raise RuntimeError("Remote seeder did not start")
            with tempfile.TemporaryDirectory(prefix="pn-vpn-") as work:
                verify(ns, Path(work), probe, signals, port)
            probe.stdin.write("y")
            probe.stdin.flush()
            if signals.get(timeout=10) != "PASS remote peer" or probe.wait(timeout=10):
                raise RuntimeError("Remote seeder failed")
            print("PASS WireGuard metadata, block requests, route loss, API error, blocked retry, verified file recovery")
        finally:
            if probe.poll() is None:
                probe.kill()
                probe.wait()
finally:
    holder.terminate()
    holder.wait()
PY
