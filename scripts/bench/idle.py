"""Launch standalone PeerNexus JARs with fresh local state, then sample idle processes with psutil.

python scripts/bench/idle.py before.jar after.jar --runs 3 --seconds 30 --out idle.json
The first launch is reported separately. Filesystem caches are not flushed.
"""
import argparse
import base64
from contextlib import ExitStack
import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import socket
import statistics
import subprocess
import tempfile
import time
from collections import Counter

import psutil

from loopback import loadtest


def free_ports():
    sockets = [socket.socket() for _ in range(4)]
    try:
        for sock in sockets:
            sock.bind(("127.0.0.1", 0))
        return [sock.getsockname()[1] for sock in sockets]
    finally:
        for sock in sockets:
            sock.close()


def live_heap(child):
    """Opt-in diagnostic for this benchmark's own JVM. The histogram can trigger a full GC."""
    if child.poll() is not None:
        raise RuntimeError("benchmark daemon exited")
    try:
        output = subprocess.check_output(["jcmd", str(child.pid), "GC.class_histogram"], timeout=30, text=True)
    except subprocess.TimeoutExpired:
        if child.poll() is not None:
            raise RuntimeError("benchmark daemon exited during heap sampling")
        # Keep the lifecycle trial running. Report a failed diagnostic after saving the evidence.
        return dict(heap_error="jcmd timed out after 30 seconds")
    # Read the summary only. Avoid storing class names, process arguments or the raw diagnostic.
    for line in reversed(output.splitlines()):
        fields = line.split()
        if len(fields) == 3 and fields[0] == "Total":
            return dict(live_objects=int(fields[1]), live_bytes=int(fields[2]))
    raise RuntimeError("no live-heap summary from jcmd")


def download_threads(child):
    output = subprocess.check_output(["jcmd", str(child.pid), "Thread.print"], timeout=30, text=True)
    states = Counter()
    writers = 0
    scheduler = False
    for line in output.splitlines():
        if line.startswith('"'):
            scheduler = line.startswith('"Request-Scheduler"')
            writers += line.startswith('"block-writer"')
        elif scheduler and "java.lang.Thread.State:" in line:
            states[line.split(":", 1)[1].strip().split()[0]] += 1
            scheduler = False
    return dict(scheduler_states=dict(states), block_writers=writers)


def prepare_torrents(port, password, folder, count, mode, cleanup, cycles, child, live_every, interval):
    proc = psutil.Process(child.pid)
    tracker = loadtest.serve_tracker([])
    cleanup.callback(tracker.server_close)
    cleanup.callback(tracker.shutdown)
    announce = f"http://127.0.0.1:{tracker.server_address[1]}/announce"
    headers = {"Authorization": "Basic " + base64.b64encode(f"admin:{password}".encode()).decode(),
               "Content-Type": "application/json"}

    def call(path="", body=None, method=None):
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
        try:
            conn.request(method or ("POST" if body is not None else "GET"), "/api/torrents" + path,
                         json.dumps(body) if body is not None else None, headers)
            response = conn.getresponse()
            result = json.loads(response.read())
            if response.status != 200 or not result.get("success"):
                raise RuntimeError(f"torrent setup failed at {path}: HTTP {response.status}")
            return result["data"]
        finally:
            conn.close()

    fixtures = []
    for i in range(count):
        name = f"fixture-{i}.bin"
        data = bytes([i % 256]) * 65536
        info = {"name": name, "length": len(data), "piece length": len(data),
                "pieces": hashlib.sha1(data).digest(), "private": 1}
        path = Path(folder, name + ".torrent")
        path.write_bytes(loadtest.bencode({"announce": announce, "info": info}))
        if mode == "seed":
            Path(folder, name).write_bytes(data)
        fixtures.append((path, hashlib.sha256(data).digest()))

    def start_all():
        hashes = []
        for path, _ in fixtures:
            added = call("", dict(input=str(path), outputDir=folder))
            hashes.append(added["hash"])
            call("/" + added["hash"] + "/start", {})
        return hashes

    owned = start_all()

    def await_state(state, expected=count):
        deadline = time.perf_counter() + 30
        while time.perf_counter() < deadline:
            rows = call()
            if len(rows) == expected and all(row["state"] == state for row in rows):
                return
            time.sleep(.1)
        raise RuntimeError(f"expected {expected} {state}, got {[r['state'] for r in rows]}")

    await_state("COMPLETED" if mode == "seed" else "DOWNLOADING")
    history = []
    if mode == "paused":
        call("/pause-all", {})
        await_state("STOPPED")
    start = time.perf_counter()
    for cycle in range(1, cycles + 1):
        if mode == "paused":
            call("/resume-all", {})
            await_state("DOWNLOADING")
            time.sleep(.25)
            call("/pause-all", {})
            await_state("STOPPED")
        else:
            # Only remove benchmark-owned queue entries. Rehash the synthetic payload before each re-add.
            for key in owned:
                call("/" + key, method="DELETE")
            await_state("empty", 0)
            for path, digest in fixtures:
                if hashlib.sha256(path.with_suffix("").read_bytes()).digest() != digest:
                    raise RuntimeError("payload changed during removal")
            if start_all() != owned:
                raise RuntimeError("torrent identity changed during re-add")
            await_state("COMPLETED")
        time.sleep(max(.25, start + cycle * interval - time.perf_counter()))
        heap = live_heap(child) if live_every and cycle % live_every == 0 else {}
        sample = dict(cycle=cycle, seconds=round(time.perf_counter() - start, 3),
                      threads=proc.num_threads(), **heap,
                      handles=proc.num_handles() if os.name == "nt" else proc.num_fds(),
                      rss_mib=round(proc.memory_info().rss / 1048576, 3))
        history.append(sample)
        if heap or cycle == cycles:
            print(sample, flush=True)
    return history


def trial(jar, duration, torrents=0, mode="seed", cycles=0, live_every=0, interval=0):
    api, ws, stream, peer = free_ports()
    with tempfile.TemporaryDirectory(prefix="pn-idle-") as folder, ExitStack() as cleanup:
        config = Path(folder, "config.json")
        config.write_text(json.dumps(dict(port=peer, maxActiveTorrents=0, maxActiveDownloads=0, maxActiveSeeds=0,
                                          stateDirectory=str(Path(folder, "state")),
                                          dhtEnabled=False, lsdEnabled=False, pexEnabled=False, upnpEnabled=False)))
        command = ["java", "-jar", str(jar.resolve()), "serve", "--config", str(config),
                   "--port", str(api), "--bind", "127.0.0.1", "--ws-port", str(ws), "--stream-port", str(stream)]
        password = secrets.token_hex(24)
        begin = time.perf_counter()
        child = subprocess.Popen(command, cwd=folder, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                 env=dict(os.environ, PEERNEXUS_PASSWORD=password, PEERNEXUS_DATA_DIR=folder))
        try:
            while time.perf_counter() - begin < 30 and child.poll() is None:
                conn = http.client.HTTPConnection("127.0.0.1", api, timeout=1)
                try:
                    conn.request("GET", "/health")
                    if conn.getresponse().status == 200:
                        break
                except OSError:
                    pass
                finally:
                    conn.close()
                time.sleep(.01)
            else:
                raise RuntimeError("health check failed")
            startup = (time.perf_counter() - begin) * 1000
            proc = psutil.Process(child.pid)
            history = []
            if torrents:
                history = prepare_torrents(api, password, folder, torrents, mode, cleanup, cycles, child, live_every, interval)
            time.sleep(3)
            # Count observed checkpoint replacements, excluding startup and forced shutdown.
            def checkpoints():
                return {p.name: p.stat().st_mtime_ns for p in Path(folder, "state").glob("*.state")}
            previous = checkpoints()
            updates = 0
            samples = []
            start = time.perf_counter()
            while True:
                current = checkpoints()
                updates += sum(previous.get(k) != value for k, value in current.items())
                previous = current
                cpu = proc.cpu_times()
                now = time.perf_counter() - start
                samples.append(dict(s=round(now, 3), rss_mib=round(proc.memory_info().rss / 1048576, 3),
                                    threads=proc.num_threads(), cpu_s=cpu.user + cpu.system,
                                    handles=proc.num_handles() if os.name == "nt" else proc.num_fds(),
                                    children=len(proc.children(recursive=True))))
                if now >= duration:
                    break
                time.sleep(min(1, duration - now))
            try:
                sockets = len(proc.net_connections(kind="inet"))
            except (psutil.Error, OSError):
                sockets = None
            threads = download_threads(child) if mode == "waiting" else {}
            return dict(jar=jar.parent.name, torrents=torrents, paused=mode == "paused", mode=mode,
                        **threads, startup_ms=round(startup, 1),
                        cycles=cycles, history=history, sockets=sockets, checkpoints=len(previous), updates=updates,
                        cpu_pct=round(100 * (samples[-1]["cpu_s"] - samples[0]["cpu_s"]) / now, 3),
                        median_rss_mib=statistics.median(s["rss_mib"] for s in samples), samples=samples)
        finally:
            child.terminate()
            try:
                child.wait(timeout=10)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jars", type=Path, nargs="+")
    parser.add_argument("--torrents", type=int, default=0, help="add this many private synthetic torrents")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--paused", action="store_const", dest="mode", const="paused", help="pause incomplete torrents")
    modes.add_argument("--waiting", action="store_const", dest="mode", const="waiting",
                       help="keep incomplete torrents running with no peers and report scheduler states")
    parser.set_defaults(mode="seed")
    parser.add_argument("--cycles", type=int, default=0, help="pause/resume rounds or remove/re-add cycles for seeds")
    parser.add_argument("--interval", type=float, default=0, help="minimum cycle length in seconds")
    parser.add_argument("--live-every", type=int, default=0,
                        help="ask jcmd for live heap every N cycles (can trigger GC, use only for diagnostics)")
    parser.add_argument("--seconds", type=int, help="sample duration (defaults to 20 for waiting, 30 otherwise)")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--out", type=Path, default=Path("idle.json"))
    args = parser.parse_args()
    if args.seconds is None:
        args.seconds = 20 if args.mode == "waiting" else 30
    if min(args.runs, args.seconds) < 1:
        parser.error("runs and seconds must be positive")
    if args.torrents < 0 or (args.mode != "seed" and not args.torrents):
        parser.error("torrents cannot be negative and --paused or --waiting needs at least one torrent")
    if args.cycles < 0 or args.interval < 0 or (args.cycles and not args.torrents):
        parser.error("--cycles needs --torrents, a nonnegative count and a nonnegative interval")
    if not 0 <= args.live_every <= args.cycles:
        parser.error("--live-every must be between zero and the number of cycles")
    if args.mode == "waiting" and args.cycles:
        parser.error("--waiting is a steady-state workload without lifecycle cycles")
    results = []
    for run in range(args.runs):
        for jar in args.jars[::1 if run % 2 == 0 else -1]:
            row = dict(run=run + 1, **trial(jar, args.seconds, args.torrents, args.mode, args.cycles, args.live_every, args.interval))
            results.append(row)
            print({key: value for key, value in row.items() if key not in ("samples", "history")}, flush=True)
            args.out.write_text(json.dumps(results, indent=2))
    if any("heap_error" in sample for row in results for sample in row["history"]):
        raise SystemExit("Incomplete heap diagnostics. See heap_error in the saved samples.")


if __name__ == "__main__":
    main()
