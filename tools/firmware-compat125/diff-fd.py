"""Compare two FD images: header words, first-difference regions, FV payload hash."""
import hashlib
import struct
import sys
from pathlib import Path

FD_HEADER_WORDS = 16


def regions(a: bytes, b: bytes, limit: int = 24):
    """Yield (start, end) of contiguous differing runs, capped."""
    start = None
    count = 0
    for index in range(min(len(a), len(b))):
        if a[index] != b[index]:
            if start is None:
                start = index
        elif start is not None:
            yield start, index
            count += 1
            start = None
            if count >= limit:
                return
    if start is not None:
        yield start, min(len(a), len(b))


def main():
    left, right = Path(sys.argv[1]), Path(sys.argv[2])
    a, b = left.read_bytes(), right.read_bytes()
    print(f"LEFT={left.name} bytes={len(a)}")
    print(f"RIGHT={right.name} bytes={len(b)}")
    print("LEFT_HEADER " + " ".join(f"{w:08x}" for w in struct.unpack_from("<16I", a, 0)))
    print("RIGHT_HEADER " + " ".join(f"{w:08x}" for w in struct.unpack_from("<16I", b, 0)))
    for name, data in (("LEFT", a), ("RIGHT", b)):
        magic = data.find(b"ARMd")
        print(f"{name}_ARMD_OFFSET={magic} RES5={struct.unpack_from('<I', data, magic + 4)[0]:08x}")
        print(f"{name}_PREFIX_SHA256={hashlib.sha256(data[:0x8000]).hexdigest().upper()}")
        print(f"{name}_FV_SHA256={hashlib.sha256(data[0x8000:]).hexdigest().upper()}")
    prefix_same = a[:0x8000] == b[:0x8000]
    print(f"PREFIX_IDENTICAL={prefix_same}")
    print(f"FV_IDENTICAL={a[0x8000:] == b[0x8000:]}")
    total = sum(1 for x, y in zip(a, b) if x != y)
    print(f"DIFFERING_BYTES={total}")
    print("FIRST_REGIONS:")
    for start, end in regions(a, b):
        print(f"  {start:#x}..{end:#x} ({end - start} bytes)")


if __name__ == "__main__":
    main()
