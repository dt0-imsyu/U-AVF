"""Extract the released QEMU_EFI.fd from the baseline probe image for comparison."""
import hashlib
import sys
from pathlib import Path

from pyfatfs.PyFatFS import PyFatFS

source = Path(sys.argv[1])
target = Path(sys.argv[2])
with PyFatFS(str(source), offset=1048576, read_only=True) as fs:
    data = fs.readbytes("/EFI/EDK2/QEMU_EFI.fd")
    components = {name: hashlib.sha256(fs.readbytes(name)).hexdigest().upper()
                  for name in ("/CASPER/VMLINUZ", "/EFI/BOOT/BOOTAA64.EFI")}
target.write_bytes(data)
print("RELEASED_FD_SHA256=" + hashlib.sha256(data).hexdigest().upper())
print("RELEASED_FD_BYTES=" + str(len(data)))
for name, digest in components.items():
    print(f"{name}={digest}")
