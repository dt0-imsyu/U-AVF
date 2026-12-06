"""Validate additive diagnostic candidates against their exact base APK."""
import hashlib
import io
import json
import mmap
import re
import shutil
import zipfile
from pathlib import Path, PurePosixPath

BASELINE_SHA256 = 'A2D177F49A91B8BA767445EBFC2DE8D905C848DC657593B8C0894FE0CABE6C63'
COMPATIBILITY_FIRMWARE_SHA256 = 'AF8D4ED5059F909794B43BC95544F3AB66AE24266BF07C545B2C505CEAFBEE11'
DUAL_TABLES_FIRMWARE_SHA256 = '282914146949FC6A26D3FEB8AE932A37C2A27C84CC49B3CC858BA25A2F3EE8CD'
FIRMWARE_PATH = '/EFI/EDK2/QEMU_EFI.fd'
ESP_START = 1 << 20
ESP_END = 127 << 20
UBUNTU_INSTALLER = 'uavf-compat125-ubuntu-installer.img'
UBUNTU_LIVE = 'uavf-compat125-software-x11-prefix.img'
PROBE_IMAGE = 'uavf-compat125-v1-boot.img'
PROBE_MANIFEST = 'uavf-compat125-v1-manifest.json'
PROBE_PAYLOAD = ('uavf-compat125-v1-wrapper.Image', 'uavf-compat125-v1-kernel.Image',
                 'uavf-compat125-v1-initrd.gz')
WINDOWS_RUNTIME = 'assets/windows-setup/iso-boot-runtime.zip'
MAVK_LIVE = 'p7-platform-prefix-mavk-live.img'
MAVK_LEGACY_FIRMWARE_SHA256 = '2FC8B2D2781AC215CF7A14DE8219E51B4554CAF8AF163703FCC4DF18BA3F37A7'


def sha(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(8 * 1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest().upper()


def replace_firmware(image, candidate, allowed_sha):
    from pyfatfs.PyFatFS import PyFatFS

    with PyFatFS(str(image), offset=ESP_START, read_only=True) as esp:
        previous = esp.readbytes(FIRMWARE_PATH)
    if len(previous) != len(candidate) or hashlib.sha256(previous).hexdigest().upper() not in allowed_sha:
        raise ValueError('Unexpected firmware preimage: ' + image.name)
    if previous != candidate:
        with image.open('r+b') as output, mmap.mmap(output.fileno(), 0) as data:
            start = data.find(previous, ESP_START, ESP_END)
            if start < 0 or data.find(previous, start + 1, ESP_END) >= 0:
                raise ValueError('Expected one contiguous firmware extent in the ESP: ' + image.name)
            data[start:start + len(candidate)] = candidate
    with PyFatFS(str(image), offset=ESP_START, read_only=True) as esp:
        if esp.readbytes(FIRMWARE_PATH) != candidate:
            raise ValueError('Firmware readback failed: ' + image.name)


def stage_mavk_firmware(base, directory, prefix, description, windows_runtime=None):
    """Rebase the retained Mavk Live ESP onto the firmware used by Windows."""
    with zipfile.ZipFile(base) as package:
        bundle = windows_runtime if windows_runtime is not None else package.read(WINDOWS_RUNTIME)
        with zipfile.ZipFile(io.BytesIO(bundle)) as windows:
            if windows.namelist().count('qemu_efi.fd') != 1:
                raise ValueError('Expected one WinPE firmware entry')
            firmware = windows.read('qemu_efi.fd')
    if len(firmware) != 2 << 20 or prefix.stat().st_size != 128 << 20:
        raise ValueError('Unexpected Mavk Live image or firmware size')
    manifest = json.loads(description.read_text(encoding='utf-8'))
    if manifest.get('prefix_sha256') != sha(prefix):
        raise ValueError('Mavk Live prefix fingerprint mismatch')
    baselines = {MAVK_LEGACY_FIRMWARE_SHA256, hashlib.sha256(firmware).hexdigest().upper()}
    staged = directory / MAVK_LIVE
    with prefix.open('rb') as source, staged.open('xb') as target:
        shutil.copyfileobj(source, target)
    replace_firmware(staged, firmware, baselines)
    manifest['prefix_sha256'] = sha(staged)
    target_description = directory / description.name
    target_description.write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    return {'assets/' + staged.name: staged, 'assets/' + target_description.name: target_description}


def validate(base, directory):
    base, directory = Path(base), Path(directory).resolve()
    manifest = json.loads((directory / 'overlay-manifest.json').read_text(encoding='utf-8'))
    if manifest.get('baseline_apk_sha256', '').upper() != BASELINE_SHA256 or sha(base) != BASELINE_SHA256:
        raise ValueError('Diagnostic overlay requires the verified U-AVF 1.2 release APK')
    entries = manifest.get('assets')
    if not isinstance(entries, list) or not 1 <= len(entries) <= 16:
        raise ValueError('Invalid diagnostic overlay inventory')
    result = {}
    with zipfile.ZipFile(base) as package:
        for entry in entries:
            name, local = entry['path'], entry['file']
            if (not re.fullmatch(r'assets/uavf-compat125-[A-Za-z0-9_.-]+', name)
                    or '..' in PurePosixPath(name).parts or name in package.namelist() or name in result):
                raise ValueError('Overlay must be additive and diagnostic-only: ' + name)
            source = (directory / local).resolve()
            if not source.is_relative_to(directory) or not source.is_file() or source.is_symlink():
                raise ValueError('Overlay file escapes candidate directory')
            size = entry['bytes']
            if type(size) is not int or not 0 < size <= 134217728 or source.stat().st_size != size:
                raise ValueError('Invalid candidate size: ' + name)
            digest = entry['sha256']
            if not re.fullmatch('[0-9A-Fa-f]{64}', digest) or sha(source) != digest.upper():
                raise ValueError('Diagnostic candidate SHA-256 mismatch: ' + name)
            result[name] = source
    return result


def stage_shared_firmware(base, firmware, directory, windows_runtime=None, live_prefix=None,
                          probe_directory=None):
    """Share one approved firmware across WinPE and the three compatibility ESPs."""
    from pyfatfs.PyFatFS import PyFatFS

    candidate = firmware.read_bytes()
    if len(candidate) != 2 << 20:
        raise ValueError('Expected a 2 MiB compatibility firmware')
    candidate_sha = hashlib.sha256(candidate).hexdigest().upper()
    staged = {}
    with zipfile.ZipFile(base) as package:
        bundle = windows_runtime if windows_runtime is not None else package.read(WINDOWS_RUNTIME)
        with zipfile.ZipFile(io.BytesIO(bundle)) as windows:
            if windows.namelist().count('qemu_efi.fd') != 1 or windows.read('qemu_efi.fd') != candidate:
                raise ValueError('WinPE runtime must contain the same compatibility firmware')

        if probe_directory is None:
            manifest = json.loads(package.read('assets/' + PROBE_MANIFEST))
        else:
            manifest = json.loads((probe_directory / PROBE_MANIFEST).read_text(encoding="utf-8"))
            if manifest.get("source_apk_sha256") != sha(base):
                raise ValueError("Replacement diagnostic assets were built from a different APK")
            for name in PROBE_PAYLOAD:
                asset = 'assets/' + name
                replacement = probe_directory / name
                expected = manifest['assets'][name]
                if replacement.stat().st_size != expected['bytes'] or sha(replacement) != expected['sha256']:
                    raise ValueError("Replacement diagnostic asset fingerprint mismatch: " + name)
                if not name.endswith('.gz') and hashlib.sha256(package.read(asset)).hexdigest().upper() != expected['sha256']:
                    raise ValueError("Replacement diagnostic asset changes kernel or wrapper: " + name)
                staged[asset] = replacement
        if manifest.get("baseline_apk_sha256") != BASELINE_SHA256:
            raise ValueError("Diagnostic release lineage does not match the Android probe")
        for name in (UBUNTU_INSTALLER, UBUNTU_LIVE, PROBE_IMAGE):
            asset = 'assets/' + name
            destination = directory / name
            replacement = live_prefix if name == UBUNTU_LIVE else None
            if name == PROBE_IMAGE and probe_directory is not None:
                replacement = probe_directory / name
            size = replacement.stat().st_size if replacement is not None else package.getinfo(asset).file_size
            if size != 128 << 20:
                raise ValueError('Expected a 128 MiB compatibility prefix: ' + name)
            source = replacement.open('rb') if replacement is not None else package.open(asset)
            with source as original, destination.open('xb') as output:
                shutil.copyfileobj(original, output)
            with PyFatFS(str(destination), offset=ESP_START, read_only=True) as esp:
                previous = esp.readbytes(FIRMWARE_PATH)
                if name == PROBE_IMAGE and probe_directory is not None:
                    initrd = esp.readbytes('/CASPER/INITRD')
                    target = manifest['assets'][PROBE_PAYLOAD[-1]]
                    if len(initrd) != target['bytes'] or hashlib.sha256(initrd).hexdigest().upper() != target['sha256']:
                        raise ValueError("Replacement diagnostic ESP and direct initrds disagree")
            previous_sha = hashlib.sha256(previous).hexdigest().upper()
            if previous_sha not in (COMPATIBILITY_FIRMWARE_SHA256, DUAL_TABLES_FIRMWARE_SHA256, candidate_sha):
                raise ValueError('Unexpected firmware preimage: ' + name)
            if name == PROBE_IMAGE and (manifest['components'][FIRMWARE_PATH] != previous_sha
                    or manifest['assets'][name]['sha256'] != sha(destination)):
                raise ValueError('Diagnostic probe manifest differs from its input image')
            with destination.open('r+b') as output, mmap.mmap(output.fileno(), 0) as image:
                start = image.find(previous, ESP_START, ESP_END)
                if start < 0 or image.find(previous, start + 1, ESP_END) >= 0:
                    raise ValueError('Expected one contiguous firmware extent in the ESP: ' + name)
                image[start:start + len(candidate)] = candidate
            with PyFatFS(str(destination), offset=ESP_START, read_only=True) as esp:
                if esp.readbytes(FIRMWARE_PATH) != candidate:
                    raise ValueError('Firmware readback failed: ' + name)
            staged[asset] = destination

    manifest['components'][FIRMWARE_PATH] = candidate_sha
    manifest['assets'][PROBE_IMAGE]['sha256'] = sha(staged['assets/' + PROBE_IMAGE])
    for entry in manifest.get('entries', []):
        if entry['name'] == PROBE_IMAGE:
            entry['sha256'] = manifest['assets'][PROBE_IMAGE]['sha256']
    # Upgrade the early candidate's single-attempt probe configuration.
    if manifest.get('memory_attempts_bytes') == [4 << 30]:
        manifest['memory_attempts_bytes'] = [gib << 30 for gib in (4, 3, 2)]
    manifest_path = directory / PROBE_MANIFEST
    manifest_path.write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8', newline='\n')
    staged['assets/' + PROBE_MANIFEST] = manifest_path
    return staged
