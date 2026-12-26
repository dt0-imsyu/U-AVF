#!/usr/bin/env python3
# SPDX-License-Identifier: LicenseRef-UAVF-1.0
"""Install one signed U-AVF WDDM package through the Windows QA relay."""

import argparse
from contextlib import ExitStack
import os
from pathlib import Path
import re
import socket
import stat
import struct
import subprocess
import sys
import time


ENDPOINT = "localabstract:uavf_windows_qa_install_signed_driver"
# The guest assigns these names by index. Paths and filenames never cross the wire.
FILES = (
    "uavfgpu.inf", "uavfgpu.cat", "uavfgpu.sys", "uavfgpu_umd.dll",
    "dxvk_d3d11.dll", "dxvk_dxgi.dll", "vulkan-1.dll",
    "vulkan_malibridge.dll", "uavf_malibridge_icd.json", "uavf-vkb-relay.exe",
)
MAX_PACKAGE = 64 * 1024 * 1024
MAX_OUTPUT = 128 * 1024
RESULT = re.compile(rb"RESULT (\d{1,10}) ([01]) ([01]) (\d{1,5}) (\d{1,6}) ([01])\n")


def send_package(client, files):
    for file, size in files:
        client.sendall(struct.pack("<I", size))
        left = size
        while left:
            block = file.read(min(left, 65536))
            if not block:
                raise OSError(f"Package file changed size during upload: {file.name}")
            client.sendall(block)
            left -= len(block)
    client.sendall(b"END\n")


def read_result(header, stream):
    parsed = RESULT.fullmatch(header)
    if not parsed:
        raise ValueError("No final guest result. If the upload completed, check driver status before retrying.")
    code, exited, reboot, codepage, size, truncated = map(int, parsed.groups())
    if code > 0xFFFFFFFF or size > MAX_OUTPUT or reboot != (exited and code == 3010):
        raise ValueError("Invalid driver installation result")
    output = stream.read(size)
    if len(output) != size or stream.readline(16) != b"END\n":
        raise ValueError("Incomplete driver installation result. Check driver status before retrying.")
    if output.startswith((b"\xff\xfe", b"\xfe\xff")):
        encoding = "utf-16"
    elif b"\x00" in output[:64]:
        encoding = "utf-16-le"
    else:
        encoding = f"cp{codepage}"
    try:
        message = output.decode(encoding, errors="replace")
    except LookupError:
        message = output.decode("utf-8", errors="replace")
    if message:
        print(message.rstrip())
    if truncated:
        print("PnPUtil output truncated by the QA relay.", file=sys.stderr)
    label = "PnPUtil exit code" if exited else "QA relay error"
    print(f"{label}: {code} (0x{code:08x})")
    if exited:
        print(f"Reboot required: {'yes' if reboot else 'no'}")
    return 0 if exited and code in (0, 3010) else 1


def install(adb, files):
    port = int(subprocess.check_output([*adb, "forward", "tcp:0", ENDPOINT],
                                       text=True, timeout=10).strip())
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=10) as client:
            with client.makefile("rb") as stream:
                header = stream.readline(128)
                if header == b"UAVF_QA_DRIVER 1\n":
                    client.settimeout(60)
                    send_package(client, files)
                    client.settimeout(145)
                    header = stream.readline(128)
                return read_result(header, stream)
    finally:
        subprocess.run([*adb, "forward", "--remove", f"tcp:{port}"],
                       check=False, timeout=10, capture_output=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB device serial")
    parser.add_argument("--package", required=True, type=Path, help="Signed uavfgpu package directory")
    args = parser.parse_args()
    try:
        with ExitStack() as opened:
            files = []
            total = 0
            for name in FILES:
                path = args.package / name
                if path.is_symlink() or not path.is_file():
                    raise ValueError(f"Expected a regular package file: {path}")
                file = opened.enter_context(path.open("rb"))
                info = os.fstat(file.fileno())
                total += info.st_size
                if not stat.S_ISREG(info.st_mode) or not info.st_size or total > MAX_PACKAGE:
                    raise ValueError(f"Invalid package size at {path}")
                files.append((file, info.st_size))
            start = time.monotonic()
            try:
                return install(["adb", "-s", args.serial], files)
            finally:
                print(f"Elapsed: {time.monotonic() - start:.2f} s")
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"QA installation: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
