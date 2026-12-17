#!/usr/bin/env python3
"""Download the same public torrent with PeerNexus and with a natively installed qBittorrent, on this computer's own
network (no Docker, no NAT in between), and write the same CSV files as bench.py, so summarize.py reads them.

  python scripts/bench/native.py --jar target/peernexus.jar --qbittorrent "C:/Program Files/qBittorrent/qbittorrent.exe" \
      --torrent docs/bench/torrents/ubuntu-24.04.5-live-server-amd64.iso.torrent --runs 3 --seconds 120 --out docs/bench/runs/native-1

Both clients start cold each run (new profile, new folder). qBittorrent is driven over its Web API on 127.0.0.1 and
PeerNexus prints its own numbers (`peernexus bench`); CPU and memory of both come from the operating system (psutil:
100 % is one core, memory is the resident set of the process and its children). Use legal public torrents only.
Needs Python 3.9+ and `pip install psutil`.
"""
import argparse
import csv
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request

import psutil

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bench  # noqa: E402  (the parts that talk to qBittorrent and read the machine)

QBIT_PORT = 18080


def tree(proc):
    try:
        return [proc] + proc.children(recursive=True)
    except psutil.Error:
        return [proc]


def sampler(proc, stop, rows):
    """Every second: CPU % (100 = one core) and resident memory (MB) of the process and its children."""
    start = time.time()
    seen = {}
    rows_started = False
    while not stop.is_set():
        cpu = rss = 0.0
        for p in tree(proc):
            try:
                known = seen.setdefault(p.pid, p)
                cpu += known.cpu_percent(None)  # since the last look; the very first look of a process says 0
                rss += p.memory_info().rss
            except psutil.Error:
                continue
        if rows_started:
            rows.append((round(time.time() - start, 1), round(cpu, 1), round(rss / 1048576, 1)))
        rows_started = True
        stop.wait(1.0)


def write_stats(out_dir, name, rows):
    with open(f"{out_dir}/{name}-proc.csv", "w", newline="", encoding="utf-8") as f:
        csv.writer(f).writerows([("t_s", "cpu_pct", "mem_mb")] + rows)


def run_peernexus(jar, torrent, seconds, out_dir, n, jfr, jvm_flags=()):
    work = tempfile.mkdtemp(prefix="pn-native-")
    for sub in ("dl", "cfg", "out"):
        os.makedirs(os.path.join(work, sub))
    cmd = ["java"] + (list(jvm_flags) if jvm_flags else ["-Xmx512m"])
    if jfr:
        cmd.append(f"-XX:StartFlightRecording=filename={work}/out/pn.jfr,settings=profile,dumponexit=true")
    cmd += ["-jar", os.path.abspath(jar), "bench", os.path.abspath(torrent), "--seconds", str(seconds), "--csv",
            f"{work}/out/pn.csv", "--timeline", f"{work}/out/pn-timeline.csv", "-o", f"{work}/dl", "-c",
            f"{work}/cfg/config.json"]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8",
                            errors="replace", cwd=f"{work}/cfg")
    stats, stop = [], threading.Event()
    watcher = threading.Thread(target=sampler, args=(psutil.Process(proc.pid), stop, stats), daemon=True)
    watcher.start()
    output = proc.communicate()[0]
    stop.set()
    watcher.join(5)
    os.makedirs(out_dir, exist_ok=True)
    shutil.copy(f"{work}/out/pn.csv", f"{out_dir}/peernexus-{n}.csv")
    shutil.copy(f"{work}/out/pn-timeline.csv", f"{out_dir}/peernexus-{n}-timeline.csv")
    if jfr and os.path.exists(f"{work}/out/pn.jfr"):
        shutil.copy(f"{work}/out/pn.jfr", f"{out_dir}/peernexus-{n}.jfr")
    with open(f"{out_dir}/peernexus-{n}-summary.txt", "w", encoding="utf-8") as f:
        f.write(bench.log_free(output))
    write_stats(out_dir, f"peernexus-{n}", stats)
    shutil.rmtree(work, ignore_errors=True)


_opener = None


def qbit(path, data=None, files=None):
    """A call to qBittorrent's Web API, logged in with the bench-only password (the cookie is kept between calls)."""
    import http.cookiejar
    global _opener
    if _opener is None:
        _opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    url = f"http://127.0.0.1:{QBIT_PORT}{path}"
    if files:
        boundary = os.urandom(8).hex()
        body = b""
        for key, value in (data or {}).items():
            body += f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode()
        for key, (filename, content) in files.items():
            body += (f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"; filename="{filename}"\r\n'
                     f'Content-Type: application/x-bittorrent\r\n\r\n').encode() + content + b"\r\n"
        body += f"--{boundary}--\r\n".encode()
        req = urllib.request.Request(url, data=body, headers={"Content-Type": f"multipart/form-data; boundary={boundary}",
                                                              "Referer": f"http://127.0.0.1:{QBIT_PORT}"})
    else:
        req = urllib.request.Request(url, data=urllib.parse.urlencode(data).encode() if data else None,
                                     headers={"Referer": f"http://127.0.0.1:{QBIT_PORT}"})
    with _opener.open(req, timeout=10) as response:
        return response.read()


def credentials():
    """A password for the Web UI (recent qBittorrent will not start it without one); requests from this computer need none."""
    import base64
    import hashlib
    salt = os.urandom(16)
    digest = hashlib.pbkdf2_hmac("sha512", b"bench-only", salt, 100000, dklen=64)
    return base64.b64encode(salt).decode() + ":" + base64.b64encode(digest).decode()


def run_qbit(exe, torrent, seconds, out_dir, n):
    work = tempfile.mkdtemp(prefix="qb-native-")
    config_dir = os.path.join(work, "profile", "qBittorrent", "config")
    os.makedirs(config_dir)
    dl = os.path.join(work, "dl").replace("\\", "/")
    os.makedirs(dl)
    with open(os.path.join(config_dir, ("qBittorrent.ini" if os.name == "nt" else "qBittorrent.conf")), "w", encoding="utf-8") as f:
        f.write("[LegalNotice]\nAccepted=true\n[BitTorrent]\n"
                f"Session\\DefaultSavePath={dl}\nSession\\Port=6881\n[Preferences]\nWebUI\\Address=127.0.0.1\n"
                f"WebUI\\Enabled=true\nWebUI\\Username=bench\nWebUI\\Password_PBKDF2=\"@ByteArray({credentials()})\"\nWebUI\\Port={QBIT_PORT}\nWebUI\\LocalHostAuthEnabled=false\nWebUI\\CSRFProtection=false\n"
                f"WebUI\\HostHeaderValidation=false\nDownloads\\SavePath={dl}\nGeneral\\CloseToTray=false\n")
    proc = subprocess.Popen([exe, f"--profile={os.path.join(work, 'profile')}", "--confirm-legal-notice",
                             "--no-splash", f"--webui-port={QBIT_PORT}"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    stats, stop = [], threading.Event()
    rows, first_piece = [], None
    try:
        global _opener
        _opener = None
        for _ in range(120):
            try:
                qbit("/api/v2/auth/login", {"username": "bench", "password": "bench-only"})
                qbit("/api/v2/app/version")
                break
            except OSError:
                time.sleep(0.5)
        else:
            raise RuntimeError("qBittorrent did not start")
        threading.Thread(target=sampler, args=(psutil.Process(proc.pid), stop, stats), daemon=True).start()
        with open(torrent, "rb") as f:
            content = f.read()
        t0 = time.time()
        qbit("/api/v2/torrents/add", {"savepath": dl}, {"torrents": (os.path.basename(torrent), content)})
        while time.time() - t0 < seconds:
            try:
                info = json.loads(qbit("/api/v2/torrents/info"))
                if info:
                    t = info[0]
                    peers = t.get("num_seeds", 0) + t.get("num_leechs", 0)
                    rows.append((round(time.time() - t0, 2), peers, t.get("downloaded", 0), t.get("dlspeed", 0)))
                    if first_piece is None and t.get("downloaded", 0) > 0:
                        states = json.loads(qbit(f"/api/v2/torrents/pieceStates?hash={t['hash']}"))
                        if any(state == 2 for state in states):
                            first_piece = round(time.time() - t0, 2)
            except (OSError, ValueError):
                pass
            time.sleep(0.5)
    finally:
        stop.set()
        for p in tree(psutil.Process(proc.pid)):
            try:
                p.kill()
            except psutil.Error:
                pass
        time.sleep(2)
    os.makedirs(out_dir, exist_ok=True)
    with open(f"{out_dir}/qbittorrent-{n}.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["t_s", "peers", "bytes", "rate_bps"])
        w.writerows(rows)
    with open(f"{out_dir}/qbittorrent-{n}-first-data.txt", "w", encoding="utf-8") as f:
        f.write(str(first_piece))
    write_stats(out_dir, f"qbittorrent-{n}", stats)
    shutil.rmtree(work, ignore_errors=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--jar", required=True)
    ap.add_argument("--qbittorrent", required=True, help="path of qbittorrent.exe (or the qbittorrent binary)")
    ap.add_argument("--torrent", required=True)
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--seconds", type=int, default=120)
    ap.add_argument("--out", required=True)
    ap.add_argument("--clients", default="peernexus,qbittorrent")
    ap.add_argument("--jfr", action="store_true")
    ap.add_argument("--jvm-flags", default="", help="flags for the java command of PeerNexus, instead of -Xmx512m")
    ap.add_argument("--reference-url", default="")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    report = bench.machine_report("releases.ubuntu.com")
    report.append("- measured natively on this computer's own network, no container, no NAT of ours in between")
    if args.reference_url:
        report.append(f"- plain HTTPS download, one connection, 8 s: {bench.link_speed(args.reference_url):.1f} MB/s")
    with open(os.path.join(args.out, "machine.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(report) + "\n")
    for n in range(1, args.runs + 1):
        for client in args.clients.split(","):
            print(f"run {n}/{args.runs}: {client}", flush=True)
            if client == "peernexus":
                run_peernexus(args.jar, args.torrent, args.seconds, args.out, n, args.jfr, args.jvm_flags.split())
            else:
                run_qbit(args.qbittorrent, args.torrent, args.seconds, args.out, n)
            time.sleep(10)
    print("done; summarize with: python scripts/bench/summarize.py " + args.out)


if __name__ == "__main__":
    sys.exit(main())
