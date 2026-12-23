"""Kill the engine during playback, switch films quickly, stop one that cannot open, and remove one that plays.

Everything is on loopback in a temporary folder, with the real mpv drawing to nowhere (its own temporary settings say so).
Checked is what a person would be left with: no mpv without an engine, never two of them, no film that cannot be stopped.
Prints one JSON line and fails when something is left behind. Needs mpv, ffmpeg and psutil.

  python scripts/bench/playback_recovery.py --jar target/peernexus.jar --mpv /usr/bin/mpv
  python scripts/bench/playback_recovery.py --jar target/peernexus.jar --mpv /usr/bin/mpv --pause-seconds 1800
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

import psutil

from crash_recovery import crash, start_seeders
from idle import free_ports, loadtest
from profile_restart import daemon, require, wait_for

PIECE = loadtest.PIECE


def make_film(path, source):
    subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", f"{source}=size=640x360:rate=24:duration=600", "-f",
                    "lavfi", "-i", "sine=duration=600", "-c:v", "libx264", "-preset", "ultrafast", "-b:v", "350k",
                    "-c:a", "aac", "-shortest", str(path)], check=True, timeout=120)
    return path.read_bytes()


def torrent(root, name, files, announce):
    data = b"".join(content for _, content in files)
    info = {"name": name, "files": [{"length": len(content), "path": [file]} for file, content in files],
            "piece length": PIECE, "private": 1,
            "pieces": b"".join(hashlib.sha1(data[i:i + PIECE]).digest() for i in range(0, len(data), PIECE))}
    path = root / (name + ".torrent")
    path.write_bytes(loadtest.bencode({"announce": announce, "info": info}))
    return path, hashlib.sha1(loadtest.bencode(info)).hexdigest(), data


def check(command, root, pause_seconds):
    notes = root / "players"
    films = [("a.mkv", make_film(root / "a.mkv", "testsrc2")), ("b.mkv", make_film(root / "b.mkv", "testsrc"))]
    ports = []
    tracker = loadtest.serve_tracker(ports)
    announce = f"http://127.0.0.1:{tracker.server_address[1]}/announce"
    path, key, data = torrent(root, "films", films, announce)
    lonely, lonely_key, _ = torrent(root, "lonely", [("nobody.mkv", os.urandom(8 << 20))], "http://127.0.0.1:9/announce")
    seeders = loadtest.Seeders(data, bytes.fromhex(key), 2, delay_ms=1200)  # slow, so the film plays while it downloads
    start_seeders(seeders)
    ports.extend(seeders.ports)
    config = root / "config.json"
    config.write_text(json.dumps(dict(port=free_ports()[3], stateDirectory=str(root / "state"),
                                      downloadDirectory=str(root / "downloads"), dhtEnabled=False, lsdEnabled=False,
                                      pexEnabled=False, upnpEnabled=False)), encoding="utf8")
    result = {}

    def players():
        pids = [int(note.stem) for note in notes.glob("*.player")] if notes.exists() else []
        return [pid for pid in pids if psutil.pid_exists(pid) and psutil.Process(pid).name().lower().startswith("mpv")]

    def play(call, file, torrent_key=key):
        call("POST", "/api/player/play", {"hash": torrent_key, "file": file})

    def add(call, file, torrent_key):
        call("POST", "/api/torrents", {"input": str(file), "outputDir": str(root / "downloads")})
        call("POST", f"/api/torrents/{torrent_key}/start")

    def playing(call, name):
        state = call("GET", "/api/player")
        require(not state.get("error"), f"the player reports: {state.get('error')}")
        return state["state"] == "playing" and state.get("file") == name and state.get("positionMs", 0) > 500

    # 1. the engine is killed while a film plays that is still being downloaded
    with daemon(command, root, config) as call:
        add(call, path, key)
        wait_for(lambda: call("GET", "/api/torrents")[0]["progress"] > 0, "the download did not start")
        play(call, 0)
        wait_for(lambda: playing(call, "a.mkv"), "the film did not play")
        result["downloaded_at_crash"] = round(call("GET", "/api/torrents")[0]["progress"], 2)
        require(result["downloaded_at_crash"] < 1, "the download was finished before the crash, so nothing was proved")
        crash(call)
    left = players()
    result["players_left_by_the_crash"] = len(left)
    with daemon(command, root, config) as call:
        wait_for(lambda: not any(psutil.pid_exists(pid) for pid in left), "the next engine left the old player open")
        require(call("GET", "/api/player")["state"] == "idle", "the player should be idle after a restart")
        wait_for(lambda: call("GET", "/api/torrents")[0]["progress"] > 0, "the download was lost")
        play(call, 0)
        wait_for(lambda: playing(call, "a.mkv"), "the film did not play again after the crash")

        # 2. a pause, and going on from the same place
        call("POST", "/api/player/pause")
        wait_for(lambda: call("GET", "/api/player")["state"] == "paused", "the film did not pause")
        before = call("GET", "/api/player")["positionMs"]
        time.sleep(pause_seconds)
        after = call("GET", "/api/player")
        require(after["state"] == "paused" and abs(after["positionMs"] - before) < 100, "the pause was not kept")
        call("POST", "/api/player/resume")
        wait_for(lambda: call("GET", "/api/player")["positionMs"] > before + 500, "the film did not go on")
        require(call("GET", "/api/player")["positionMs"] < before + 5000, "the film went on from another place")
        result["paused_seconds"] = pause_seconds

        # 3. one film after the other, without waiting for any of them
        for number in range(9):
            play(call, number % 2)
            time.sleep(.15)
        play(call, 1)
        wait_for(lambda: playing(call, "b.mkv"), "the last film chosen is not the one that plays")
        wait_for(lambda: len(players()) == 1, f"{len(players())} players are open after switching films")

        # 4. a film nobody sends can be stopped while it opens
        add(call, lonely, lonely_key)
        wait_for(lambda: any(r["hash"] == lonely_key for r in call("GET", "/api/torrents")), "the second download is missing")
        play(call, 0, lonely_key)
        wait_for(lambda: call("GET", "/api/player")["state"] == "loading" and players(), "the film should be opening")
        started = time.monotonic()
        call("POST", "/api/player/stop")
        require(call("GET", "/api/player")["state"] == "idle", "the film that was opening is still there")
        result["stop_while_opening_ms"] = round((time.monotonic() - started) * 1000)
        require(result["stop_while_opening_ms"] < 3000, "stopping a film that was opening took too long")
        wait_for(lambda: not players(), "a player stayed open after Stop")

        # 5. the download that plays is removed
        play(call, 0)
        wait_for(lambda: playing(call, "a.mkv"), "the film did not play")
        call("DELETE", f"/api/torrents/{key}")
        wait_for(lambda: call("GET", "/api/player")["state"] == "idle" and not players(),
                 "the film of a removed download is still open")

        # 6. added again, it plays from the new download
        add(call, path, key)
        play(call, 0)
        wait_for(lambda: playing(call, "a.mkv"), "the download that was added again does not play")
        call("POST", "/api/player/stop")
        wait_for(lambda: not players(), "a player stayed open at the end")
    result["ok"] = True
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    chosen = parser.add_mutually_exclusive_group(required=True)
    chosen.add_argument("--jar")
    chosen.add_argument("--binary")
    parser.add_argument("--mpv", required=True)
    parser.add_argument("--pause-seconds", type=int, default=5)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="pn-play-", ignore_cleanup_errors=True) as folder:
        root = Path(folder)
        (root / "mpv").mkdir()
        (root / "mpv" / "mpv.conf").write_text("vo=null\nao=null\n", encoding="utf8")
        os.environ.update(PEERNEXUS_MPV=str(Path(args.mpv).resolve()), MPV_HOME=str(root / "mpv"))
        notes = f"-Dpeernexus.players.dir={root / 'players'}"
        command = (["java", "-Xmx512m", notes, "-jar", str(Path(args.jar).resolve())] if args.jar
                   else [str(Path(args.binary).resolve()), notes])
        try:
            print(json.dumps(check(command, root, args.pause_seconds)))
        finally:
            for note in (root / "players").glob("*.player"):  # only when a check failed
                if psutil.pid_exists(int(note.stem)) and psutil.Process(int(note.stem)).name().lower().startswith("mpv"):
                    psutil.Process(int(note.stem)).kill()


if __name__ == "__main__":
    sys.exit(main())
