#!/usr/bin/env python3
"""Connect the PC's OpenSSH client to an isolated U-AVF Windows guest."""

import argparse
import base64
from pathlib import Path
import subprocess
import sys


SOCKET = "localabstract:uavf_windows_qa_ssh"
HOST_ALIAS = "uavf-windows-qa"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial of the QA tablet")
    parser.add_argument("--user", required=True, help="Provisioned Windows QA account")
    parser.add_argument("--identity", required=True, type=Path, help="QA SSH private key")
    parser.add_argument("--known-hosts", required=True, type=Path, help="Pinned QA guest SSH host key")
    parser.add_argument("--timeout", type=int, default=1800, help="Wall-clock timeout in seconds")
    commands = parser.add_subparsers(dest="operation", required=True)
    commands.add_parser("shell", help="Open an interactive terminal")
    for name in ("powershell", "cmd"):
        commands.add_parser(name).add_argument("command", help="Command as a single argument")
    upload = commands.add_parser("put")
    upload.add_argument("local")
    upload.add_argument("remote")
    download = commands.add_parser("get")
    download.add_argument("remote")
    download.add_argument("local")
    args = parser.parse_args()

    if not args.identity.is_file() or not args.known_hosts.is_file():
        parser.error("The SSH identity and pre-provisioned host-key file must exist")
    if not 1 <= args.timeout <= 7200:
        parser.error("Timeout must be between 1 and 7200 seconds")
    if not args.user or any(not (c.isascii() and (c.isalnum() or c in "_.-")) for c in args.user):
        parser.error("Use a simple local Windows QA account name")

    adb = ["adb", "-s", args.serial, "forward"]
    port = subprocess.check_output([*adb, "tcp:0", SOCKET], text=True, timeout=15).strip()
    if not port.isascii() or not port.isdecimal() or not 1 <= int(port) <= 65535:
        raise RuntimeError("ADB did not return an allocated port")

    try:
        strict_options = [
            "-F", "NUL" if sys.platform == "win32" else "/dev/null",
            "-i", str(args.identity.resolve()),
            "-o", f'UserKnownHostsFile="{args.known_hosts.resolve().as_posix()}"',
            "-o", "GlobalKnownHostsFile=none",
            "-o", f"HostKeyAlias={HOST_ALIAS}",
            "-o", "StrictHostKeyChecking=yes",
            "-o", "UpdateHostKeys=no",
            "-o", "IdentitiesOnly=yes",
            "-o", "BatchMode=yes",
            "-o", "ConnectTimeout=10",
            "-o", "ServerAliveInterval=15",
            "-o", "ServerAliveCountMax=3",
        ]
        target = f"{args.user}@127.0.0.1"
        if args.operation in ("put", "get"):
            remote = f"{target}:{args.remote}"
            local = str(Path(args.local).resolve())
            paths = [local, remote] if args.operation == "put" else [remote, local]
            command = ["scp", "-P", port, *strict_options, "--", *paths]
        else:
            command = ["ssh", "-p", port, *strict_options]
            if args.operation == "shell":
                command += ["-t", target]
            else:
                remote = "cmd.exe /d /c " + args.command
                if args.operation == "powershell":
                    encoded = base64.b64encode(args.command.encode("utf-16le")).decode("ascii")
                    remote = "powershell.exe -NoProfile -NonInteractive -EncodedCommand " + encoded
                command += ["-T", target, remote]
        return subprocess.run(command, timeout=args.timeout, check=False).returncode
    finally:
        subprocess.run([*adb, "--remove", f"tcp:{port}"], timeout=15, check=False,
                       stdout=subprocess.DEVNULL)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except subprocess.TimeoutExpired:
        print("Windows QA connection timed out", file=sys.stderr)
        sys.exit(124)
    except (OSError, RuntimeError, subprocess.CalledProcessError) as error:
        print(f"Windows QA transport failed: {error}", file=sys.stderr)
        sys.exit(255)
