#!/usr/bin/env python3
# SPDX-License-Identifier: LicenseRef-UAVF-1.0
"""Read GPU trace records from the installed Windows QA guest."""

import argparse
import json
import re
import socket
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


ENDPOINT = "localabstract:uavf_windows_qa_gpu_trace"
HEADER = re.compile(rb"(CLOCK|UMD_OFFSET|UMD|CRASH|CRASH_DROP|END) ([0-9]{1,5})\n")
EVENT_NS = {"event": "http://schemas.microsoft.com/win/2004/08/events/event"}
UMD_SHARE = re.compile(
    rb"\[([0-9]+) pid=([0-9]+) tid=([0-9]+)\] Triton: vgpu: "
    rb"export res_id=([0-9]+) share=(0x[0-9a-fA-F]+) size=([0-9]+)"
)


def records(stream, session):
    anchor = stream.readline(96).split()
    if len(anchor) != 3 or anchor[0] != b"ANDROID_TIME":
        raise ValueError("Missing Android clock anchor")
    yield {"session": session, "kind": "ANDROID_TIME", "boottime_ns": int(anchor[1]),
           "monotonic_ns": int(anchor[2]), "host_received_ns": time.monotonic_ns()}
    if stream.readline(32) != b"UAVF_GPU_TRACE 1\n":
        raise ValueError("Windows QA relay did not open the GPU trace")
    offset = None
    pending = b""
    while True:
        header = HEADER.fullmatch(stream.readline(64))
        if not header:
            raise ValueError("Missing or invalid GPU trace record")
        kind, size = header[1].decode("ascii"), int(header[2])
        if size > 4096:
            raise ValueError("Oversized GPU trace record")
        payload = stream.read(size)
        if len(payload) != size:
            raise ValueError("Incomplete GPU trace record")
        event = {"session": session, "kind": kind, "host_received_ns": time.monotonic_ns()}
        if kind == "CLOCK":
            qpc, frequency, uptime, filetime = map(int, payload.split())
            if frequency <= 0:
                raise ValueError("Invalid Windows QPC frequency")
            event.update(qpc=qpc, qpc_frequency=frequency, uptime_ms=uptime, filetime=filetime)
        elif kind == "UMD_OFFSET":
            offset = int(payload)
            pending = b""
            event["offset"] = offset
        elif kind == "UMD":
            if offset is None:
                raise ValueError("UMD data arrived before its file offset")
            event.update(offset=offset, bytes=size, text=payload.decode("utf-8", errors="replace"))
            line_offset = offset - len(pending)
            offset += size
            lines = (pending + payload).split(b"\n")
            pending = lines.pop()
            if len(pending) > 4096:
                pending = b""
            for line in lines:
                match = UMD_SHARE.match(line)
                if match:
                    tick, pid, tid, resource, share, length = match.groups()
                    yield {"session": session, "kind": "UMD_KMT_EXPORT", "offset": line_offset,
                           "host_received_ns": event["host_received_ns"], "tick_ms": int(tick),
                           "pid": int(pid), "tid": int(tid), "resource_id": int(resource),
                           "share_id": int(share, 16), "size": int(length)}
                line_offset += len(line) + 1
        elif kind == "CRASH":
            try:
                xml = ET.fromstring(payload)
            except ET.ParseError as error:
                raise ValueError("Invalid crash event XML") from error
            fields = {node.get("Name"): node.text for node in xml.findall("event:EventData/event:Data", EVENT_NS)}
            timestamp = xml.find("event:System/event:TimeCreated", EVENT_NS)
            event.update(app=fields.get("AppName"), pid=fields.get("ProcessId"),
                         module=fields.get("ModuleName"), exception=fields.get("ExceptionCode"),
                         fault_offset=fields.get("FaultingOffset"),
                         windows_utc=timestamp.get("SystemTime") if timestamp is not None else None,
                         record_id=xml.findtext("event:System/event:EventRecordID", namespaces=EVENT_NS))
        elif size:
            raise ValueError("Unexpected GPU trace footer payload")
        yield event
        if kind == "END":
            return


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial of the QA tablet")
    parser.add_argument("--seconds", type=int, default=30, choices=range(1, 3601),
                        metavar="1..3600", help="Maximum time to record to stdout as JSON Lines")
    args = parser.parse_args()
    adb = ["adb", "-s", args.serial]
    port = int(subprocess.check_output([*adb, "forward", "tcp:0", ENDPOINT], text=True, timeout=10).strip())
    deadline = time.monotonic() + args.seconds
    session = 0
    emitted = False
    try:
        while time.monotonic() < deadline:
            session += 1
            timeout = min(5, max(0.1, deadline - time.monotonic()))
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=timeout) as client:
                    with client.makefile("rb") as stream:
                        for event in records(stream, session):
                            print(json.dumps(event, ensure_ascii=True), flush=True)
                            emitted |= event["kind"] == "CLOCK"
                            if time.monotonic() >= deadline:
                                break
            except (OSError, ValueError) as error:
                print(f"QA trace session {session}: {error}", file=sys.stderr)
                time.sleep(min(1, max(0, deadline - time.monotonic())))
    finally:
        subprocess.run([*adb, "forward", "--remove", f"tcp:{port}"], check=False, timeout=10)
    return 0 if emitted else 1


if __name__ == "__main__":
    raise SystemExit(main())
