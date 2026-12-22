"""Compare daemon resource costs for a dashboard and concurrent local readers on private state."""
import argparse
import base64
import concurrent.futures
import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import statistics
import subprocess
import tempfile
import time

import psutil

from idle import free_ports


def run(jar, readers, rounds, quiet_seconds):
    api, ws, stream, peer = free_ports()
    with tempfile.TemporaryDirectory(prefix="pn-http-bench-") as folder:
        config = Path(folder, "config.json")
        config.write_text(json.dumps(dict(port=peer, listenAddress="127.0.0.1",
            stateDirectory=str(Path(folder, "state")), dhtEnabled=False, lsdEnabled=False,
            pexEnabled=False, upnpEnabled=False)))
        cp = str(jar.resolve())
        command = ["java", "-cp", cp, "com.example.jtorrent.Main", "serve", "--config", str(config),
                   "--port", str(api), "--bind", "127.0.0.1", "--ws-port", str(ws), "--stream-port", str(stream)]
        password = secrets.token_hex(24)
        headers = {"Authorization": "Basic " + base64.b64encode(f"admin:{password}".encode()).decode()}

        def read(count):
            samples = []
            connection = http.client.HTTPConnection("127.0.0.1", api, timeout=10)
            try:
                for i in range(count):
                    start = time.perf_counter()
                    connection.request("GET", ("/api/torrents", "/api/stats")[i % 2], headers=headers)
                    reply = connection.getresponse()
                    body = json.loads(reply.read())
                    if reply.status != 200 or not body["success"]:
                        raise RuntimeError("dashboard request failed")
                    samples.append(1000 * (time.perf_counter() - start))
                return samples
            finally:
                connection.close()

        with subprocess.Popen(command, cwd=folder, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                              env=dict(os.environ, PEERNEXUS_PASSWORD=password, PEERNEXUS_DATA_DIR=folder)) as child:
            try:
                deadline = time.monotonic() + 30
                while True:
                    try:
                        read(1)
                        break
                    except OSError:
                        if child.poll() is not None or time.monotonic() >= deadline:
                            raise
                        time.sleep(.05)
                proc = psutil.Process(child.pid)
                with concurrent.futures.ThreadPoolExecutor(max_workers=readers) as pool:
                    list(pool.map(read, [max(6, 96 // readers)] * readers))
                    initial = proc.cpu_times()
                    start = time.perf_counter()
                    times = sorted(t for batch in pool.map(read, [rounds] * readers) for t in batch)
                    elapsed = time.perf_counter() - start
                    final = proc.cpu_times()
                time.sleep(2)
                resources = dict(threads=proc.num_threads(),
                                 handles=proc.num_handles() if os.name == "nt" else proc.num_fds(),
                                 rss_mib=round(proc.memory_info().rss / 1048576, 3))
                recovery = {}
                if quiet_seconds:
                    time.sleep(quiet_seconds)
                    recovery = dict(quiet_seconds=quiet_seconds, idle_threads=proc.num_threads(),
                                    idle_handles=proc.num_handles() if os.name == "nt" else proc.num_fds(),
                                    idle_rss_mib=round(proc.memory_info().rss / 1048576, 3))
                    recovery["resume_ms"] = round(read(1)[0], 3)
                return dict(readers=readers, requests=len(times), seconds=round(elapsed, 3),
                            cpu_s=round(final.user + final.system - initial.user - initial.system, 4),
                            p50_ms=round(statistics.median(times), 3), p95_ms=round(times[int(len(times)*.95)], 3),
                            **resources, **recovery)
            finally:
                child.terminate()
                try:
                    child.wait(10)
                except subprocess.TimeoutExpired:
                    child.kill()
                    child.wait()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jars", type=Path, nargs="+")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--quiet-seconds", type=int, default=0, help="also measure idle resources and first request after a pause")
    args = parser.parse_args()
    if args.quiet_seconds < 0 or args.runs < 1:
        parser.error("runs must be positive and quiet time nonnegative")
    results = []
    for pair in range(args.runs):
        for readers in ((2,) if args.quiet_seconds else (2, 16)):
            for jar in args.jars[::1 if pair % 2 == 0 else -1]:
                record = dict(pair=pair, jar=jar.parent.name, sha256=hashlib.sha256(jar.read_bytes()).hexdigest(),
                              **run(jar, readers, 512 // readers, args.quiet_seconds))
                results.append(record)
                print(record, flush=True)
                args.out.write_text(json.dumps(results, indent=2))
