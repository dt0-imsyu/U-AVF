"""Reuse the Windows Setup payload with the firmware from the Ubuntu compatibility ESP."""

import argparse
from copy import copy
import io
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

from pyfatfs.PyFatFS import PyFatFS

WINDOWS_RUNTIME = "assets/windows-setup/iso-boot-runtime.zip"
UBUNTU_PREFIX = "assets/uavf-compat125-ubuntu-installer.img"
EXPECTED_FIRMWARE = "af8d4ed5059f909794b43bc95544f3ab66ae24266bf07c545b2c505ceafbee11"


def build(base_apk, output, ubuntu_prefix=None, expected_firmware=EXPECTED_FIRMWARE):
    with ZipFile(base_apk) as package, TemporaryDirectory(dir=output.parent) as work:
        prefix = ubuntu_prefix
        if prefix is None:
            prefix = Path(work) / "ubuntu-prefix.img"
            prefix.write_bytes(package.read(UBUNTU_PREFIX))
        with PyFatFS(str(prefix), offset=1048576, read_only=True) as esp:
            firmware = esp.readbytes("/EFI/EDK2/QEMU_EFI.fd")
        digest = sha256(firmware).hexdigest()
        if digest != expected_firmware.lower():
            raise ValueError("Ubuntu compatibility firmware fingerprint differs: " + digest)
        with ZipFile(io.BytesIO(package.read(WINDOWS_RUNTIME))) as original:
            names = original.namelist()
            if names.count("qemu_efi.fd") != 1 or len(names) != len(set(names)):
                raise ValueError("Expected one firmware entry and no duplicate runtime entries")
            with ZipFile(output, "x", compression=ZIP_DEFLATED) as candidate:
                for entry in original.infolist():
                    content = firmware if entry.filename == "qemu_efi.fd" else original.read(entry)
                    candidate.writestr(copy(entry), content)
    print(f"Windows Setup candidate EDK2 SHA-256 {digest}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-apk", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--ubuntu-prefix", type=Path, help="Audited candidate Ubuntu prefix")
    parser.add_argument("--firmware-sha256", default=EXPECTED_FIRMWARE)
    args = parser.parse_args()
    build(args.base_apk, args.output, args.ubuntu_prefix, args.firmware_sha256)
