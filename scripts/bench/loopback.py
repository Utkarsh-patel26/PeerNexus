#!/usr/bin/env python3
"""The client's own ceiling: PeerNexus and qBittorrent download the same file from several seeders on this computer's loopback.

The internet link of the machine that measures is usually the limit of a real download (about 10 MB/s here), so it cannot
show a client that could go faster. Here nothing leaves the machine: a few seeder processes serve one memory-mapped file
(each handles many connections, so the seeders are not the limit up to a few hundred MB/s), a tracker lists them, and each
client downloads from a cold start. What is reported per client and run: the time, the mean rate, the CPU seconds the client
and its children used (user + system, from the operating system), the CPU seconds per GB, and the peak resident memory.
The same bytes, the same seeders, the same machine: the numbers compare the two clients with each other, not with a network.

  python scripts/bench/loopback.py --peernexus ./peernexus --qbittorrent /usr/bin/qbittorrent-nox --size-mb 2048 --runs 3

`--peernexus` is the native executable (or `java` with `--jar` for a JVM run); `--qbittorrent` is qbittorrent-nox 4.x/5.x.
Needs Python 3.9+ and `pip install psutil`. Writes `loopback.json` (all runs) and prints a table.
"""
import argparse
from contextlib import ExitStack
import datetime
import hashlib
import http.cookiejar
import json
import mmap
import multiprocessing
import os
import platform
import random
import socket
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request

import psutil

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "native"))
import loadtest  # noqa: E402  (bencode, the seeder protocol, the tracker)

PIECE = 1024 * 1024  # 1 MiB pieces, as a big torrent has them


def seeder_process(path, info_hash, count, report, ready, delay, drops, counter, piece_bytes=PIECE):
    """One process: `count` seeders (one port each) over the shared file; reports its ports through the queue."""
    import asyncio
    with open(path, "rb") as f:
        data = mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ)
    loadtest.PIECE = piece_bytes
    seeders = loadtest.Seeders(data, info_hash, count, delay, drops, counter)
    loop = asyncio.new_event_loop()
    asyncio.set_event_loop(loop)
    loop.set_exception_handler(lambda _l, _c: None)
    loop.run_until_complete(seeders.start())
    report.put(seeders.ports)
    ready.set()
    loop.run_forever()


def family_cpu_and_peak(proc, stop, out):
    """Sample a process and its children every 0.1 s until `stop` (or until the process ends): the CPU seconds are the last
    readings of each process while it was alive, the peak is the largest resident total seen. Short-lived children and CPU time after
    the final sample can be missed, particularly for multithreaded processes."""
    peak, cpu_of, sys_of = 0, {}, {}
    peak_threads = peak_handles = 0
    while not stop.is_set():
        try:
            family = [proc] + proc.children(recursive=True)
        except psutil.Error:
            break
        rss = threads = handles = 0
        for p in family:
            try:
                t = p.cpu_times()
                cpu_of[p.pid] = t.user + t.system
                sys_of[p.pid] = t.system
                rss += p.memory_info().rss
                threads += p.num_threads()
                handles += p.num_handles() if os.name == "nt" else p.num_fds()
            except psutil.Error:
                pass
        peak = max(peak, rss)
        peak_threads = max(peak_threads, threads)
        peak_handles = max(peak_handles, handles)
        if not proc.is_running():
            break
        time.sleep(0.1)
    out["cpu_s"], out["peak_mb"], out["system_s"] = sum(cpu_of.values()), peak / 1048576, sum(sys_of.values())
    out["peak_threads"], out["peak_handles_or_fds"] = peak_threads, peak_handles


def milestones(path, begin, pieces, piece_bytes=PIECE):
    """Approximate process-relative timestamps from the CLI log. Missing events stay absent."""
    events = {"Download session started": "session", "Connected to peer:": "connect",
              "Handshake successful with peer:": "handshake", "Attempting to connect to peer:": "dial"}
    times, verified = {}, []
    with open(path, encoding="utf-8", errors="replace") as log:
        for line in log:
            try:
                ms = round(1000 * (datetime.datetime.fromisoformat(line[:23]).timestamp() - begin))
            except ValueError:
                continue
            for marker, name in events.items():
                if marker in line:
                    times.setdefault(name + "_ms", ms)
            if "verified and marked COMPLETE" in line:
                verified.append(ms)
    verified.sort()
    if verified:
        times["first_verified_ms"] = verified[0]
        for pct in (10, 50, 90, 100):
            count = (pieces * pct + 99) // 100
            if count <= len(verified):
                times[f"verified_{pct}_ms"] = verified[count - 1]
        whole_seconds = (verified[-1] - verified[0]) / 1000
        if whole_seconds > 0 and len(verified) == pieces:
            times["verified_span_mib_s"] = round((pieces - 1) * piece_bytes / 1048576 / whole_seconds, 2)
        if whole_seconds >= 1:
            left = peak = 0
            for right, ms in enumerate(verified):
                while ms - verified[left] >= 1000:
                    left += 1
                peak = max(peak, right - left + 1)
            times["peak_1s_mib"] = peak * piece_bytes / 1048576
    return times


def file_digest(path):
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.digest()


def verified_file(path, expected):
    return os.path.isfile(path) and file_digest(path) == expected


def artifact_digests(participants):
    """Identify the exact jars and executables without saving local paths."""
    import shutil
    result = {}
    for name, _, options in participants:
        if name == "qbittorrent":
            path = shutil.which(options.qbittorrent)
        else:
            path = options.jar or shutil.which(options.peernexus)
        if path and os.path.isfile(path):
            result[name] = file_digest(path).hex()
    return result


def run_peernexus(args, torrent, workdir, size):
    out_dir = os.path.join(workdir, "pn-out")
    os.makedirs(out_dir)
    config = os.path.join(workdir, "pn.json")
    options = {"port": loadtest.free_port(), "dhtEnabled": False, "upnpEnabled": False, "lsdEnabled": False,
               "pexEnabled": False, "stateDirectory": os.path.join(workdir, "pn-state")}
    if args.max_peers is not None:
        options["maxPeers"] = args.max_peers
    with open(config, "w") as f:
        json.dump(options, f)
    command = ([args.java, *args.java_args.split(), "-jar", args.jar] if args.jar else [args.peernexus]) + ["download", torrent, out_dir, "-c", config]
    begin = time.time()
    started = time.perf_counter()
    log = os.path.join(workdir, "pn.log")
    with open(log, "wb") as output:
        proc = subprocess.Popen(command, cwd=workdir, stdout=output, stderr=subprocess.STDOUT)
    stop, usage = threading.Event(), {}
    sampler = threading.Thread(target=family_cpu_and_peak, args=(psutil.Process(proc.pid), stop, usage), daemon=True)
    sampler.start()
    try:
        proc.wait(timeout=args.timeout)
    except subprocess.TimeoutExpired:
        proc.kill()
        proc.wait()
    finally:
        seconds = time.perf_counter() - started
        if proc.poll() is None:
            proc.kill()
            proc.wait()
        stop.set()
        sampler.join()
    done = verified_file(os.path.join(out_dir, "payload.bin"), args.digest)
    return {"client": "peernexus", "max_peers": args.max_peers, "seconds": seconds, "ok": done and proc.returncode == 0,
            **usage, **milestones(log, begin, size // args.piece_bytes, args.piece_bytes)}


class Qbit:
    def __init__(self, port):
        self.base = f"http://127.0.0.1:{port}"
        self.cookies = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.cookies))

    def login(self, password):
        """qBittorrent 4/5 prints a one-time password for `admin` when none is set; the cookie it gives is kept."""
        body = urllib.parse.urlencode({"username": "admin", "password": password}).encode()
        request = urllib.request.Request(self.base + "/api/v2/auth/login", data=body, headers={"Referer": self.base})
        with self.opener.open(request, timeout=10) as answer:
            if answer.status != 204 and answer.read().strip() != b"Ok.":
                raise OSError("qBittorrent refused the login")

    def call(self, path, data=None):
        body = urllib.parse.urlencode(data).encode() if data is not None else None
        request = urllib.request.Request(self.base + path, data=body, headers={"Referer": self.base})
        with self.opener.open(request, timeout=10) as answer:
            return answer.read()

    def info(self):
        return json.loads(self.call("/api/v2/torrents/info"))

    def completed_pieces(self, info_hash):
        query = urllib.parse.urlencode({"hash": info_hash})
        return json.loads(self.call(f"/api/v2/torrents/pieceStates?{query}")).count(2)


def run_qbit(args, torrent, workdir, size):
    port = loadtest.free_port()
    profile = os.path.join(workdir, "qb-profile")
    conf_dir = os.path.join(profile, "qBittorrent", "config")
    os.makedirs(conf_dir)
    with open(os.path.join(conf_dir, "qBittorrent.conf"), "w") as f:
        f.write("[LegalNotice]\nAccepted=true\n\n[Preferences]\n"
                f"WebUI\\Port={port}\nWebUI\\Address=127.0.0.1\nBittorrent\\DHT=false\nBittorrent\\PeX=false\nBittorrent\\LSD=false\n"
                "Connection\\PortRangeMin=" + str(loadtest.free_port()) + "\nConnection\\UPnP=false\nConnection\\UseUPnP=false\n"
                "Downloads\\SavePath=" + os.path.join(workdir, "qb-out").replace("\\", "/") + "\n")
    out_dir = os.path.join(workdir, "qb-out")
    os.makedirs(out_dir)
    log_path = os.path.join(workdir, "qb.log")
    command = [args.qbittorrent, f"--profile={profile}", f"--webui-port={port}", f"--save-path={out_dir}", torrent]
    started = time.perf_counter()
    with open(log_path, "wb") as output:
        proc = subprocess.Popen(command, cwd=workdir, stdout=output, stderr=subprocess.STDOUT)
    qb = Qbit(port)
    stop, usage, observed = threading.Event(), {}, {}
    sampler = threading.Thread(target=family_cpu_and_peak, args=(psutil.Process(proc.pid), stop, usage), daemon=True)
    sampler.start()
    done = False
    try:
        logged_in = False
        while time.perf_counter() - started < args.timeout and proc.poll() is None:
            try:
                if not logged_in:
                    with open(log_path, encoding="utf-8", errors="replace") as log_file:
                        log = log_file.read()
                    marker = "temporary password is provided for this session: "
                    if marker in log:
                        qb.login(log.split(marker, 1)[1].split()[0])
                        logged_in = True
                rows = qb.info()
                if rows:
                    sample = rows[0]
                    elapsed_ms = round((time.perf_counter() - started) * 1000)
                    peers = sample.get("num_seeds", 0) + sample.get("num_leechs", 0)
                    observed["peak_peers_sampled"] = max(observed.get("peak_peers_sampled", 0), peers)
                    if peers > 0:
                        observed.setdefault("connect_ms", elapsed_ms)
                    completed = qb.completed_pieces(sample["hash"]) * args.piece_bytes
                    elapsed_ms = round((time.perf_counter() - started) * 1000)
                    if completed > 0:
                        observed.setdefault("first_verified_ms", elapsed_ms)
                    for pct in (10, 50, 90, 100):
                        if completed * 100 >= pct * size:
                            observed.setdefault(f"verified_{pct}_ms", elapsed_ms)
                    if completed == size and sample["progress"] >= 1:
                        done = True
                        break
            except OSError:
                pass  # The Web API can refuse connections until the daemon is listening and authenticated.
            time.sleep(0.05)
    finally:
        seconds = time.perf_counter() - started
        stop.set()
        sampler.join()
        proc.terminate()
        try:
            proc.wait(10)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()
    got = os.path.join(out_dir, "payload.bin")
    return {"client": "qbittorrent", "seconds": seconds, "ok": done and verified_file(got, args.digest),
            **usage, **observed}


def clients(args):
    """Keep the same tracker, payload and seeder processes for paired trials."""
    result = []
    if args.jar or args.peernexus:
        result.append(("peernexus", run_peernexus, args))
    native_comparison = getattr(args, "compare_peernexus", None)
    if args.compare_jar or native_comparison:
        comparison = argparse.Namespace(**vars(args))
        comparison.jar = args.compare_jar
        comparison.peernexus = native_comparison
        if args.compare_max_peers is not None:
            comparison.max_peers = args.compare_max_peers
        result.append(("comparison", run_peernexus, comparison))
    if args.qbittorrent:
        result.append(("qbittorrent", run_qbit, args))
    return result


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--peernexus", help="the native executable")
    paired = ap.add_mutually_exclusive_group()
    paired.add_argument("--compare-jar", help="second jar on the same swarm, alternating client order each round")
    paired.add_argument("--compare-peernexus", help="second native executable on the same swarm")
    ap.add_argument("--jar", help="run the jar with java instead (a JVM comparison)")
    ap.add_argument("--java", default="java")
    ap.add_argument("--java-args", default="", help="options for the JVM of a --jar run, e.g. a flight recording")
    ap.add_argument("--qbittorrent", help="qbittorrent-nox")
    ap.add_argument("--size-mb", type=int, default=2048)
    ap.add_argument("--piece-kib", type=int, choices=(16, 32, 64, 128, 256, 512, 1024), default=PIECE // 1024,
                    help="smaller pieces exercise more selections and verification events for the same payload")
    ap.add_argument("--seed", type=int, default=42, help="seed for reproducible synthetic content")
    ap.add_argument("--seeders", type=int, default=8)
    ap.add_argument("--max-peers", type=int, help="PeerNexus configured connection limit for the torrent")
    ap.add_argument("--compare-max-peers", type=int, help="override the connection limit for the paired PeerNexus run")
    ap.add_argument("--delay-ms", type=int, default=0, help="reply delay per block, with overlapping requests")
    ap.add_argument("--disconnect-seeders", type=int, default=0, help="seeders that close after eight requests")
    ap.add_argument("--seeder-processes", type=int, default=4)
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--timeout", type=int, default=600)
    ap.add_argument("--out", default="loopback.json")
    ap.add_argument("--work-dir", help="existing directory on the filesystem to benchmark")
    args = ap.parse_args()
    args.piece_bytes = args.piece_kib * 1024
    if args.delay_ms < 0 or args.disconnect_seeders < 0 or args.disconnect_seeders >= args.seeders:
        ap.error("delay and disconnect count must be nonnegative and one seeder must stay online")
    if min(args.size_mb, args.seeders, args.seeder_processes, args.runs, args.timeout) < 1:
        ap.error("sizes, counts and timeout must be positive")
    if args.compare_jar and not args.jar:
        ap.error("--compare-jar needs --jar")
    if args.compare_peernexus and (not args.peernexus or args.jar):
        ap.error("--compare-peernexus needs --peernexus without --jar")
    if any(limit is not None and limit < 1 for limit in (args.max_peers, args.compare_max_peers)):
        ap.error("peer limits must be positive")
    if args.compare_max_peers is not None and not (args.compare_jar or args.compare_peernexus):
        ap.error("--compare-max-peers needs a paired PeerNexus run")
    for name in ("peernexus", "jar", "compare_jar", "compare_peernexus", "qbittorrent"):
        if getattr(args, name) and os.path.exists(getattr(args, name)):
            setattr(args, name, os.path.abspath(getattr(args, name)))
    if not (args.peernexus or args.jar) and not args.qbittorrent:
        ap.error("give --peernexus (or --jar) and/or --qbittorrent")

    with ExitStack() as cleanup:
        work = cleanup.enter_context(tempfile.TemporaryDirectory(prefix="pn-loopback-", dir=args.work_dir))
        return benchmark(args, work, cleanup)


def stop_seeder(process):
    if process.is_alive():
        process.terminate()
    process.join(timeout=5)
    if process.is_alive():
        process.kill()
        process.join()
    process.close()


def benchmark(args, work, cleanup):
    payload_path = os.path.join(work, "payload.bin")
    size = args.size_mb * 1048576
    sha = []
    rng, digest = random.Random(args.seed), hashlib.sha256()
    with open(payload_path, "wb") as f:
        for _ in range(size // args.piece_bytes):
            block = rng.randbytes(args.piece_bytes)
            f.write(block)
            digest.update(block)
            sha.append(hashlib.sha1(block).digest())
    args.digest = digest.digest()
    info = {"name": "payload.bin", "length": size, "piece length": args.piece_bytes, "pieces": b"".join(sha), "private": 1}
    info_hash = hashlib.sha1(loadtest.bencode(info)).digest()

    ports, queue = [], multiprocessing.Queue()
    cleanup.callback(queue.close)
    workers = min(args.seeders, args.seeder_processes)
    counters = []
    remaining_drops = args.disconnect_seeders
    for i in range(workers):
        per = args.seeders // workers + int(i < args.seeders % workers)
        ready = multiprocessing.Event()
        counter = multiprocessing.RawValue("Q", 0)
        counters.append(counter)
        drops = min(per, remaining_drops)
        remaining_drops -= drops
        p = multiprocessing.Process(target=seeder_process, args=(payload_path, info_hash, per, queue, ready,
                                                                 args.delay_ms, drops, counter, args.piece_bytes), daemon=True)
        p.start()
        cleanup.callback(stop_seeder, p)
        if not ready.wait(60):
            raise RuntimeError("local seeders did not start in time")
        ports.extend(queue.get(timeout=60))
    tracker_ports = list(ports)
    tracker = loadtest.serve_tracker(tracker_ports)
    cleanup.callback(tracker.server_close)
    cleanup.callback(tracker.shutdown)
    torrent = os.path.join(work, "payload.torrent")
    with open(torrent, "wb") as f:
        f.write(loadtest.bencode({"announce": f"http://127.0.0.1:{tracker.server_address[1]}/announce", "info": info}))

    results = []
    participants = clients(args)
    artifacts = artifact_digests(participants)
    for run in range(args.runs):
        for name, runner, options in participants[::1 if run % 2 == 0 else -1]:
            with tempfile.TemporaryDirectory(prefix=f"pn-run-{name}-", dir=work) as workdir:
                if hasattr(os, "sync"):
                    os.sync()  # the payload just made, or the last run's file, must not be written out during this one
                sent = sum(c.value for c in counters)
                result = runner(options, torrent, workdir, size)
                result["client"] = name
            result["payload_ratio"] = round((sum(c.value for c in counters) - sent) / size, 5)
            result["run"] = run + 1
            result["mb_per_s"] = round(args.size_mb / result["seconds"], 1) if result["ok"] and result["seconds"] else 0
            result["cpu_s_per_gb"] = round(result.get("cpu_s", 0) / (args.size_mb / 1024), 2)
            result["cpu_pct"] = round(100 * result.get("cpu_s", 0) / result["seconds"], 1) if result["seconds"] else 0
            results.append(result)
            print(json.dumps({k: (round(v, 2) if isinstance(v, float) else v) for k, v in result.items()}), flush=True)
    summary = {}
    for name, _, _ in participants:
        rows = [r for r in results if r["client"] == name and r["ok"]]
        if rows:
            summary[name] = {k: round(statistics.median(r[k] for r in rows), 2) for k in ("seconds", "mb_per_s", "cpu_s", "system_s", "cpu_s_per_gb", "cpu_pct", "peak_mb")}
    cpu = ""
    try:
        cpu = next((l.split(":", 1)[1].strip() for l in open("/proc/cpuinfo") if l.startswith("model name")), "")
    except OSError:
        pass
    environment = {"cpu": cpu or platform.processor(), "platform": platform.platform()}
    print(json.dumps({**environment, "size_mb": args.size_mb, "piece_bytes": args.piece_bytes, "seeders": args.seeders, "median": summary}, indent=2))
    with open(args.out, "w") as f:
        json.dump({"size_mb": args.size_mb, "piece_bytes": args.piece_bytes, "seeders": args.seeders, "seed": args.seed,
                   "delay_ms": args.delay_ms, "disconnect_seeders": args.disconnect_seeders,
                   "sha256": args.digest.hex(), "artifact_sha256": artifacts,
                   "environment": environment, "runs": results, "median": summary}, f, indent=2)
    return 0 if all(r["ok"] for r in results) else 1


if __name__ == "__main__":
    multiprocessing.freeze_support()
    sys.exit(main())
