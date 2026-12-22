#!/usr/bin/env python3
"""Run the daemon against many seeders on this machine and report its memory.

A tracker and N seeders are started here (loopback only, nothing leaves the machine); the daemon downloads one torrent
from all of them. Prints one JSON line: peers connected, seconds taken, peak resident memory (Linux), and whether the
file came out byte for byte the same. Used by the native build in CI and by hand:

  python scripts/native/loadtest.py --binary ./peernexus --peers 200 --size-mb 64
"""
import argparse
import asyncio
import hashlib
import http.server
import json
import os
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time

PIECE = 256 * 1024
BLOCK = 16384


def bencode(value):
    if isinstance(value, int):
        return b"i%de" % value
    if isinstance(value, bytes):
        return b"%d:%s" % (len(value), value)
    if isinstance(value, str):
        return bencode(value.encode())
    if isinstance(value, list):
        return b"l" + b"".join(bencode(v) for v in value) + b"e"
    if isinstance(value, dict):
        return b"d" + b"".join(bencode(k) + bencode(v) for k, v in sorted(value.items())) + b"e"
    raise TypeError(type(value))


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Seeders:
    """N seeders in one event loop: each has its own port, all serve the same bytes."""

    def __init__(self, data, info_hash, count, delay_ms=0, disconnect_count=0, counter=None,
                 wait_for_all=False):
        self.data, self.info_hash, self.count = data, info_hash, count
        self.pieces = (len(data) + PIECE - 1) // PIECE
        self.ports = []
        self.connections = 0
        self.served = 0
        self.delay = delay_ms / 1000
        self.disconnect_count = disconnect_count
        self.counter = counter
        # Set once everyone is connected, or after 20 s. A fast engine is otherwise done before the last ones connect.
        self.everyone = asyncio.Event()
        if not wait_for_all:
            self.everyone.set()

    def send_block(self, writer, frame):
        writer.write(frame)
        self.served += len(frame) - 13
        if self.counter is not None:
            self.counter.value = self.served

    async def delayed_blocks(self, queue, writer):
        # Requests can overlap while replies are in flight. A sleep in the request loop would serialize them.
        while True:
            deadline, frame = await queue.get()
            remaining = deadline - time.monotonic()
            if remaining > 0:
                await asyncio.sleep(remaining)
            self.send_block(writer, frame)
            await writer.drain()

    async def handle(self, reader, writer):
        queue = asyncio.Queue(maxsize=256) if self.delay else None
        sender = asyncio.create_task(self.delayed_blocks(queue, writer)) if queue else None
        drop = writer.get_extra_info("sockname")[1] in self.ports[:self.disconnect_count]
        blocks = 0
        try:
            hello = await reader.readexactly(68)
            if hello[28:48] != self.info_hash:
                return
            self.connections += 1
            if self.connections >= self.count:
                self.everyone.set()
            writer.write(b"\x13BitTorrent protocol" + bytes(8) + self.info_hash + os.urandom(20))
            bits = bytearray((self.pieces + 7) // 8)
            for i in range(self.pieces):
                bits[i // 8] |= 0x80 >> (i % 8)
            writer.write(struct.pack(">IB", 1 + len(bits), 5) + bytes(bits))
            await writer.drain()
            while True:
                (length,) = struct.unpack(">I", await reader.readexactly(4))
                if length == 0:
                    continue
                body = await reader.readexactly(length)
                kind = body[0]
                if kind == 2:  # interested
                    writer.write(struct.pack(">IB", 1, 1))  # unchoke
                elif kind == 6:  # request
                    if not self.everyone.is_set():
                        try:
                            await asyncio.wait_for(self.everyone.wait(), timeout=20)
                        except asyncio.TimeoutError:
                            self.everyone.set()
                    index, begin, size = struct.unpack(">III", body[1:13])
                    start = index * PIECE + begin
                    block = self.data[start:start + size]
                    frame = struct.pack(">IBII", 9 + len(block), 7, index, begin) + block
                    if sender:
                        if sender.done():
                            await sender
                        await asyncio.wait_for(queue.put((time.monotonic() + self.delay, frame)), timeout=10)
                    else:
                        self.send_block(writer, frame)
                    blocks += 1
                    if drop and blocks == 8:
                        return
                await writer.drain()
        except (asyncio.IncompleteReadError, ConnectionError):
            pass
        finally:
            if sender:
                sender.cancel()
                await asyncio.gather(sender, return_exceptions=True)
            writer.close()

    async def start(self):
        for _ in range(self.count):
            server = await asyncio.start_server(self.handle, "127.0.0.1", 0)
            self.ports.append(server.sockets[0].getsockname()[1])


def serve_tracker(ports):
    """Bind the tracker on a port of the OS's choosing and answer announces with whatever `ports` holds by then.

    The tracker is bound before the seeders: choosing its port first and binding it later let one of 200 seeders
    take that same port in between ("Address already in use" on a CI runner).
    """

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            compact = b"".join(socket.inet_aton("127.0.0.1") + struct.pack(">H", p) for p in ports)
            body = bencode({"interval": 1800, "complete": len(ports), "incomplete": 0, "peers": compact})
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):
            pass

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


def rss_kb(pid):
    """Resident memory of a process in kB on Linux and macOS, None elsewhere."""
    try:
        if sys.platform == "darwin":
            out = subprocess.run(["ps", "-o", "rss=", "-p", str(pid)], capture_output=True, text=True).stdout.strip()
            return int(out) if out else None
        if sys.platform == "win32":
            out = subprocess.run(["tasklist", "/FI", f"PID eq {pid}", "/FO", "CSV", "/NH"], capture_output=True,
                                 text=True).stdout.strip().splitlines()
            fields = out[0].strip('"').split('","') if out else []
            digits = "".join(c for c in fields[-1] if c.isdigit()) if fields else ""
            return int(digits) if digits else None
        with open(f"/proc/{pid}/status") as f:
            for line in f:
                if line.startswith("VmRSS"):
                    return int(line.split()[1])
    except (OSError, ValueError):
        pass
    return None


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--binary", required=True, help="the native executable")
    ap.add_argument("--peers", type=int, default=200)
    ap.add_argument("--size-mb", type=int, default=64)
    ap.add_argument("--timeout", type=int, default=240)
    args = ap.parse_args()

    work = tempfile.mkdtemp(prefix="pn-load-")
    data = os.urandom(args.size_mb * 1024 * 1024)
    hashes = b"".join(hashlib.sha1(data[i:i + PIECE]).digest() for i in range(0, len(data), PIECE))
    tracker = serve_tracker(seeders_ports := [])
    tracker_port = tracker.server_address[1]
    info = {"name": "payload.bin", "length": len(data), "piece length": PIECE, "pieces": hashes}
    info_hash = hashlib.sha1(bencode(info)).digest()
    torrent = os.path.join(work, "payload.torrent")
    with open(torrent, "wb") as f:
        f.write(bencode({"announce": f"http://127.0.0.1:{tracker_port}/announce", "info": info}))

    seeders = Seeders(data, info_hash, args.peers, wait_for_all=True)
    loop = asyncio.new_event_loop()
    started = threading.Event()

    def run_loop():
        asyncio.set_event_loop(loop)
        loop.run_until_complete(seeders.start())
        started.set()
        loop.run_forever()

    threading.Thread(target=run_loop, daemon=True).start()
    started.wait(30)
    seeders_ports.extend(seeders.ports)

    out = os.path.join(work, "out")
    os.makedirs(out)
    config = os.path.join(work, "config.json")
    with open(config, "w") as f:
        json.dump({"port": free_port(), "dhtEnabled": False, "lsdEnabled": False, "pexEnabled": False,
                   "upnpEnabled": False, "stateDirectory": os.path.join(work, "state")}, f)
    begin = time.time()
    proc = subprocess.Popen([args.binary, "download", torrent, out, "-c", config], cwd=work,
                            stdout=open(os.path.join(work, "daemon.log"), "wb"), stderr=subprocess.STDOUT)
    peak = 0
    while proc.poll() is None and time.time() - begin < args.timeout:
        current = rss_kb(proc.pid)
        if current:
            peak = max(peak, current)
        time.sleep(0.05)
    if proc.poll() is None:
        proc.kill()
    seconds = time.time() - begin
    result = os.path.join(out, "payload.bin")
    identical = os.path.exists(result) and open(result, "rb").read() == data
    print(json.dumps({"peers_offered": args.peers, "peers_connected": seeders.connections,
                      "seconds": round(seconds, 1), "peak_rss_mb": round(peak / 1024, 1) if peak else None,
                      "identical": identical, "exit_code": proc.returncode}))
    if not identical:
        print(open(os.path.join(work, "daemon.log"), encoding="utf-8", errors="replace").read()[-60000:], file=sys.stderr)
    sys.exit(0 if identical else 1)


if __name__ == "__main__":
    main()
