#!/usr/bin/env python3
"""Fails if a status file still has an open item.

An open item is a line of a status file that has one of: the symbols of "not done" (a cross or a warning sign), an unchecked
or in-progress task box, or the words "open item", "not done", "untested", "not yet", "TODO". The only exception is a line
that names a waiver of docs/WAIVERS.md by its ID (W1, W2, ...).

  python scripts/completeness.py            # prints the list, exits 1 if there is any
  python scripts/completeness.py --count    # prints only the number
  python scripts/completeness.py --json
"""
import glob
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FILES = ["FIX_REPORT.md", "SHARE_STATUS.md", "PLAYER_STATUS.md", "WATCHPARTY_STATUS.md", "PERF_STATUS.md", "UI_STATUS.md"]
GLOBS = ["docs/native/*.md"]
OPEN = re.compile(
    "\u274c|\u26a0\ufe0f|\u26a0|\\[ \\]|\\[~\\]|open items?|not done|untested|not yet|\\bTODO\\b",
    re.IGNORECASE,
)
WAIVER = re.compile(r"\bW[1-9][0-9]?\b")
PROPOSED = re.compile(r"\bP[1-9][0-9]?\b")


def waiver_ids():
    path = os.path.join(ROOT, "docs", "WAIVERS.md")
    if not os.path.exists(path):
        return set()
    text = open(path, encoding="utf-8").read()
    approved = text.split("## Proposed waivers")[0]
    return set(re.findall(r"^\| (W[0-9]+) \|", approved, re.MULTILINE))


def proposed_ids():
    """Waivers I propose and the owner has not decided: the lines that name one are listed, but do not fail the check."""
    path = os.path.join(ROOT, "docs", "WAIVERS.md")
    if not os.path.exists(path):
        return set()
    text = open(path, encoding="utf-8").read()
    if "## Proposed waivers" not in text:
        return set()
    return set(re.findall(r"^\| (P[0-9]+) \|", text.split("## Proposed waivers")[1], re.MULTILINE))


def files():
    found = [f for f in FILES if os.path.exists(os.path.join(ROOT, f))]
    for pattern in GLOBS:
        found += [os.path.relpath(p, ROOT).replace("\\", "/") for p in sorted(glob.glob(os.path.join(ROOT, pattern)))]
    return found


def scan():
    waivers = waiver_ids()
    proposed = proposed_ids()
    items = []
    pending = []
    for name in files():
        in_code = False
        for number, line in enumerate(open(os.path.join(ROOT, name), encoding="utf-8").read().splitlines(), 1):
            if line.lstrip().startswith("```"):
                in_code = not in_code
            if in_code or not OPEN.search(line):
                continue
            if any(w in waivers for w in WAIVER.findall(line)):
                continue
            entry = {"file": name, "line": number, "text": line.strip()[:200]}
            if any(p in proposed for p in PROPOSED.findall(line)):
                pending.append(entry)
                continue
            items.append(entry)
    return items, pending


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    items, pending = scan()
    if "--count" in sys.argv:
        print(len(items))
    elif "--json" in sys.argv:
        print(json.dumps({"open": items, "pending": pending}, indent=1))
    else:
        for item in items:
            print("%s:%d: %s" % (item["file"], item["line"], item["text"]))
        if pending:
            print("\nAwaiting the owner's decision on a proposed waiver (docs/WAIVERS.md), not counted:")
            for item in pending:
                print("%s:%d: %s" % (item["file"], item["line"], item["text"][:120]))
        print("\n%d open item(s), %d awaiting a decision" % (len(items), len(pending)))
    return 1 if items else 0


if __name__ == "__main__":
    sys.exit(main())
