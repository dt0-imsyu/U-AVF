"""Show which DEBUG strings survive into the linked PrePi module."""
import subprocess
from pathlib import Path

DLL = Path("/var/tmp/uavf-compat125-build-D/Build/Compat125Windows/RELEASE_GCC5/"
           "AARCH64/ArmVirtPkg/PrePi/ArmVirtPrePiUniCoreRelocatable/DEBUG/"
           "ArmVirtPrePiUniCoreRelocatable.dll")

data = DLL.read_bytes()
print("bytes", len(data))
for probe in (b"DebugPrint", b"DebugPrintEnabled", b"MMU", b"MEM_AUDIT",
              b"Failed to enable", b"PrePi", b"FDT"):
    print(f"{probe.decode():22s} {data.find(probe)}")

# Print all readable long strings that look like a DEBUG format string.
result = subprocess.run(["strings", "-n", "12", str(DLL)], capture_output=True, text=True)
lines = [line for line in result.stdout.splitlines() if "%" in line or "=" in line]
print("--- candidate format strings:", len(lines))
for line in lines[:25]:
    print("   ", line[:100])
