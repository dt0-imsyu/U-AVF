"""Compare one Heaven launch per Android logcat capture using SurfaceFlinger timestamps."""

import argparse
from datetime import datetime
from pathlib import Path
import re
import statistics


PRESENT = re.compile(r"SurfaceControl frame=(\d+) .*?present_ns=(\d+)")


def report(path, start, end):
    origin = None
    frames = {}
    with path.open(encoding="utf-8-sig", errors="replace") as log:
        for line in log:
            match = PRESENT.search(line)
            if not match and "AVF swapchain created: 1920x1200" not in line:
                continue
            stamp = datetime.strptime("2000-" + line[:18], "%Y-%m-%d %H:%M:%S.%f")
            if not match:
                if origin is not None and stamp != origin:
                    raise ValueError(f"{path}: split multiple swapchains before comparing")
                origin = stamp
                continue
            if origin is None or not start <= (stamp - origin).total_seconds() < end:
                continue
            frame, present = map(int, match.groups())
            if not present or frames.setdefault(frame, present) != present:
                raise ValueError(f"{path}: missing or conflicting timestamp at frame {frame}")

    if len(frames) < 2 or max(frames) - min(frames) + 1 != len(frames):
        raise ValueError(f"{path}: incomplete sequence, check logcat and the selected window")
    times = sorted(set(frames.values()))
    if len(times) < 2:
        raise ValueError(f"{path}: fewer than two distinct presents")
    dt = sorted((b - a) / 1e6 for a, b in zip(times, times[1:]))
    n = len(dt)
    print(f"{path.name}  {len(times)} presents in {sum(dt)/1000:.2f} s  "
          f"{1000/statistics.mean(dt):.3f} FPS  "
          f"p50/p95/p99 {dt[n//2]:.1f}/{dt[n*95//100]:.1f}/{dt[n*99//100]:.1f} ms  "
          f"1% low {1000/statistics.mean(dt[n*99//100:]):.3f} FPS  max {dt[-1]:.1f} ms")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("logs", type=Path, nargs="+")
    parser.add_argument("--start", type=float, required=True, help="seconds from swapchain creation")
    parser.add_argument("--end", type=float, required=True, help="exclusive, before exiting Heaven")
    args = parser.parse_args()
    if not 0 <= args.start < args.end:
        parser.error("Expected 0 <= start < end")
    for path in args.logs:
        report(path, args.start, args.end)
