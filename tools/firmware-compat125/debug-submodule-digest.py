#!/usr/bin/env python3
"""Diagnose why an exported submodule digest differs from the recorded one."""
import io
import json
import subprocess
import sys
import tarfile
from pathlib import Path

repo = Path(sys.argv[1])
path = sys.argv[2]
commit = sys.argv[3]
data = subprocess.check_output(["git", "-C", str(repo / path), "archive", "--format=tar", commit])
import hashlib
digest = hashlib.sha256()
count = 0
kinds = {}
sizes = {}
with tarfile.open(fileobj=io.BytesIO(data)) as tar:
    for member in tar.getmembers():
        kinds[member.type] = kinds.get(member.type, 0) + 1
        if not member.isfile() or member.issym() or member.islnk():
            continue
        count += 1
        blob = tar.extractfile(member).read()
        digest.update(member.name.encode())
        digest.update(b"\0")
        digest.update(hashlib.sha256(blob).digest())
        sizes[member.name] = len(blob)
print("archive files", count, "digest", digest.hexdigest())
print("member kinds", kinds)
record = json.loads((Path(__file__).resolve().parents[2] / "firmware/edk2-baseline/submodules.json").read_text())
entry = next((e for e in record["submodules"] if e["path"] == path), None)
print("recorded", entry and (entry["files"], entry["treeSha256"]))
