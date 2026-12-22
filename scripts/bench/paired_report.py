"""Render the two PeerNexus builds from one loopback.py JSON run. Never drop failed pairs silently."""
import argparse
import json
from pathlib import Path
from statistics import median


METRICS = (
    ("connect_ms", "First connection (ms)"),
    ("handshake_ms", "First handshake (ms)"),
    ("first_verified_ms", "First verified piece (ms)"),
    *((f"verified_{n}_ms", f"{n}% verified (ms)") for n in (10, 50, 90, 100)),
    ("seconds", "End to end (s)"),
    ("mb_per_s", "Useful MiB/s"),
    ("verified_span_mib_s", "Verified interval MiB/s"),
    ("peak_1s_mib", "Peak MiB in one second"),
    ("cpu_s_per_gb", "CPU seconds/GiB"),
    ("peak_mb", "Peak RSS (MiB)"),
    ("peak_threads", "Peak threads"),
    ("peak_handles_or_fds", "Peak handles or descriptors"),
    ("payload_ratio", "Seeder payload / file size"),
)


def render(data):
    pairs = {}
    for row in data["runs"]:
        client = row["client"]
        if client not in ("peernexus", "comparison"):
            continue
        pair = pairs.setdefault(row["run"], {})
        if client in pair:
            raise ValueError(f"Repeated {client} in trial {row['run']}")
        pair[client] = row
    if not pairs:
        raise ValueError("No PeerNexus trials")
    failed = [n for n, pair in pairs.items() if len(pair) != 2 or not all(r["ok"] for r in pair.values())]
    good = [pair for n, pair in pairs.items() if n not in failed]
    noun = "seeder" if data["seeders"] == 1 else "seeders"
    lines = [f'{data["size_mb"]} MiB, {data["piece_bytes"]} bytes per piece, {data["seeders"]} {noun}. '
             f'Both outputs verified in {len(good)} of {len(pairs)} pairs.']
    if failed:
        lines.append("Failed or incomplete pairs " + ", ".join(map(str, failed)) + ".")
    lines.extend(["", "Cells show median (minimum to maximum). Change compares medians on matched trials.",
                  "", "| Metric | First build | Second build | Change | Pairs |",
                  "| --- | ---: | ---: | ---: | ---: |"])
    for field, name in METRICS:
        matched = [p for p in good if all(r.get(field) is not None for r in p.values())]
        if not matched:
            lines.append(f"| {name} | n/a | n/a | n/a | 0 |")
            continue
        cells, values = [], []
        for client in ("peernexus", "comparison"):
            samples = [p[client][field] for p in matched]
            digits = 5 if field == "payload_ratio" else 2
            values.append(median(samples))
            cells.append(f"{values[-1]:.{digits}f} ({min(samples):.{digits}f} to {max(samples):.{digits}f})")
        change = f"{100 * (values[1] / values[0] - 1):+.2f}%" if values[0] else "n/a"
        lines.append(f"| {name} | {cells[0]} | {cells[1]} | {change} | {len(matched)} |")
    return "\n".join(lines), bool(failed)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    table, incomplete = render(json.loads(args.report.read_text(encoding="utf-8")))
    print(table)
    raise SystemExit(int(incomplete))
