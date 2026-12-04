"""Locate FDT blobs inside a raw image and list ESP files."""
import struct
import sys
from pathlib import Path

from pyfatfs.PyFatFS import PyFatFS

FDT_MAGIC = b"\xd0\x0d\xfe\xed"
ESP_OFFSET = 1_048_576

path = Path(sys.argv[1])
data = path.read_bytes()
print("image", path.name, "bytes", len(data))
offset = 0
found = []
while True:
    index = data.find(FDT_MAGIC, offset)
    if index < 0:
        break
    if index + 40 <= len(data):
        total, off_struct, off_strings, off_rsv, version, last_comp, boot_cpuid, size_strings, size_struct = \
            struct.unpack_from(">9I", data, index + 4)
        if 0x100 < total < 4 * 1024 * 1024 and off_struct < total and off_strings < total:
            found.append((index, total, off_rsv, size_struct, size_strings, version, last_comp))
    offset = index + 4
print("fdtCandidates", len(found))
for entry in found[:10]:
    print(f"  off=0x{entry[0]:x} totalsize={entry[1]} rsvOff={entry[2]} "
          f"struct={entry[3]} strings={entry[4]} version={entry[5]} lastComp={entry[6]}")

with PyFatFS(str(path), offset=ESP_OFFSET, read_only=True) as fs:
    for name in sorted(fs.walk.files("/")):
        info = fs.getinfo(name)
        print(f"ESP {info.size:10d} {name}")
