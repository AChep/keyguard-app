#!/usr/bin/env python3
"""Averages the proxy's samples over each step of a PROXY=caddy run.

    python3 bench/proxy/steps.py bench/results/<name>
"""
import csv
import json
import sys
from pathlib import Path

run = Path(sys.argv[1])
steps = [s for s in json.loads((run / "summary.json").read_text())["steps"] if "unix_from" in s]
rows = list(csv.DictReader(open(run / "proxy" / "samples.csv")))
print(f"{'open':>7} {'relay MiB':>10} {'proxy MiB':>10} {'proxy anon':>10} {'relay cpu%':>10} {'proxy cpu%':>10}")
points = []
for step in steps:
    picked = [r for r in rows if r["unix"] and step["unix_from"] <= float(r["unix"]) <= step["unix_to"]]

    def mean(key):
        values = [float(r[key]) for r in picked if r.get(key)]
        return sum(values) / len(values) if values else float("nan")

    relay = step["relay"]
    proxy_mem = mean("cg_mem_mib")
    points.append((step["gen_open"], proxy_mem, relay.get("cg_mem_mib", float("nan"))))
    print(f"{step['gen_open']:>7} {relay.get('cg_mem_mib', float('nan')):>10.1f} {proxy_mem:>10.1f} "
          f"{mean('rss_anon_mib'):>10.1f} {relay.get('cg_cpu_pct', float('nan')):>10.1f} {mean('cg_cpu_pct'):>10.1f}")
if len(points) >= 2:
    (n0, p0, r0), (n1, p1, r1) = points[0], points[-1]
    print(f"proxy KiB per connection: {(p1 - p0) / (n1 - n0) * 1024:.1f}; relay: {(r1 - r0) / (n1 - n0) * 1024:.1f}")
