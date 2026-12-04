"""Dump raw bytes around the FV header to locate the true FFS start."""
import struct
import sys
from pathlib import Path

for name in sys.argv[1:]:
    data = Path(name).read_bytes()
    base = data.find(b"_FVH") - 40
    print("=" * 70)
    print(Path(name).name, "fvBase", hex(base))
    print("header bytes:", data[base:base + 96].hex(" "))
    header_length = struct.unpack_from("<H", data, base + 48)[0]
    print("headerLength", header_length, "-> next bytes:",
          data[base + header_length:base + header_length + 32].hex(" "))
    # Extended header: u16 size, then 16-byte volume name GUID.
    ext_size = struct.unpack_from("<H", data, base + header_length)[0]
    print("extHeaderSize", ext_size)
    ffs_start = base + header_length + ext_size
    print("ffsStart", hex(ffs_start))
    print("first file guid:", data[ffs_start:ffs_start + 16].hex(" "))
    raw_size = int.from_bytes(data[ffs_start + 20:ffs_start + 23], "little")
    print("first file size", raw_size, "type", hex(data[ffs_start + 18]))
