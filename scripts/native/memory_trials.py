#!/usr/bin/env python3
"""Try web view flags one set at a time and print how much memory the app uses with each (Windows).

The flags the shell starts the web view with are in src-tauri/src/main.rs; the web view adds what is in the environment
variable WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS on top. Each trial starts the app fresh (app_memory.py), lets it settle and
reads the private memory of every process. The figures are what decides which flags go into main.rs: a flag stays only if it
lowers the total by more than the noise of two runs of the same set (the first set is run twice, to show it).

  python scripts/native/memory_trials.py --app src-tauri/target/release/peernexus-shell.exe
"""
import argparse
import json
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))

TRIALS = [
    ("as shipped", ""),
    ("as shipped, again", ""),
    ("no GPU at all", "--disable-gpu"),
    ("network service inside the browser process", "--enable-features=NetworkServiceInProcess2"),
    ("V8 with a small young generation", "--js-flags=--max-semi-space-size=1 --semi-space-growth-factor=1"),
    ("V8 lite mode", "--js-flags=--lite-mode"),
    ("no site isolation", "--disable-site-isolation-trials --disable-features=IsolateOrigins,site-per-process"),
    ("no spare renderer, no prerender, no back-forward cache", "--disable-features=SpareRendererForSitePerProcess,BackForwardCache,Prerender2,PreloadingHoldback"),
    ("small raster and tile memory", "--disable-gpu-rasterization --disable-accelerated-2d-canvas --force-device-scale-factor=1"),
    ("everything that helped by itself, together", None),
]


def run(app, flags, settle):
    out = os.path.join(tempfile.mkdtemp(prefix="pn-trial-"), "rows.json")
    env = dict(os.environ)
    if flags:
        env["WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS"] = flags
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
    args = ap.parse_args()
    results = []
    for name, flags in TRIALS:
        if flags is None:
            helped = [f for (n, f), (_, total, _) in zip(TRIALS, results) if f and total < results[0][1] - 8]
            flags = " ".join(helped)
            if not flags:
                print("\nnothing lowered the total by more than 8 MB, so there is nothing to combine")
                break
        try:
            total, roles = run(os.path.abspath(args.app), flags, args.settle)
        except Exception as e:  # a flag set that stops the app from starting is itself a result
            print(f"{name:<58} FAILED: {e}")
            results.append((name, 1e9, {}))
            continue
        results.append((name, total, roles))
        mix = ", ".join(f"{k} {v:.0f}" for k, v in sorted(roles.items(), key=lambda kv: -kv[1])[:5])
        print(f"{name:<58} private {total:7.1f} MB   ({mix})   {flags}", flush=True)


if __name__ == "__main__":
    main()
