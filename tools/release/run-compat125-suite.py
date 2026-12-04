#!/usr/bin/env python3
"""Run every offline 1.2.5 suite and record honest per-suite status.

Each suite reports PASS/FAIL/SKIP/NOT_TESTED from its own exit code and its
prerequisite check. A suite that cannot run is NOT_TESTED, never PASS. The JSON
record is immutable (create-only) and names the exact command and duration.
Hardware, real VM boot and production Firebase are out of scope here.
"""
import argparse
import datetime as dt
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[2]


def has(command):
    return shutil.which(command) is not None


def can_import(module):
    """A suite whose runtime dependency is missing is NOT_TESTED, not failed."""
    return importlib.util.find_spec(module) is not None


def wsl_path(path):
    """Windows path to a WSL /mnt/<drive>/... path; the inverse of wslpath -w."""
    text = Path(path).resolve().as_posix()
    drive, rest = text.split(":", 1)
    return f"/mnt/{drive.lower()}{rest}"


def wsl(script, *args):
    return ["wsl.exe", "--", "python3", wsl_path(ROOT / script), *map(str, args)]


def suites(released_apk, software_candidate):
    node = "node.exe" if os.name == "nt" else "node"
    python = sys.executable
    entries = [
        ("java-host", [python, "-B", str(ROOT / "tools/release/run-java-tests.py"),
                       "--apk", str(released_apk)], released_apk.is_file()),
        ("release-overlay", [python, "-B", str(ROOT / "tools/release/test-compatibility-assets.py")], True),
        ("candidate-payload", [python, "-B",
                               str(ROOT / "tools/release/test-verify-compat125-candidate.py")], True),
        ("platform-integrity", [python, "-B", str(ROOT / "tools/release/test-platform-integrity.py")], True),
        ("probe-builder", [python, "-B", str(ROOT / "tools/compat125-runtime/test_builder.py")],
         can_import("pyfatfs")),
        ("capture-recovery", [python, "-B", str(ROOT / "tools/linux-gnome/test-capture-recovery.py")], True),
        ("firmware-policy", wsl("tools/firmware-compat125/test.py", "--sanitize"), has("wsl.exe")),
        ("firmware-host-tools", [python, "-B", str(ROOT / "tools/firmware-compat125/test-host-tools.py")], True),
        ("firmware-baseline", [python, "-B", str(ROOT / "tools/firmware-compat125/verify-baseline.py")], True),
        ("firmware-preflight", [python, "-B", str(ROOT / "tools/firmware-compat125/test-build-preflight.py")], True),
        ("firebase-migration", [python, "-B", str(ROOT / "backend/firebase/test-migration.py")], True),
        ("firebase-schema", [node, "--test", str(ROOT / "backend/firebase/test-schema.mjs")], has("node.exe")),
    ]
    if software_candidate:
        entries.append(("graphics-software-live",
                        [python, "-B", str(ROOT / "tools/compat125-graphics/test-software-live.py"),
                         "--candidate-dir", str(software_candidate)], True))
    else:
        entries.append(("graphics-software-live", [], False))
    return entries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--software-candidate", type=Path)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--allow-failure", action="store_true")
    args = parser.parse_args()
    apk = args.apk.resolve()
    software = args.software_candidate.resolve() if args.software_candidate else None
    if args.report.exists():
        raise SystemExit("Report already exists; keep the previous run immutable")
    results, failed = [], 0
    for name, command, ready in suites(apk, software):
        entry = {"suite": name, "command": command}
        if not ready:
            entry.update(status="NOT_TESTED", seconds=0,
                         reason="required tool, runtime dependency or input unavailable")
        else:
            started = time.monotonic()
            completed = subprocess.run(command, cwd=ROOT, capture_output=True, text=True,
                                       errors="replace")
            entry.update(seconds=round(time.monotonic() - started, 2),
                         exitCode=completed.returncode,
                         status="PASS" if completed.returncode == 0 else "FAIL")
            tail = [line for line in completed.stdout.splitlines() if line.strip()][-6:]
            if completed.stderr.strip():
                tail += ["stderr: " + line for line in completed.stderr.strip().splitlines()[-3:]]
            entry["tail"] = tail
            if completed.returncode:
                failed += 1
        print(f"{entry['status']:11} {name}", flush=True)
        results.append(entry)
    record = {"schema": 1, "createdAt": dt.datetime.now(dt.timezone.utc).isoformat(),
              "baselineApkSha256": None, "hardwareStatus": "NOT_TESTED",
              "productionFirebase": "NOT_TESTED", "suites": results}
    import hashlib
    digest = hashlib.sha256()
    with apk.open("rb") as stream:
        for block in iter(lambda: stream.read(8 * 1024 * 1024), b""):
            digest.update(block)
    record["baselineApkSha256"] = digest.hexdigest().upper()
    args.report.parent.mkdir(parents=True, exist_ok=True)
    with args.report.open("x", encoding="utf-8") as output:
        json.dump(record, output, indent=2)
        output.write("\n")
    print(f"SUITES_TOTAL={len(results)} FAILED={failed} "
          f"NOT_TESTED={sum(r['status'] == 'NOT_TESTED' for r in results)}")
    print("HARDWARE_STATUS=NOT_TESTED")
    return 0 if failed == 0 or args.allow_failure else 1


if __name__ == "__main__":
    raise SystemExit(main())
