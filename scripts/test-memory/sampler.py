#!/usr/bin/env python3
"""Samples system memory and the RSS of every Java (and MySQL) process once a second.

Writes two CSV files to the output directory:
  system.csv     ts_ms, mem_total_kb, mem_available_kb, shmem_kb, swap_used_kb, tmp_used_kb
  processes.csv  ts_ms, pid, role, rss_kb, label
Runs until killed (SIGTERM/SIGINT).
"""
import os
import signal
import sys
import time

out_dir = sys.argv[1]
interval = float(sys.argv[2]) if len(sys.argv) > 2 else 1.0
tmp_dir = sys.argv[3] if len(sys.argv) > 3 else "/tmp"

stop = False


def on_signal(*_):
    global stop
    stop = True


signal.signal(signal.SIGTERM, on_signal)
signal.signal(signal.SIGINT, on_signal)


def meminfo():
    values = {}
    with open("/proc/meminfo") as f:
        for line in f:
            key, rest = line.split(":", 1)
            values[key] = int(rest.split()[0])
    return values


def role_of(cmdline):
    if "GradleDaemon" in cmdline:
        return "gradle-daemon", ""
    if "Gradle Test Executor" in cmdline:
        label = cmdline[cmdline.index("Gradle Test Executor"):].split("\0")[0]
        return "test-jvm", label
    if "GradleWorkerMain" in cmdline or "worker.org.gradle" in cmdline:
        return "gradle-worker", ""
    if "GradleWrapperMain" in cmdline or "GradleMain" in cmdline:
        return "gradle-client", ""
    if "kotlin-daemon" in cmdline.lower() or "KotlinCompileDaemon" in cmdline:
        return "kotlin-daemon", ""
    return "java-other", ""


def processes():
    for pid in os.listdir("/proc"):
        if not pid.isdigit():
            continue
        try:
            with open(f"/proc/{pid}/comm") as f:
                comm = f.read().strip()
            if comm not in ("java", "mysqld", "mariadbd") and not comm.startswith("Gradle"):
                continue
            with open(f"/proc/{pid}/cmdline", "rb") as f:
                cmdline = f.read().decode(errors="replace")
            rss = 0
            with open(f"/proc/{pid}/status") as f:
                for line in f:
                    if line.startswith("VmRSS:"):
                        rss = int(line.split()[1])
                        break
        except OSError:
            continue
        if comm in ("mysqld", "mariadbd"):
            yield pid, "mysql", rss, ""
        else:
            role, label = role_of(cmdline)
            yield pid, role, rss, label


def tmp_used_kb():
    try:
        st = os.statvfs(tmp_dir)
        return (st.f_blocks - st.f_bfree) * st.f_frsize // 1024
    except OSError:
        return -1


with open(os.path.join(out_dir, "system.csv"), "w", buffering=1) as sys_out, \
        open(os.path.join(out_dir, "processes.csv"), "w", buffering=1) as proc_out:
    sys_out.write("ts_ms,mem_total_kb,mem_available_kb,shmem_kb,swap_used_kb,tmp_used_kb\n")
    proc_out.write("ts_ms,pid,role,rss_kb,label\n")
    while not stop:
        ts = int(time.time() * 1000)
        m = meminfo()
        sys_out.write(f"{ts},{m['MemTotal']},{m['MemAvailable']},{m.get('Shmem', 0)},"
                      f"{m['SwapTotal'] - m['SwapFree']},{tmp_used_kb()}\n")
        for pid, role, rss, label in processes():
            proc_out.write(f"{ts},{pid},{role},{rss},{label}\n")
        time.sleep(interval)
