#!/usr/bin/env python3
"""Starts an installed engine the way the app does and checks what a user relies on.

  python packaging/smoke.py --engine <path to peernexus[.exe]> --ui-dir <folder with index.html> --version 1.0.0

Checks: `--version` prints "PeerNexus <version>"; `serve` answers /health with status ok and the same version;
/ serves the interface; an unauthenticated API call is refused and one with the password works; the process ends
when told to. Exit status 0 only if all hold. Prints one line per check.
"""
import argparse
import base64
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

PORT = 8080
PASSWORD = "smoke-test-pw"


def get(path, auth=False):
    request = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}")
    if auth:
        request.add_header("Authorization", "Basic " + base64.b64encode(f"admin:{PASSWORD}".encode()).decode())
    with urllib.request.urlopen(request, timeout=5) as answer:
        return answer.status, answer.read()


def check(ok, what):
    print(("ok   " if ok else "FAIL ") + what, flush=True)
    return ok


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--engine", required=True)
    ap.add_argument("--ui-dir", required=True)
    ap.add_argument("--version", required=True, help="the numeric or full version the installer carries")
    args = ap.parse_args()
    ok = True

    out = subprocess.run([args.engine, "--version"], capture_output=True, text=True, timeout=60).stdout.strip()
    expected = args.version.split("-")[0]
    ok &= check(out.startswith("PeerNexus ") and expected in out, f"--version prints PeerNexus {expected} (got {out!r})")
    ok &= check(os.path.isfile(os.path.join(args.ui_dir, "index.html")), "the interface (index.html) is installed")

    data = tempfile.mkdtemp(prefix="pn-smoke-")
    env = dict(os.environ, PEERNEXUS_PASSWORD=PASSWORD, PEERNEXUS_DATA_DIR=data)
    log = open(os.path.join(data, "engine.log"), "w")
    engine = subprocess.Popen([args.engine, "serve", "--bind", "127.0.0.1", "--ui-dir", args.ui_dir, "--config",
                               os.path.join(data, "config.json")], cwd=data, env=env, stdout=log, stderr=subprocess.STDOUT)
    try:
        health = None
        end = time.time() + 90
        while time.time() < end and health is None:
            if engine.poll() is not None:
                break
            try:
                status, body = get("/health")
                health = json.loads(body)
            except (urllib.error.URLError, OSError, ValueError):
                time.sleep(0.5)
        ok &= check(health is not None and health.get("status") == "ok", f"/health answers ok ({health})")
        if health:
            ok &= check(expected in str(health.get("version", "")), f"/health carries the version {expected}")
            status, body = get("/")
            ok &= check(status == 200 and b"<html" in body.lower(), "/ serves the interface")
            try:
                get("/api/torrents")
                refused = False
            except urllib.error.HTTPError as e:
                refused = e.code == 401
            ok &= check(refused, "the API refuses a call without the password")
            status, _ = get("/api/torrents", auth=True)
            ok &= check(status == 200, "the API answers with the password")
    finally:
        engine.terminate()
        try:
            engine.wait(timeout=20)
            ended = True
        except subprocess.TimeoutExpired:
            engine.kill()
            ended = False
        log.close()
    ok &= check(ended, "the engine ends when asked to")
    if not ok:
        print("--- engine.log ---")
        print(open(os.path.join(data, "engine.log"), errors="replace").read()[-4000:])
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
