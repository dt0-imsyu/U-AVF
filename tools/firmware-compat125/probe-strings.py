"""Check whether a built object or FD contains a DEBUG() string."""
import sys
from pathlib import Path

for name in sys.argv[1:]:
    data = Path(name).read_bytes()
    print(f"{Path(name).name} bytes={len(data)}")
    for probe in (b"MEM_AUDIT", b"fdt_dram", b"PCI:FDT_FOUND", b"PSCI_AUDIT"):
        print(f"  {probe.decode():14s} {data.find(probe)}")
