#!/usr/bin/env python3
"""What a person had before an upgrade is there after it: an unfinished download, its folder and file choice, and settings.

  python packaging/upgrade_check.py before --engine <installed engine> --data <empty folder>
  ... install the new version over the old one ...
  python packaging/upgrade_check.py after --engine <installed engine> --data <the same folder>

The download has two files, one of them skipped, and nobody to get it from, so it stays unfinished. Nothing leaves this
computer. Prints one line per check; exit status 0 only if all hold.
"""
import argparse
import base64
import faulthandler
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.request

from smoke import check, local_ports


def bencode(value):
    if isinstance(value, int):
        return b"i%de" % value
    if isinstance(value, bytes):
        return b"%d:%s" % (len(value), value)
    if isinstance(value, str):
        return bencode(value.encode())
    if isinstance(value, list):
        return b"l" + b"".join(map(bencode, value)) + b"e"
    return b"d" + b"".join(bencode(k) + bencode(value[k]) for k in sorted(value)) + b"e"


class Engine:
    def __init__(self, command, data):
        self.port, ws, stream, peer = local_ports()
        self.password = secrets.token_hex(24)
        config = data / "config.json"
        if not config.exists():
            config.write_text(json.dumps(dict(port=peer, stateDirectory=str(data / "state"), dhtEnabled=False,
                                              downloadDirectory=str(data / "downloads"), lsdEnabled=False,
                                              pexEnabled=False, upnpEnabled=False)), encoding="utf8")
        env = dict(os.environ, PEERNEXUS_PASSWORD=self.password, PEERNEXUS_DATA_DIR=str(data),
                   PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1")
        self.process = subprocess.Popen([*command, "serve", "--bind", "127.0.0.1", "--config", str(config), "--port",
                                         str(self.port), "--ws-port", str(ws), "--stream-port", str(stream)], cwd=data,
                                        env=env, stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT)

    def call(self, method, path, body=None):
        request = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}", method=method,
                                         data=None if body is None else json.dumps(body).encode())
        request.add_header("Authorization", "Basic " + base64.b64encode(f"admin:{self.password}".encode()).decode())
        request.add_header("Content-Type", "application/json")
        with urllib.request.urlopen(request, timeout=10) as answer:
            reply = json.loads(answer.read())
        if path != "/health" and not reply.get("success"):
            raise RuntimeError(f"{method} {path}: {reply.get('error')}")
        return reply.get("data")

    def __enter__(self):
        end = time.time() + 60
        while time.time() < end and self.process.poll() is None:
            try:
                self.call("GET", "/health")
                return self
            except (urllib.error.URLError, OSError):
                time.sleep(.2)
        self.process.kill()
        raise RuntimeError("the engine did not start")

    def __exit__(self, *_):
        self.process.terminate()
        try:
            self.process.wait(20)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("phase", choices=["before", "after"])
    engine = ap.add_mutually_exclusive_group(required=True)
    engine.add_argument("--engine")
    engine.add_argument("--jar")
    ap.add_argument("--data", required=True)
    args = ap.parse_args()
    faulthandler.dump_traceback_later(180, exit=True)  # a check that hangs says where
    command = ["java", "-jar", os.path.abspath(args.jar)] if args.jar else [os.path.abspath(args.engine)]
    data = Path(args.data).resolve()
    data.mkdir(parents=True, exist_ok=True)
    info = {"name": "unfinished", "piece length": 16384, "pieces": b"".join(hashlib.sha1(bytes([i])).digest() for i in range(8)),
            "files": [{"length": 65536, "path": ["wanted.bin"]}, {"length": 65536, "path": ["skipped.bin"]}]}
    key = hashlib.sha1(bencode(info)).hexdigest()
    ok = True
    with Engine(command, data) as running:
        if args.phase == "before":
            path = data / "unfinished.torrent"
            path.write_bytes(bencode({"announce": "http://127.0.0.1:9/announce", "info": info}))
            running.call("POST", "/api/torrents", {"input": str(path), "outputDir": str(data / "chosen"),
                                                   "chooseFiles": True})
            end = time.time() + 20
            while time.time() < end and not running.call("GET", f"/api/torrents/{key}").get("awaitingFiles"):
                time.sleep(.1)
            running.call("POST", f"/api/torrents/{key}/files/confirm", {"expected": "22", "priorities": "20"})
            running.call("PUT", "/api/settings/limits", {"maxUploadKBps": 321})
        end = time.time() + 20
        detail = {}
        while time.time() < end:  # a download is restored shortly after the engine answers
            try:
                detail = running.call("GET", f"/api/torrents/{key}")
                if (data / "chosen" / "unfinished" / "wanted.bin").is_file():
                    break
                time.sleep(.3)
            except (urllib.error.HTTPError, RuntimeError):
                time.sleep(.3)
        files = {f["path"].split("/")[-1]: f["priority"] for f in detail.get("files", [])}
        rows = [r for r in running.call("GET", "/api/torrents") if r["hash"] == key]
        ok &= check(len(rows) == 1 and rows[0]["progress"] < 1, f"{args.phase}: the unfinished download is in the list")
        ok &= check(files.get("skipped.bin") == "SKIP" and files.get("wanted.bin") not in (None, "SKIP"),
                    f"{args.phase}: the choice of files is kept ({files})")
        ok &= check((data / "chosen" / "unfinished" / "wanted.bin").is_file(), f"{args.phase}: it goes to the chosen folder")
        ok &= check(running.call("GET", "/api/settings/limits").get("maxUploadKBps") == 321, f"{args.phase}: the changed setting is kept")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
