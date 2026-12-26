#!/usr/bin/env python3
# SPDX-License-Identifier: LicenseRef-UAVF-1.0
"""Collect bounded DWM and LogonUI minidumps from the Windows QA relay."""

import argparse
import hashlib
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile
import time


ENDPOINT = "localabstract:uavf_windows_qa_gpu_dumps"
PROCESSES = ((b"DWM", "dwm.exe"), (b"LOGONUI", "LogonUI.exe"))
RECORD = re.compile(rb"(DWM|LOGONUI) ([0-9]{1,10}) ([0-9]{1,8})\n")
MAX_DUMP_SIZE = 32 * 1024 * 1024


def collect(stream, output_dir):
    if stream.readline(64) != b"UAVF_GPU_DUMPS 1\n":
        raise ValueError("Windows QA relay did not open the dump channel")
    with tempfile.TemporaryDirectory(dir=output_dir) as staging:
        pending = []
        for kind, process in PROCESSES:
            line = stream.readline(64)
            if line == b"MISSING\n":
                continue
            header = RECORD.fullmatch(line)
            if not header or header[1] != kind:
                raise ValueError("Invalid GPU dump header")
            pid, size = int(header[2]), int(header[3])
            if not 0 < pid <= 0xffffffff or not 32 <= size <= MAX_DUMP_SIZE:
                raise ValueError("Invalid GPU dump PID or size")
            path = Path(staging) / f"{process}.{pid}.dmp"
            digest = hashlib.sha256()
            with path.open("xb") as dump:
                magic = stream.read(4)
                if magic != b"MDMP":
                    raise ValueError("Invalid minidump signature")
                digest.update(magic)
                dump.write(magic)
                remaining = size - 4
                while remaining:
                    data = stream.read(min(128 * 1024, remaining))
                    if not data:
                        raise ValueError("Incomplete minidump")
                    digest.update(data)
                    dump.write(data)
                    remaining -= len(data)
            pending.append((path, digest.hexdigest()))
        if stream.readline(64) != b"END\n":
            raise ValueError("GPU dump relay did not complete the transfer")
        saved = []
        for path, digest in pending:
            folder = output_dir / digest / path.name.rsplit(".", 2)[0]
            folder.mkdir(parents=True, exist_ok=True)
            destination = folder / path.name
            if not any(folder.glob("*.dmp")):
                path.replace(destination)
                saved.append(destination)
        return saved


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--seconds", type=int, default=30)
    parser.add_argument("--symbols", help="Run CDB on new dumps with this symbol path")
    parser.add_argument("--images", help="Executable search path for the matching guest binaries")
    parser.add_argument("--debugger", default="cdb.exe")
    args = parser.parse_args()
    if not 1 <= args.seconds <= 3600:
        parser.error("--seconds must be between 1 and 3600")
    args.output.mkdir(parents=True, exist_ok=True)
    adb = ["adb", "-s", args.serial]
    port = int(subprocess.check_output([*adb, "forward", "tcp:0", ENDPOINT], text=True, timeout=10).strip())
    end = time.monotonic() + args.seconds
    connected = False
    analysis_failed = False
    try:
        while time.monotonic() < end:
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=5) as client:
                    with client.makefile("rb") as stream:
                        saved = collect(stream, args.output)
                connected = True
            except (OSError, ValueError) as error:
                print(f"GPU dump transfer: {error}", file=sys.stderr)
                saved = []
            for path in saved:
                print(path, flush=True)
                if args.symbols:
                    command = [args.debugger, "-z", str(path.resolve()), "-y", args.symbols]
                    if args.images:
                        command.extend(["-i", args.images])
                    command.extend(["-c", ".reload; .ecxr; kP; !analyze -v; q"])
                    with path.with_suffix(".analysis.txt").open("w", encoding="utf-8") as report:
                        try:
                            subprocess.run(command, stdout=report, stderr=subprocess.STDOUT,
                                           check=True, timeout=90)
                        except (OSError, subprocess.SubprocessError) as error:
                            print(f"CDB failed for {path}: {error}", file=sys.stderr)
                            analysis_failed = True
            time.sleep(min(3, max(0, end - time.monotonic())))
    finally:
        subprocess.run([*adb, "forward", "--remove", f"tcp:{port}"], check=False, timeout=10)
    return 0 if connected and not analysis_failed else 1


if __name__ == "__main__":
    raise SystemExit(main())
