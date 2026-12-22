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
import secrets
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

PASSWORD = secrets.token_hex(24)


def local_ports():
    sockets = [socket.socket() for _ in range(4)]
    try:
        for sock in sockets:
            sock.bind(("127.0.0.1", 0))
        return [sock.getsockname()[1] for sock in sockets]
    finally:
        for sock in sockets:
            sock.close()


def get(port, path, auth=False):
    request = urllib.request.Request(f"http://127.0.0.1:{port}{path}")
    if auth:
        request.add_header("Authorization", "Basic " + base64.b64encode(f"admin:{PASSWORD}".encode()).decode())
    with urllib.request.urlopen(request, timeout=5) as answer:
        return answer.status, answer.read()


def check(ok, what):
    print(("ok   " if ok else "FAIL ") + what, flush=True)
    return ok


def main():
    ap = argparse.ArgumentParser()
    engine = ap.add_mutually_exclusive_group(required=True)
    engine.add_argument("--engine")
    engine.add_argument("--jar", help="exercise the packaged JVM engine with java -jar")
    ap.add_argument("--ui-dir", required=True)
    ap.add_argument("--version", required=True, help="the numeric or full version the installer carries")
    args = ap.parse_args()
    command = ["java", "-jar", os.path.abspath(args.jar)] if args.jar else [os.path.abspath(args.engine)]
    with tempfile.TemporaryDirectory(prefix="pn-smoke-") as data:
        return smoke(command, os.path.abspath(args.ui_dir), args.version, data)


def smoke(command, ui_dir, version, data):
    ok = True

    out = subprocess.run([*command, "--version"], capture_output=True, text=True, timeout=60).stdout.strip()
    expected = version.split("-")[0]
    ok &= check(out.startswith("PeerNexus ") and expected in out, f"--version prints PeerNexus {expected} (got {out!r})")
    ok &= check(os.path.isfile(os.path.join(ui_dir, "index.html")), "the interface (index.html) is installed")

    port, ws, stream, peer = local_ports()
    config = os.path.join(data, "config.json")
    with open(config, "w") as settings:
        json.dump(dict(port=peer, stateDirectory=os.path.join(data, "state"), dhtEnabled=False,
                       lsdEnabled=False, pexEnabled=False, upnpEnabled=False), settings)
    env = dict(os.environ, PEERNEXUS_PASSWORD=PASSWORD, PEERNEXUS_DATA_DIR=data)
    engine = subprocess.Popen([*command, "serve", "--bind", "127.0.0.1", "--ui-dir", ui_dir, "--config", config,
                               "--port", str(port), "--ws-port", str(ws), "--stream-port", str(stream)],
                              cwd=data, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT)
    try:
        health = None
        end = time.time() + 90
        while time.time() < end and health is None:
            if engine.poll() is not None:
                break
            try:
                status, body = get(port, "/health")
                health = json.loads(body)
            except (urllib.error.URLError, OSError, ValueError):
                time.sleep(0.5)
        ok &= check(health is not None and health.get("status") == "ok", f"/health answers ok ({health})")
        if health:
            ok &= check(expected in str(health.get("version", "")), f"/health carries the version {expected}")
            status, body = get(port, "/")
            ok &= check(status == 200 and b"<html" in body.lower(), "/ serves the interface")
            try:
                get(port, "/api/torrents")
                refused = False
            except urllib.error.HTTPError as e:
                refused = e.code == 401
            ok &= check(refused, "the API refuses a call without the password")
            status, _ = get(port, "/api/torrents", auth=True)
            ok &= check(status == 200, "the API answers with the password")
    finally:
        engine.terminate()
        try:
            engine.wait(timeout=20)
            ended = True
        except subprocess.TimeoutExpired:
            engine.kill()
            ended = False
            engine.wait()
    ok &= check(ended, "the engine ends when asked to")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
