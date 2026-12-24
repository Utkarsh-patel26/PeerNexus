#!/usr/bin/env python3
"""Writes the version in the file VERSION (or the one given) to every place that holds one.

  python scripts/set-version.py            # from VERSION
  python scripts/set-version.py 1.0.1-rc1  # also updates VERSION
  python scripts/set-version.py --pom 1.0.1-rc1  # only pom.xml (the installers: Tauri gets its version as an option)

Places: pom.xml (the project's own version), ui/package.json and its lock file, src-tauri/tauri.conf.json,
src-tauri/Cargo.toml and the entry of the app in src-tauri/Cargo.lock. The Java test VersionSourceTest checks that they agree.
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def path(*parts):
    return os.path.join(ROOT, *parts)


def read(p):
    return open(p, encoding="utf-8", newline="").read()


def write(p, text):
    open(p, "w", encoding="utf-8", newline="").write(text)


def sub_once(text, pattern, replacement, what):
    new, count = re.subn(pattern, replacement, text, count=1, flags=re.S)
    if count != 1:
        raise SystemExit("could not find the version in " + what)
    return new


def main():
    args = sys.argv[1:]
    pom_only = args[:1] == ["--pom"]
    if pom_only:
        args = args[1:]
        if not args:
            raise SystemExit("--pom needs a version")
    if args:
        version = args[0]
    else:
        version = read(path("VERSION")).strip()
    if not re.fullmatch(r"\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?", version):
        raise SystemExit("not a version: " + version)
    if args and not pom_only:
        write(path("VERSION"), version + "\n")

    p = path("pom.xml")
    write(p, sub_once(read(p), r"(<artifactId>jtorrent-cli</artifactId>\s*<version>)[^<]+(</version>)", r"\g<1>" + version + r"\g<2>", p))

    if pom_only:
        print("version", version, "(pom.xml)")
        return

    p = path("src-tauri", "tauri.conf.json")
    write(p, sub_once(read(p), r'("version"\s*:\s*")[^"]+(")', r"\g<1>" + version + r"\g<2>", p))

    p = path("src-tauri", "Cargo.toml")
    write(p, sub_once(read(p), r'(\[package\].*?\nversion\s*=\s*")[^"]+(")', r"\g<1>" + version + r"\g<2>", p))

    p = path("src-tauri", "Cargo.lock")
    if os.path.exists(p):
        text = read(p)
        name = re.search(r'\[package\]\s*name\s*=\s*"([^"]+)"', read(path("src-tauri", "Cargo.toml"))).group(1)
        write(p, sub_once(text, r'(name = "' + re.escape(name) + r'"\r?\nversion = ")[^"]+(")', r"\g<1>" + version + r"\g<2>", p))

    p = path("ui", "package.json")
    write(p, sub_once(read(p), r'("version"\s*:\s*")[^"]+(")', r"\g<1>" + version + r"\g<2>", p))
    p = path("ui", "package-lock.json")
    if os.path.exists(p):
        data = read(p)
        data = sub_once(data, r'("version"\s*:\s*")[^"]+(")', r"\g<1>" + version + r"\g<2>", p)
        data = sub_once(data, r'(""\s*:\s*\{\s*"name"\s*:\s*"[^"]+",\s*"version"\s*:\s*")[^"]+(")', r"\g<1>" + version + r"\g<2>", p)
        write(p, data)
    print("version", version)


if __name__ == "__main__":
    main()
