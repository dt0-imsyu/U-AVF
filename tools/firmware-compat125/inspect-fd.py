#!/usr/bin/env python3
"""Compare a candidate firmware image with the released one structurally."""
import argparse
import hashlib
from pathlib import Path
import struct


def describe(path):
    data = Path(path).read_bytes()
    fv = data.find(b"_FVH")
    result = {
        "path": str(path),
        "bytes": len(data),
        "sha256": hashlib.sha256(data).hexdigest().upper(),
        "fvHeader": fv,
    }
    if fv >= 0:
        base = fv - 40
        result["fvLength"] = struct.unpack_from("<Q", data, base + 32)[0]
        result["fvGuid"] = data[base + 16:base + 32].hex()
        result["attributes"] = hex(struct.unpack_from("<I", data, base + 44)[0])
        result["headerLength"] = struct.unpack_from("<H", data, base + 48)[0]
        result["revision"] = data[base + 55]
    # The kvmtool flash header ends with "ARMd" magic near offset 0x38.
    result["armdMagic"] = data.find(b"ARMd")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("images", nargs="+", type=Path)
    args = parser.parse_args()
    for path in args.images:
        info = describe(path)
        for key, value in info.items():
            print(f"{key}={value}")
        print()


if __name__ == "__main__":
    main()
