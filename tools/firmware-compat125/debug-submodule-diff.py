#!/usr/bin/env python3
"""Find files whose bytes differ between an exported archive and a directory."""
import hashlib
import io
import subprocess
import sys
import tarfile
from pathlib import Path

repo, relative, commit, extracted = sys.argv[1:5]
data = subprocess.check_output(["git", "-C", str(Path(repo) / relative),
                                "archive", "--format=tar", commit])
differences = []
with tarfile.open(fileobj=io.BytesIO(data)) as tar:
    for member in tar.getmembers():
        if not member.isfile() or member.issym() or member.islnk():
            continue
        expected = tar.extractfile(member).read()
        target = Path(extracted) / member.name
        if not target.is_file():
            differences.append((member.name, "missing", len(expected), 0))
            continue
        actual = target.read_bytes()
        if actual != expected:
            differences.append((member.name, "content", len(expected), len(actual)))
for item in differences[:10]:
    print(item)
print("total differences:", len(differences))
