"""Compare the module inventory inside the compressed DXE firmware volume.

The top-level FV only holds PAD/SEC/FV_IMAGE. The modules live inside the
FV_IMAGE file's LZMA-compressed GUIDed section, so a plain string search cannot
see them. This extracts the nested FV and lists every FFS file.
"""
import argparse
import hashlib
import lzma
import struct
import sys
import uuid
from pathlib import Path

LZMA_GUID = "ee4e5898-3914-4259-9d6e-dc7bd79403cf"
SECTION_GUID_DEFINED = 0x02
FFS_HEADER = 24


def fv_base(data):
    index = data.find(b"_FVH")
    return index - 40 if index >= 0 else -1


def fv_checksum_ok(data, base):
    header_length = struct.unpack_from("<H", data, base + 0x30)[0]
    total = 0
    for offset in range(0, header_length, 2):
        total += struct.unpack_from("<H", data, base + offset)[0]
    return (total & 0xFFFF) == 0


def iter_ffs(data, start, end):
    cursor = start
    while cursor + FFS_HEADER <= end:
        guid = data[cursor:cursor + 16]
        ic, ftype, fattrs = struct.unpack_from("<HBB", data, cursor + 16)
        size = int.from_bytes(data[cursor + 20:cursor + 23], "little")
        if ftype == 0xFF or size == 0xFFFFFF:
            return
        if size < FFS_HEADER or cursor + size > end:
            return
        yield cursor, guid, ftype, size
        cursor += (size + 7) & ~7


def iter_sections(data, start, end):
    cursor = start
    while cursor + 4 <= end:
        size = int.from_bytes(data[cursor:cursor + 3], "little")
        stype = data[cursor + 3]
        if size < 4 or cursor + size > end:
            return
        yield cursor, stype, size
        cursor += (size + 3) & ~3


def extract_nested(data):
    base = fv_base(data)
    if base < 0:
        raise SystemExit("no FV header")
    header_length = struct.unpack_from("<H", data, base + 0x30)[0]
    fv_length = struct.unpack_from("<Q", data, base + 0x20)[0]
    end = base + fv_length
    for offset, guid, ftype, size in iter_ffs(data, base + header_length, end):
        if ftype != 0x0B:          # EFI_FV_FILETYPE_FIRMWARE_VOLUME_IMAGE
            continue
        for sec_off, stype, sec_size in iter_sections(data, offset + FFS_HEADER,
                                                      offset + size):
            if stype != SECTION_GUID_DEFINED:
                continue
            sec_guid = str(uuid.UUID(bytes_le=data[sec_off + 4:sec_off + 20]))
            data_offset = struct.unpack_from("<H", data, sec_off + 20)[0]
            if sec_guid != LZMA_GUID:
                continue
            payload = data[sec_off + data_offset:sec_off + sec_size]
            for mode in (lzma.FORMAT_ALONE, lzma.FORMAT_AUTO):
                try:
                    return lzma.decompress(payload, format=mode)
                except lzma.LZMAError:
                    continue
            try:
                # NO compression? fall back to the raw section body.
                return payload
            except Exception:  # noqa: BLE001
                pass
    raise SystemExit("no LZMA FV image found")


def inventory(nested):
    base = fv_base(nested)
    if base < 0:
        raise SystemExit("nested blob is not an FV")
    header_length = struct.unpack_from("<H", nested, base + 0x30)[0]
    fv_length = struct.unpack_from("<Q", nested, base + 0x20)[0]
    files = []
    for offset, guid, ftype, size in iter_ffs(nested, base + header_length, base + fv_length):
        text = str(uuid.UUID(bytes_le=guid)).upper()
        # The FFS UI section carries the module name; read it when present.
        name = ffs_ui_name(nested, offset, size)
        files.append((text, ftype, size, name))
    return files


def ffs_ui_name(blob, offset, size):
    for sec_off, stype, sec_size in iter_sections(blob, offset + FFS_HEADER, offset + size):
        if stype != 0x15:          # EFI_SECTION_USER_INTERFACE
            continue
        raw = blob[sec_off + 4:sec_off + sec_size]
        try:
            return raw.decode("utf-16-le").split("\x00")[0]
        except UnicodeDecodeError:
            return ""
    return ""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("left", type=Path)
    parser.add_argument("right", type=Path)
    args = parser.parse_args()

    loaded = {}
    for path in (args.left, args.right):
        data = path.read_bytes()
        base = fv_base(data)
        ok = fv_checksum_ok(data, base)
        nested = extract_nested(data)
        files = inventory(nested)
        loaded[path] = files
        print(f"{path.name}: fvChecksum={'OK' if ok else 'BAD'} "
              f"nestedBytes={len(nested)} modules={len(files)}")

    left = {f[3] or f[0]: f for f in loaded[args.left]}
    right = {f[3] or f[0]: f for f in loaded[args.right]}
    missing = sorted(set(left) - set(right))
    extra = sorted(set(right) - set(left))
    print(f"MISSING_IN_RIGHT={len(missing)} EXTRA_IN_RIGHT={len(extra)}")
    for name in missing:
        print("  MISSING " + name)
    for name in extra:
        print("  EXTRA   " + name)
    return 0 if not missing else 1


if __name__ == "__main__":
    sys.exit(main())
