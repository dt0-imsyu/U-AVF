"""Check that a packaged WinPE runtime matches the app's input contract."""

import argparse
import hashlib
import io
import json
import re
import zipfile
from pathlib import Path


def verify(apk, source, *, require_shared_firmware=False, require_mavk_firmware=False):
    java = source.read_text(encoding="utf-8")
    asset, = re.findall(r'\bASSET = "([^"]+)";', java)
    allowlist, = re.findall(r'\bENTRIES = Set\.of\((.*?)\);', java, re.S)
    expected = set(re.findall(r'"([^"]+)"', allowlist))
    asset = "assets/" + asset
    with zipfile.ZipFile(apk) as package:
        if asset not in package.namelist():
            raise ValueError("Missing packaged WinPE runtime")
        if not 0 < package.getinfo(asset).file_size <= 4 * 1024**2:
            raise ValueError("Invalid packaged WinPE bundle size")
        data = package.read(asset)
    with zipfile.ZipFile(io.BytesIO(data)) as bundle:
        entries = bundle.infolist()
        if len(entries) != len(expected) or set(bundle.namelist()) != expected:
            raise ValueError("Packaged WinPE file list differs from WindowsIsoBootRuntime")
        for entry in entries:
            if entry.is_dir() or not 0 < entry.file_size <= 2 * 1024**2:
                raise ValueError(f"Invalid WinPE file size: {entry.filename}")
        corrupted = bundle.testzip()
        if corrupted:
            raise ValueError(f"Invalid WinPE ZIP checksum: {corrupted}")
        for name, constant in (("bootaa64.efi", "EFI_SHA"), ("qemu_efi.fd", "FIRMWARE_SHA")):
            digest, = re.findall(r'\b' + constant + r' = "([0-9A-F]{64})";', java)
            allowed = {digest}
            if name == "qemu_efi.fd":
                allowed.update(re.findall(r'\b(?:COMPAT|SHARED_DEBUG|DUAL_TABLES|FAST_BDS)_FIRMWARE_SHA = "([0-9A-F]{64})";', java))
            if hashlib.sha256(bundle.read(name)).hexdigest().upper() not in allowed:
                raise ValueError(f"Packaged WinPE file fingerprint differs: {name}")
        if require_shared_firmware or require_mavk_firmware:
            return verify_shared_firmware(apk, bundle.read("qemu_efi.fd"), require_mavk_firmware)


def verify_shared_firmware(apk, firmware, include_mavk=False):
    from pyfatfs.PyFatFS import PyFatBytesIOFS

    digest = hashlib.sha256(firmware).hexdigest().upper()
    firmware_path = "/EFI/EDK2/QEMU_EFI.fd"
    images = ("uavf-compat125-ubuntu-installer.img", "uavf-compat125-software-x11-prefix.img",
              "uavf-compat125-v1-boot.img")
    if include_mavk:
        images += ("p7-platform-prefix-mavk-live.img",)
    with zipfile.ZipFile(apk) as package:
        try:
            manifest = json.loads(package.read("assets/uavf-compat125-v1-manifest.json"))
            if manifest["components"][firmware_path].upper() != digest:
                raise ValueError("Compatibility manifest and Windows firmware differ")
            for name in images:
                with PyFatBytesIOFS(package.open("assets/" + name), offset=1 << 20) as esp:
                    if esp.readbytes(firmware_path) != firmware:
                        raise ValueError("Ubuntu or probe firmware differs from Windows: " + name)
        except KeyError as missing:
            raise ValueError(f"Missing shared-firmware input: {missing}") from missing
    return digest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--require-shared-firmware", action="store_true")
    parser.add_argument("--require-mavk-firmware", action="store_true")
    args = parser.parse_args()
    try:
        digest = verify(args.apk, args.source, require_shared_firmware=args.require_shared_firmware,
                        require_mavk_firmware=args.require_mavk_firmware)
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        parser.exit(1, f"WINDOWS_ISO_RUNTIME=FAIL {error}\n")
    print("WINDOWS_ISO_RUNTIME=PASS")
    if digest is not None:
        print(f"SHARED_EDK2=PASS {digest}")


if __name__ == "__main__":
    main()
