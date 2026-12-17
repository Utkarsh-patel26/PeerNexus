#!/usr/bin/env python3
"""Where the desktop app's memory goes, per process, with the web view's processes told apart by their type.

Starts the app the way desktop_check.py does (own data folder and web view profile, password from the environment),
lets it settle, then prints one table: every process of the app and of its web view with its kind, resident set and
private (unshared) memory in MB. Resident memory counts pages two processes share twice; the private figure does not,
so it is what a user's task manager "memory" column is closest to. The extra browser flags a trial wants go in
WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS (Windows), which the web view reads at start.

  python scripts/native/app_memory.py --app src-tauri/target/release/peernexus-shell.exe [--hash '#/settings'] [--minimise]
"""
import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

import psutil

PORT = 8080
PASSWORD = "app-memory-pw"


def kind(process):
    """The role of a process: the shell, the engine, or the browser/renderer/gpu/utility process of the web view."""
    name = process.name().lower()
    if "webview2" in name or "webkit" in name or "webprocess" in name:
        try:
            line = " ".join(process.cmdline())
        except psutil.Error:
            return "webview"
        match = re.search(r"--type=([\w-]+)", line)
        if match:
            sub = re.search(r"--utility-sub-type=([\w.]+)", line)
            return match.group(1) + (f":{sub.group(1).split('.')[-1]}" if sub else "")
        return "browser"
    return name


def table(root):
    rows = []
    for process in [root] + root.children(recursive=True):
        try:
            full = process.memory_full_info()
            rows.append({"pid": process.pid, "kind": kind(process), "rss_mb": round(full.rss / 1048576, 1),
                         "private_mb": round(getattr(full, "uss", getattr(full, "private", 0)) / 1048576, 1)})
        except psutil.Error:
            pass
    return rows


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--app", required=True)
    ap.add_argument("--settle", type=int, default=25)
    ap.add_argument("--hash", default="", help="not used by the shell yet; reserved for opening a screen")
    ap.add_argument("--minimise", action="store_true", help="minimise the window (Windows) before measuring")
    ap.add_argument("--close", action="store_true", help="close the window to the tray (Windows) before measuring")
    ap.add_argument("--reopen", action="store_true", help="after closing, start the app again (it hands over to the running copy), wait, and measure")
    ap.add_argument("--out", default="")
    args = ap.parse_args()

    work = tempfile.mkdtemp(prefix="pn-mem-")
    data = os.path.join(work, "data")
    os.makedirs(data)
    with open(os.path.join(data, "config.json"), "w") as f:
        json.dump({"port": 6881, "dhtEnabled": False, "stateDirectory": os.path.join(work, "state")}, f)
    env = dict(os.environ, PEERNEXUS_PASSWORD=PASSWORD, PEERNEXUS_DATA_DIR=data, WEBVIEW2_USER_DATA_FOLDER=os.path.join(work, "webview"))
    log = open(os.path.join(work, "app.log"), "wb")
    app = subprocess.Popen([os.path.abspath(args.app)], env=env, stdout=log, stderr=subprocess.STDOUT, cwd=work)
    try:
        end = time.time() + 90
        while time.time() < end:
            try:
                urllib.request.urlopen(f"http://127.0.0.1:{PORT}/health", timeout=2).close()
                break
            except (urllib.error.URLError, OSError):
                time.sleep(0.5)
        else:
            raise SystemExit("the engine did not answer")
        time.sleep(args.settle)
        if args.close and sys.platform == "win32":
            import ctypes
            user32 = ctypes.windll.user32
            handles = []

            @ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.c_void_p, ctypes.c_void_p)
            def each_window(hwnd, _):
                pid = ctypes.c_ulong()
                user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
                if pid.value == app.pid and user32.IsWindowVisible(hwnd):
                    handles.append(hwnd)
                return True

            user32.EnumWindows(each_window, 0)
            for hwnd in handles:
                user32.PostMessageW(hwnd, 0x0010, 0, 0)  # WM_CLOSE
            time.sleep(15)
            if args.reopen:
                print("-- in the tray:")
                tray = table(psutil.Process(app.pid))
                print(f'  tray total rss {round(sum(r["rss_mb"] for r in tray), 1)}  private {round(sum(r["private_mb"] for r in tray), 1)}')
                subprocess.run([os.path.abspath(args.app)], env=env, cwd=work, timeout=30, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                time.sleep(args.settle)
                print("-- reopened:")
        if args.minimise and sys.platform == "win32":
            import ctypes
            user32 = ctypes.windll.user32
            handles = []

            @ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.c_void_p, ctypes.c_void_p)
            def each(hwnd, _):
                pid = ctypes.c_ulong()
                user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
                if pid.value == app.pid and user32.IsWindowVisible(hwnd):
                    handles.append(hwnd)
                return True

            user32.EnumWindows(each, 0)
            for hwnd in handles:
                user32.ShowWindow(hwnd, 6)  # SW_MINIMIZE
            time.sleep(15)
        rows = table(psutil.Process(app.pid))
        total = {"rss_mb": round(sum(r["rss_mb"] for r in rows), 1), "private_mb": round(sum(r["private_mb"] for r in rows), 1)}
        for r in sorted(rows, key=lambda r: -r["private_mb"]):
            print(f'{r["pid"]:>7}  {r["kind"]:<22} rss {r["rss_mb"]:>7.1f}  private {r["private_mb"]:>7.1f}')
        print(f'  total rss {total["rss_mb"]}  private {total["private_mb"]}')
        if args.out:
            with open(args.out, "w") as f:
                json.dump({"rows": rows, "total": total}, f, indent=1)
    finally:
        try:
            for child in psutil.Process(app.pid).children(recursive=True):
                child.kill()
        except psutil.Error:
            pass
        app.kill()
        log.close()
        with open(os.path.join(work, "app.log"), errors="replace") as f:
            said = f.read().strip()
        if said:
            print("the app said:", said[-1500:])


if __name__ == "__main__":
    main()
