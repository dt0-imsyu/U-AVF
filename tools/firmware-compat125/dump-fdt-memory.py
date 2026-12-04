"""Show /memory and /reserved-memory facts from an FDT blob or a live guest."""
import sys
from pathlib import Path

import libfdt  # type: ignore


def main(path):
    blob = Path(path).read_bytes()
    fdt = libfdt.Fdt(blob)
    print("totalsize", fdt.totalsize())
    print("root #address-cells", fdt.address_cells())
    print("root #size-cells", fdt.size_cells())
    rsv = fdt.off_mem_rsvmap()
    print("rsvmap offset", rsv, "aligned", rsv % 8 == 0)
    try:
        base, size = fdt.get_mem_rsv(0)
        print("rsv[0] base", hex(base), "size", hex(size))
    except Exception as error:  # noqa: BLE001
        print("rsv[0] error", error)
    mem = fdt.path_offset("/memory")
    if mem >= 0:
        reg = fdt.getprop(mem, "reg")
        print("/memory reg bytes", len(reg), "=", bytes(reg).hex(" "))
        print("/memory device_type", fdt.getprop(mem, "device_type"))
    else:
        print("/memory missing", mem)
    for _, node in fdt.subnodes("/memory"):
        print("  subnode", node)


if __name__ == "__main__":
    main(sys.argv[1])
