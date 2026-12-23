"""How long a jump in a film takes while it downloads: time to the first frame, stalls, look-ahead, and nobody to send it.

A 40 minute film on loopback, real mpv drawing to nowhere, the seeders send --rate-kbps together. Jumps go forwards and
backwards to places that are not there yet. "Resumed" is when the player's own clock moves on from the new place. Then the
seeders go away in the middle: the player must say it waits for peers, promise no time, let other tracks be chosen, and go on
when they are back.
Prints one JSON line. Needs mpv, ffmpeg and psutil.

  python scripts/bench/seek_report.py --jar target/peernexus.jar --mpv /usr/bin/mpv --seeders 4
"""
import argparse
import asyncio
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import time

from crash_recovery import start_seeders
from idle import free_ports, loadtest
from playback_recovery import torrent
from profile_restart import daemon, require

MINUTES = 40
PIECE = loadtest.PIECE


class Seeders(loadtest.Seeders):
    """Seeders like real peers: each sends at its own pace, forgets cancelled requests, and can go away and come back."""

    online = True

    def pace(self, kbps):
        self.block_seconds = 16 / kbps

    async def handle(self, reader, writer):
        self.loop = asyncio.get_running_loop()
        if not self.online:
            writer.close()
            return
        self.writers = getattr(self, "writers", set()) | {writer}
        wanted, waiting = {}, asyncio.Event()
        sender = asyncio.create_task(self.send(wanted, waiting, writer))
        try:
            if (await reader.readexactly(68))[28:48] != self.info_hash:
                return
            bits = bytearray((self.pieces + 7) // 8)
            for i in range(self.pieces):
                bits[i // 8] |= 0x80 >> (i % 8)
            writer.write(b"\x13BitTorrent protocol" + bytes(8) + self.info_hash + os.urandom(20)
                         + struct.pack(">IB", 1 + len(bits), 5) + bytes(bits))
            while True:
                (length,) = struct.unpack(">I", await reader.readexactly(4))
                body = await reader.readexactly(length)
                if body[:1] == b"\x02":  # interested
                    writer.write(struct.pack(">IB", 1, 1))
                elif body[:1] == b"\x06":
                    wanted[body[1:13]] = True
                    waiting.set()
                elif body[:1] == b"\x08":
                    wanted.pop(body[1:13], None)
        except (asyncio.IncompleteReadError, ConnectionError):
            pass
        finally:
            sender.cancel()
            writer.close()

    async def send(self, wanted, waiting, writer):
        due = time.monotonic()
        while True:
            while not wanted:
                waiting.clear()
                await waiting.wait()
            due = max(due, time.monotonic() - .05) + self.block_seconds
            await asyncio.sleep(max(0, due - time.monotonic()))
            if wanted:
                request = next(iter(wanted))
                del wanted[request]
                index, begin, size = struct.unpack(">III", request)
                start = index * PIECE + begin
                block = self.data[start:start + size]
                self.send_block(writer, struct.pack(">IBII", 9 + len(block), 7, index, begin) + block)
                await writer.drain()

    def leave(self):
        self.online = False
        for writer in self.writers:
            self.loop.call_soon_threadsafe(writer.close)


def measure(command, root, count, rate):
    film, words = root / "film.mkv", root / "words.srt"
    words.write_text("".join(f"{n}\n00:{n:02d}:00,000 --> 00:{n:02d}:30,000\nMinute {n}\n\n" for n in range(1, MINUTES)), encoding="utf8")
    subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", f"testsrc2=size=320x180:rate=12:duration={MINUTES * 60}",
                    "-f", "lavfi", "-i", f"sine=frequency=330:duration={MINUTES * 60}", "-f", "lavfi", "-i",
                    f"sine=frequency=550:duration={MINUTES * 60}", "-i", str(words), "-map", "0", "-map", "1", "-map", "2",
                    "-map", "3", "-c:a", "aac", "-b:a", "32k", "-c:s", "srt", "-c:v", "libx264", "-preset", "ultrafast", "-g", "24", "-b:v", "400k", "-minrate", "400k", "-maxrate",
                    "400k", "-bufsize", "800k", "-x264-params", "nal-hrd=cbr", str(film)], check=True, timeout=120)
    ports = []
    tracker = loadtest.serve_tracker(ports)
    path, key, data = torrent(root, "films", [("film.mkv", film.read_bytes())],
                              f"http://127.0.0.1:{tracker.server_address[1]}/announce")
    seeders = Seeders(data, bytes.fromhex(key), count)
    seeders.pace(rate / count)
    start_seeders(seeders)
    ports.extend(seeders.ports)
    config = root / "config.json"
    config.write_text(json.dumps(dict(port=free_ports()[3], stateDirectory=str(root / "state"),
                                      downloadDirectory=str(root / "downloads"), dhtEnabled=False, lsdEnabled=False,
                                      pexEnabled=False, upnpEnabled=False)), encoding="utf8")
    result = {"seeders": count, "film_mb": round(len(data) / 1048576), "seeders_send_kbps": rate}
    with daemon(command, root, config) as call:
        def state():
            return call("GET", "/api/player")

        def until(predicate, seconds, what):
            end = time.monotonic() + seconds
            while time.monotonic() < end:
                now = state()
                if predicate(now):
                    return now
                time.sleep(.03)
            raise RuntimeError(f"{what}; the player says {({k: now.get(k) for k in ('state', 'positionMs', 'buffering', 'waitingFor')})}")

        def moving(target):
            return lambda s: (s["state"] == "playing" and not s["buffering"]
                              and target + 150 < s["positionMs"] < target + 30000)

        def there(second, now=None):
            """How many seconds of film are on disk without a gap from this second on."""
            for start, end in (now or state())["downloaded"]:
                if start * MINUTES * 60 <= second + 1 < end * MINUTES * 60:
                    return round(end * MINUTES * 60 - second)
            return 0

        def jump(minute):
            missing = there(minute * 60) == 0
            started = time.monotonic()
            call("POST", "/api/player/seek", {"positionMs": minute * 60000})
            until(moving(minute * 60000), 30, f"the jump to minute {minute} did not play")
            taken = round((time.monotonic() - started) * 1000)
            stalls = 0
            for _ in range(20):  # a second of watching
                stalls += bool(state()["buffering"])
                time.sleep(.05)
            return {"minute": minute, "was_missing": missing, "resumed_ms": taken, "stalled_samples_of_20": stalls}

        call("POST", "/api/torrents", {"input": str(path), "outputDir": str(root / "downloads")})
        call("POST", f"/api/torrents/{key}/start")
        started = time.monotonic()
        call("POST", "/api/player/play", {"hash": key, "file": 0})
        until(moving(0), 30, "the film did not start")
        result["first_frame_ms"] = round((time.monotonic() - started) * 1000)
        result["jumps"] = [jump(minute) for minute in (20, 30, 10, 36, 5, 25, 15, 33)]
        # the look-ahead: from the last place on, five minutes come before anything else
        place, before = 33 * 60, call("GET", "/api/torrents")[0]["downloaded"]
        started = time.monotonic()
        while there(place) < 300 and time.monotonic() - started < 40:
            time.sleep(.1)
        fetched = call("GET", "/api/torrents")[0]["downloaded"] - before
        result["ahead_s"] = there(place)
        result["ahead_reached_after_s"] = round(time.monotonic() - started, 1)
        result["fetched_meanwhile_mb"] = round(fetched / 1048576, 1)
        result["five_minutes_mb"] = round(len(data) * 300 / (MINUTES * 60) / 1048576, 1)
        require(result["ahead_s"] >= 300, "five minutes ahead were not reached")

        # nobody to send it
        seeders.leave()
        missing = next(m for m in (28, 22, 13, 39) if there(m * 60) == 0)
        call("POST", "/api/player/seek", {"positionMs": missing * 60000})
        waiting = until(lambda s: s["buffering"] and s.get("waitingFor") == "peers", 30, "the player does not say it waits for peers")
        require("bufferEtaSeconds" not in waiting, "a time is promised although nobody can send the data")
        require(abs(waiting["positionMs"] - missing * 60000) < 1000, "the chosen place is not shown while waiting")
        # other tracks can be chosen while the film waits, and a track that is not there is refused with a reason
        call("POST", "/api/player/audio", {"id": 2})
        call("POST", "/api/player/subtitle", {"id": 1})
        chosen = state()
        require([t["id"] for t in chosen["audioTracks"] if t["selected"]] == [2]
                and [t["id"] for t in chosen["subtitleTracks"] if t["selected"]] == [1], "the tracks chosen while waiting are not in use")
        require(chosen["buffering"] and abs(chosen["positionMs"] - missing * 60000) < 1000, "choosing a track lost the place")
        try:
            call("POST", "/api/player/audio", {"id": 9})
            raise AssertionError("a track that is not there was accepted")
        except RuntimeError:
            pass
        seeders.online = True
        started = time.monotonic()
        until(moving(missing * 60000), 90, "the film did not go on after the seeders were back")
        result["resumed_after_peers_are_back_s"] = round(time.monotonic() - started, 1)
        call("POST", "/api/player/stop")
    result["ok"] = True
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--jar", required=True)
    parser.add_argument("--mpv", required=True)
    parser.add_argument("--seeders", type=int, default=1)
    parser.add_argument("--rate-kbps", type=int, default=1500)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="pn-seek-", ignore_cleanup_errors=True) as folder:
        root = Path(folder)
        (root / "mpv").mkdir()
        (root / "mpv" / "mpv.conf").write_text("vo=null\nao=null\n", encoding="utf8")
        os.environ.update(PEERNEXUS_MPV=str(Path(args.mpv).resolve()), MPV_HOME=str(root / "mpv"))
        command = ["java", "-Xmx512m", f"-Dpeernexus.players.dir={root / 'players'}", "-jar", str(Path(args.jar).resolve())]
        print(json.dumps(measure(command, root, args.seeders, args.rate_kbps)))


if __name__ == "__main__":
    sys.exit(main())
