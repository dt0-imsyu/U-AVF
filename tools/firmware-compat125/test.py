#!/usr/bin/env python3
"""Compile the firmware's actual C policy and optional EDK2 integration fixtures.

No source writes. All compiler output goes to a new temporary directory.
Requires a native C compiler; --edk2 also uses its read-only headers and libfdt.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shlex
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
AREA = ROOT / "firmware/compat125"


def check_module_declarations(edk2, area):
    """A module must declare every library class whose symbol it calls.

    The staged ArmPkg PlatformBm.c calls SerialPortWrite(); without SerialPortLib
    in the INF, BdsDxe fails at link time. The firmware build caught this, so the
    same rule is enforced offline against the staged replacement.
    """
    import re
    staged = area / "source/ArmPkg/Library/PlatformBootManagerLib/PlatformBootManagerLib.inf"
    source = area / "source/ArmPkg/Library/PlatformBootManagerLib/PlatformBm.c"
    if not staged.is_file():
        raise SystemExit("staged PlatformBootManagerLib.inf is missing")
    if not source.is_file():
        # The .c stays at baseline in this overlay; use the external tree copy.
        source = edk2 / "ArmPkg/Library/PlatformBootManagerLib/PlatformBm.c"
    text = source.read_text(encoding="utf-8", errors="replace")
    inf = staged.read_text(encoding="utf-8", errors="replace")
    libraries = {
        "SerialPortLib": "SerialPortWrite",
        "UefiBootServicesTableLib": "gBS",
    }
    sections = {}
    current = None
    for line in inf.splitlines():
        stripped = line.strip()
        if stripped.startswith("[") and stripped.endswith("]"):
            current = stripped
            sections.setdefault(current, set())
        elif current and stripped and not stripped.startswith("#"):
            sections[current].add(stripped)
    declared = sections.get("[LibraryClasses]", set())
    missing = []
    for library, symbol in libraries.items():
        if re.search(r"\b" + re.escape(symbol) + r"\b", text) and library not in declared:
            missing.append(library)
    if missing:
        raise SystemExit("module calls undeclared library classes: " + ", ".join(missing))
    print("PASS module declarations: " + staged.name)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--edk2", type=Path)
    p.add_argument("--sanitize", action="store_true")
    a = p.parse_args()
    manifest = json.loads((AREA / "manifest.json").read_text())
    for name, entry in manifest["files"].items():
        if hashlib.sha256((AREA / "source" / name).read_bytes()).hexdigest() != \
                entry["candidate_sha256"]:
            raise SystemExit(f"stale candidate manifest: {name}")
    for name in ("Compat125.h", "Compat125Fdt.h"):
        if (AREA / "include" / name).read_bytes() != \
                (AREA / "source/OvmfPkg/Include/Library" / name).read_bytes():
            raise SystemExit(f"stale mirrored header: {name}")
    cc = shlex.split(os.environ.get("CC", "cc"))
    flags = ["-std=c11", "-Wall", "-Wextra", "-Werror", "-g"]
    if a.sanitize:
        flags += ["-fsanitize=address,undefined", "-fno-omit-frame-pointer"]
    with tempfile.TemporaryDirectory(prefix="uavf-compat125-test-") as tmp:
        out = Path(tmp)

        def run(name, args):
            exe = out / name
            command = cc + flags + args + ["-o", str(exe)]
            print(shlex.join(command), flush=True)
            subprocess.run(command, check=True)
            subprocess.run([str(exe)], check=True)

        run("policy", [str(AREA / "tests/policy.c"), "-Wpedantic"])
        if a.edk2:
            edk = a.edk2.resolve()
            lib = edk / "EmbeddedPkg/Library/FdtLib"
            # Compile the platform's actual EmbeddedPkg FdtLib with
            # upstream's native endian/libc adapter, not replacement policy.
            (out / "libfdt_env.h").write_bytes(
                (edk / "MdePkg/Library/BaseFdtLib/libfdt/libfdt/libfdt_env.h").read_bytes())
            includes = [
                out, lib, AREA / "source/OvmfPkg/Include",
                edk / "MdePkg/Include", edk / "MdePkg/Include/X64",
                edk / "MdeModulePkg/Include",
                edk / "EmbeddedPkg/Include", edk / "OvmfPkg/Include",
                edk / "ArmVirtPkg/Include",
            ]
            native = [
                "-D_DEFAULT_SOURCE", "-DMDEPKG_NDEBUG", "-fshort-wchar",
                "-ffunction-sections", "-fdata-sections",
                "-Wno-unused-parameter", "-Wno-unused-variable",
                *[f"-I{x}" for x in includes],
            ]
            # Compile this translation unit independently. integration.c supplies
            # Uefi.h globally and can otherwise hide a missing production include.
            subprocess.run(cc + flags + native + [
                "-D_PCD_GET_MODE_64_PcdPciExpressBaseAddress=0ULL",
                "-c", str(AREA / "source/OvmfPkg/Library/BaseCachingPciExpressLib/PciExpressLib.c"),
                "-o", str(out / "pci-standalone.o")], check=True)
            check_module_declarations(a.edk2, AREA)
            objects = []
            for source in sorted(lib.glob("*.c")):
                if source.name == "fdt_strtoul.c":  # use native libc strtoul
                    continue
                obj = out / (source.stem + ".o")
                # Baseline libfdt has signedness warnings; do not suppress
                # them for our staged production modules or test fixtures.
                subprocess.run(cc + flags + native + [
                    "-Wno-sign-compare", "-c", str(source), "-o", str(obj)], check=True)
                objects.append(str(obj))
            run("integration", [
                *native, "-Wl,--gc-sections",
                str(AREA / "tests/integration.c"),
                *objects,
            ])
    print("PASS candidate hashes and mirrored production headers")


if __name__ == "__main__":
    main()
