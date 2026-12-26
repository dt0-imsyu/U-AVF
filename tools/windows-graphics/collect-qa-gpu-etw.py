#!/usr/bin/env python3
# SPDX-License-Identifier: LicenseRef-UAVF-1.0
"""Record one bounded Windows QA GPU and desktop composition ETW session."""

import argparse
from contextlib import contextmanager
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile
import time


ENDPOINT = "localabstract:uavf_windows_qa_gpu_etw"
MAX_BYTES = 64 * 1024 * 1024


class InterruptedTransfer(ValueError):
    def __init__(self, message, clock):
        super().__init__(message)
        self.clock = clock


def next_header(stream):
    line = stream.readline(128)
    error = re.fullmatch(rb"ERROR ([0-9a-fA-F]{8})\n", line)
    if error:
        raise ValueError(f"Windows QA recorder error 0x{error[1].decode('ascii')}")
    return line


@contextmanager
def connect(port, wait_seconds):
    deadline = time.monotonic() + wait_seconds
    while True:
        with socket.create_connection(("127.0.0.1", port), timeout=4) as client:
            with client.makefile("rb") as stream:
                try:
                    signature = stream.readline(128)
                except OSError:
                    signature = b""
                if signature in (b"UAVF_GPU_ETW 1\n", b"UAVF_GPU_ETW 2\n"):
                    client.settimeout(65)
                    yield stream, signature == b"UAVF_GPU_ETW 2\n"
                    return
        if time.monotonic() >= deadline:
            raise ValueError("The installed Windows QA relay did not open the ETW channel")
        time.sleep(1)


def collect(stream, output, expected_clock=None):
    started = re.fullmatch(rb"CAPTURING ([0-9]{1,5}) ([0-9]{1,20}) ([0-9]{1,20})\n",
                           next_header(stream))
    if not started:
        raise ValueError("Windows QA relay did not start ETW recording")
    clock = tuple(map(int, started.groups()))
    milliseconds, qpc, frequency = clock
    if not 1 <= milliseconds <= 60000 or frequency <= 0:
        raise ValueError("Invalid Windows ETW capture clock")
    if expected_clock is not None and clock != expected_clock:
        raise ValueError("Windows QA relay returned a different ETW capture")
    print(f"CAPTURING duration_ms={milliseconds} guest_qpc={qpc} qpc_frequency={frequency}", flush=True)
    try:
        header = next_header(stream)
    except OSError as error:
        raise InterruptedTransfer("Lost Windows ETW recording header", clock) from error
    if not header:
        raise InterruptedTransfer("Lost Windows ETW recording header", clock)
    recording = re.fullmatch(rb"ETL ([0-9]{1,8})\n", header)
    if not recording or not 64 <= int(recording[1]) <= MAX_BYTES:
        raise ValueError("Invalid Windows ETW recording length")

    size = int(recording[1])
    print(f"TRANSFERRING bytes={size}", flush=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as folder:
        staged = Path(folder) / output.name
        remaining = size
        with staged.open("xb") as file:
            while remaining:
                try:
                    block = stream.read1(min(128 * 1024, remaining))
                except OSError as error:
                    raise InterruptedTransfer(
                        f"Interrupted Windows ETW recording ({size - remaining}/{size} bytes)", clock) from error
                if not block:
                    raise InterruptedTransfer(
                        f"Truncated Windows ETW recording ({size - remaining}/{size} bytes)", clock)
                file.write(block)
                remaining -= len(block)
        try:
            footer = next_header(stream)
        except OSError as error:
            raise InterruptedTransfer("Lost Windows ETW recording footer", clock) from error
        if not footer:
            raise InterruptedTransfer("Lost Windows ETW recording footer", clock)
        if footer != b"END\n":
            raise ValueError("Windows QA relay did not complete the ETW transfer")
        os.link(staged, output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--wait-seconds", type=int, default=0,
                        help="Wait for the ETW relay during guest boot")
    args = parser.parse_args()
    if not 0 <= args.wait_seconds <= 600:
        parser.error("--wait-seconds must be between 0 and 600")
    output = args.output.resolve()
    if output.suffix.lower() != ".etl" or output.exists():
        parser.error("The output must be a new .etl file")
    output.parent.mkdir(parents=True, exist_ok=True)
    adb = ["adb", "-s", args.serial]
    port = int(subprocess.check_output([*adb, "forward", "tcp:0", ENDPOINT], text=True, timeout=10).strip())
    try:
        try:
            with connect(port, args.wait_seconds) as (stream, supports_replay):
                collect(stream, output)
        except InterruptedTransfer as error:
            if not supports_replay:
                raise
            print(f"{error}. Retrying the same capture once.", file=sys.stderr)
            with connect(port, 3) as (stream, _):
                collect(stream, output, expected_clock=error.clock)
        print(output)
    except (OSError, ValueError) as error:
        print(error, file=sys.stderr)
        return 1
    finally:
        subprocess.run([*adb, "forward", "--remove", f"tcp:{port}"], check=False, timeout=10)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
