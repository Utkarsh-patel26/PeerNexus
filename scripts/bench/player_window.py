"""Windows: the player comes to the front when a film is started, and never takes the front again by itself.

Plays a silent recording with the real mpv while a window of this script stands for the program the person works in. After
Play the player must be above it. Once the person has gone back to their own window, pausing, going on, seeking and
changing the volume must leave it in front. Prints one JSON line.

  python scripts/bench/player_window.py --engine peernexus.exe --mpv mpv.exe
"""
import argparse
import ctypes
from ctypes import wintypes
import faulthandler
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import time
import tkinter
import wave

from crash_recovery import start_seeders
from idle import free_ports, loadtest
from playback_recovery import torrent
from profile_restart import daemon, require

user32 = ctypes.WinDLL("user32")
user32.GetForegroundWindow.restype = wintypes.HWND
EACH_WINDOW = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
user32.EnumWindows.argtypes = [EACH_WINDOW, wintypes.LPARAM]
user32.GetAncestor.restype = wintypes.HWND
user32.GetAncestor.argtypes = [wintypes.HWND, wintypes.UINT]
user32.GetWindowThreadProcessId.argtypes = [wintypes.HWND, ctypes.POINTER(wintypes.DWORD)]
user32.GetWindowLongW.argtypes = [wintypes.HWND, ctypes.c_int]
user32.IsWindowVisible.argtypes = [wintypes.HWND]
user32.SetForegroundWindow.argtypes = [wintypes.HWND]
TOPMOST = 0x8


def owner(window):
    pid = wintypes.DWORD()
    user32.GetWindowThreadProcessId(window, ctypes.byref(pid))
    return pid.value


def stack():
    """Visible windows from the front to the back. (Going from one to the next by hand can go round for ever.)"""
    found = []

    def each(window, _):
        if user32.IsWindowVisible(window):
            found.append(window)
        return True

    user32.EnumWindows(EACH_WINDOW(each), 0)
    return found


def check(command, root):
    recording = io.BytesIO()
    with wave.open(recording, "wb") as out:
        out.setnchannels(1)
        out.setsampwidth(2)
        out.setframerate(8000)
        out.writeframes(bytes(2 * 8000 * 120))
    ports = []
    tracker = loadtest.serve_tracker(ports)
    path, key, data = torrent(root, "sound", [("silence.wav", recording.getvalue())],
                              f"http://127.0.0.1:{tracker.server_address[1]}/announce")
    seeders = loadtest.Seeders(data, bytes.fromhex(key), 1)
    start_seeders(seeders)
    ports.extend(seeders.ports)
    config = root / "config.json"
    config.write_text(json.dumps(dict(port=free_ports()[3], stateDirectory=str(root / "state"),
                                      downloadDirectory=str(root / "downloads"), dhtEnabled=False, lsdEnabled=False,
                                      pexEnabled=False, upnpEnabled=False)), encoding="utf8")
    desk = tkinter.Tk()
    desk.title("PeerNexus window check")
    desk.geometry("420x120+80+80")
    tkinter.Label(desk, text="Checking that the player keeps its place.\nThis closes by itself.").pack(expand=True)

    def wait(predicate, seconds=10):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            desk.update()
            if predicate():
                return True
            time.sleep(.05)
        return False

    def mine():
        return user32.GetAncestor(desk.winfo_id(), 2)

    def player():
        pids = {int(note.stem) for note in (root / "players").glob("*.player")}
        return next((w for w in stack() if owner(w) in pids), None)

    def in_front():
        film, windows = player(), stack()
        return user32.GetForegroundWindow() == mine() and (not film or windows.index(mine()) < windows.index(film))

    def back_to_work():
        # Windows lets a program take the front only right after input, so press a key that means nothing to anybody
        # (Alt opens the menu of a window that is in front already, and that waits for the person for ever)
        if wait(in_front, .2):
            return True
        for _ in range(5):
            user32.keybd_event(0xE8, 0, 0, 0)
            user32.keybd_event(0xE8, 0, 2, 0)
            user32.SetForegroundWindow(mine())
            if wait(in_front, 1):
                return True
        return False

    result = {}
    with daemon(command, root, config) as call:
        call("POST", "/api/torrents", {"input": str(path), "outputDir": str(root / "downloads")})
        call("POST", f"/api/torrents/{key}/start")
        require(wait(lambda: call("GET", "/api/torrents")[0]["progress"] >= 1), "the recording did not arrive")
        back_to_work()
        call("POST", "/api/player/play", {"hash": key, "file": 0})
        require(wait(lambda: player() and stack().index(player()) < stack().index(mine())),
                "the player did not come in front of the window that was used")
        result["has_keyboard_focus_after_play"] = owner(user32.GetForegroundWindow()) == owner(player())
        require(wait(lambda: not user32.GetWindowLongW(player(), -20) & TOPMOST), "the player stays on top of everything")
        result["stays_on_top"] = False
        require(back_to_work(), "this script could not bring its own window back to the front")
        for path_, body in (("pause", {}), ("resume", {}), ("seek", {"positionMs": 60000}), ("volume", {"percent": 40}),
                            ("speed", {"speed": 1.5}), ("seek", {"positionMs": 5000})):
            call("POST", f"/api/player/{path_}", body)
            before = user32.GetForegroundWindow()  # normally this script's window; somebody may be using the computer
            taken = wait(lambda: owner(user32.GetForegroundWindow()) == owner(player())
                         or before == mine() == user32.GetForegroundWindow() and not in_front(), 1)
            require(not taken, f"the player came to the front again on {path_}")
        result["left_the_front_alone"] = True
        call("POST", "/api/player/stop")
        require(wait(lambda: player() is None), "the player window stayed open")
    desk.destroy()
    result["ok"] = True
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    chosen = parser.add_mutually_exclusive_group(required=True)
    chosen.add_argument("--jar")
    chosen.add_argument("--engine")
    parser.add_argument("--mpv", required=True)
    args = parser.parse_args()
    faulthandler.dump_traceback_later(180, exit=True)  # a check that hangs says where
    with tempfile.TemporaryDirectory(prefix="pn-window-", ignore_cleanup_errors=True) as folder:
        root = Path(folder)
        (root / "mpv").mkdir()
        (root / "mpv" / "mpv.conf").write_text("ao=null\nautofit=480x270\n", encoding="utf8")
        os.environ.update(PEERNEXUS_MPV=str(Path(args.mpv).resolve()), MPV_HOME=str(root / "mpv"))
        notes = f"-Dpeernexus.players.dir={root / 'players'}"
        command = (["java", "-Xmx256m", notes, "-jar", str(Path(args.jar).resolve())] if args.jar
                   else [str(Path(args.engine).resolve()), notes])
        print(json.dumps(check(command, root)))


if __name__ == "__main__":
    sys.exit(main())
