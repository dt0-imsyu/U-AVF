"""Compare the nested FV of two FD images for the UART stage markers."""
import importlib.util
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("cfv", HERE / "compare-fv-inventory.py")
cfv = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cfv)

PROBES = [b"MEM_AUDIT", b"PCI:FDT_FOUND", b"PCI:PCD_FINAL", b"PSCI_AUDIT",
          b"AVF_GIC_FDT", b"PCI:RANGE", b"PCI:ECAM"]

for name in sys.argv[1:]:
    data = Path(name).read_bytes()
    nested = cfv.extract_nested(data)
    print(f"{Path(name).name} fd={len(data)} nested={len(nested)}")
    for probe in PROBES:
        print(f"   {probe.decode():16s} {nested.find(probe)}")
