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
import hashlib
import http.cookiejar
import json
import mmap
import multiprocessing
import os
import shutil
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


def seeder_process(path, info_hash, count, report, ready):
    """One process: `count` seeders (one port each) over the shared file; reports its ports through the queue."""
    import asyncio
    with open(path, "rb") as f:
        data = mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ)
    loadtest.PIECE = PIECE
    seeders = loadtest.Seeders(data, info_hash, count)
    loop = asyncio.new_event_loop()
    asyncio.set_event_loop(loop)
    loop.set_exception_handler(lambda _l, _c: None)
    loop.run_until_complete(seeders.start())
    report.put(seeders.ports)
    ready.set()
    loop.run_forever()


def family_cpu_and_peak(proc, stop, out):
    """Sample a process and its children every 0.1 s until `stop` (or until the process ends): the CPU seconds are the last
    readings of each process while it was alive, the peak is the largest resident total seen. A process that ends between
    two readings loses at most 0.1 s of its CPU time."""
    peak, cpu_of, sys_of = 0, {}, {}
    while not stop.is_set():
        try:
            family = [proc] + proc.children(recursive=True)
        except psutil.Error:
            break
        rss = 0
        for p in family:
            try:
                t = p.cpu_times()
                cpu_of[p.pid] = t.user + t.system
                sys_of[p.pid] = t.system
                rss += p.memory_info().rss
            except psutil.Error:
                pass
        peak = max(peak, rss)
        if not proc.is_running():
            break
        time.sleep(0.1)
    out["cpu_s"], out["peak_mb"], out["system_s"] = sum(cpu_of.values()), peak / 1048576, sum(sys_of.values())


def run_peernexus(args, torrent, workdir, size):
    out_dir = os.path.join(workdir, "pn-out")
    os.makedirs(out_dir)
    config = os.path.join(workdir, "pn.json")
    with open(config, "w") as f:
        json.dump({"port": loadtest.free_port(), "dhtEnabled": False, "upnpEnabled": False, "stateDirectory": os.path.join(workdir, "pn-state")}, f)
    command = ([args.java, *args.java_args.split(), "-jar", args.jar] if args.jar else [args.peernexus]) + ["download", torrent, out_dir, "-c", config]
    begin = time.time()
    proc = subprocess.Popen(command, cwd=workdir, stdout=open(os.path.join(workdir, "pn.log"), "wb"), stderr=subprocess.STDOUT)
    stop, usage = threading.Event(), {}
    sampler = threading.Thread(target=family_cpu_and_peak, args=(psutil.Process(proc.pid), stop, usage), daemon=True)
    sampler.start()
    try:
        proc.wait(timeout=args.timeout)
    except subprocess.TimeoutExpired:
        proc.kill()
    seconds = time.time() - begin
    stop.set()
    sampler.join()
    done = os.path.exists(os.path.join(out_dir, "payload.bin")) and os.path.getsize(os.path.join(out_dir, "payload.bin")) == size
    return {"client": "peernexus", "seconds": seconds, "ok": done and proc.returncode == 0, **usage}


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
            if answer.read().strip() != b"Ok.":
                raise OSError("qBittorrent refused the login")

    def call(self, path, data=None):
        body = urllib.parse.urlencode(data).encode() if data is not None else None
        request = urllib.request.Request(self.base + path, data=body, headers={"Referer": self.base})
        with self.opener.open(request, timeout=10) as answer:
            return answer.read()

    def add(self, torrent, save):
        boundary = "----bench"
        with open(torrent, "rb") as f:
            payload = f.read()
        parts = [("savepath", save), ("paused", "false")]
        body = b""
        for k, v in parts:
            body += f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode()
        body += f'--{boundary}\r\nContent-Disposition: form-data; name="torrents"; filename="t.torrent"\r\nContent-Type: application/x-bittorrent\r\n\r\n'.encode() + payload + f"\r\n--{boundary}--\r\n".encode()
        request = urllib.request.Request(self.base + "/api/v2/torrents/add", data=body, headers={"Content-Type": f"multipart/form-data; boundary={boundary}", "Referer": self.base})
        self.opener.open(request, timeout=20).read()

    def info(self):
        return json.loads(self.call("/api/v2/torrents/info"))


def run_qbit(args, torrent, workdir, size):
    port = loadtest.free_port()
    profile = os.path.join(workdir, "qb-profile")
    conf_dir = os.path.join(profile, "qBittorrent", "config")
    os.makedirs(conf_dir)
    with open(os.path.join(conf_dir, "qBittorrent.conf"), "w") as f:
        f.write("[LegalNotice]\nAccepted=true\n\n[Preferences]\n"
                f"WebUI\\Port={port}\nWebUI\\LocalHostAuthEnabled=false\nWebUI\\HostHeaderValidationEnabled=false\n"
                "WebUI\\CSRFProtection=false\nWebUI\\Address=127.0.0.1\nBittorrent\\DHT=false\nBittorrent\\PeX=false\nBittorrent\\LSD=false\n"
                "Connection\\PortRangeMin=" + str(loadtest.free_port()) + "\nConnection\\UPnP=false\nConnection\\UseUPnP=false\n"
                "Downloads\\SavePath=" + os.path.join(workdir, "qb-out").replace("\\", "/") + "\n")
    out_dir = os.path.join(workdir, "qb-out")
    os.makedirs(out_dir)
    proc = subprocess.Popen([args.qbittorrent, f"--profile={profile}", f"--webui-port={port}"], cwd=workdir,
                            stdout=open(os.path.join(workdir, "qb.log"), "wb"), stderr=subprocess.STDOUT)
    qb = Qbit(port)
    try:
        logged_in = False
        for _ in range(100):
            try:
                if not logged_in:
                    log = open(os.path.join(workdir, "qb.log"), errors="replace").read()
                    marker = "temporary password is provided for this session: "
                    if marker in log:
                        qb.login(log.split(marker, 1)[1].split()[0])
                        logged_in = True
                qb.call("/api/v2/app/version")
                break
            except OSError:
                time.sleep(0.3)
        else:
            raise SystemExit("qBittorrent's web interface did not come up: " + open(os.path.join(workdir, "qb.log"), errors="replace").read()[-1500:])
        begin = time.time()
        stop, usage = threading.Event(), {}
        sampler = threading.Thread(target=family_cpu_and_peak, args=(psutil.Process(proc.pid), stop, usage), daemon=True)
        sampler.start()
        qb.add(torrent, out_dir)
        done = False
        while time.time() - begin < args.timeout:
            rows = qb.info()
            if rows and rows[0]["progress"] >= 0.99999:
                done = True
                break
            time.sleep(0.25)
        seconds = time.time() - begin
        stop.set()
        sampler.join()
    finally:
        proc.terminate()
        try:
            proc.wait(10)
        except subprocess.TimeoutExpired:
            proc.kill()
    got = os.path.join(out_dir, "payload.bin")
    return {"client": "qbittorrent", "seconds": seconds, "ok": done and os.path.exists(got) and os.path.getsize(got) == size, **usage}


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--peernexus", help="the native executable")
    ap.add_argument("--jar", help="run the jar with java instead (a JVM comparison)")
    ap.add_argument("--java", default="java")
    ap.add_argument("--java-args", default="", help="options for the JVM of a --jar run, e.g. a flight recording")
    ap.add_argument("--qbittorrent", help="qbittorrent-nox")
    ap.add_argument("--size-mb", type=int, default=2048)
    ap.add_argument("--seeders", type=int, default=8)
    ap.add_argument("--seeder-processes", type=int, default=4)
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--timeout", type=int, default=600)
    ap.add_argument("--out", default="loopback.json")
    args = ap.parse_args()
    for name in ("peernexus", "jar", "qbittorrent"):  # the clients run in folders of their own: paths must not be relative
        if getattr(args, name) and os.path.exists(getattr(args, name)):
            setattr(args, name, os.path.abspath(getattr(args, name)))
    if not (args.peernexus or args.jar) and not args.qbittorrent:
        ap.error("give --peernexus (or --jar) and/or --qbittorrent")

    work = tempfile.mkdtemp(prefix="pn-loopback-")
    payload_path = os.path.join(work, "payload.bin")
    size = args.size_mb * 1048576
    sha = []
    with open(payload_path, "wb") as f:  # random, in 16 MiB chunks, hashed by piece as it is written
        chunk, pending = 16 * 1048576, b""
        written = 0
        while written < size:
            block = os.urandom(min(chunk, size - written))
            f.write(block)
            written += len(block)
            pending += block
            while len(pending) >= PIECE:
                sha.append(hashlib.sha1(pending[:PIECE]).digest())
                pending = pending[PIECE:]
        if pending:
            sha.append(hashlib.sha1(pending).digest())
    info = {"name": "payload.bin", "length": size, "piece length": PIECE, "pieces": b"".join(sha)}
    info_hash = hashlib.sha1(loadtest.bencode(info)).digest()

    ports, processes, queue = [], [], multiprocessing.Queue()
    per = max(1, args.seeders // args.seeder_processes)
    for _ in range(args.seeder_processes):
        ready = multiprocessing.Event()
        p = multiprocessing.Process(target=seeder_process, args=(payload_path, info_hash, per, queue, ready), daemon=True)
        p.start()
        processes.append(p)
        ready.wait(60)
        ports.extend(queue.get(timeout=60))
    tracker_ports = list(ports)
    tracker = loadtest.serve_tracker(tracker_ports)
    torrent = os.path.join(work, "payload.torrent")
    with open(torrent, "wb") as f:
        f.write(loadtest.bencode({"announce": f"http://127.0.0.1:{tracker.server_address[1]}/announce", "info": info}))

    results = []
    for run in range(args.runs):
        for name, runner in (("peernexus", run_peernexus), ("qbittorrent", run_qbit)):
            if name == "peernexus" and not (args.peernexus or args.jar) or name == "qbittorrent" and not args.qbittorrent:
                continue
            workdir = tempfile.mkdtemp(prefix=f"pn-run-{name}-", dir=work)
            result = runner(args, torrent, workdir, size)
            result["run"] = run + 1
            result["mb_per_s"] = round(args.size_mb / result["seconds"], 1) if result["seconds"] else 0
            result["cpu_s_per_gb"] = round(result.get("cpu_s", 0) / (args.size_mb / 1024), 2)
            result["cpu_pct"] = round(100 * result.get("cpu_s", 0) / result["seconds"], 1) if result["seconds"] else 0
            results.append(result)
            print(json.dumps({k: (round(v, 2) if isinstance(v, float) else v) for k, v in result.items()}), flush=True)
            shutil.rmtree(workdir, ignore_errors=True)
    for p in processes:
        p.kill()
    summary = {}
    for name in ("peernexus", "qbittorrent"):
        rows = [r for r in results if r["client"] == name and r["ok"]]
        if rows:
            summary[name] = {k: round(statistics.median(r[k] for r in rows), 2) for k in ("seconds", "mb_per_s", "cpu_s", "system_s", "cpu_s_per_gb", "cpu_pct", "peak_mb")}
    cpu = ""
    try:
        cpu = next((l.split(":", 1)[1].strip() for l in open("/proc/cpuinfo") if l.startswith("model name")), "")
    except OSError:
        pass
    print(json.dumps({"cpu": cpu, "size_mb": args.size_mb, "seeders": args.seeders, "median": summary}, indent=2))
    with open(args.out, "w") as f:
        json.dump({"size_mb": args.size_mb, "seeders": args.seeders, "runs": results, "median": summary}, f, indent=2)
    shutil.rmtree(work, ignore_errors=True)
    sys.exit(0 if all(r["ok"] for r in results) else 1)


if __name__ == "__main__":
    multiprocessing.freeze_support()
    main()
