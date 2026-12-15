#!/usr/bin/env python3
"""Download the same public torrent with PeerNexus and with qBittorrent-nox, one after the other, and compare.

Never part of `mvn verify`: it uses the real internet and takes minutes. Everything runs in Docker so each client starts
cold (fresh state, fresh download folder, no DHT table) and is measured the same way from outside:

  * peers and bytes: PeerNexus prints them itself (`peernexus bench`), qBittorrent is polled over its Web API every 0.5 s
  * CPU and memory: `docker stats` of the container, for both

Use only legal public torrents (Ubuntu, Debian, Fedora ISOs ...). Usage:

  python scripts/bench/bench.py --jar target/jtorrent-gui.jar --torrent ubuntu.iso.torrent --runs 3 --seconds 120 \
      --out docs/bench/runs/2026-12-15

Needs Docker and Python 3.9+, nothing else.
"""
import argparse
import csv
import json
import os
import platform
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

QBIT_IMAGE = "lscr.io/linuxserver/qbittorrent:latest"
JRE_IMAGE = "eclipse-temurin:21-jre"
QBIT_PORT = 18080


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", **kw)


def docker_stats_sampler(name, stop, rows):
    """Every ~1.5 s: CPU % and memory of the container, as Docker reports them."""
    start = time.time()
    while not stop.is_set():
        out = run(["docker", "stats", "--no-stream", "--format", "{{.CPUPerc}}|{{.MemUsage}}", name]).stdout.strip()
        try:
            cpu, mem = out.split("|")
            used = mem.split("/")[0].strip()
            value = float(re.sub(r"[^0-9.]", "", used))
            mb = value * {"KiB": 1 / 1024, "MiB": 1, "GiB": 1024, "B": 1 / 1048576}.get(re.sub(r"[0-9. ]", "", used), 1)
            rows.append((time.time() - start, float(cpu.strip("%")), mb))
        except (ValueError, KeyError):
            pass


def machine_report(torrent_host):
    lines = ["# Machine and network", "", f"- OS: {platform.platform()}", f"- CPU: {platform.processor()}"]
    info = run(["docker", "info", "--format", "{{.NCPU}} CPUs, {{.MemTotal}} bytes, Docker {{.ServerVersion}}"]).stdout
    lines.append(f"- Docker VM: {info.strip()}")
    ping = run(["ping", "-n" if os.name == "nt" else "-c", "4", torrent_host]).stdout
    match = re.search(r"(Average|avg)[^0-9]*([0-9.]+)", ping)
    lines.append(f"- ping to {torrent_host}: {match.group(2) + ' ms' if match else 'n/a'}")
    return lines


def link_speed(url):
    """A plain single HTTPS download for 8 s: a rough ceiling for what this connection can do."""
    try:
        start = time.time()
        got = 0
        with urllib.request.urlopen(url, timeout=15) as response:
            while time.time() - start < 8:
                chunk = response.read(262144)
                if not chunk:
                    break
                got += len(chunk)
        return got / (time.time() - start) / 1e6
    except OSError:
        return -1


def log_free(text):
    """What the bench command summarised at its end, without the session's own log and screen output (megabytes)."""
    marker = text.find("== PeerNexus bench ==")
    return text[marker:] if marker >= 0 else "(the bench command printed no summary)\n"


def run_peernexus(jar, torrent, seconds, out_dir, n, jfr, native=None):
    work = tempfile.mkdtemp(prefix="pn-bench-")
    for sub in ("dl", "cfg", "out"):
        os.makedirs(os.path.join(work, sub))
    name = "bench-pn-" + uuid.uuid4().hex[:6]
    opts = "-Xmx512m"
    if jfr:
        opts += f" -XX:StartFlightRecording=filename=/out/pn-{n}.jfr,settings=profile,dumponexit=true"
    bench_args = ["bench", "/t.torrent", "--seconds", str(seconds), "--csv", "/out/pn.csv", "--timeline",
                  "/out/pn-timeline.csv", "-o", "/dl", "-c", "/cfg/config.json"]
    common = ["docker", "run", "--rm", "--name", name, "-p", "6881:6881", "-p", "6881:6881/udp",
              "-v", f"{os.path.abspath(torrent)}:/t.torrent:ro", "-v", f"{work}/dl:/dl", "-v", f"{work}/cfg:/cfg",
              "-v", f"{work}/out:/out", "-w", "/cfg"]
    if native:
        # the native executable in a plain Linux image; the resident set of the process is sampled once a second
        script = ("/app/peernexus " + " ".join(bench_args) + " & P=$!; while kill -0 $P 2>/dev/null; do "
                  "grep VmRSS /proc/$P/status | tr -s ' ' | cut -d' ' -f2 >> /out/rss-kb.txt; sleep 1; done; wait $P")
        cmd = common + ["-v", f"{os.path.abspath(native)}:/app/peernexus:ro", "ubuntu:24.04", "sh", "-c", script]
    else:
        cmd = common + ["-v", f"{os.path.abspath(jar)}:/app/app.jar:ro", "-e", f"JAVA_TOOL_OPTIONS={opts}",
                        JRE_IMAGE, "java", "-jar", "/app/app.jar"] + bench_args
    stats, stop = [], threading.Event()
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8",
                            errors="replace")
    time.sleep(3)
    sampler = threading.Thread(target=docker_stats_sampler, args=(name, stop, stats), daemon=True)
    sampler.start()
    output = proc.communicate()[0]
    stop.set()
    sampler.join(5)
    os.makedirs(out_dir, exist_ok=True)
    shutil.copy(f"{work}/out/pn.csv", f"{out_dir}/peernexus-{n}.csv")
    shutil.copy(f"{work}/out/pn-timeline.csv", f"{out_dir}/peernexus-{n}-timeline.csv")
    if jfr and os.path.exists(f"{work}/out/pn-{n}.jfr"):
        shutil.copy(f"{work}/out/pn-{n}.jfr", f"{out_dir}/peernexus-{n}.jfr")
    if os.path.exists(f"{work}/out/rss-kb.txt"):
        shutil.copy(f"{work}/out/rss-kb.txt", f"{out_dir}/peernexus-{n}-rss-kb.txt")
    with open(f"{out_dir}/peernexus-{n}-summary.txt", "w", encoding="utf-8") as f:
        f.write(log_free(output))
    with open(f"{out_dir}/peernexus-{n}-docker.csv", "w", newline="", encoding="utf-8") as f:
        csv.writer(f).writerows([("t_s", "cpu_pct", "mem_mb")] + stats)
    shutil.rmtree(work, ignore_errors=True)


def qbit_call(path, data=None, files=None):
    url = f"http://127.0.0.1:{QBIT_PORT}{path}"
    if files:
        boundary = uuid.uuid4().hex
        body = b""
        for key, value in (data or {}).items():
            body += f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode()
        for key, (filename, content) in files.items():
            body += (f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"; filename="{filename}"\r\n'
                     f'Content-Type: application/x-bittorrent\r\n\r\n').encode() + content + b"\r\n"
        body += f"--{boundary}--\r\n".encode()
        req = urllib.request.Request(url, data=body, headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})
    else:
        req = urllib.request.Request(url, data=urllib.parse.urlencode(data).encode() if data else None)
    with urllib.request.urlopen(req, timeout=10) as response:
        return response.read()


QBIT_CONF = r"""[BitTorrent]
Session\DefaultSavePath=/downloads
Session\Port=6881
[Preferences]
WebUI\Address=*
WebUI\Port=8080
WebUI\LocalHostAuthEnabled=false
WebUI\AuthSubnetWhitelistEnabled=true
WebUI\AuthSubnetWhitelist=0.0.0.0/0
WebUI\CSRFProtection=false
WebUI\HostHeaderValidation=false
Downloads\SavePath=/downloads
"""


def run_qbit(torrent, seconds, out_dir, n):
    work = tempfile.mkdtemp(prefix="qb-bench-")
    os.makedirs(f"{work}/config/qBittorrent")
    os.makedirs(f"{work}/dl")
    with open(f"{work}/config/qBittorrent/qBittorrent.conf", "w", encoding="utf-8") as f:
        f.write(QBIT_CONF)
    name = "bench-qb-" + uuid.uuid4().hex[:6]
    run(["docker", "run", "-d", "--rm", "--name", name, "-p", f"{QBIT_PORT}:8080", "-p", "6881:6881",
         "-p", "6881:6881/udp", "-e", "PUID=1000", "-e", "PGID=1000", "-e", "WEBUI_PORT=8080",
         "-v", f"{work}/config:/config", "-v", f"{work}/dl:/downloads", QBIT_IMAGE])
    stats, stop = [], threading.Event()
    try:
        for _ in range(120):
            try:
                qbit_call("/api/v2/app/version")
                break
            except OSError:
                time.sleep(0.5)
        else:
            raise RuntimeError("qBittorrent did not start")
        threading.Thread(target=docker_stats_sampler, args=(name, stop, stats), daemon=True).start()
        with open(torrent, "rb") as f:
            content = f.read()
        t0 = time.time()
        qbit_call("/api/v2/torrents/add", {"savepath": "/downloads"}, {"torrents": (os.path.basename(torrent), content)})
        rows, first_piece = [], None
        thash = None
        while time.time() - t0 < seconds:
            try:
                info = json.loads(qbit_call("/api/v2/torrents/info"))
                if info:
                    t = info[0]
                    thash = t["hash"]
                    peers = t.get("num_seeds", 0) + t.get("num_leechs", 0)
                    rows.append((round(time.time() - t0, 2), peers, t.get("downloaded", 0), t.get("dlspeed", 0)))
                    if first_piece is None and thash and t.get("downloaded", 0) > 0:
                        states = json.loads(qbit_call(f"/api/v2/torrents/pieceStates?hash={thash}"))
                        if any(state == 2 for state in states):  # 2: piece downloaded
                            first_piece = round(time.time() - t0, 2)
            except (OSError, ValueError):
                pass
            time.sleep(0.5)
    finally:
        stop.set()
        run(["docker", "rm", "-f", name])
        time.sleep(1)
    os.makedirs(out_dir, exist_ok=True)
    with open(f"{out_dir}/qbittorrent-{n}.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["t_s", "peers", "bytes", "rate_bps"])
        w.writerows(rows)
    with open(f"{out_dir}/qbittorrent-{n}-first-data.txt", "w", encoding="utf-8") as f:
        f.write(str(first_piece))
    with open(f"{out_dir}/qbittorrent-{n}-docker.csv", "w", newline="", encoding="utf-8") as f:
        csv.writer(f).writerows([("t_s", "cpu_pct", "mem_mb")] + stats)
    shutil.rmtree(work, ignore_errors=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--jar", default="")
    ap.add_argument("--torrent", required=True, help="a .torrent file of a legal public torrent")
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--seconds", type=int, default=120)
    ap.add_argument("--out", required=True)
    ap.add_argument("--clients", default="peernexus,qbittorrent")
    ap.add_argument("--native", default="", help="run this native executable instead of the jar")
    ap.add_argument("--jfr", action="store_true", help="record a Java Flight Recorder profile of each PeerNexus run")
    ap.add_argument("--reference-url", default="", help="an HTTPS URL of a big file, to measure the link's plain speed")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    report = machine_report("releases.ubuntu.com")
    if args.reference_url:
        report.append(f"- plain HTTPS download, one connection, 8 s: {link_speed(args.reference_url):.1f} MB/s")
    with open(os.path.join(args.out, "machine.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(report) + "\n")
    clients = args.clients.split(",")
    for n in range(1, args.runs + 1):
        for client in clients:
            print(f"run {n}/{args.runs}: {client}", flush=True)
            if client == "peernexus":
                run_peernexus(args.jar, args.torrent, args.seconds, args.out, n, args.jfr, args.native or None)
            elif client == "qbittorrent":
                run_qbit(args.torrent, args.seconds, args.out, n)
            time.sleep(5)
    print("done; summarize with: python scripts/bench/summarize.py " + args.out)


if __name__ == "__main__":
    sys.exit(main())
