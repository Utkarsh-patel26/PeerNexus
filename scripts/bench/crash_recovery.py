"""Kill the engine while it adds, downloads, starts up and seeds, and check what the next engine makes of it.

Everything is on loopback in a temporary folder. The seeders count the bytes they send, so data that had to be downloaded
again after a crash is measured, not guessed. Prints one JSON line and fails when a download is lost or wrong.

  python scripts/bench/crash_recovery.py --jar target/peernexus.jar
"""
import argparse
import asyncio
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import threading
import time

from idle import free_ports, loadtest
from profile_restart import daemon, require, wait_for

PIECE = loadtest.PIECE


def start_seeders(seeders):
    ready = threading.Event()
    loop = asyncio.new_event_loop()

    def run():
        asyncio.set_event_loop(loop)
        loop.set_exception_handler(lambda _loop, _context: None)  # the killed engine resets its connections
        loop.run_until_complete(seeders.start())
        ready.set()
        loop.run_forever()

    threading.Thread(target=run, daemon=True).start()
    require(ready.wait(30), "the seeders did not start")


def crash(call):
    call.process.kill()
    call.process.wait(15)


def check(command, root, size):
    data = os.urandom(size)
    info = {"name": "payload.bin", "length": size, "piece length": PIECE, "private": 1,
            "pieces": b"".join(hashlib.sha1(data[i:i + PIECE]).digest() for i in range(0, size, PIECE))}
    key = hashlib.sha1(loadtest.bencode(info)).hexdigest()
    seeders = loadtest.Seeders(data, bytes.fromhex(key), 4, delay_ms=150)
    ports = []
    tracker = loadtest.serve_tracker(ports)
    start_seeders(seeders)
    ports.extend(seeders.ports)
    torrent = root / "payload.torrent"
    torrent.write_bytes(loadtest.bencode(
        {"announce": f"http://127.0.0.1:{tracker.server_address[1]}/announce", "info": info}))
    config = root / "config.json"
    config.write_text(json.dumps(dict(port=free_ports()[3], stateDirectory=str(root / "state"),
                                      downloadDirectory=str(root / "downloads"), dhtEnabled=False, lsdEnabled=False,
                                      pexEnabled=False, upnpEnabled=False)), encoding="utf8")
    output = root / "downloads" / "payload.bin"

    def row(call):
        rows = {r["hash"]: r for r in call("GET", "/api/torrents")}
        require(list(rows) == [key], f"expected the one download after the crash, found {len(rows)}")
        return rows[key]

    result = {"size_mb": size >> 20}

    # 1. right after the add was answered, while the files are still to be chosen
    with daemon(command, root, config) as call:
        call("POST", "/api/torrents", {"input": str(torrent), "outputDir": str(root / "downloads"), "chooseFiles": True})
        crash(call)
    with daemon(command, root, config) as call:
        detail = call("GET", f"/api/torrents/{key}")
        require(row(call) and detail.get("awaitingFiles"), "the choice of files was lost with the crash")
        require(seeders.served == 0, "data was downloaded before the files were chosen")
        call("POST", f"/api/torrents/{key}/files/confirm", {"expected": "2", "priorities": "2"})

        # 2. in the middle of the transfer
        wait_for(lambda: row(call)["progress"] >= .4, "the transfer did not reach 40 %")
        at_crash = row(call)["progress"]
        crash(call)
    result["progress_at_crash"] = round(at_crash, 3)
    with daemon(command, root, config) as call:
        wait_for(lambda: row(call)["progress"] > 0, "nothing of the transfer was kept")
        result["progress_first_seen_after"] = round(row(call)["progress"], 3)
        wait_for(lambda: row(call)["progress"] >= 1, "the transfer did not finish after the crash")
        wait_for(lambda: output.read_bytes() == data, "the file differs")
        # 3. just after the last piece, while seeding begins
        crash(call)
    result["downloaded_twice_mb"] = round((seeders.served - size) / 1048576, 1)
    require(seeders.served <= size * 1.25, f"too much was downloaded again: {seeders.served - size} bytes")

    # 4. again and again during the start, when the saved data is checked
    served = seeders.served
    for delay in (0, .1, .3, .6):
        with daemon(command, root, config) as call:
            time.sleep(delay)
            crash(call)
    with daemon(command, root, config) as call:
        wait_for(lambda: row(call)["progress"] >= 1, "the finished download was forgotten")
        require(row(call)["state"] != "ERROR", "the finished download reports an error")
    result["downloaded_after_finish_mb"] = round((seeders.served - served) / 1048576, 1)
    require(output.read_bytes() == data, "the finished file changed")
    result["ok"] = True
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    chosen = parser.add_mutually_exclusive_group(required=True)
    chosen.add_argument("--jar")
    chosen.add_argument("--binary")
    parser.add_argument("--size-mb", type=int, default=64)
    args = parser.parse_args()
    command = ["java", "-Xmx512m", "-jar", str(Path(args.jar).resolve())] if args.jar else [str(Path(args.binary).resolve())]
    with tempfile.TemporaryDirectory(prefix="pn-crash-", ignore_cleanup_errors=True) as folder:
        print(json.dumps(check(command, Path(folder), args.size_mb << 20)))


if __name__ == "__main__":
    sys.exit(main())
