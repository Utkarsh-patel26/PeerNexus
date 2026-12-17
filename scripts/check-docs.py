#!/usr/bin/env python3
"""Checks the documentation against the repository and the program.

  python scripts/check-docs.py [--jar target/peernexus.jar]

1. Links: every relative link of every Markdown file points at a file that exists, and a #fragment at a heading that
   exists in that file (the way GitHub makes them).
2. Commands: every `java -jar .../peernexus.jar <command> ...` example in README.md names a command and flags that the
   program's own --help lists (so a renamed command or flag breaks the build), and the offline examples are RUN:
   --version, create, validate-torrent, id.
Exit status 1 with one line per problem.
"""
import glob
import os
import re
import shutil
import subprocess
import sys
import tempfile

sys.stdout.reconfigure(encoding="utf-8")
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SKIP_DIRS = {"node_modules", "target", ".git", "dist", "dist-guest", "gen", "native-out", "native-fast", "native-prof"}
problems = []


def markdown_files():
    for base, dirs, names in os.walk(ROOT):
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS and not d.startswith("tmp")]
        for name in names:
            if name.endswith(".md"):
                yield os.path.join(base, name)


def slug(heading):
    text = re.sub(r"[`*_]", "", heading.strip().lower())
    text = re.sub(r"[^\w\- ]", "", text)
    return text.replace(" ", "-")


def anchors(path):
    found = set()
    counts = {}
    in_code = False
    for line in open(path, encoding="utf-8").read().splitlines():
        if line.lstrip().startswith("```"):
            in_code = not in_code
        if in_code:
            continue
        m = re.match(r"^#{1,6}\s+(.*?)\s*#*$", line)
        if m:
            s = slug(m.group(1))
            n = counts.get(s, 0)
            counts[s] = n + 1
            found.add(s if n == 0 else f"{s}-{n}")
    return found


def check_links():
    cache = {}
    for path in markdown_files():
        rel = os.path.relpath(path, ROOT).replace("\\", "/")
        if rel.startswith("docs/prompts/"):
            continue  # the briefs for runs: they name files that do not exist yet
        text = open(path, encoding="utf-8").read()
        text = re.sub(r"```.*?```", "", text, flags=re.S)
        text = re.sub(r"`[^`\n]*`", "", text)
        for m in re.finditer(r"\[[^\]]*\]\(([^)\s]+)(?:\s+\"[^\"]*\")?\)", text):
            target = m.group(1)
            if re.match(r"^[a-z][a-z0-9+.-]*:", target) or target.startswith("#") and False:
                continue
            file_part, _, fragment = target.partition("#")
            if file_part == "":
                dest = path
            else:
                dest = os.path.normpath(os.path.join(os.path.dirname(path), file_part))
            if not os.path.exists(dest):
                problems.append(f"{rel}: the link ({target}) points at nothing")
                continue
            if fragment and dest.endswith(".md"):
                if dest not in cache:
                    cache[dest] = anchors(dest)
                if fragment.lower() not in cache[dest]:
                    problems.append(f"{rel}: the link ({target}) has no heading #{fragment}")


def help_text(jar):
    return subprocess.run(["java", "-jar", jar, "--help"], capture_output=True, text=True, timeout=120).stdout


def readme_examples():
    text = open(os.path.join(ROOT, "README.md"), encoding="utf-8").read()
    out = []
    for block in re.findall(r"```(?:bash|sh|shell)?\n(.*?)```", text, flags=re.S):
        joined = re.sub(r"\\\n\s*", " ", block)
        for line in joined.splitlines():
            line = line.strip()
            if re.match(r"^(\$ )?java -jar \S*peernexus\.jar\b", line):
                out.append(re.sub(r"^(\$ )?java -jar \S*peernexus\.jar\s*", "", line))
    return out


def check_commands(jar):
    helptext = help_text(jar)
    if "Usage:" not in helptext:
        problems.append("the program printed no usage text for --help")
        return 0
    examples = readme_examples()
    words = set(re.findall(r"^\s{2}([a-z][a-z-]*(?: (?:create|join|say|leave|announce|dump))?)", helptext, re.M))
    commands = {w.split()[0] for w in words} | {"serve", "headless"}
    for example in examples:
        parts = re.findall(r"""(?:"[^"]*"|'[^']*'|\S)+""", example)
        if not parts:
            continue
        first = parts[0]
        if first.startswith("-"):
            flags = [p for p in parts if p.startswith("-")]
        else:
            if first not in commands:
                problems.append(f"README example `{example[:70]}`: the program has no command `{first}`")
                continue
            flags = [p for p in parts[1:] if p.startswith("-")]
        for flag in flags:
            flag = flag.split("=")[0]
            if flag in ("-f", "-v") or flag in helptext:
                continue
            problems.append(f"README example `{example[:70]}`: --help does not list {flag}")
    return len(examples)


def run_offline_examples(jar):
    work = tempfile.mkdtemp(prefix="pn-docs-")
    try:
        os.makedirs(os.path.join(work, "my-files"))
        open(os.path.join(work, "my-files", "a.txt"), "w").write("hello " * 1000)

        def run(*args):
            return subprocess.run(["java", "-jar", jar, *args], capture_output=True, text=True, cwd=work, timeout=120)

        r = run("--version")
        if r.returncode != 0 or not r.stdout.startswith("PeerNexus"):
            problems.append(f"`--version` printed {r.stdout!r}")
        r = run("create", "./my-files", "output.torrent")  # the README's minimal example
        if r.returncode != 0 or not os.path.exists(os.path.join(work, "output.torrent")):
            problems.append(f"README `create ./my-files output.torrent` failed: {r.stdout[-200:]} {r.stderr[-200:]}")
            return
        r = run("create", "./my-files", "output.torrent", "-f")  # the README's overwrite example
        if r.returncode != 0:
            problems.append(f"README `create ... -f` failed: {r.stderr[-200:]}")
        r = run("validate-torrent", "output.torrent")
        if r.returncode != 0 or "a.txt" not in r.stdout + r.stderr:
            problems.append(f"README `validate-torrent output.torrent` failed or does not name the file: {r.stdout[-200:]}")
        env_dir = os.path.join(work, "data")
        os.makedirs(env_dir)
        r = run("id")
        if r.returncode != 0:
            problems.append(f"`id` failed: {r.stderr[-200:]}")
    finally:
        shutil.rmtree(work, ignore_errors=True)


def main():
    jar = os.path.join(ROOT, "target", "peernexus.jar")
    if "--jar" in sys.argv:
        jar = os.path.abspath(sys.argv[sys.argv.index("--jar") + 1])
    check_links()
    count = 0
    if os.path.exists(jar):
        count = check_commands(jar)
        run_offline_examples(jar)
    else:
        problems.append(f"{jar} does not exist: build it first (mvn package)")
    for p in problems:
        print("PROBLEM " + p)
    print(f"{len(problems)} problem(s); {count} README command examples checked against --help")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
