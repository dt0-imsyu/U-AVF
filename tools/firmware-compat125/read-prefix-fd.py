"""Read /EFI/EDK2/QEMU_EFI.fd back out of a prefix image and hash it."""
import hashlib
import sys
from pathlib import Path

from pyfatfs.PyFatFS import PyFatFS

for name in sys.argv[1:]:
    with PyFatFS(name, offset=1_048_576, read_only=True) as fs:
        data = fs.readbytes("/EFI/EDK2/QEMU_EFI.fd")
        names = sorted(fs.walk.files("/"))
    print(f"{Path(name).name} FD_SHA256={hashlib.sha256(data).hexdigest().upper()} "
          f"bytes={len(data)} files={len(names)}")
