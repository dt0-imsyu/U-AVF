#!/usr/bin/env python3
"""Create a NEW isolated EDK2 workspace and apply the compat125 overlay.

Two modes:
  --baseline <dirty tree>   copy an existing working tree (legacy mode)
  --base-revision <commit>  export a clean commit from the baseline repository,
                            apply the recorded U-AVF patch, add the recorded
                            untracked sources, then overlay compat125.

Destination must not exist. No hardlinks, no source writes, no build reuse.
"""
import argparse
import hashlib
import json
import pathlib
import shutil
import subprocess
import tarfile
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
AREA = ROOT / "firmware/compat125"
UPSTREAM = ROOT / "firmware/edk2-baseline"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verified_upstream():
    """Read the recorded U-AVF baseline and verify every hash before use."""
    record = json.loads((UPSTREAM / "baseline.json").read_text(encoding="utf-8"))
    hashes = json.loads((UPSTREAM / "hashes.json").read_text(encoding="utf-8"))
    if record.get("schema") != 1 or hashes.get("schema") != 1:
        raise SystemExit("unsupported EDK2 baseline schema")
    for name, entry in hashes["files"].items():
        path = UPSTREAM / name
        if not path.is_file():
            raise SystemExit("missing EDK2 baseline input: " + name)
        data = path.read_bytes()
        if hashlib.sha256(data).hexdigest() != entry["sha256"]:
            raise SystemExit("EDK2 baseline input changed: " + name)
        if len(data) != entry["bytes"]:
            raise SystemExit("EDK2 baseline input size changed: " + name)
    return record, hashes


def export_commit(repository, commit, destination):
    """Export a clean tree from the object store; never touch the working copy."""
    if not (Path(repository) / ".git").exists():
        raise SystemExit("base repository is not a git checkout")
    resolved = subprocess.run(["git", "-C", str(repository), "rev-parse", commit],
                              capture_output=True, text=True)
    if resolved.returncode or resolved.stdout.strip() != commit:
        raise SystemExit("base revision is not an exact commit in the repository")
    with tempfile.TemporaryDirectory(prefix="uavf-edk2-export-") as temp:
        archive = Path(temp) / "tree.tar"
        with archive.open("wb") as output:
            result = subprocess.run(["git", "-C", str(repository), "archive",
                                     "--format=tar", commit], stdout=output)
            if result.returncode:
                raise SystemExit("git archive failed for the base revision")
        destination.mkdir(parents=True, exist_ok=False)
        with tarfile.open(archive) as tar:
            links = []
            for member in tar.getmembers():
                target = destination / member.name
                if not target.resolve().is_relative_to(destination.resolve()):
                    raise SystemExit("archive member escapes destination")
                if member.issym() or member.islnk():
                    # Preserve upstream tree exactly; record instead of silently
                    # materialising an unexpected link as a regular file.
                    links.append(member.name)
            tar.extractall(destination, filter="tar")
            if links:
                (destination / "compat125-archive-links.json").write_text(
                    json.dumps(sorted(links), indent=2) + "\n")


def submodule_tree_digest(directory):
    """Digest a tree using the same ordering as the archive digest.

    Sorting must use the full posix path string: sorting Path objects compares
    component tuples, where "a.txt" and "a/b.txt" order differently. That subtle
    difference made byte-identical trees look mismatched.
    """
    directory = Path(directory)
    names = sorted(p.relative_to(directory).as_posix()
                   for p in directory.rglob("*")
                   if p.is_file() and not p.is_symlink()
                   and ".git" not in p.relative_to(directory).parts)
    digest = hashlib.sha256()
    for name in names:
        digest.update(name.encode())
        digest.update(b"\0")
        digest.update(hashlib.sha256((directory / name).read_bytes()).digest())
    return digest.hexdigest(), len(names)


def copy_submodules(repository, destination):
    """git archive omits submodules; export the recorded checkout commits instead.

    A filesystem copy from a Windows mount is far too slow (tens of thousands of
    files), so each submodule is exported with `git archive` from its own object
    store. The recorded tree digest is still verified after export.
    """
    record_path = UPSTREAM / "submodules.json"
    if not record_path.is_file():
        raise SystemExit("submodule record is missing: " + str(record_path))
    record = json.loads(record_path.read_text(encoding="utf-8"))
    restored = []
    for entry in record["submodules"]:
        commit = entry.get("checkout")
        if not commit:
            continue
        source = Path(repository) / entry["path"]
        if not (source / ".git").exists() and not (source / ".git").is_file():
            raise SystemExit("submodule checkout missing: " + entry["path"])
        actual = subprocess.run(["git", "-C", str(source), "rev-parse", "HEAD"],
                                capture_output=True, text=True)
        if actual.stdout.strip() != commit:
            raise SystemExit("submodule checkout moved: " + entry["path"])
        target = destination / entry["path"]
        if target.exists() and any(target.iterdir()):
            raise SystemExit("export unexpectedly populated submodule: " + entry["path"])
        target.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="uavf-submodule-") as temp:
            archive = Path(temp) / "tree.tar"
            with archive.open("wb") as output:
                if subprocess.run(["git", "-C", str(source), "archive", "--format=tar",
                                   commit], stdout=output).returncode:
                    raise SystemExit("submodule archive failed: " + entry["path"])
            with tarfile.open(archive) as tar:
                for member in tar.getmembers():
                    resolved = (target / member.name).resolve()
                    if not resolved.is_relative_to(target.resolve()):
                        raise SystemExit("submodule member escapes destination")
                tar.extractall(target, filter="tar")
        digest, count = submodule_tree_digest(target)
        if digest != entry["treeSha256"] or count != entry["files"]:
            raise SystemExit("restored submodule mismatch: " + entry["path"])
        restored.append(entry["path"])
    (destination / "compat125-submodules.json").write_text(
        json.dumps({"restored": restored}, indent=2) + "\n")
    return restored


def apply_recorded_baseline(destination, record):
    patch = UPSTREAM / record["trackedPatch"]
    # Apply inside the exported tree so git resolves paths relative to its root.
    check = subprocess.run(["git", "apply", "--check", str(patch)],
                           cwd=destination, capture_output=True, text=True)
    if check.returncode:
        # The exported tree has no repository yet; create a throwaway index so
        # `git apply` can validate and apply without touching any real checkout.
        subprocess.run(["git", "init", "--quiet", str(destination)], check=True)
        check = subprocess.run(["git", "apply", "--check", str(patch)],
                               cwd=destination, capture_output=True, text=True)
    if check.returncode:
        raise SystemExit("recorded U-AVF patch does not apply:\n" + check.stderr)
    subprocess.run(["git", "apply", str(patch)], cwd=destination, check=True)
    untracked = UPSTREAM / record["untrackedRoot"]
    for source in sorted(untracked.rglob("*")):
        if not source.is_file():
            continue
        relative = source.relative_to(untracked)
        target = destination / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(source.read_bytes())


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--baseline", type=Path, help="existing working tree (legacy mode)")
    p.add_argument("--base-revision", help="exact commit for reproducible mode")
    p.add_argument("--destination", type=Path, required=True)
    p.add_argument("--cache", type=Path,
                   help="unbuilt prior staging copy; verify non-overlay files before copying")
    a = p.parse_args()
    if bool(a.base_revision) == bool(a.baseline):
        raise SystemExit("choose exactly one of --baseline or --base-revision")
    if a.cache and a.base_revision:
        raise SystemExit("--cache applies only to the legacy copy mode")
    if a.base_revision:
        dst = a.destination.resolve()
        if dst.exists():
            raise SystemExit("destination must be new")
        repository = Path(__import__("os").environ.get(
            "UAVF_EDK2_REPOSITORY", str(ROOT.parent / "firmware-work/edk2")))
        record, hashes = verified_upstream()
        if record["baseCommit"] != a.base_revision:
            raise SystemExit("base revision differs from the recorded baseline")
        export_commit(repository, a.base_revision, dst)
        copy_submodules(repository, dst)
        apply_recorded_baseline(dst, record)
        verified_untracked = {name for name in hashes["files"]
                              if name.startswith(record["untrackedRoot"] + "/")}
        for name in sorted(verified_untracked):
            relative = name[len(record["untrackedRoot"]) + 1:]
            if digest(dst / relative) != hashes["files"][name]["sha256"]:
                raise SystemExit("untracked source mismatch: " + relative)
        return overlay(dst, DummyManifest())
    src = a.baseline.resolve()
    dst = a.destination.resolve()
    return legacy(src, dst, a.cache)


class DummyManifest:
    """Marker: overlay reads the compat125 manifest from disk in both modes."""


def overlay(dst, _marker=None, before=None):
    """Apply the compat125 replacements and record the exact delta ledger."""
    manifest_bytes = (AREA / "manifest.json").read_bytes()
    manifest = json.loads(manifest_bytes)
    candidates = {}
    for name, entry in manifest["files"].items():
        original = dst / name
        actual = digest(original) if original.exists() else None
        if actual != entry["baseline_sha256"]:
            raise SystemExit(f"baseline hash mismatch: {name}")
        candidates[name] = (AREA / "source" / name).read_bytes()
        if hashlib.sha256(candidates[name]).hexdigest() != entry["candidate_sha256"]:
            raise SystemExit(f"candidate hash mismatch: {name}")
    if before is None:
        before = {}
        for path in dst.rglob("*"):
            if path.is_file():
                before[path.relative_to(dst).as_posix()] = digest(path)
    for name in manifest["files"]:
        target = dst / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(candidates[name])
    changed = {
        path.relative_to(dst).as_posix() for path in dst.rglob("*")
        if path.is_file() and before.get(path.relative_to(dst).as_posix()) != digest(path)
    }
    if changed != set(manifest["files"]):
        raise RuntimeError(f"unexpected source delta: {changed ^ set(manifest['files'])}")
    (dst / "compat125-stage.json").write_text(json.dumps({
        "baseline": str(dst), "manifest_sha256": hashlib.sha256(manifest_bytes).hexdigest(),
        "baseline_source_files": before, "delta_whitelist": sorted(changed)
    }, indent=2) + "\n")
    print(dst, flush=True)
    return dst


def legacy(src, dst, cache):
    if src == dst or src in dst.parents or dst in src.parents or dst.exists():
        raise SystemExit("destination must be new and outside baseline")
    manifest_bytes = (AREA / "manifest.json").read_bytes()
    manifest = json.loads(manifest_bytes)
    candidates = {}
    for name, entry in manifest["files"].items():
        original = src / name
        actual = digest(original) if original.exists() else None
        if actual != entry["baseline_sha256"]:
            raise SystemExit(f"baseline hash mismatch: {name}")
        candidates[name] = (AREA / "source" / name).read_bytes()
        if hashlib.sha256(candidates[name]).hexdigest() != entry["candidate_sha256"]:
            raise SystemExit(f"candidate hash mismatch: {name}")
    copy_src, before = src, None
    if cache:
        copy_src = cache.resolve()
        if (copy_src == dst or copy_src in dst.parents or dst in copy_src.parents or
                (copy_src / "Build").exists()):
            raise SystemExit("cache must be separate and unbuilt")
        ledger = json.loads((copy_src / "compat125-stage.json").read_text())
        if Path(ledger["baseline"]).resolve() != src:
            raise SystemExit("cache baseline does not match --baseline")
        before = ledger["baseline_source_files"]
        for name, entry in manifest["files"].items():
            if before.get(name) != entry["baseline_sha256"]:
                raise SystemExit(f"cache baseline hash mismatch: {name}")
        actual_files = set()
        for path in copy_src.rglob("*"):
            if path.is_symlink():
                raise SystemExit(f"cache symlink requires review: {path}")
            if not path.is_file():
                continue
            name = path.relative_to(copy_src).as_posix()
            if name == "compat125-stage.json":
                continue
            actual_files.add(name)
            if name not in manifest["files"] and digest(path) != before.get(name):
                raise SystemExit(f"cache non-overlay hash mismatch: {name}")
        if actual_files != set(before) | set(manifest["files"]):
            raise SystemExit("cache file set differs from recorded baseline plus overlay")
    def ignore(folder, names):
        ignored = {n for n in names if n in {
            ".git", "Build", "__pycache__", "compat125-stage.json"}}
        for name in set(names) - ignored:
            if (Path(folder) / name).is_symlink():
                raise RuntimeError(f"source symlink requires review: {folder}/{name}")
        return ignored
    shutil.copytree(copy_src, dst, ignore=ignore)
    return overlay(dst, None, before)


if __name__ == "__main__":
    main()
