#!/usr/bin/env python3
"""Measure the whole desktop app (the Tauri shell, its web view and the native engine) at idle and during a download.

The app is started the way a user starts it; PEERNEXUS_PASSWORD and PEERNEXUS_DATA_DIR (read by src-tauri/src/main.rs)
only tell it a password and a folder so that this script can add a download over the REST API. Seeders and a tracker run
here on loopback, nothing leaves the machine. What is measured is the resident memory and the CPU of the app's process
and everything it started (the engine, the web view's processes), summed; on macOS the web view runs in services that
are not children of the app, so the processes named com.apple.WebKit.* that started after the app are counted too.
Resident memory counts a page that two processes share twice: the figure is an upper bound.

Prints one JSON line and exits 1 when a budget in docs/native/desktop-budgets.json is exceeded or a figure is more than
20% worse than the baseline of the operating system in docs/native/desktop-baseline.json.

  python scripts/native/desktop_check.py --app src-tauri/target/release/peernexus-app --os linux
"""
import argparse
import asyncio
import base64
import hashlib
import json
import os
import re
import socket
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request

import psutil

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, HERE)
import app_memory  # noqa: E402  (tells the web view's processes apart)
import loadtest  # noqa: E402  (the seeders and the tracker of the engine's own load test)

BUDGETS = os.path.join(ROOT, "docs", "native", "desktop-budgets.json")
BASELINE = os.path.join(ROOT, "docs", "native", "desktop-baseline.json")
REGRESSION = 1.20
PORT = 8080  # the shell opens the page of the engine at this address (src-tauri/src/main.rs)
PASSWORD = "desktop-check-pw"
FLOOR = {"idle_cpu_pct": 2.0}  # a figure this small moves by more than 20% between two runs


def auth():
    return "Basic " + base64.b64encode(f"admin:{PASSWORD}".encode()).decode()


def call(method, path, body=None, timeout=10):
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", data=data, method=method)
    request.add_header("Authorization", auth())
    if data:
        request.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(request, timeout=timeout) as answer:
        return json.loads(answer.read() or b"null")


_known = {}  # pid -> Process: psutil measures CPU between two calls on the same object


def family(root, started_at):
    """The app's process and everything it started, plus the macOS web view services that started after it."""
    found = {}
    try:
        for process in [root] + root.children(recursive=True):
            found[process.pid] = _known.setdefault(process.pid, process)
    except psutil.Error:
        pass
    if sys.platform == "darwin":
        for process in psutil.process_iter(["name", "create_time"]):
            try:
                if process.info["name"].startswith("com.apple.WebKit.") and process.info["create_time"] >= started_at - 1:
                    found[process.pid] = _known.setdefault(process.pid, process)
            except (psutil.Error, AttributeError):
                pass
    return list(found.values())


def private_bytes(process):
    """Memory only this process uses (unique set size): what a task manager's memory column is closest to. The
    resident set counts every shared system library again for each of the web view's processes (about 100 MB of
    the Windows figure), so it is reported too but is not what the budgets of the lightweight targets are set on."""
    if sys.platform == "darwin":  # the other users of the web view's services are not readable by psutil: ask `footprint`
        footprint = macos_footprint(process.pid)
        if footprint is not None:
            return footprint
    try:
        return process.memory_full_info().uss
    except (psutil.AccessDenied, AttributeError):
        return process.memory_info().rss  # cannot be read on this system: the resident set, an upper bound


def macos_footprint(pid):
    """The physical footprint (what Activity Monitor's Memory column shows) in bytes, or None when `footprint` cannot say."""
    try:
        said = subprocess.run(["footprint", "-p", str(pid)], capture_output=True, text=True, timeout=20).stdout
    except (OSError, subprocess.SubprocessError):
        return None
    match = re.search(r"[Ff]ootprint:\s*([\d.]+)\s*([KMG]?B)", said)
    if not match:
        return None
    return float(match.group(1)) * {"B": 1, "KB": 1024, "MB": 1048576, "GB": 1073741824}[match.group(2)]


def sample(processes, primed, cpu_by_role=None):
    """(resident MB, CPU % of one core since the last call, names, private MB) summed over the processes."""
    rss, cpu, names, private = 0, 0.0, [], 0
    for process in processes:
        try:
            rss += process.memory_info().rss
            private += private_bytes(process)
            usage = process.cpu_percent(None)  # the first call of a process answers 0.0: it only starts the clock
            if process.pid in primed:
                cpu += usage
                if cpu_by_role is not None:
                    role = app_memory.kind(process)
                    cpu_by_role[role] = cpu_by_role.get(role, 0.0) + usage
            primed.add(process.pid)
            names.append(process.name())
        except psutil.Error:
            pass
    return rss / 1048576, cpu, names, private / 1048576


def close_window_to_tray(pid):
    """Close the app's window the way the user does (Windows): the app goes on in the tray with no web view."""
    import ctypes
    user32 = ctypes.windll.user32
    handles = []

    @ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.c_void_p, ctypes.c_void_p)
    def each(hwnd, _):
        owner = ctypes.c_ulong()
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(owner))
        if owner.value == pid and user32.IsWindowVisible(hwnd):
            handles.append(hwnd)
        return True

    user32.EnumWindows(each, 0)
    for hwnd in handles:
        user32.PostMessageW(hwnd, 0x0010, 0, 0)  # WM_CLOSE
    return len(handles)


def engines(app):
    """The engine processes the app runs (peernexus or peernexus-sha, not the shell itself)."""
    found = []
    for process in psutil.Process(app.pid).children(recursive=True):
        try:
            if process.name().lower().removesuffix(".exe") in ("peernexus", "peernexus-sha"):
                found.append(process)
        except psutil.Error:
            pass
    return found


def crash_engine(app, problems):
    """End the engine the hard way. The app must start one new engine, which has its downloads again."""
    before = engines(app)
    if len(before) != 1:
        problems.append(f"expected one engine before the crash, found {len(before)}")
        return None
    known = {t["hash"]: t.get("progress") for t in call("GET", "/api/torrents").get("data") or []}
    killed_at = time.time()
    before[0].kill()
    before[0].wait(10)
    wait_for_engine(app, 30)
    seconds = round(time.time() - killed_at, 1)
    after = engines(app)
    if len(after) != 1 or after[0].pid == before[0].pid:
        problems.append(f"expected one new engine after the crash, found {[p.pid for p in after]}")
    restored = {}
    end = time.time() + 30
    while time.time() < end and restored != known:  # a restored download is checked against the disk before it counts
        restored = {t["hash"]: t.get("progress") for t in call("GET", "/api/torrents").get("data") or []}
        time.sleep(0.5)
    if restored != known:
        problems.append(f"the downloads after the crash differ: {known} became {restored}")
    return seconds


def wait_for_engine(app, timeout):
    root = psutil.Process(app.pid)
    end = time.time() + timeout
    while time.time() < end:
        if app.poll() is not None:
            raise SystemExit(f"the app ended by itself with status {app.returncode}")
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/health", timeout=2):
                return
        except (urllib.error.URLError, OSError):
            time.sleep(0.5)
    seen = []
    try:
        for process in [root] + root.children(recursive=True):
            seen.append(f"{process.pid} {process.name()} {process.status()}")
    except psutil.Error as e:
        seen.append(f"(the process list could not be read: {e})")
    listening = sorted({(c.laddr.port, c.pid) for c in psutil.net_connections("inet") if c.status == "LISTEN"})
    raise SystemExit(f"the engine did not answer on port {PORT} within {timeout} s. The app ended: {app.poll()}. "
                     f"Its processes: {seen}. Listening (port, pid): {listening[:40]}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--app", required=True, help="the desktop app's executable")
    ap.add_argument("--os", required=True, choices=["linux", "macos", "windows"])
    ap.add_argument("--peers", type=int, default=100)
    ap.add_argument("--size-mb", type=int, default=256)
    ap.add_argument("--timeout", type=int, default=240)
    ap.add_argument("--settle", type=int, default=20, help="seconds the app runs before its idle figures are taken")
    ap.add_argument("--out", default="desktop-result.json")
    args = ap.parse_args()

    work = tempfile.mkdtemp(prefix="pn-desktop-")
    data_dir = os.path.join(work, "data")
    os.makedirs(data_dir)

    payload = os.urandom(args.size_mb * 1024 * 1024)
    pieces = b"".join(hashlib.sha1(payload[i:i + loadtest.PIECE]).digest() for i in range(0, len(payload), loadtest.PIECE))
    info = {"name": "payload.bin", "length": len(payload), "piece length": loadtest.PIECE, "pieces": pieces,
            "private": 1}
    info_hash = hashlib.sha1(loadtest.bencode(info)).digest()
    tracker_ports = []
    tracker = loadtest.serve_tracker(tracker_ports)  # bound first: a seeder could otherwise take the port
    tracker_port = tracker.server_address[1]
    torrent = os.path.join(work, "payload.torrent")
    with open(torrent, "wb") as f:
        f.write(loadtest.bencode({"announce": f"http://127.0.0.1:{tracker_port}/announce", "info": info}))
    seeders = loadtest.Seeders(payload, info_hash, args.peers)
    loop = asyncio.new_event_loop()
    ready = threading.Event()

    def run_loop():
        asyncio.set_event_loop(loop)
        loop.set_exception_handler(lambda _loop, _context: None)  # Windows reports every reset by the engine here
        loop.run_until_complete(seeders.start())
        ready.set()
        loop.run_forever()

    threading.Thread(target=run_loop, daemon=True).start()
    ready.wait(30)
    tracker_ports.extend(seeders.ports)
    # chosen after the seeders are bound: one of them could otherwise take it, and /health then reports the engine as down
    with open(os.path.join(data_dir, "config.json"), "w") as f:
        json.dump({"port": loadtest.free_port(), "dhtEnabled": False, "pexEnabled": False,
                   "lsdEnabled": False, "upnpEnabled": False,
                   "stateDirectory": os.path.join(work, "state")}, f)

    with socket.socket() as probe:  # something else on the port would answer for the app, and the numbers would be its
        if probe.connect_ex(("127.0.0.1", PORT)) == 0:
            raise SystemExit(f"port {PORT} is in use: stop whatever listens on it (an engine from an earlier run?)")
    env = dict(os.environ, PEERNEXUS_PASSWORD=PASSWORD, PEERNEXUS_DATA_DIR=data_dir,
               PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1",
               WEBVIEW2_USER_DATA_FOLDER=os.path.join(work, "webview"))  # a profile of its own: a leftover web view of an earlier run held the user's
    log = open(os.path.join(work, "app.log"), "wb")
    started_at = time.time()
    app = subprocess.Popen([os.path.abspath(args.app)], env=env, stdout=log, stderr=subprocess.STDOUT, cwd=work)
    problems = []
    result = {"os": args.os}
    try:
        wait_for_engine(app, 90)
        result["engine_ready_s"] = round(time.time() - started_at, 1)
        root = psutil.Process(app.pid)
        primed = set()

        end = time.time() + args.settle
        while time.time() < end:  # the window opens and loads the page meanwhile
            sample(family(root, started_at), primed)
            time.sleep(1)
        rss_readings, cpu_readings, names, private_readings = [], [], [], []
        cpu_by_role = {}
        for _ in range(10):
            time.sleep(1)
            rss, cpu, names, private = sample(family(root, started_at), primed, cpu_by_role)
            rss_readings.append(rss)
            cpu_readings.append(cpu)
            private_readings.append(private)
        result["idle_rss_mb"] = round(statistics.median(rss_readings), 1)
        result["idle_private_mb"] = round(statistics.median(private_readings), 1)
        result["idle_cpu_pct"] = round(statistics.mean(cpu_readings), 1)
        result["idle_cpu_breakdown_pct"] = {role: round(value / len(cpu_readings), 2)
                                             for role, value in sorted(cpu_by_role.items())}
        result["idle_processes"] = sorted(set(names))
        parts = {}
        for process in family(root, started_at):
            try:
                parts[process.name()] = parts.get(process.name(), 0) + process.memory_info().rss / 1048576
            except psutil.Error:
                pass
        result["idle_breakdown_mb"] = {k: round(v, 1) for k, v in sorted(parts.items(), key=lambda kv: -kv[1])}
        by_kind = {}
        for process in family(root, started_at):  # private memory by the role of each process (the web view's browser, renderer, gpu...)
            try:
                role = app_memory.kind(process)
                by_kind[role] = by_kind.get(role, 0) + private_bytes(process) / 1048576
            except psutil.Error:
                pass
        result["idle_private_breakdown_mb"] = {k: round(v, 1) for k, v in sorted(by_kind.items(), key=lambda kv: -kv[1])}
        if len(names) < 2:
            problems.append(f"only {names} ran: the web view did not start")

        added = call("POST", "/api/torrents", {"input": torrent, "outputDir": os.path.join(work, "out")})
        if not added.get("success"):
            problems.append(f"adding the download was refused: {added}")
        else:  # an added torrent waits until it is started
            call("POST", f"/api/torrents/{added['data']['hash']}/start")
        peak, peak_private, cpu_load, finished_at = 0.0, 0.0, [], None
        begin = time.time()
        while time.time() - begin < args.timeout:
            rss, cpu, _, private = sample(family(root, started_at), primed)
            peak = max(peak, rss)
            peak_private = max(peak_private, private)
            cpu_load.append(cpu)
            listing = call("GET", "/api/torrents").get("data") or []
            if listing and all(float(t.get("progress", 0)) >= 99.999 or t.get("state") in ("SEEDING", "COMPLETED") for t in listing):
                finished_at = time.time()
                break
            time.sleep(0.25)
        if finished_at is None:
            result["torrents_at_the_end"] = call("GET", "/api/torrents").get("data")
        result["load_rss_mb"] = round(peak, 1)
        result["load_private_mb"] = round(peak_private, 1)
        result["load_cpu_pct"] = round(statistics.mean(cpu_load), 1) if cpu_load else None
        result["load_seconds"] = round((finished_at or time.time()) - begin, 1)
        result["peers_connected"] = seeders.connections
        out_file = os.path.join(work, "out", "payload.bin")
        identical = finished_at is not None and os.path.exists(out_file) and open(out_file, "rb").read() == payload
        if not identical:
            problems.append("the download did not finish with the same bytes")
        if seeders.connections < args.peers * 0.75:
            problems.append(f"only {seeders.connections} of {args.peers} seeders were connected to")
        if args.os == "windows":  # the tray: the window closed, the web view gone, the engine still running
            if close_window_to_tray(app.pid) == 0:
                problems.append("no window to close to the tray")
            time.sleep(12)
            _, _, _, early = sample(family(root, started_at), primed)
            result["tray_private_after_12s_mb"] = round(early, 1)
            # the engine gives the memory of a finished transfer back after 10 quiet seconds (IdleHeap, checked every 5 s)
            time.sleep(18)
            rss, _, names, private = sample(family(root, started_at), primed)
            result["tray_rss_mb"] = round(rss, 1)
            result["tray_private_mb"] = round(private, 1)
            tray_parts = {}
            for process in family(root, started_at):  # what is left in the tray, by role: the engine, the shell, anything of the web view
                try:
                    role = app_memory.kind(process)
                    tray_parts[role] = tray_parts.get(role, 0) + private_bytes(process) / 1048576
                except psutil.Error:
                    pass
            result["tray_private_breakdown_mb"] = {k: round(v, 1) for k, v in sorted(tray_parts.items(), key=lambda kv: -kv[1])}
            if any("webview" in n.lower() for n in names):
                problems.append(f"the web view still runs after the window was closed to the tray: {sorted(set(names))}")
        result["engine_back_after_crash_s"] = crash_engine(app, problems)
    except BaseException:
        log.flush()
        print("what the app said:", open(os.path.join(work, "app.log"), encoding="utf-8", errors="replace").read()[-4000:],
              file=sys.stderr)
        engine_log = os.path.join(data_dir, "engine.log")  # what the shell kept of the engine's output
        print("what the engine said:", open(engine_log, encoding="utf-8", errors="replace").read()[-6000:]
              if os.path.exists(engine_log) else "(nothing: the engine never started, or the shell did not keep its output)",
              file=sys.stderr)
        raise
    finally:
        for process in family(psutil.Process(app.pid), started_at) if app.poll() is None else []:
            try:
                process.kill()
            except psutil.Error:
                pass
        app.wait()

    budgets = json.load(open(BUDGETS)).get(args.os, {}) if os.path.exists(BUDGETS) else {}
    for key, limit in budgets.items():
        value = result.get(key)
        if isinstance(value, (int, float)) and value > limit:
            problems.append(f"{key} = {value} is over its budget of {limit}")
    baseline = json.load(open(BASELINE)).get(args.os, {}) if os.path.exists(BASELINE) else {}
    for key, base in baseline.items():
        value = result.get(key)
        if isinstance(value, (int, float)) and value > max(base, FLOOR.get(key, 0)) * REGRESSION:
            problems.append(f"{key} = {value} is more than 20% worse than the baseline {base}")
    if problems:
        result["problems"] = problems
        print(open(os.path.join(work, "app.log"), encoding="utf-8", errors="replace").read()[-4000:], file=sys.stderr)
    print(json.dumps(result, indent=2))
    with open(args.out, "w") as f:
        json.dump(result, f, indent=2)
    sys.exit(1 if problems else 0)


if __name__ == "__main__":
    main()
