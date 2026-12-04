#!/usr/bin/env python3
"""Create reviewable source replacements and exact-baseline unified patches.

Never writes to --baseline. Output is restricted to firmware/compat125.
Run once to capture a baseline; later runs require its recorded source hashes.
"""
import argparse
import difflib
import hashlib
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
AREA = ROOT / "firmware/compat125"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--refresh-only", action="store_true",
                        help="Refresh review patches from verified existing replacements without regenerating source")
    args = parser.parse_args()
    baseline = args.baseline.resolve()
    if baseline == AREA or AREA in baseline.parents:
        raise SystemExit("baseline must be external read-only source")
    manifest = AREA / "manifest.json"
    # Check the complete recorded baseline BEFORE replacing any staged files.
    if manifest.exists():
        for name, entry in json.loads(manifest.read_text())["files"].items():
            original = baseline / name
            actual = sha(original.read_bytes()) if original.is_file() else None
            if actual != entry["baseline_sha256"]:
                raise SystemExit(f"baseline drift: {name}")
    if args.refresh_only:
        if not manifest.is_file():
            raise SystemExit("refresh requires an existing manifest")
        entries = json.loads(manifest.read_text())["files"]
        # Validate all candidates before writing any review artifacts.
        for name, entry in entries.items():
            candidate = AREA / "source" / name
            if sha(candidate.read_bytes()) != entry["candidate_sha256"]:
                raise SystemExit(f"candidate drift: {name}")
        patches = AREA / "patches"
        patches.mkdir(exist_ok=True)
        for name in entries:
            original = baseline / name
            before = original.read_text().replace("\r\n", "\n") if original.exists() else ""
            after = (AREA / "source" / name).read_text()
            diff = "".join(difflib.unified_diff(
                before.splitlines(True), after.splitlines(True),
                fromfile="a/" + name, tofile="b/" + name))
            (patches / (name.replace("/", "__") + ".patch")).write_text(diff, newline="\n")
        print(f"PATCH_REFRESH=PASS FILES={len(entries)} SOURCE_WRITES=0")
        return
    files = {}

    def read(path):
        data = (baseline / path).read_bytes()
        files[path] = {"baseline_sha256": sha(data)}
        return data.decode().replace("\r\n", "\n")

    def write(path, text):
        dst = AREA / "source" / path
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_text(text, encoding="utf-8", newline="\n")

    path = "EmbeddedPkg/Drivers/FdtClientDxe/FdtClientDxe.c"
    text = read(path)
    begin = text.index("    // Android's crosvm emits")
    end = text.index("    //\n    // A 'compatible'", begin)
    text = text[:begin] + text[end:]
    begin = text.index("    for (Compatible = Type;")
    end = text.index("\n  }\n\n  return EFI_NOT_FOUND;", begin)
    text = text[:begin] + """    {
    BOOLEAN Matched = FALSE;
    for (Compatible = Type; Compatible < Type + Len;) {
      CONST CHAR8 *End;
      for (End = Compatible; End < Type + Len && *End != '\\0'; End++) {
      }
      if (End == Type + Len) {
        return EFI_PROTOCOL_ERROR;
      }
      if (AsciiStrCmp (CompatibleString, Compatible) == 0) {
        Matched = TRUE;
      }
      Compatible = End + 1;
    }
    if (Matched) {
      *Node = Next;
      return EFI_SUCCESS;
    }
    }""" + text[end:]
    text = text.replace(
        '(Len >= 5) && (AsciiStrCmp (NodeStatus, "okay") == 0)',
        '(Len == 5) && (NodeStatus[4] == 0) && (AsciiStrCmp (NodeStatus, "okay") == 0)')
    text = text.replace(
        '(Len >= 3) && (AsciiStrCmp (NodeStatus, "ok") == 0)',
        '(Len == 3) && (NodeStatus[2] == 0) && (AsciiStrCmp (NodeStatus, "ok") == 0)')
    text = text.replace(
        "  return EFI_NOT_FOUND;\n}\n\nSTATIC\nEFI_STATUS\nEFIAPI\nFindCompatibleNode (",
        "  return Next == -FDT_ERR_NOTFOUND ? EFI_NOT_FOUND : EFI_PROTOCOL_ERROR;\n"
        "}\n\nSTATIC\nEFI_STATUS\nEFIAPI\nFindCompatibleNode (")
    begin = text.index("  EFI_STATUS  Status;", text.index("FindCompatibleNodeReg ("))
    end = text.index("\n}\n", begin)
    text = text[:begin] + """  EFI_STATUS Status;
  INT32 Node, Parent, A, S;
  Status = FindCompatibleNode (This, CompatibleString, &Node);
  if (EFI_ERROR (Status)) {
    return Status;
  }
  Parent = fdt_parent_offset (mDeviceTreeBase, Node);
  if (Parent < 0) {
    return EFI_PROTOCOL_ERROR;
  }
  // Nested PCI host CPU addresses require parent-bus ranges translation.
  // This platform does not implement it; never interpret them as physical.
  if (Parent != 0 &&
      (AsciiStrCmp (CompatibleString, "pci-host-cam-generic") == 0 ||
       AsciiStrCmp (CompatibleString, "pci-host-ecam-generic") == 0)) {
    return EFI_UNSUPPORTED;
  }
  A = fdt_address_cells (mDeviceTreeBase, Parent);
  S = fdt_size_cells (mDeviceTreeBase, Parent);
  if (A < 1 || A > 2 || S < 1 || S > 2) {
    return EFI_PROTOCOL_ERROR;
  }
  Status = GetNodeProperty (This, Node, "reg", Reg, RegSize);
  if (EFI_ERROR (Status)) {
    return Status;
  }
  if (*RegSize == 0 || (*RegSize % ((A + S) * 4)) != 0) {
    return EFI_PROTOCOL_ERROR;
  }
  *AddressCells = (UINTN)A;
  *SizeCells = (UINTN)S;
  return EFI_SUCCESS;""" + text[end:]
    write(path, text)

    path = "OvmfPkg/Library/BaseCachingPciExpressLib/PciExpressLib.c"
    text = read(path)
    text = text.replace("#include <Base.h>", "#include <Uefi.h>")
    text = text.replace("#include <Library/PcdLib.h>", """#include <Library/PcdLib.h>
#include <Library/UefiBootServicesTableLib.h>
#include <Library/Compat125Fdt.h>""")
    begin = text.index("STATIC UINT64  mPciExpressBaseAddress;")
    end = text.index("\n/**\n  Gets the base address", begin)
    text = text[:begin] + """STATIC C125_CONFIG mConfig;
STATIC BOOLEAN mConfigValid;

STATIC BOOLEAN
C125AccessValid (UINTN Address, UINT32 Width)
{
  C125_U64 Physical;
  return mConfigValid && (Address & ~(UINTN)0x0fffffff) == 0 &&
    C125ConfigAddress (&mConfig, (UINT32)(Address >> 20),
      (UINT32)((Address >> 15) & 31), (UINT32)((Address >> 12) & 7),
      (UINT32)(Address & 0xfff), Width, &Physical);
}

STATIC UINTN
GetAvfPciCamAddress (UINTN Address)
{
  C125_U64 Physical = 0;
  C125ConfigAddress (&mConfig, (UINT32)(Address >> 20),
    (UINT32)((Address >> 15) & 31), (UINT32)((Address >> 12) & 7),
    (UINT32)(Address & 0xfff), 1, &Physical);
  return (UINTN)Physical;
}

RETURN_STATUS EFIAPI
PciExpressLibInitialize (VOID)
{
  FDT_CLIENT_PROTOCOL *Fdt;
  C125_MAP Map;
  EFI_STATUS Status;
  mConfigValid = FALSE;
  Status = gBS->LocateProtocol (&gFdtClientProtocolGuid, NULL, (VOID **)&Fdt);
  if (EFI_ERROR (Status)) {
    return Status;
  }
  Status = C125ReadHost (Fdt, &mConfig, &Map);
  if (EFI_ERROR (Status) ||
      PcdGet64 (PcdPciExpressBaseAddress) != mConfig.Base) {
    return EFI_PROTOCOL_ERROR;
  }
  mConfigValid = TRUE;
  return RETURN_SUCCESS;
}
""" + text[end:]
    text = text.replace("mPciExpressBaseAddress", "mConfig.Base")
    # Every scalar accessor fails without issuing MMIO, even in RELEASE.
    pattern = r"(PciExpress(?:Read|Write|Or|And|AndThenOr|BitFieldRead|BitFieldWrite|BitFieldOr|BitFieldAnd|BitFieldAndThenOr)(8|16|32)\\s*\\([^{}]*?\\)\\s*\\{)"
    # Raw regex above intentionally authored as plain source; normalize escapes.
    pattern = pattern.replace("\\\\", "\\")
    def guard(match):
        bits = int(match[2])
        return match[1] + f"""
  if (!C125AccessValid (Address, {bits // 8})) {{
    return (UINT{bits})MAX_UINT{bits};
  }}
"""
    text, count = re.subn(pattern, guard, text)
    if count != 30:
        raise SystemExit(f"accessor baseline drift: expected 30, got {count}")
    # Buffers must not cross the function/configuration-register boundary.
    for name in ("PciExpressReadBuffer", "PciExpressWriteBuffer"):
        begin = text.index(name + " (")
        brace = text.index("{", begin)
        # Keep declarations before statements for EDK2 style.
        pos = text.index("  ASSERT_INVALID_PCI_ADDRESS", brace)
        text = text[:pos] + """  if (!C125AccessValid (StartAddress, 1) ||
      Size > (mConfig.Kind == C125_CAM ? 256U : 4096U) -
             (StartAddress & 0xfff)) {
    return 0;
  }
""" + text[pos:]
    write(path, text)

    path = "OvmfPkg/Library/BaseCachingPciExpressLib/BaseCachingPciExpressLib.inf"
    text = read(path).replace("  MdePkg/MdePkg.dec", """  MdePkg/MdePkg.dec
  EmbeddedPkg/EmbeddedPkg.dec
  OvmfPkg/OvmfPkg.dec""")
    text = text.replace("  PciPcdProducerLib", "  UefiBootServicesTableLib\n  PciPcdProducerLib")
    text += "\n[Protocols]\n  gFdtClientProtocolGuid\n"
    write(path, text)

    path = "OvmfPkg/Fdt/FdtPciPcdProducerLib/FdtPciPcdProducerLib.inf"
    text = read(path)
    if "OvmfPkg/OvmfPkg.dec" not in text:
        text = text.replace("  MdePkg/MdePkg.dec", "  MdePkg/MdePkg.dec\n  OvmfPkg/OvmfPkg.dec")
    write(path, text)

    path = "ArmVirtPkg/Library/ArmVirtPciHostBridgeUtilityLib/ArmVirtPciHostBridgeUtilityLib.c"
    text = read(path)
    begin = text.index("  mRootBridge.Io.Base")
    end = text.index("\n\n", begin)
    text = text[:begin] + """  mRootBridge.Bus.Translation = 0;
  mRootBridge.Io = *Io;
  mRootBridge.Mem = *Mem;
  mRootBridge.MemAbove4G = *MemAbove4G;
  mRootBridge.PMem = *PMem;
  mRootBridge.PMemAbove4G = *PMemAbove4G;""" + text[end:]
    write(path, text)

    # ModuleEntryPoint.S is unchanged from the baseline and is not an overlay.

    # This platform overrides the access library for PciBus, PciHostBridge,
    # and VirtioPciDevice. Keep these overrides and all non-compat policy.
    path = "ArmPkg/Library/PlatformBootManagerLib/PlatformBootManagerLib.inf"
    text = read(path)
    if "SerialPortLib" not in text:
        # The U-AVF PlatformBm.c prints diagnostic UART markers with
        # SerialPortWrite(); without the library class the BdsDxe link fails.
        # The DSC already resolves SerialPortLib for DXE_DRIVER, so only the
        # declaration is missing. No stub and no diagnostic removal.
        text = text.replace("  PrintLib\n", "  PrintLib\n  SerialPortLib\n")
        if "SerialPortLib" not in text:
            raise SystemExit("cannot add SerialPortLib to PlatformBootManagerLib.inf")
        write(path, text)

    path = "ArmVirtPkg/KvmtoolPlatformDxe/KvmtoolPlatformDxe.c"
    text = read(path)
    diagnostic = text.index("//\n// Ubuntu/FDT diagnostic build only.")
    text = text[:diagnostic] + text[text.index("/** Decide", diagnostic):]
    text = text.replace("Decide if the firmware should expose ACPI tables or Device Tree and\n    install the appropriate protocol interface.",
                        "Publish the hardware description protocols for this platform.")
    start = text.index("  if (!KVMTOOL_UBUNTU_DIAGNOSTIC_FORCE_DEVICE_TREE")
    end = text.index("\n  // Expose the Device Tree.", start)
    text = text[:start] + """  if (!PcdGetBool (PcdForceNoAcpi)) {
    // Windows uses ACPI. The Ubuntu compatibility guest boots with acpi=off
    // and needs the FDT configuration table from FdtClientDxe.
    return gBS->InstallMultipleProtocolInterfaces (
                  &ImageHandle,
                  &gEdkiiPlatformHasAcpiGuid,
                  NULL,
                  &gEdkiiPlatformHasDeviceTreeGuid,
                  NULL,
                  NULL
                  );
  }
""" + text[end:]
    write(path, text)

    path = "ArmPkg/Library/PlatformBootManagerLib/PlatformBm.c"
    text = read(path)
    start = text.index("\nPlatformBootManagerAfterConsole (")
    marker = "  if (!EFI_ERROR (Status)) {\n    Status = AvfEmitGopKeyframe ("
    index = text.index(marker, start)
    text = text[:index] + text[index:].replace(marker,
        "  // Serial GOP samples are for diagnostic firmware builds only.\n"
        "  if (FALSE && !EFI_ERROR (Status)) {\n    Status = AvfEmitGopKeyframe (", 1)
    text = text.replace("  AvfWaitForSerialEscape (GraphicsOutput);",
                        "  if (FALSE) {\n    AvfWaitForSerialEscape (GraphicsOutput);\n  }", 1)
    write(path, text)

    for header in ("Compat125.h", "Compat125Fdt.h"):
        write("OvmfPkg/Include/Library/" + header, (AREA / "include" / header).read_text())

    # Read replacement-file baseline bytes too, then emit exact hash/diff ledger.
    patches = AREA / "patches"
    patches.mkdir(exist_ok=True)
    for candidate in sorted((AREA / "source").rglob("*")):
        if not candidate.is_file():
            continue
        path = candidate.relative_to(AREA / "source").as_posix()
        if path not in files:
            if (baseline / path).is_file():
                read(path)
            else:
                files[path] = {"baseline_sha256": None}
        original = ((baseline / path).read_text().replace("\r\n", "\n")
                    if (baseline / path).exists() else "")
        result = candidate.read_text()
        files[path]["candidate_sha256"] = sha(candidate.read_bytes())
        diff = "".join(difflib.unified_diff(
            original.splitlines(True), result.splitlines(True),
            fromfile="a/" + path, tofile="b/" + path))
        (patches / (path.replace("/", "__") + ".patch")).write_text(diff, newline="\n")
    manifest = AREA / "manifest.json"
    if manifest.exists():
        old = json.loads(manifest.read_text())["files"]
        for path, item in files.items():
            if path in old and old[path]["baseline_sha256"] != item["baseline_sha256"]:
                raise SystemExit(f"baseline drift: {path}")
        # Additions are allowed (a new deliberately staged replacement) but
        # removals would silently drop coverage, so they fail closed.
        removed = set(old) - set(files)
        if removed:
            raise SystemExit(f"whitelisted files removed: {sorted(removed)}")
        added = sorted(set(files) - set(old))
        if added:
            print("Added replacements: " + ", ".join(added))
    manifest.write_text(json.dumps({
        "schema": 1,
        "baseline_apk_sha256": "a2d177f49a91b8ba767445ebfc2de8d905c848dc657593b8c0894fe0cabe6c63",
        "architecture": "AARCH64",
        "files": files,
    }, indent=2) + "\n")
    print(f"Prepared {len(files)} whitelisted files in {AREA}")


if __name__ == "__main__":
    main()
