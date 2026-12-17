#!/usr/bin/env python3
"""Prints the CHANGELOG.md section of a version (the release notes). Without an argument: the version in VERSION.

Falls back to the "Unreleased" section when the version has none (a release candidate or a dry run), so a draft release
always has notes.
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def main():
    version = sys.argv[1] if len(sys.argv) > 1 else open(os.path.join(ROOT, "VERSION"), encoding="utf-8").read().strip()
    version = version.lstrip("v")
    base = version.split("-")[0]
    text = open(os.path.join(ROOT, "CHANGELOG.md"), encoding="utf-8").read()
    for name in (version, base, "Unreleased"):
        m = re.search(r"^## \[" + re.escape(name) + r"\][^\n]*\n(.*?)(?=^## \[|^\[[^\]]+\]: )", text, re.S | re.M)
        if m and m.group(1).strip():
            heading = "" if name == version else "(notes of " + name + ")\n\n"
            sys.stdout.reconfigure(encoding="utf-8")
            print(heading + m.group(1).strip())
            return 0
    print("No release notes for " + version, file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
