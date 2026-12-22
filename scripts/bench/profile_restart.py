"""Exercise a saved profile switch across three isolated daemon launches."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
import websocket

from idle import free_ports, loadtest


def require(condition, description):
    if not condition:
        raise RuntimeError(description)


@contextmanager
def daemon(command, root, config):
    api, ws, stream, _ = free_ports()
    password = secrets.token_hex(24)
    auth = base64.b64encode(f"admin:{password}".encode()).decode()
    args = [*command, "serve", "--config", str(config), "--bind", "127.0.0.1",
            "--port", str(api), "--ws-port", str(ws), "--stream-port", str(stream)]
    process = subprocess.Popen(args, cwd=root, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                               env=dict(os.environ, PEERNEXUS_DATA_DIR=str(root), PEERNEXUS_PASSWORD=password,
                                        PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1"))

    def call(method, path, body=None):
        conn = http.client.HTTPConnection("127.0.0.1", api, timeout=10)
        try:
            conn.request(method, path, json.dumps(body) if body is not None else None,
                         {"Authorization": "Basic " + auth, "Content-Type": "application/json"})
            response = conn.getresponse()
            data = json.loads(response.read())
            require(response.status == 200 and data.get("success", path == "/health"),
                    f"{method} {path} failed with HTTP {response.status}")
            return data.get("data")
        finally:
            conn.close()

    try:
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline and process.poll() is None:
            try:
                call("GET", "/health")
                break
            except OSError:
                time.sleep(.05)
        else:
            raise RuntimeError("daemon failed to start")
        call.ws = ws
        call.auth = auth
        call.process = process
        yield call
    finally:
        if process.poll() is None:
            process.terminate()
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
            raise


def wait_for(predicate, description):
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(.1)
    raise RuntimeError(description)


def check(command, root, announce):
    first, second = root / "first", root / "second"
    config = root / "config.json"
    config.write_text(json.dumps(dict(port=free_ports()[3], stateDirectory=str(first),
                                      downloadDirectory=str(root / "downloads"), dhtEnabled=False,
                                      lsdEnabled=False, pexEnabled=False, upnpEnabled=False)), encoding="utf8")

    def refused(candidate, resource):
        before = candidate.read_bytes()
        registration = (first / "instance.lock").read_bytes()
        result = subprocess.run([*command, "serve", "--config", str(candidate), "--bind", "127.0.0.1"],
                                cwd=root, capture_output=True, timeout=15,
                                env=dict(os.environ, PEERNEXUS_DATA_DIR=str(root),
                                         PEERNEXUS_PASSWORD=secrets.token_hex(24),
                                         PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1"))
        require(result.returncode == 1 and b"Another PeerNexus process owns this " + resource in result.stderr,
                "duplicate daemon did not report ownership conflict")
        require(candidate.read_bytes() == before, "duplicate changed settings")
        require((first / "instance.lock").read_bytes() == registration, "duplicate replaced handoff")

    def switch(call, destination):
        call("PUT", "/api/settings", {"stateDirectory": str(destination)})
        call("PUT", "/api/settings", {"maxUploadKBps": "250"})
        saved = json.loads(config.read_text(encoding="utf8"))
        require(saved["stateDirectory"] == str(destination), "subsequent save lost profile choice")

    def writer(candidate, args, conflict=None):
        before = candidate.read_bytes()
        result = subprocess.run([*command, *args, "--config", str(candidate)], cwd=root,
                                stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, timeout=15,
                                env=dict(os.environ, PEERNEXUS_DATA_DIR=str(root),
                                         PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1"))
        if conflict:
            require(result.returncode == 1 and b"owns this " + conflict in result.stderr,
                    "CLI writer did not report its conflict")
            require(candidate.read_bytes() == before, "CLI writer replaced settings")
        else:
            require(result.returncode == 0, "CLI writer failed after daemon exit")

    def upload(call, name, choose=False):
        info = {"name": name, "piece length": 16384, "length": 16384, "private": 1,
                "pieces": hashlib.sha1(bytes(16384)).digest()}
        encoded = base64.b64encode(loadtest.bencode({"announce": announce, "info": info})).decode()
        result = call("POST", "/api/torrents", {"torrentBase64": encoded, "chooseFiles": choose,
                                                  "outputDir": str(root / "downloads")})
        return result["hash"]

    def states(call):
        return {row["hash"]: row["state"] for row in call("GET", "/api/torrents")}

    with daemon(command, root, config) as call:
        key = upload(call, "first.bin")
        call("POST", f"/api/torrents/{key}/start", {})
        wait_for(lambda: any(row["state"] == "DOWNLOADING" for row in call("GET", "/api/torrents")),
                 "first transfer did not start")
        alternate = root / "alternate.json"
        alternate.write_bytes(config.read_bytes())
        refused(alternate, b"state directory")
        switch(call, second)
        with ThreadPoolExecutor(max_workers=3) as workers:
            for index in range(3):
                requests = [
                    workers.submit(call, "PUT", "/api/settings", {"maxPeers": str(81 + index)}),
                    workers.submit(call, "PUT", "/api/settings/limits", {"maxUploadKBps": 251 + index}),
                    workers.submit(call, "PUT", "/api/settings/queue", {"maxActiveSeeds": 11 + index}),
                ]
                for request in requests:
                    request.result()
                saved = json.loads(config.read_text(encoding="utf8"))
                require(saved["stateDirectory"] == str(second) and saved["maxPeers"] == 81 + index
                        and saved["maxActiveSeeds"] == 11 + index and saved["maxUploadKBps"] == 251 + index,
                        "concurrent edits lost settings")
                require(call("GET", "/api/settings/limits")["maxUploadKBps"] == 251 + index,
                        "concurrent form save lost live speed limit")
        refused(config, b"settings file")
        identity = first / "identity.json"
        prior = identity.read_bytes() if identity.exists() else None
        writer(config, ["password", "reset"], b"settings file")
        writer(config, ["id", "--reset-identity"], b"settings file")
        writer(alternate, ["id", "--reset-identity"], b"state directory")
        writer(alternate, ["download", str(first / "uploads" / (key + ".torrent"))], b"state directory")
        require((identity.read_bytes() if identity.exists() else None) == prior, "CLI replaced daemon identity")
        link = "magnet:?xt=urn:btih:" + "ab" * 20 + "&dn=handoff-fixture"

        def forward(expected):
            result = subprocess.run([*command, "get", link], cwd=root, capture_output=True, timeout=15,
                                    env=dict(os.environ, PEERNEXUS_DATA_DIR=str(root),
                                             PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1"))
            require(result.returncode == expected, "unexpected link delivery status")
            require(link.encode() not in result.stdout + result.stderr, "link exposed by caller")
            if expected:
                require(b"Cannot deliver link" in result.stderr, "missing retry message")

        forward(1)
        page = websocket.create_connection(f"ws://127.0.0.1:{call.ws}/", suppress_origin=True,
                                           header=["Authorization: Basic " + call.auth], timeout=5)
        try:
            forward(0)
            for _ in range(30):
                event = json.loads(page.recv())
                if event.get("type") == "link":
                    require(event["link"] == link, "wrong link delivered")
                    break
            else:
                raise RuntimeError("link missing from active profile")
        finally:
            page.close()
        require(set(states(call)) == {key}, "handoff started an unexpected transfer")
        independent = json.loads(alternate.read_text(encoding="utf8"))
        independent.update(stateDirectory=str(root / "independent"), port=free_ports()[3])
        alternate.write_text(json.dumps(independent), encoding="utf8")
        with daemon(command, root, alternate) as other_call:
            require(not states(other_call) and key in states(call), "independent queues interfered")
        call("POST", "/api/torrents/pause-all", {})
        checkpoint = first / (key + ".state")
        wait_for(lambda: checkpoint.is_file() and checkpoint.stat().st_size > 0, "missing original checkpoint")
        held = upload(call, "pending.bin", choose=True)
        wait_for(lambda: states(call).get(held) == "AWAITING_FILES", "selection did not wait")
        require(not second.exists(), "live service wrote to the pending profile")
    original = checkpoint.read_bytes()
    writer(config, ["password", "reset"])
    require(json.loads(config.read_text(encoding="utf8")).get("webPasswordHash"), "reset did not persist")
    writer(config, ["id", "--reset-identity"])
    require((second / "identity.json").is_file(), "identity missing after exit")
    with daemon(command, root, config) as call:
        require(not call("GET", "/api/torrents"), "second profile inherited the first queue")
        switch(call, first)
        other = upload(call, "second.bin")
        require((second / "uploads" / (other + ".torrent")).is_file(), "upload left the active profile")
        require(not (first / "uploads" / (other + ".torrent")).exists(), "second upload appeared in first profile")
    require(checkpoint.read_bytes() == original, "second daemon modified the first checkpoint")
    with daemon(command, root, config) as call:
        wait_for(lambda: states(call) == {key: "STOPPED", held: "AWAITING_FILES"},
                 "paused and awaiting-selection entries did not return")
        call("POST", "/api/torrents/pause-all", {})
        wait_for(lambda: states(call).get(held) == "STOPPED", "pending selection did not pause")
        call("POST", f"/api/torrents/{held}/start", {})
        wait_for(lambda: states(call).get(held) == "AWAITING_FILES", "resume bypassed file selection")
        require(not (root / "downloads/pending.bin").exists(), "file created before confirmation")
        call("POST", f"/api/torrents/{held}/files/confirm", {})
        wait_for(lambda: states(call).get(held) == "DOWNLOADING", "file confirmation failed")
    print("Profile switch, repeated save, checkpoint isolation and queue restoration passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    artifact = parser.add_mutually_exclusive_group(required=True)
    artifact.add_argument("--jar", type=Path)
    artifact.add_argument("--binary", type=Path)
    args = parser.parse_args()
    cmd = ["java", "-jar", str(args.jar.resolve())] if args.jar else [str(args.binary.resolve())]
    tracker = loadtest.serve_tracker([])
    try:
        with tempfile.TemporaryDirectory(prefix="pn-profiles-") as folder:
            check(cmd, Path(folder), f"http://127.0.0.1:{tracker.server_address[1]}/announce")
    finally:
        tracker.shutdown()
        tracker.server_close()
