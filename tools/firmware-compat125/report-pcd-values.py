"""Report which PCD values the built FD actually carries.

PcdDebugPropertyMask and PcdFixedDebugPrintErrorLevel decide at runtime whether
DEBUG() reaches the UART. If the values in the image are wrong, compiled-in
strings still never print, so the binary must be checked, not the source.
"""
import struct
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import importlib.util

spec = importlib.util.spec_from_file_location(
    "cfv", Path(__file__).resolve().parent / "compare-fv-inventory.py")
cfv = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cfv)

for name in sys.argv[1:]:
    data = Path(name).read_bytes()
    nested = cfv.extract_nested(data)
    print(f"{Path(name).name} fd={len(data)} nested={len(nested)}")
    # The PCD database is a serialised blob; the masks appear as one byte in a
    # vardata record. Look for the known 0x23 / 0x2f and 0x21 single bytes near
    # the PCD database signature "PCDR" / "PcdD".
    for signature in (b"PCDR", b"PcdD"):
        index = nested.find(signature)
        print(f"  {signature.decode()} at {index}")
    print("  MEM_AUDIT", nested.find(b"MEM_AUDIT"))
