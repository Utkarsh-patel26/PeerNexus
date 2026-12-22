"""Exhaust a private tmpfs, deny writes on restart, then verify recovery from the same checkpoint."""

import argparse
from contextlib import ExitStack
import errno
import hashlib
import json
import multiprocessing
import os
from pathlib import Path
import random
import re
import shutil
import subprocess
import tempfile
import time

from loopback import PIECE, loadtest, seeder_process, stop_seeder, verified_file


def wait_for_verified_piece(process, log):
    deadline = time.monotonic() + 45
    while process.poll() is None and time.monotonic() < deadline:
        if b"verified and marked COMPLETE" in log.read_bytes():
            return
        time.sleep(0.02)
    raise RuntimeError("The fixture did not verify any piece before filling the destination")


def fill_destination(filler):
    chunk = bytes(PIECE)
    with filler.open("wb", buffering=0) as reservation:
        while True:
            try:
                reservation.write(chunk)
            except OSError as error:
                if error.errno != errno.ENOSPC:
                    raise
                return


def trial(jar, mount, work, cleanup):
    local_jar = work / "engine.jar"
    shutil.copyfile(jar, local_jar)
    payload = work / "fixture.bin"
    pieces, digest = [], hashlib.sha256()
    rng = random.Random(42)
    with payload.open("wb") as target:
        for _ in range(32):
            data = rng.randbytes(PIECE)
            target.write(data)
            pieces.append(hashlib.sha1(data).digest())
            digest.update(data)
    info = {"name": "payload.bin", "length": payload.stat().st_size, "piece length": PIECE,
            "pieces": b"".join(pieces), "private": 1}
    info_hash = hashlib.sha1(loadtest.bencode(info)).digest()

    ports, ready = multiprocessing.Queue(), multiprocessing.Event()
    cleanup.callback(ports.close)
    seeder = multiprocessing.Process(
        target=seeder_process, args=(payload, info_hash, 1, ports, ready, 100, 0, None), daemon=True)
    seeder.start()
    cleanup.callback(stop_seeder, seeder)
    if not ready.wait(30):
        raise RuntimeError("The local seeder did not start")
    tracker = loadtest.serve_tracker(ports.get(timeout=15))
    cleanup.callback(tracker.server_close)
    cleanup.callback(tracker.shutdown)
    torrent = work / "fixture.torrent"
    torrent.write_bytes(loadtest.bencode(
        {"info": info, "announce": f"http://127.0.0.1:{tracker.server_address[1]}/announce"}))
    state = work / "state"
    config = work / "config.json"
    config.write_text(json.dumps({"port": loadtest.free_port(), "dhtEnabled": False, "upnpEnabled": False,
                                  "lsdEnabled": False, "pexEnabled": False, "stateDirectory": str(state)}))
    env = dict(os.environ, PEERNEXUS_DATA_DIR=str(work))

    with tempfile.TemporaryDirectory(dir=mount, prefix="payload-") as destination:
        out = Path(destination)
        sentinel = out / "unrelated.txt"
        sentinel.write_bytes(b"unrelated fixture")
        filler = out / "fixture-reservation"
        log = work / "full.log"
        command = ["java", "-jar", str(local_jar), "download", str(torrent), str(out), "-c", str(config)]
        with log.open("wb") as output, subprocess.Popen(
                command, cwd=work, env=env, stdout=output, stderr=subprocess.STDOUT) as process:
            try:
                wait_for_verified_piece(process, log)
                fill_destination(filler)
                failed = process.wait(timeout=25)
            finally:
                if process.poll() is None:
                    process.kill()
        first = log.read_text(encoding="utf-8", errors="replace")
        saved = state / (info_hash.hex() + ".state")
        verified = len(re.findall(r"verified and marked COMPLETE", first))
        if failed == 0 or "Storage error" not in first or "No space left on device" not in first:
            raise RuntimeError("Expected a reported disk-full error and nonzero exit")
        if not 0 < verified < len(pieces) or not saved.is_file():
            raise RuntimeError("The failed run must preserve a partial, verified checkpoint")
        filler.unlink()
        # A new destination can exist yet be unwritable. Probe it before creating any payload.
        restricted = out / "restricted"
        restricted.mkdir(mode=0o500)
        try:
            restricted_command = [*command[:5], str(restricted), *command[6:]]
            denied_dir = subprocess.run(restricted_command, cwd=work, env=env, stdout=subprocess.PIPE,
                                        stderr=subprocess.STDOUT, timeout=40)
            if denied_dir.returncode == 0 or b"No write access" not in denied_dir.stdout or any(restricted.iterdir()):
                raise RuntimeError("Expected a read-only directory failure before creating files")
        finally:
            restricted.chmod(0o700)
        checkpoint = saved.read_bytes()
        target = out / "payload.bin"
        # Corrupt a previously verified piece so a blind resume fails the final comparison.
        index = int(re.search(r"Piece (\d+) verified and marked COMPLETE", first).group(1))
        with target.open("r+b") as stream:
            stream.seek(index * PIECE)
            byte = stream.read(1)
            stream.seek(index * PIECE)
            stream.write(bytes([byte[0] ^ 1]))
        before = hashlib.sha256(target.read_bytes()).digest()
        original_mode = target.stat().st_mode & 0o777
        denied_log = work / "denied.log"
        target.chmod(0o400)
        try:
            with denied_log.open("wb") as output:
                denied = subprocess.run(command, cwd=work, env=env, stdout=output,
                                        stderr=subprocess.STDOUT, timeout=40)
        finally:
            target.chmod(original_mode)
        message = denied_log.read_text(encoding="utf-8", errors="replace")
        if denied.returncode == 0 or "Permission denied" not in message or "payload.bin" not in message:
            raise RuntimeError("Expected denied write access to payload.bin and nonzero exit")
        if saved.read_bytes() != checkpoint or hashlib.sha256(target.read_bytes()).digest() != before:
            raise RuntimeError("Permission failure changed the checkpoint or payload")
        with (work / "resumed.log").open("wb") as resumed:
            result = subprocess.run(command, cwd=work, env=env, stdout=resumed, stderr=subprocess.STDOUT, timeout=100)
        if result.returncode != 0 or not verified_file(out / "payload.bin", digest.digest()):
            raise RuntimeError("Restart did not produce the original digest")
        if sentinel.read_bytes() != b"unrelated fixture":
            raise RuntimeError("Unrelated content changed")
        print(json.dumps({"folder_exit": denied_dir.returncode, "permission_exit": denied.returncode, "repaired_piece": index,
                          "verified_pieces_before_failure": verified, "disk_full_exit": failed,
                          "restart_exit": result.returncode, "sha256": digest.hexdigest()}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--scratch", required=True, type=Path, help="fresh 40 MiB tmpfs in a private mount namespace")
    args = parser.parse_args()
    if os.geteuid() == 0:
        parser.error("Run as an unprivileged user so denial of write access is effective")
    mount = args.scratch.resolve()
    filesystem = os.statvfs(mount)
    if not mount.is_mount() or any(mount.iterdir()) or filesystem.f_blocks * filesystem.f_frsize != 40 * PIECE:
        parser.error("--scratch must be an empty, dedicated 40 MiB mount")
    with tempfile.TemporaryDirectory(prefix="pn-storage-fault-") as directory, ExitStack() as cleanup:
        trial(args.jar.resolve(), mount, Path(directory), cleanup)


if __name__ == "__main__":
    main()
