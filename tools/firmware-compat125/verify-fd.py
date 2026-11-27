#!/usr/bin/env python3
"""Verify the built FD artifacts using the build's own FFS inventory.

The release uses one universal ARM64 image. A second Linux-first image is built
only for A/B comparison in testing, so it is optional and never required.

Compressed firmware volumes do not contain plain module-name strings, so module
presence is read from the per-policy FFS directories that edk2 generates.
"""
import argparse
import hashlib
from pathlib import Path

UNIVERSAL = "Compat125Windows"
COMPARISON = "Compat125LinuxFirst"
COMMON = ("BdsDxe", "FdtClientDxe", "PciHostBridgeDxe", "VirtioBlk", "ArmGicDxe")
GPU_IN_UNIVERSAL = "VirtioGpuDxe"
EXPECTED_SIZE = 2 * 1024 * 1024


def ffs_modules(workspace, policy):
    ffs = workspace / "Build" / policy / "RELEASE_GCC5/FV/Ffs"
    if not ffs.is_dir():
        raise SystemExit("missing FFS inventory: " + str(ffs))
    return {entry.name for entry in ffs.iterdir()}


def describe(workspace, policy):
    fd = workspace / f"Build/{policy}/RELEASE_GCC5/FV/KVMTOOL_EFI.fd"
    if not fd.is_file():
        return None
    data = fd.read_bytes()
    return {
        "bytes": len(data),
        "sha256": hashlib.sha256(data).hexdigest().upper(),
        "names": ffs_modules(workspace, policy),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workspace", type=Path, required=True)
    parser.add_argument("--require-distinct", action="store_true",
                        help="fail unless the optional comparison image differs")
    args = parser.parse_args()
    failures = []

    universal = describe(args.workspace, UNIVERSAL)
    if universal is None:
        raise SystemExit("missing universal FD")
    if universal["bytes"] != EXPECTED_SIZE:
        failures.append(f"universal size {universal['bytes']}")
    for module in COMMON:
        if not any(module in name for name in universal["names"]):
            failures.append("universal lacks " + module)
    # The universal image keeps the virtio-gpu driver so a GPU-capable host gets
    # accelerated output. The driver only binds when the device exists, so its
    # presence does not make a GPU mandatory for boot.
    if not any(GPU_IN_UNIVERSAL in name for name in universal["names"]):
        failures.append("universal lacks " + GPU_IN_UNIVERSAL)

    print("UNIVERSAL_FD_BYTES=" + str(universal["bytes"]))
    print("UNIVERSAL_FD_SHA256=" + universal["sha256"])
    print("UNIVERSAL_FFS_MODULES=" + str(len(universal["names"])))

    comparison = describe(args.workspace, COMPARISON)
    if comparison is not None:
        print("COMPARISON_FD_BYTES=" + str(comparison["bytes"]))
        print("COMPARISON_FD_SHA256=" + comparison["sha256"])
        print("COMPARISON_FFS_MODULES=" + str(len(comparison["names"])))
        if any(GPU_IN_UNIVERSAL in name for name in comparison["names"]):
            failures.append("comparison image still embeds " + GPU_IN_UNIVERSAL)
        if (args.require_distinct and
                comparison["sha256"] == universal["sha256"]):
            failures.append("comparison image is identical to the universal one")
    elif args.require_distinct:
        failures.append("comparison image requested but not built")

    print("FD_VERIFY=" + ("FAIL" if failures else "PASS"))
    for failure in failures:
        print(failure)
    return 0 if not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
