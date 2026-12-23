#!/usr/bin/env python3
"""Summarises a profile-tests.sh run: which test classes and tests used the most memory,
and what the whole machine looked like at its busiest moment.

Usage: report.py <run dir> [top N]
Writes <run dir>/report.txt (also printed) and <run dir>/classes.csv, <run dir>/tests.csv.
"""
import bisect
import csv
import glob
import os
import sys
from collections import defaultdict

run_dir = sys.argv[1]
top_n = int(sys.argv[2]) if len(sys.argv) > 2 else 25
lines = []


def out(text=""):
    lines.append(text)


def mb(kb):
    try:
        kb = float(kb)
    except (TypeError, ValueError):
        return "-"
    if kb < 0:
        return "-"
    return f"{kb / 1024:,.0f}"


def num(row, key):
    try:
        return float(row.get(key) or -1)
    except ValueError:
        return -1


def short(name, width=70):
    return name if len(name) <= width else "…" + name[-(width - 1):]


# ---- Listener rows -----------------------------------------------------------------------
classes, tests = [], []
for path in glob.glob(os.path.join(run_dir, "listener", "jvm-*.csv")):
    with open(path, newline="") as f:
        for row in csv.DictReader(f):
            (classes if row["kind"] == "CLASS" else tests).append(row)

for row in classes + tests:
    row["rss_growth_kb"] = num(row, "rss_peak_kb") - num(row, "rss_start_kb")
    row["rss_kept_kb"] = num(row, "rss_end_kb") - num(row, "rss_start_kb")
    start, end = num(row, "tmp_free_start_kb"), num(row, "tmp_free_end_kb")
    row["tmp_left_kb"] = start - end if start >= 0 and end >= 0 else -1
    row["secs"] = (num(row, "end_ms") - num(row, "start_ms")) / 1000

# ---- Sampler rows ------------------------------------------------------------------------
system = []
sys_path = os.path.join(run_dir, "system.csv")
if os.path.exists(sys_path):
    with open(sys_path, newline="") as f:
        system = [{k: int(v) for k, v in r.items()} for r in csv.DictReader(f)]
procs_by_ts = defaultdict(list)
proc_path = os.path.join(run_dir, "processes.csv")
if os.path.exists(proc_path):
    with open(proc_path, newline="") as f:
        for r in csv.DictReader(f):
            procs_by_ts[int(r["ts_ms"])].append(r)

# Peak /tmp use while each class ran, above what /tmp held when it started (only clear-cut when
# one test JVM runs at a time).
if system:
    times = [s["ts_ms"] for s in system]
    for row in classes:
        lo = bisect.bisect_left(times, num(row, "start_ms"))
        hi = bisect.bisect_right(times, num(row, "end_ms"))
        window = system[max(lo - 1, 0):max(hi, lo)]
        if window:
            base = window[0]["tmp_used_kb"]
            row["tmp_peak_growth_kb"] = max(s["tmp_used_kb"] for s in window) - base
            row["sys_used_peak_kb"] = max(s["mem_total_kb"] - s["mem_available_kb"] for s in window)
        else:
            row["tmp_peak_growth_kb"] = -1
            row["sys_used_peak_kb"] = -1

out(f"Test memory profile: {run_dir}")
out(f"{len(classes)} test classes, {len(tests)} tests, "
    f"{len({r['pid'] for r in classes})} test JVMs")
failed = [r for r in classes if r["result"] != "SUCCESSFUL"]
if failed:
    out(f"{len(failed)} test classes did not succeed (see classes.csv, column result)")
out()

# ---- Whole machine -----------------------------------------------------------------------
if system:
    peak = max(system, key=lambda s: s["mem_total_kb"] - s["mem_available_kb"])
    used = peak["mem_total_kb"] - peak["mem_available_kb"]
    out("== Whole machine ==")
    out(f"RAM {mb(peak['mem_total_kb'])} MB. Peak in use {mb(used)} MB "
        f"({100 * used / peak['mem_total_kb']:.0f}%), "
        f"{(peak['ts_ms'] - system[0]['ts_ms']) / 1000:,.0f}s into the run")
    out(f"Peak tmpfs/shared memory (Shmem) {mb(max(s['shmem_kb'] for s in system))} MB, "
        f"peak used in the temp dir {mb(max(s['tmp_used_kb'] for s in system))} MB, "
        f"peak swap {mb(max(s['swap_used_kb'] for s in system))} MB")
    procs = procs_by_ts.get(peak["ts_ms"], [])
    by_role = defaultdict(lambda: [0, 0])
    for p in procs:
        by_role[p["role"]][0] += 1
        by_role[p["role"]][1] += int(p["rss_kb"])
    out("At that moment:")
    for role, (count, rss) in sorted(by_role.items(), key=lambda kv: -kv[1][1]):
        out(f"  {role:<14} {count:>3} processes  {mb(rss):>8} MB RSS")
    out(f"  {'Shmem/tmpfs':<14} {'':>3}             {mb(peak['shmem_kb']):>8} MB")
    running = [r for r in classes
               if num(r, "start_ms") <= peak["ts_ms"] <= num(r, "end_ms")]
    rss_by_pid = {p["pid"]: int(p["rss_kb"]) for p in procs}
    if running:
        out("  Test classes running then (JVM RSS MB, class):")
        for r in sorted(running, key=lambda r: -rss_by_pid.get(r["pid"], 0)):
            out(f"    {mb(rss_by_pid.get(r['pid'], 0)):>7}  {r['class']}")
    test_jvm_peak = max(
        (sum(int(p["rss_kb"]) for p in ps if p["role"] == "test-jvm"), ts)
        for ts, ps in procs_by_ts.items()) if procs_by_ts else (0, 0)
    concurrent = max((sum(1 for p in ps if p["role"] == "test-jvm")
                      for ps in procs_by_ts.values()), default=0)
    out(f"Most test JVMs at once: {concurrent}. "
        f"Peak RSS of all test JVMs together: {mb(test_jvm_peak[0])} MB")
    out()


def table(title, rows, key, columns, note=None):
    rows = [r for r in rows if num(r, key) > 0]
    rows.sort(key=lambda r: -num(r, key))
    out(f"== {title} ==")
    if note:
        out(note)
    header = "".join(f"{c[0]:>10}" for c in columns)
    out(f"{header}  test")
    for r in rows[:top_n]:
        cells = "".join(f"{c[1](r):>10}" for c in columns)
        name = r["class"] if r["kind"] == "CLASS" else f"{r['class']}.{r['test']}"
        out(f"{cells}  {short(name, 90)}")
    out()


cols_rss = [
    ("peak MB", lambda r: mb(r["rss_peak_kb"])),
    ("+peak MB", lambda r: mb(r["rss_growth_kb"])),
    ("kept MB", lambda r: mb(r["rss_kept_kb"])),
    ("heap MB", lambda r: mb(r["heap_peak_kb"])),
    ("direct MB", lambda r: mb(r["direct_kb"])),
    ("secs", lambda r: f"{r['secs']:,.0f}"),
]
table("Test classes by peak JVM RSS", classes, "rss_peak_kb", cols_rss,
      "Peak resident memory of the JVM while the class ran (includes what earlier classes in "
      "the same JVM left behind, unless run with one class per JVM).")
table("Test classes by RSS growth while running", classes, "rss_growth_kb", cols_rss,
      "How far RSS rose above where it was when the class started.")
table("Test classes by heap still in use after a GC at the end", classes, "heap_after_gc_kb", [
    ("live MB", lambda r: mb(r["heap_after_gc_kb"])),
    ("peak MB", lambda r: mb(r["heap_peak_kb"])),
    ("secs", lambda r: f"{r['secs']:,.0f}"),
], "Heap the class left reachable: statics, caches or leaks that later classes in the JVM carry.")
table("Test classes by direct + mapped buffer memory at the end", classes, "direct_kb", [
    ("direct MB", lambda r: mb(r["direct_kb"])),
    ("mapped MB", lambda r: mb(r["mapped_kb"])),
    ("anon MB", lambda r: mb(r["rss_anon_end_kb"])),
    ("file MB", lambda r: mb(r["rss_file_end_kb"])),
    ("shmem MB", lambda r: mb(r["rss_shmem_end_kb"])),
])
table("Test classes by temp dir space left behind", classes, "tmp_left_kb", [
    ("left MB", lambda r: mb(r["tmp_left_kb"])),
    ("peak+ MB", lambda r: mb(r.get("tmp_peak_growth_kb", -1))),
    ("secs", lambda r: f"{r['secs']:,.0f}"),
], "Temp dir free space lost between the start and end of the class. On a tmpfs /tmp this "
   "is RAM. Only exact when one test JVM runs at a time.")
if any(num(r, "tmp_peak_growth_kb") > 0 for r in classes):
    table("Test classes by peak temp dir use while running", classes, "tmp_peak_growth_kb", [
        ("peak+ MB", lambda r: mb(r["tmp_peak_growth_kb"])),
        ("left MB", lambda r: mb(r["tmp_left_kb"])),
        ("secs", lambda r: f"{r['secs']:,.0f}"),
    ], "Only exact when one test JVM runs at a time.")
if any(num(r, "nmt_committed_kb") > 0 for r in classes):
    table("Test classes by native memory (NMT committed)", classes, "nmt_committed_kb", [
        ("NMT MB", lambda r: mb(r["nmt_committed_kb"])),
        ("RSS MB", lambda r: mb(r["rss_end_kb"])),
    ])
    out("NMT categories (KB) of the top 10:")
    for r in sorted(classes, key=lambda r: -num(r, "nmt_committed_kb"))[:10]:
        out(f"  {r['class']}: {r['nmt']}")
    out()
table("Tests by RSS growth while running", tests, "rss_growth_kb", cols_rss[:5])

# ---- Per JVM accumulation ----------------------------------------------------------------
jvms = defaultdict(list)
for r in classes:
    jvms[r["pid"]].append(r)
if jvms and max(len(v) for v in jvms.values()) > 1:
    out("== Test JVMs by high-water mark RSS ==")
    out("A JVM's RSS rarely shrinks, so a JVM that runs many classes keeps its highest use.")
    out(f"{'HWM MB':>10}{'classes':>10}  first class .. last class")
    ranked = sorted(jvms.items(), key=lambda kv: -max(num(r, "hwm_kb") for r in kv[1]))
    for pid, rows in ranked[:top_n]:
        rows.sort(key=lambda r: num(r, "start_ms"))
        out(f"{mb(max(num(r, 'hwm_kb') for r in rows)):>10}{len(rows):>10}  "
            f"{short(rows[0]['class'], 50)} .. {short(rows[-1]['class'], 50)}")
    out()


def write_csv(path, rows):
    if not rows:
        return
    keys = list(rows[0].keys())
    with open(path, "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=keys, extrasaction="ignore")
        w.writeheader()
        w.writerows(rows)


write_csv(os.path.join(run_dir, "classes.csv"), classes)
write_csv(os.path.join(run_dir, "tests.csv"), tests)
text = "\n".join(lines)
with open(os.path.join(run_dir, "report.txt"), "w") as f:
    f.write(text + "\n")
print(text)
