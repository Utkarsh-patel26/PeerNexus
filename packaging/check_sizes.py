#!/usr/bin/env python3
"""Fail when an installer is bigger than its budget (docs/native/installer-budgets.json), and print every size.

  python packaging/check_sizes.py installers/ [--label linux] [--out sizes.json]

The kind of installer comes from the file name: *-setup.exe is nsis, *.msi msi, *.dmg dmg, *.deb, *.rpm, *.AppImage.
"""
import argparse
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
BUDGETS = os.path.join(os.path.dirname(HERE), "docs", "native", "installer-budgets.json")


def kind(name):
    lower = name.lower()
    if lower.endswith("-setup.exe"):
        return "nsis"
    for suffix, k in ((".msi", "msi"), (".dmg", "dmg"), (".deb", "deb"), (".rpm", "rpm"), (".appimage", "appimage")):
        if lower.endswith(suffix):
            return k
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("folder")
    ap.add_argument("--label", default="")
    ap.add_argument("--out", default="")
    args = ap.parse_args()
    with open(BUDGETS) as f:
        budgets = {k: v for k, v in json.load(f).items() if not k.startswith("_")}
    rows, failed = [], []
    for name in sorted(os.listdir(args.folder)):
        k = kind(name)
        if k is None or name.startswith("linuxdeploy"):
            continue
        mb = round(os.path.getsize(os.path.join(args.folder, name)) / 1048576, 1)
        ok = mb <= budgets[k]
        rows.append({"file": name, "kind": k, "mb": mb, "budget_mb": budgets[k], "ok": ok})
        print(f"{'ok  ' if ok else 'OVER'} {name:<48} {mb:>7.1f} MB  (budget {budgets[k]} MB)")
        if not ok:
            failed.append(name)
    if not rows:
        print("no installer found in", args.folder)
        sys.exit(1)
    if args.out:
        with open(args.out, "w") as f:
            json.dump({"label": args.label, "installers": rows}, f, indent=1)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as f:
            f.write(f"### Installer sizes ({args.label})\n\n| file | MB | budget | |\n|---|---:|---:|---|\n")
            for r in rows:
                f.write(f"| {r['file']} | {r['mb']} | {r['budget_mb']} | {'ok' if r['ok'] else '**over**'} |\n")
    if failed:
        print("over the budget:", ", ".join(failed))
        sys.exit(1)


if __name__ == "__main__":
    main()
