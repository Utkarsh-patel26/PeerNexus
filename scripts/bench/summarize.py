#!/usr/bin/env python3
"""Turn the CSV files of scripts/bench/bench.py into one markdown table (median and range over the runs)."""
import csv
import glob
import os
import re
import statistics
import sys


def rows(path):
    with open(path, newline="") as f:
        return list(csv.DictReader(f))


def at(samples, second, key):
    """The last sample at or before a second; None if the run ended before that second (so a short run does not
    pass its last figures off as the figures of a later moment)."""
    last = None
    for row in samples:
        if float(row["t_s"]) <= second:
            last = row
    if last is None or (second < 1e8 and second - float(last["t_s"]) > 2):
        return None
    return float(last[key])


def rate_at(samples, second):
    end = at(samples, second, "bytes")
    start = at(samples, max(0, second - 10), "bytes") or 0
    if end is None:
        return None
    span = 10 if second >= 10 else second
    return (end - start) / span / 1e6


def first_peer(samples):
    for row in samples:
        if float(row["peers"]) > 0:
            return float(row["t_s"])
    return None


def fmt(values, unit="", digits=1):
    values = [v for v in values if v is not None]
    if not values:
        return "n/a"
    if len(values) == 1:
        return f"{values[0]:.{digits}f}{unit}"
    return f"{statistics.median(values):.{digits}f}{unit} ({min(values):.{digits}f}-{max(values):.{digits}f})"


def docker(path):
    if not os.path.exists(path):
        return None, None
    data = rows(path)
    if not data:
        return None, None
    mem = [float(r["mem_mb"]) for r in data]
    cpu = [float(r["cpu_pct"]) for r in data]
    return statistics.mean(cpu), max(mem)


def main():
    out = sys.argv[1]
    clients = {}
    for client in ("peernexus", "qbittorrent"):
        files = sorted(f for f in glob.glob(os.path.join(out, f"{client}-[0-9].csv")))
        if not files:
            continue
        metrics = {k: [] for k in ("first_peer", "first_piece", "p5", "p10", "p30", "p60", "r30", "r60", "r120",
                                    "total", "cpu", "rss")}
        for f in files:
            n = re.search(r"-(\d)\.csv$", f).group(1)
            samples = rows(f)
            metrics["first_peer"].append(first_peer(samples))
            for sec in (5, 10, 30, 60):
                metrics[f"p{sec}"].append(at(samples, sec, "peers"))
            for sec in (30, 60, 120):
                metrics[f"r{sec}"].append(rate_at(samples, sec))
            metrics["total"].append(at(samples, 1e9, "bytes") / 1e6)
            timeline = os.path.join(out, f"{client}-{n}-timeline.csv")
            if os.path.exists(timeline):
                piece = [float(r["ms"]) / 1000 for r in rows(timeline) if r["kind"] == "piece"]
                metrics["first_piece"].append(piece[0] if piece else None)
            else:
                marker = os.path.join(out, f"{client}-{n}-first-data.txt")
                text = open(marker).read().strip() if os.path.exists(marker) else "None"
                metrics["first_piece"].append(None if text == "None" else float(text))
            stats = os.path.join(out, f"{client}-{n}-proc.csv")
            cpu, mem = docker(stats if os.path.exists(stats) else os.path.join(out, f"{client}-{n}-docker.csv"))
            metrics["cpu"].append(cpu)
            metrics["rss"].append(mem)
        clients[client] = (len(files), metrics)
    lines = ["| Metric | " + " | ".join(f"{c} ({n} runs)" for c, (n, _) in clients.items()) + " |",
             "|---|" + "---|" * len(clients)]
    table = [("Time to first peer (s)", "first_peer", "", 1), ("Time to first piece (s)", "first_piece", "", 1),
             ("Peers at 5 s", "p5", "", 0), ("Peers at 10 s", "p10", "", 0), ("Peers at 30 s", "p30", "", 0),
             ("Peers at 60 s", "p60", "", 0), ("Rate at 30 s (MB/s, 10 s avg)", "r30", "", 2),
             ("Rate at 60 s (MB/s)", "r60", "", 2), ("Rate at 120 s (MB/s)", "r120", "", 2),
             ("Downloaded in the window (MB)", "total", "", 0), ("CPU, mean (%)", "cpu", "", 0),
             ("Memory, peak (MB)", "rss", "", 0)]
    for label, key, unit, digits in table:
        lines.append(f"| {label} | " + " | ".join(fmt(m[key], unit, digits) for _, m in clients.values()) + " |")
    text = "\n".join(lines)
    print(text)
    with open(os.path.join(out, "summary.md"), "w") as f:
        f.write(text + "\n")


if __name__ == "__main__":
    main()
