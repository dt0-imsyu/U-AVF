"""List FFS files inside the top-level FV of a kvmtool EDK2 flash image.

Prints GUID, type, size and offset for each file so two builds can be compared
structurally, even though the payload is compressed.
"""
import argparse
import struct
import sys
import uuid
from pathlib import Path

FV_OFFSET = 0x8000
FFS_HEADER = 24
FT = {
    0x01: "RAW", 0x02: "FREEFORM", 0x03: "SEC", 0x04: "PEI_CORE",
    0x05: "DXE_CORE", 0x06: "PEIM", 0x07: "DRIVER", 0x08: "COMBINED_PEIM_DRIVER",
    0x09: "APPLICATION", 0x0A: "SMM", 0x0B: "FIRMWARE_VOLUME_IMAGE",
    0x0C: "COMBINED_SMM_DXE", 0x0D: "SMM_CORE", 0x0E: "MM_STANDALONE",
    0x0F: "MM_CORE_STANDALONE", 0xF0: "PAD",
}


def guid_text(raw: bytes) -> str:
    return str(uuid.UUID(bytes_le=raw)).upper()


def parse(path: Path):
    data = path.read_bytes()
    base = data.find(b"_FVH") - 40
    if base < 0:
        raise SystemExit("no FV header in " + str(path))
    (length, signature, attributes, header_length, checksum, ext_offset,
     revision, _reserved) = struct.unpack_from("<Q4sIHHHBB", data, base + 32)
    if signature != b"_FVH":
        raise SystemExit("bad FV signature in " + str(path))
    print(f"fvBase={base:#x} fvLength={length} headerLength={header_length} "
          f"checksum={checksum:#06x} revision={revision}")
    cursor = base + header_length
    end = base + length
    files = []
    while cursor + FFS_HEADER <= end:
        guid = data[cursor:cursor + 16]
        ic_checksum, ftype, fattrs = struct.unpack_from("<HBB", data, cursor + 16)
        size = int.from_bytes(data[cursor + 20:cursor + 23], "little")
        # Erased flash is all ones; a PAD file also has an all-ones name but a
        # valid type/size, so only the type marks the end of the volume.
        if ftype == 0xFF or size == 0xFFFFFF:
            break
        if size < FFS_HEADER or cursor + size > end:
            print(f"  !! malformed file at {cursor:#x} size={size} type={ftype:#x}")
            break
        files.append((cursor, guid, ftype, fattrs, size))
        cursor += (size + 7) & ~7
    print(f"fileCount={len(files)} consumed={cursor - base:#x} of {length:#x}")
    for index, (offset, guid, ftype, fattrs, size) in enumerate(files):
        print(f"{index:3d} {offset:#08x} {size:8d} {FT.get(ftype, hex(ftype)):22s} "
              f"attr={fattrs:#04x} {guid_text(guid)}")
    return files


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("images", nargs="+", type=Path)
    parser.add_argument("--diff-base", type=Path,
                        help="compare GUID list of every other image against this one")
    args = parser.parse_args()
    parsed = {}
    for path in args.images:
        print("=" * 78)
        print(path.name)
        parsed[path] = parse(path)
    if args.diff_base is not None:
        base = [guid_text(f[1]) for f in parsed[args.diff_base]]
        for path, files in parsed.items():
            if path == args.diff_base:
                continue
            other = [guid_text(f[1]) for f in files]
            missing = [g for g in base if g not in other]
            extra = [g for g in other if g not in base]
            order_ok = base == other
            print("=" * 78)
            print(f"{path.name}: sameOrder={order_ok} missing={len(missing)} extra={len(extra)}")
            for guid in missing:
                print("  MISSING " + guid)
            for guid in extra:
                print("  EXTRA   " + guid)


if __name__ == "__main__":
    main()
