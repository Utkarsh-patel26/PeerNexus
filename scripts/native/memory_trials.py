#!/usr/bin/env python3
"""Try web view settings one set at a time and print how much memory the app uses with each.

Windows: the web view adds what is in the environment variable WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS to the flags the
shell gives it (src-tauri/src/main.rs). Linux: WebKitGTK reads WEBKIT_* and JSC_* variables. Each trial starts the app fresh
(app_memory.py), lets it settle and reads the private memory of every process. A setting goes into main.rs only if it lowers
the total by clearly more than the noise of two runs of the same set (the first set is run twice, to show it).

  python scripts/native/memory_trials.py --app src-tauri/target/release/peernexus-shell.exe
  xvfb-run -a dbus-run-session -- python scripts/native/memory_trials.py --app src-tauri/target/release/peernexus-shell --os linux
"""
import argparse
import json
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))

TRIALS_WINDOWS = [
    ("as shipped", {}),
    ("as shipped, again", {}),
    ("no GPU at all", {"WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS": "--disable-gpu"}),
    ("network service inside the browser process", {"WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS": "--enable-features=NetworkServiceInProcess2"}),
    ("V8 with a small young generation", {"WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS": "--js-flags=--max-semi-space-size=1 --semi-space-growth-factor=1"}),
    ("V8 lite mode", {"WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS": "--js-flags=--lite-mode"}),
    ("no site isolation", {"WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS": "--disable-site-isolation-trials --disable-features=IsolateOrigins,site-per-process"}),
    ("no spare renderer, no prerender, no back-forward cache", {"WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS": "--disable-features=SpareRendererForSitePerProcess,BackForwardCache,Prerender2,PreloadingHoldback"}),
]

# WebKitGTK reads these from the environment of the process that makes the web view
TRIALS_LINUX = [
    ("as shipped", {}),
    ("as shipped, again", {}),
    ("no compositing (draw without the accelerated compositor)", {"WEBKIT_DISABLE_COMPOSITING_MODE": "1"}),
    ("no DMA-BUF renderer", {"WEBKIT_DISABLE_DMABUF_RENDERER": "1"}),
    ("software GL off, cairo only", {"WEBKIT_DISABLE_COMPOSITING_MODE": "1", "LIBGL_ALWAYS_SOFTWARE": "0", "GDK_BACKEND": "x11"}),
    ("JavaScriptCore with a small heap", {"JSC_gcMaxHeapSize": "67108864", "JSC_forceRAMSize": "268435456"}),
    ("JavaScriptCore without the optimising compilers", {"JSC_useDFGJIT": "0", "JSC_useFTLJIT": "0"}),
    ("one web process, no JIT at all", {"JSC_useJIT": "0", "WEBKIT_DISABLE_COMPOSITING_MODE": "1"}),
]


def run(app, extra, settle):
    out = os.path.join(tempfile.mkdtemp(prefix="pn-trial-"), "rows.json")
    env = dict(os.environ)
    env.update(extra)
    subprocess.run([sys.executable, os.path.join(HERE, "app_memory.py"), "--app", app, "--settle", str(settle), "--out", out],
                   env=env, check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=300)
    with open(out) as f:
        data = json.load(f)
    roles = {}
    for r in data["rows"]:
        roles[r["kind"]] = roles.get(r["kind"], 0) + r["private_mb"]
    return data["total"]["private_mb"], roles


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--app", required=True)
    ap.add_argument("--settle", type=int, default=20)
    ap.add_argument("--os", choices=["windows", "linux"], default="windows" if sys.platform == "win32" else "linux")
    args = ap.parse_args()
    trials = TRIALS_WINDOWS if args.os == "windows" else TRIALS_LINUX
    for name, extra in trials:
        try:
            total, roles = run(os.path.abspath(args.app), extra, args.settle)
        except Exception as e:  # a setting that stops the app from starting is itself a result
            print(f"{name:<58} FAILED: {e}", flush=True)
            continue
        mix = ", ".join(f"{k} {v:.0f}" for k, v in sorted(roles.items(), key=lambda kv: -kv[1])[:5])
        print(f"{name:<58} private {total:7.1f} MB   ({mix})   {extra}", flush=True)


if __name__ == "__main__":
    main()
