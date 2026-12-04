"""Explain why DEBUG() disappears from the linked PrePi module.

EDK2's BaseDebugLibSerialPort has two gates:
  DEBUG(Expression)        -> if (DebugPrintEnabled()) { ... }
  DebugPrintLevelEnabled() -> (ErrorLevel & PcdFixedDebugPrintErrorLevel) != 0

DebugPrintEnabled() reads PcdDebugPropertyMask. If that PCD is a constant in the
module's AutoGen (PCD mode = FixedAtBuild / PatchableInModule with a known
value), the compiler can fold the branch away and LTO then drops the string.
This script prints the PCD values that the PrePi build actually embeds.
"""
import re
import sys
from pathlib import Path

WS = Path(sys.argv[1] if len(sys.argv) > 1 else "/var/tmp/uavf-compat125-build-D")
PLATFORM = WS / "Build/Compat125Windows/RELEASE_GCC5/AARCH64"

names = ("PcdDebugPropertyMask", "PcdFixedDebugPrintErrorLevel",
         "PcdDebugPrintErrorLevel")

print("--- AutoGen / PCD database entries")
for out in sorted(PLATFORM.glob("*/**/OUTPUT/*.dsc")):
    pass

for pattern in ("**/DEBUG/AutoGen.h", "**/OUTPUT/AutoGen.c",
                "**/OUTPUT/Pcd*.c", "**/OUTPUT/*.txt"):
    for path in list(PLATFORM.glob(pattern))[:2000]:
        try:
            text = path.read_text(errors="replace")
        except Exception:
            continue
        for name in names:
            for match in re.finditer(re.escape(name) + r"[^,\n]*", text):
                line = match.group(0).strip()
                if "0x" in line or "=" in line:
                    print(f"{path.relative_to(PLATFORM)}\n    {line[:160]}")
                    break

print("--- global PCD database")
for path in PLATFORM.glob("**/PcdDatabase*"):
    print("   ", path)
