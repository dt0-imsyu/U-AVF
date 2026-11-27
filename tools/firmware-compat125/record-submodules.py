#!/usr/bin/env python3
"""Record EDK2 submodule checkouts so the reproducible export can restore them.

`git archive` omits submodules. The build needs BaseTools/Source/C/BrotliCompress/
brotli, so the reproducible mode copies each recorded submodule from the external
work tree after export, verifying the recorded HEAD commit first.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
UPSTREAM = ROOT / "firmware/edk2-baseline"


def archive_tree_digest(directory, commit):
    """Digest the canonical commit content, not a line-ending-dirty working tree."""
    import io
    import tarfile
    data = subprocess.check_output(["git", "-C", str(directory), "archive",
                                    "--format=tar", commit])
    digest = hashlib.sha256()
    count = 0
    entries = []
    with tarfile.open(fileobj=io.BytesIO(data)) as tar:
        for member in tar.getmembers():
            # Symlinks are not regular files; the exporter cannot recreate them
            # portably on a Windows mount, so they are excluded from both sides.
            if not member.isfile() or member.issym() or member.islnk():
                continue
            entries.append((member.name, hashlib.sha256(
                tar.extractfile(member).read()).digest()))
    # Sorted order matches submodule_tree_digest; archive order is git tree order.
    for name, blob_digest in sorted(entries):
        count += 1
        digest.update(name.encode())
        digest.update(b"\0")
        digest.update(blob_digest)
    return digest.hexdigest(), count


def record(repository):
    listing = subprocess.check_output(
        ["git", "-C", str(repository), "ls-files", "-s"], text=True)
    entries = []
    for line in listing.splitlines():
        meta, path = line.split("\t", 1)
        mode, commit, _stage = meta.split()
        if mode != "160000":
            continue
        directory = Path(repository) / path
        if not directory.is_dir() or not (directory / ".git").exists():
            entries.append({"path": path, "gitlink": commit, "checkout": None,
                            "note": "not populated in the external tree"})
            continue
        head = subprocess.run(["git", "-C", str(directory), "rev-parse", "HEAD"],
                              capture_output=True, text=True)
        checkout = head.stdout.strip() if head.returncode == 0 else None
        if checkout != commit:
            raise SystemExit("submodule checkout differs from gitlink: " + path)
        digest, count = archive_tree_digest(directory, commit)
        entries.append({
            "path": path,
            "gitlink": commit,
            "checkout": checkout,
            "files": count,
            "treeSha256": digest,
            "digestSource": "git archive of the recorded commit",
        })
    return entries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repository", type=Path, required=True)
    parser.add_argument("--output", type=Path,
                        default=UPSTREAM / "submodules.json")
    args = parser.parse_args()
    if args.output.exists():
        raise SystemExit("submodule record already exists; it is immutable")
    entries = record(args.repository.resolve())
    args.output.write_text(json.dumps({"schema": 1, "submodules": entries}, indent=2) + "\n")
    for entry in entries:
        print(entry["path"], entry.get("checkout"), entry.get("files"), entry.get("dirty"))


if __name__ == "__main__":
    main()
