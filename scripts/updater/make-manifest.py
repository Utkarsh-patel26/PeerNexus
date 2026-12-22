#!/usr/bin/env python3
"""Writes latest.json, the file the app's updater reads, from the signed update packages next to it.

  python scripts/updater/make-manifest.py <folder with the packages and their .sig files> <version> <tag> [--notes file]

A package is the installer (Windows setup .exe, Linux .AppImage) or the macOS .app.tar.gz, with <name>.sig beside it that
`tauri build` made when TAURI_SIGNING_PRIVATE_KEY was given. Prints nothing and writes nothing when there are no .sig files
(a build without the key makes no update packages). The URLs are those of the GitHub release with the tag.
"""
import datetime
import json
import os
import sys

REPO = "https://github.com/Utkarsh-patel26/PeerNexus"


def platform_of(name):
    lower = name.lower()
    if lower.endswith("-setup.exe"):
        return "windows-x86_64"
    if lower.endswith(".appimage"):
        return "linux-x86_64"
    if lower.endswith(".app.tar.gz"):
        if "aarch64" in lower or "arm64" in lower:
            return "darwin-aarch64"
        if "x86_64" in lower or "x64" in lower:
            return "darwin-x86_64"
    return None


def build(folder, version, tag, notes=""):
    platforms = {}
    for name in sorted(os.listdir(folder)):
        if not name.endswith(".sig"):
            continue
        package = name[:-4]
        platform = platform_of(package)
        if platform is None or not os.path.exists(os.path.join(folder, package)):
            continue
        with open(os.path.join(folder, name), encoding="utf-8") as signature_file:
            signature = signature_file.read().strip()
        platforms[platform] = {"signature": signature, "url": f"{REPO}/releases/download/{tag}/{package}"}
    if not platforms:
        return None
    return {
        "version": version,
        "notes": notes,
        "pub_date": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "platforms": platforms,
    }


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    notes = ""
    if "--notes" in sys.argv:
        notes = open(sys.argv[sys.argv.index("--notes") + 1], encoding="utf-8").read().strip()
        args = [a for a in args if a != sys.argv[sys.argv.index("--notes") + 1]]
    folder, version, tag = args[0], args[1].lstrip("v"), args[2]
    manifest = build(folder, version, tag, notes)
    if manifest is None:
        print("no signed update packages: no latest.json", file=sys.stderr)
        return 0
    with open(os.path.join(folder, "latest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2)
    print("latest.json for", ", ".join(manifest["platforms"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
