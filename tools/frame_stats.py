"""Sample Dorsal's Android frame timings without resetting the device's counters."""

import argparse
import math
import subprocess
import sys
import time


def capture(serial):
    return subprocess.run(
        ["adb", "-s", serial, "shell", "dumpsys", "gfxinfo", "dev.dorsal", "framestats"],
        stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True, timeout=15,
        encoding="utf-8", errors="replace",
    ).stdout


def frames(dump):
    """Yield completed frame timestamps (ns) and a deadline verdict, if reported."""
    columns = {}
    limit = (1 << 63) - 1  # Unfinished frame sentinel.
    for line in dump.splitlines():
        if line.strip() == "---PROFILEDATA---":
            columns = {}
            continue
        fields = line.split(",")
        if "Flags" in line:
            columns = {name.strip(): index for index, name in enumerate(fields)}
            if not {"Flags", "IntendedVsync", "FrameCompleted"} <= columns.keys():
                columns = {}
            continue
        if not columns:
            continue
        try:
            if int(fields[columns["Flags"]]) != 0:
                continue
            start = int(fields[columns["IntendedVsync"]])
            end = int(fields[columns["FrameCompleted"]])
        except (ValueError, IndexError):
            continue
        if not 0 < start < end < limit:
            continue
        try:
            deadline = int(fields[columns["FrameDeadline"]])
        except (ValueError, IndexError, KeyError):
            deadline = 0
        yield (start, end), (end > deadline if start < deadline < limit else None)


def sample(serial, count, interval, fresh):
    baseline = {key for key, _ in frames(capture(serial))} if fresh else set()
    observed = {}
    for index in range(count):
        if fresh or index:
            time.sleep(interval)
        for key, missed in frames(capture(serial)):
            if key not in baseline and (key not in observed or missed is not None):
                observed[key] = missed
    return observed


def summary(observed):
    durations = sorted(end - start for start, end in observed)
    n = len(durations)
    if not n:
        return "No eligible frames. Keep Dorsal visible and interact during sampling."
    last_start, last_end = max(observed)
    times = [f"latest {(last_end - last_start) / 1e6:.2f}"]
    for p in (50, 90, 95, 99):
        times.append(f"p{p} {durations[(p * n - 1) // 100] / 1e6:.2f}")
    known = [value for value in observed.values() if value is not None]
    misses = f"{sum(known)}/{len(known)} ({sum(known) / len(known):.1%})" if known else "unavailable"
    return f"{n} frames (ms)  " + "  ".join(times) + f"\nMissed deadlines  {misses}"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Explicitly selected ADB device serial")
    parser.add_argument("--samples", type=int, default=1, help="Number of measured captures")
    parser.add_argument("--interval", type=float, default=1, help="Seconds between captures")
    parser.add_argument("--fresh", action="store_true", help="Exclude frames present before sampling")
    args = parser.parse_args(argv)
    if not args.serial.strip() or args.serial.startswith("-") or any(c.isspace() for c in args.serial):
        parser.error("Provide one nonempty device serial")
    if args.samples < 1 or not math.isfinite(args.interval) or args.interval <= 0:
        parser.error("Samples and interval must be positive")
    try:
        observed = sample(args.serial, args.samples, args.interval, args.fresh)
    except (OSError, subprocess.SubprocessError):
        print("Capture failed. Check ADB, the selected device and USB authorization.", file=sys.stderr)
        return 2
    print(summary(observed))
    return 0 if observed else 1


if __name__ == "__main__":
    sys.exit(main())
