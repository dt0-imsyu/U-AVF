"""Compare two 128 MiB ESP prefix images at block granularity.

The FAT filesystem lives at ESP_OFFSET. Differences inside the FAT metadata
area (boot sector, FAT tables, directory entries) versus inside file clusters
are reported separately, because only the latter changes payload bytes.
"""
import argparse
import struct
from pathlib import Path

ESP_OFFSET = 1_048_576
BLOCK = 4096


def fat_layout(data: bytes):
    sector = data[ESP_OFFSET:ESP_OFFSET + 512]
    if sector[510:512] != b"\x55\xaa":
        raise SystemExit("no FAT boot signature at ESP offset")
    bytes_per_sector = struct.unpack_from("<H", sector, 11)[0]
    sectors_per_cluster = sector[13]
    reserved = struct.unpack_from("<H", sector, 14)[0]
    fat_count = sector[16]
    total_sectors = struct.unpack_from("<H", sector, 19)[0] or struct.unpack_from("<I", sector, 32)[0]
    fat_size = struct.unpack_from("<I", sector, 36)[0] or struct.unpack_from("<H", sector, 22)[0]
    return {
        "bytesPerSector": bytes_per_sector,
        "sectorsPerCluster": sectors_per_cluster,
        "reservedSectors": reserved,
        "fatCount": fat_count,
        "totalSectors": total_sectors,
        "fatSizeSectors": fat_size,
        "metadataBytes": (reserved + fat_count * fat_size) * bytes_per_sector,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("left", type=Path)
    parser.add_argument("right", type=Path)
    args = parser.parse_args()
    a = args.left.read_bytes()
    b = args.right.read_bytes()
    print(f"left={args.left.name} bytes={len(a)}")
    print(f"right={args.right.name} bytes={len(b)}")
    layout = fat_layout(a)
    print("fat=" + " ".join(f"{k}={v}" for k, v in layout.items()))
    meta_limit = ESP_OFFSET + layout["metadataBytes"]
    print(f"metadataRegion=0x{ESP_OFFSET:x}..0x{meta_limit:x}")
    blocks = min(len(a), len(b)) // BLOCK
    meta_blocks = []
    data_blocks = []
    for index in range(blocks):
        start = index * BLOCK
        if a[start:start + BLOCK] == b[start:start + BLOCK]:
            continue
        (meta_blocks if start < meta_limit else data_blocks).append(start)
    print(f"differingBlocks={len(meta_blocks) + len(data_blocks)} "
          f"metadata={len(meta_blocks)} payload={len(data_blocks)}")
    def spans(items):
        if not items:
            return "none"
        out = []
        first = prev = items[0]
        for value in items[1:]:
            if value == prev + BLOCK:
                prev = value
                continue
            out.append((first, prev + BLOCK))
            first = prev = value
        out.append((first, prev + BLOCK))
        return ", ".join(f"0x{s:x}..0x{e:x}" for s, e in out[:12]) + \
            ("" if len(out) <= 12 else f" ... (+{len(out) - 12} spans)")
    print("METADATA_SPANS " + spans(meta_blocks))
    print("PAYLOAD_SPANS  " + spans(data_blocks))


if __name__ == "__main__":
    main()
