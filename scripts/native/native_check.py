#!/usr/bin/env python3
"""Check a native build of the daemon: it works, and it stays within its budgets.

  python scripts/native/native_check.py --binary ./peernexus --os linux --out native-result.json

Measures, on this machine and over loopback only:
  startup_ms      from starting `serve` to its port accepting connections (median of 3)
  idle_rss_mb     resident memory of `serve` three seconds after it started (Linux and macOS)
  load_rss_mb     peak resident memory while one download takes its data from 200 seeders (Linux and macOS)
  size_mb         the size of the executable
and checks that `--version` answers, that a shared file arrives byte for byte through `share` and `get`, and that the
200-seeder download is identical. Fails (exit 1) when a budget in docs/native/budgets.json is exceeded, or when a
figure is more than 20% worse than the baseline of this operating system in docs/native/baseline.json.
"""
import argparse
import hashlib
import json
import os
import platform
import re
import socket
import statistics
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
BUDGETS = os.environ.get("NATIVE_BUDGETS", os.path.join(ROOT, "docs", "native", "budgets.json"))
BASELINE = os.environ.get("NATIVE_BASELINE", os.path.join(ROOT, "docs", "native", "baseline.json"))
REGRESSION = 1.20
# a figure this small moves by more than 20% from one run to the next, so it is compared from this floor
FLOORS = {"startup_ms": 100}
# Memory under load differs from one GitHub runner to the next with the same binary: the same commit measured 75.7 MB on one
# runner and 92.7 to 97.7 MB (three runs each, tight within a run) on another (runs 50047265754 and 50053526156 of this
# repository). That is the runner's hardware, not the code, so the memory under load may move by 45 % from the baseline;
# its fixed budget (150 MB) is what catches a real leak. Everything else keeps 20 %.
TOLERANCE = {"load_rss_mb": 1.45}


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def rss_mb(pid):
    """Resident memory of a process in MB, or None where it cannot be read."""
    try:
        if sys.platform.startswith("linux"):
            with open(f"/proc/{pid}/status") as f:
                for line in f:
                    if line.startswith("VmRSS"):
                        return int(line.split()[1]) / 1024
        elif sys.platform == "darwin":
            out = subprocess.run(["ps", "-o", "rss=", "-p", str(pid)], capture_output=True, text=True).stdout.strip()
            return int(out) / 1024 if out else None
        elif sys.platform == "win32":
            out = subprocess.run(["tasklist", "/FI", f"PID eq {pid}", "/FO", "CSV", "/NH"], capture_output=True,
                                 text=True).stdout.strip().splitlines()
            fields = out[0].strip('"').split('","') if out else []
            digits = re.sub(r"[^0-9]", "", fields[-1]) if fields else ""
            return int(digits) / 1024 if digits else None
    except (OSError, ValueError):
        pass
    return None


def write_config(path, port, state):
    with open(path, "w") as f:
        json.dump({"port": port, "dhtEnabled": False, "lsdEnabled": False, "pexEnabled": False,
                   "upnpEnabled": False, "stateDirectory": state}, f)


def wait_port(port, timeout=20):
    end = time.time() + timeout
    while time.time() < end:
        try:
            socket.create_connection(("127.0.0.1", port), 0.05).close()
            return True
        except OSError:
            pass
    return False


def serve_once(binary, work):
    """Start `serve`, wait for its port, return (startup ms, idle rss MB).

    The WebSocket and stream ports are given too: `serve` otherwise takes 8081 and 8082, and a runner that has
    something on either (or a previous `serve` not yet gone) made it exit at once, which showed as "did not open its port".
    """
    api = free_port()
    cfg = os.path.join(work, f"serve-{api}.json")
    write_config(cfg, free_port(), os.path.join(work, f"state-{api}"))
    begin = time.time()
    log_path = os.path.join(work, f"serve-{api}.log")
    with open(log_path, "wb") as log:
        proc = subprocess.Popen([binary, "serve", "-c", cfg, "--port", str(api), "--ws-port", str(free_port()),
                                 "--stream-port", str(free_port()), "--password", "native-check-pw"],
                                cwd=work, stdout=log, stderr=subprocess.STDOUT)
    try:
        if not wait_port(api):
            with open(log_path, "rb") as log:
                whole = log.read().decode("utf-8", "replace")
            said = whole if len(whole) < 6000 else whole[:3500] + "\n[...]\n" + whole[-2000:]
            raise SystemExit(f"serve did not open its port (exit status {proc.poll()}); it said:\n{said}")
        startup = (time.time() - begin) * 1000
        time.sleep(3)
        if proc.poll() is not None:
            with open(log_path, "rb") as log:
                whole = log.read().decode("utf-8", "replace")
            said = whole if len(whole) < 6000 else whole[:3500] + "\n[...]\n" + whole[-2000:]
            raise SystemExit(f"serve ended by itself with status {proc.returncode} within 3 s of opening its port:\n{said}")
        idle = rss_mb(proc.pid)
        if idle is None:
            raise SystemExit(f"the memory of serve (pid {proc.pid}) could not be read on {sys.platform}")
        return startup, idle
    finally:
        proc.kill()
        proc.wait()


def share_and_get(binary, work):
    """One file through `share` and `get` between two processes: True when it arrives identical."""
    data = os.urandom(8 * 1024 * 1024)
    source = os.path.join(work, "source.bin")
    with open(source, "wb") as f:
        f.write(data)
    sender_dir = os.path.join(work, "sender")
    receiver_dir = os.path.join(work, "receiver")
    out = os.path.join(work, "received")
    for d in (sender_dir, receiver_dir, out):
        os.makedirs(d)
    write_config(os.path.join(sender_dir, "config.json"), free_port(), os.path.join(sender_dir, "state"))
    write_config(os.path.join(receiver_dir, "config.json"), free_port(), os.path.join(receiver_dir, "state"))
    sender_log = open(os.path.join(sender_dir, "share.log"), "w+", encoding="utf-8", errors="replace")
    sender = subprocess.Popen([binary, "share", "-c", os.path.join(sender_dir, "config.json"), source],
                              cwd=sender_dir, stdout=sender_log, stderr=subprocess.STDOUT)
    try:
        link = None
        end = time.time() + 30
        while time.time() < end and not link:
            time.sleep(0.2)
            sender_log.seek(0)
            found = re.search(r"peernexus://\S+", sender_log.read())
            link = found.group(0) if found else None
        if not link:
            return False
        done = subprocess.run([binary, "get", "-c", os.path.join(receiver_dir, "config.json"), link, out],
                              cwd=receiver_dir, capture_output=True, timeout=120)
        received = os.path.join(out, "source.bin")
        return (done.returncode == 0 and os.path.exists(received)
                and hashlib.sha256(open(received, "rb").read()).digest() == hashlib.sha256(data).digest())
    finally:
        sender.kill()
        sender.wait()
        sender_log.close()


def load(binary):
    """The 200-seeder download: its result as loadtest.py prints it."""
    done = subprocess.run([sys.executable, os.path.join(HERE, "loadtest.py"), "--binary", binary, "--peers", "200",
                           "--size-mb", "64"], capture_output=True, text=True, timeout=300)
    lines = [l for l in done.stdout.splitlines() if l.startswith("{")]
    if not lines:
        print(done.stdout, done.stderr, file=sys.stderr)
        raise SystemExit("the load test printed no result")
    return json.loads(lines[-1])


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--binary", required=True)
    ap.add_argument("--os", required=True, choices=["linux", "macos", "windows"])
    ap.add_argument("--out", default="native-result.json")
    args = ap.parse_args()
    binary = os.path.abspath(args.binary)
    problems = []
    work = tempfile.mkdtemp(prefix="pn-native-")

    version = subprocess.run([binary, "--version"], capture_output=True, text=True, timeout=30)
    if version.returncode != 0 or not version.stdout.startswith("PeerNexus"):
        problems.append(f"--version answered {version.returncode}: {version.stdout!r} {version.stderr[-200:]!r}")

    starts, idles = [], []
    for _ in range(3):
        startup, idle = serve_once(binary, work)
        starts.append(startup)
        if idle is not None:
            idles.append(idle)
    cpu = ""
    try:
        cpu = next((l.split(":", 1)[1].strip() for l in open("/proc/cpuinfo") if l.startswith("model name")), "")
    except OSError:
        pass
    result = {"cpu": cpu or platform.processor(), "os": args.os, "size_mb": round(os.path.getsize(binary) / 1048576, 1),
              "startup_ms": round(statistics.median(starts)),
              "idle_rss_mb": round(statistics.median(idles), 1) if idles else None}

    if not share_and_get(binary, work):
        problems.append("a shared file did not arrive intact through share and get")
    # Three downloads and the median, like the start and idle figures: one run on a shared CI machine ranged from 79 to 116 MB
    # (when the garbage collector happens to run) on the same binary
    runs = [load(binary) for _ in range(3)]
    result["load_rss_mb"] = round(statistics.median(r["peak_rss_mb"] for r in runs), 1)
    result["load_rss_mb_runs"] = [r["peak_rss_mb"] for r in runs]
    result["load_peers_connected"] = min(r["peers_connected"] for r in runs)
    result["load_seconds"] = round(statistics.median(r["seconds"] for r in runs), 1)
    for loaded in runs:
        if not loaded["identical"] or loaded["peers_connected"] < 150:
            problems.append(f"the 200-seeder download failed: {loaded}")

    budgets = json.load(open(BUDGETS))
    for key, limit in budgets.items():
        value = result.get(key)
        if value is not None and value > limit:
            problems.append(f"{key} = {value} is over its budget of {limit}")
    baseline = json.load(open(BASELINE)).get(args.os, {}) if os.path.exists(BASELINE) else {}
    for key, base in baseline.items():
        value = result.get(key)
        base = max(base, FLOORS.get(key, 0))
        allowed = TOLERANCE.get(key, REGRESSION)
        if value is not None and base and value > base * allowed:
            problems.append(f"{key} = {value} is more than {round((allowed - 1) * 100)}% worse than the baseline {base}")
    result["problems"] = problems
    with open(args.out, "w") as f:
        json.dump(result, f, indent=2)
    print(json.dumps(result, indent=2))
    sys.exit(1 if problems else 0)


if __name__ == "__main__":
    main()
