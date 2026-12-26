#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Measure the isolated SurfaceControl probe from signaled present fences."""

import argparse
import math
import re
import statistics
from pathlib import Path


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path, help="UavfAvfPresent log from one process")
    parser.add_argument("--expected", type=int, required=True, help="Number of queued test frames")
    args = parser.parse_args()
    if args.expected < 2:
        parser.error("expected must be at least two")

    pattern = r"SurfaceControl frame=(\d+)(?: submit_ns=\d+)? latch=-?\d+ fence_signaled=([01]) present_ns=(\d+)"
    parsed = re.findall(pattern, args.log.read_text(encoding="utf-8"))
    frames = {}
    for frame, signaled, timestamp in parsed:
        frame, timestamp = int(frame), int(timestamp)
        if signaled != "1" or timestamp == 0:
            continue
        if frame in frames:
            raise SystemExit(f"Repeated frame identifier {frame}. Use one process run.")
        frames[frame] = timestamp

    # A repeated timestamp is one refresh. Count distinct display updates.
    times = sorted(set(frames.values()))
    if len(times) < 2:
        raise SystemExit(f"Only {len(times)} distinct presentations have a signaled timestamp.")
    spans = sorted((second - first) / 1_000_000 for first, second in zip(times, times[1:]))
    p95 = spans[math.ceil(0.95 * len(spans)) - 1]
    fps = (len(times) - 1) * 1_000_000_000 / (times[-1] - times[0])
    print(f"confirmed_frame_ids={len(frames)}/{args.expected} distinct_present_times={len(times)} "
          f"present_fps={fps:.2f} p50_ms={statistics.median(spans):.2f} p95_ms={p95:.2f}")
    if set(frames) != set(range(1, args.expected + 1)):
        raise SystemExit("Some queued frames lack a signaled presentation timestamp.")


if __name__ == "__main__":
    main()
