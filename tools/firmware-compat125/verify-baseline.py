#!/usr/bin/env python3
"""Validate the recorded EDK2 baseline and submodule ledgers."""
import hashlib
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / "firmware/edk2-baseline"
hashes = json.loads((BASE / "hashes.json").read_text())
record = json.loads((BASE / "baseline.json").read_text())
submodules = json.loads((BASE / "submodules.json").read_text())

failures = []
for name, entry in hashes["files"].items():
    path = BASE / name
    if not path.is_file():
        failures.append("missing " + name)
        continue
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != entry["sha256"] or len(data) != entry["bytes"]:
        failures.append("changed " + name)

populated = [e for e in submodules["submodules"] if e.get("checkout")]
for entry in populated:
    if entry["checkout"] != entry["gitlink"]:
        failures.append("submodule checkout differs from gitlink: " + entry["path"])
    if not entry.get("treeSha256") or not entry.get("files"):
        failures.append("submodule digest missing: " + entry["path"])

print("FILES=" + str(len(hashes["files"])))
print("SUBMODULES=" + str(len(populated)) + "/" + str(len(submodules["submodules"])))
print("BASE_COMMIT=" + record["baseCommit"])
print("RESULT=" + ("FAIL" if failures else "PASS"))
for failure in failures:
    print(failure)
sys.exit(1 if failures else 0)
