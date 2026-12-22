#!/usr/bin/env bash
# sudo bash scripts/bench/tracker_proxy_linux.sh [Maven output directory]
set -euo pipefail
uid=${2:-${SUDO_UID:-}}
gid=${3:-${SUDO_GID:-}}
if [[ $EUID != 0 || ! $uid =~ ^[1-9][0-9]*$ || ! $gid =~ ^[1-9][0-9]*$ ]]; then
  echo "Provide an unprivileged uid and gid via sudo or after the build directory" >&2
  exit 2
fi
exec unshare --net --fork bash -eu -c '
  ip link set lo up
  exec setpriv --reuid="$1" --regid="$2" --clear-groups --no-new-privs env -i PATH=/usr/bin:/bin LANG=C.UTF-8 \
    python3 - "$3"
' bash "$uid" "$gid" "${1:-target}" <<'PY'
import http.server
import os
import selectors
import socket
import ssl
import select
import threading
from pathlib import Path
import subprocess
import sys
import tempfile

build = Path(sys.argv[1]).resolve()

requests = []
direct = []


class Server(http.server.HTTPServer):
    allow_reuse_address = True


class Origin(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        direct.append(1)
        self.send_error(403)


class SecureTracker(Origin):
    def do_GET(self):
        if self.path.startswith("/downgrade?"):
            self.send_response(302)
            self.send_header("Location", "http://secure.invalid/ok")
            self.end_headers()
        else:
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"d8:intervali709e5:peers0:e")


def tracker(work, name):
    cert = Path(work, name + ".crt")
    key = Path(work, name + ".key")
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                    "-subj", "/CN=" + name, "-addext", "subjectAltName=DNS:" + name,
                    "-keyout", key, "-out", cert], check=True, capture_output=True, timeout=20)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    server = Server(("127.0.0.1", 0), SecureTracker)
    server.socket = context.wrap_socket(server.socket, server_side=True)
    start(server)
    return server


class Proxy(Origin):
    def do_CONNECT(self):
        requests.append(("CONNECT", self.path))
        target = tunnels.get(self.path)
        if target is None:
            self.send_error(503)
            return
        with socket.create_connection(target.server_address, timeout=5) as upstream:
            self.send_response(200, "Connection established")
            self.end_headers()
            streams = (self.connection, upstream)
            try:
                while True:
                    ready, _, _ = select.select(streams, [], [], 5)
                    if not ready:
                        return
                    for source in ready:
                        data = source.recv(16384)
                        if not data:
                            return
                        (upstream if source is self.connection else self.connection).sendall(data)
            except (ConnectionError, socket.timeout):
                return

    def do_GET(self):
        requests.append(("GET", self.path))
        if "/move?" in self.path:
            self.send_response(302)
            self.send_header("Location", "/ok")
        elif "/login?" in self.path:
            self.send_response(407)
        else:
            self.send_response(200)
        self.end_headers()
        if self.path.endswith("/ok") or "/ok?" in self.path:
            self.wfile.write(b"d8:intervali701e5:peers0:e")


def start(server):
    threading.Thread(target=server.serve_forever, daemon=True).start()


with tempfile.TemporaryDirectory(prefix="pn-proxy-") as work, Server(("127.0.0.1", 0), Origin) as origin, \
        socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp:
    start(origin)
    secure = tracker(work, "secure.invalid")
    unknown = tracker(work, "unknown.invalid")
    tunnels = {"secure.invalid:443": secure, "wrong.invalid:443": secure, "unknown.invalid:443": unknown}
    udp.bind(("127.0.0.1", 0))
    udp.settimeout(0.25)
    base = "http://127.0.0.1:" + str(origin.server_port)
    proxy = Server(("127.0.0.1", 0), Proxy)
    endpoint = proxy.server_address
    start(proxy)
    env = dict(os.environ, HOME=work, PEERNEXUS_DATA_DIR=work, PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1",
               PEERNEXUS_TRACKER_PROXY="http://127.0.0.1:" + str(endpoint[1]))
    hosts = Path(work, "hosts")
    hosts.write_text("127.0.0.1 localhost\n")
    java = ["java", "-Djava.io.tmpdir=" + work, "-Duser.home=" + work, "-Djdk.net.hosts.file=" + str(hosts),
            "-XX:ActiveProcessorCount=2"]
    jar = str(build / "peernexus.jar")
    services = Path(work, "META-INF/services")
    services.mkdir(parents=True)
    (services / "java.net.spi.InetAddressResolverProvider").write_text("com.example.jtorrent.tracker.TraceResolver\n")
    # A hosts-file override bypasses the resolver SPI. Only the separate CLI process uses that override.
    cmd = [arg for arg in java if not arg.startswith("-Djdk.net.hosts.file=")]
    cmd += ["-cp", work + ":" + str(build / "test-classes") + ":" + jar, "com.example.jtorrent.tracker.TrackerProxyTrace",
                  str(Path(work, "secure.invalid.crt"))]
    with subprocess.Popen(cmd, cwd=work, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as child:
        def ask(url, expected):
            child.stdin.write(url + "\n")
            child.stdin.flush()
            with selectors.DefaultSelector() as ready:
                ready.register(child.stdout, selectors.EVENT_READ)
                assert ready.select(10), "tracker request timed out"
            assert expected in child.stdout.readline(), "unexpected tracker result for " + expected

        try:
            ask("http://tracker.invalid/move", "interval 701")
            assert requests[0][1].startswith("http://tracker.invalid/move?info_hash=")
            assert requests[1] == ("GET", "http://tracker.invalid/ok")
            ask("https://tracker.invalid/ok", "proxy request failed")
            assert ("CONNECT", "tracker.invalid:443") in requests
            ask("https://secure.invalid/ok", "interval 709")
            assert ("CONNECT", "secure.invalid:443") in requests
            ask("https://wrong.invalid/ok", "TLS handshake failed")
            ask("https://unknown.invalid/ok", "TLS handshake failed")
            ask("https://secure.invalid/downgrade", "different destination")
            assert not any(path.startswith("http://secure.invalid") for _, path in requests)
            ask(base + "/login", "requires authentication")
            ask("udp://disabled.invalid:6969", "UDP disabled")
            ask("udp://127.0.0.1:" + str(udp.getsockname()[1]), "UDP disabled")
            try:
                udp.recv(64)
                raise AssertionError("direct UDP packet")
            except socket.timeout:
                pass
            proxy.shutdown()
            proxy.server_close()
            ask("http://offline.invalid/ok", "proxy request failed")
            ask(base + "/ok", "proxy request failed")
            proxy = Server(endpoint, Proxy)
            start(proxy)
            ask("http://recovered.invalid/ok", "interval 701")
            ask(base + "/ok", "interval 701")
        finally:
            child.kill()

    Path(work, "test.torrent").write_bytes(b"d4:infod6:lengthi1e4:name1:x12:piece lengthi16384e6:pieces20:"
                                           + b"x" * 20 + b"ee")
    command = java + ["-jar", jar, "debug", "announce", "test.torrent", "--tracker", base + "/ok"]
    cli = subprocess.run(command, env=env, cwd=work, capture_output=True, timeout=20, text=True)
    assert cli.returncode == 0 and "Interval: 701" in cli.stdout, "CLI did not use proxy"
    env["PEERNEXUS_TRACKER_PROXY"] = "http://secret@127.0.0.1:80"
    cli = subprocess.run(command, env=env, cwd=work, capture_output=True, timeout=20, text=True)
    assert cli.returncode != 0 and "PEERNEXUS_TRACKER_PROXY" in cli.stderr and "secret" not in cli.stderr + cli.stdout
    proxy.shutdown()
    proxy.server_close()
    for server in (origin, secure, unknown):
        server.shutdown()
        server.server_close()
    assert not direct, "unexpected direct origin request"
    print("PASS resolver control and zero local DNS attempts, HTTP redirect, HTTPS CONNECT success/refusal, bad hostname, untrusted cert, downgrade, 407, UDP suppression, proxy loss/recovery, CLI and invalid setting")
PY
