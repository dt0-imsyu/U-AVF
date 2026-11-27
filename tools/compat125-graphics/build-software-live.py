#!/usr/bin/env python3
"""Build an additive software Live candidate exclusively from the pinned release APK."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import zipfile

RELEASE_SHA = "A2D177F49A91B8BA767445EBFC2DE8D905C848DC657593B8C0894FE0CABE6C63"
BASE_ASSET = "assets/p7-platform-prefix-virgl-gbm-linux-first-cu120-xdamage-composite-overlay.img"
ASSET = "uavf-compat125-software-x11-prefix.img"
HOOK = "scripts/init-bottom/99-winavf-vsock-systemd"
ROOT = Path(__file__).resolve().parents[2]
GUEST = ROOT / "tools/linux-gnome/guest"
WHITELIST = {
    HOOK,
    "scripts/init-premount/winavf-frame-bridge.py",
    "usr/local/sbin/winavf-frame-bridge",
    "usr/local/sbin/winavf-frame-bridge.py",
    "usr/local/sbin/uavf-control.py",
    "usr/local/sbin/uavf-encoded-display.py",
    "usr/local/sbin/uavf-capture-supervisor.py",
    "usr/local/sbin/uavf-graphics-profile.py",
}


def sha(data):
    return hashlib.sha256(data).hexdigest().upper()


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def patch_hook(original):
    # Derive from the RELEASE hook, not the possibly newer local installer hook.
    anchor = b'  chmod 0755 "$rootfs/usr/local/sbin/uavf-control.py"\n'
    if original.count(anchor) != 1:
        raise ValueError("Release control staging anchor changed")
    addition = b'''  # U-AVF125 software Live helpers: root and /run frame-bridge workers.
  for name in uavf-graphics-profile.py uavf-capture-supervisor.py winavf-frame-bridge.py; do
    cp "/usr/local/sbin/$name" "$rootfs/usr/local/sbin/$name"
    chmod 0755 "$rootfs/usr/local/sbin/$name"
    cp "/usr/local/sbin/$name" "/run/$name"
    chmod 0755 "/run/$name"
  done
  # CPU-only Live profile: the control service cannot write this drop-in at
  # runtime (ProtectSystem=full), so it is staged before the root switch.
  # Without llvmpipe GNOME Shell leaves the X root black.
  mkdir -p "$rootfs/etc/systemd/system/gdm.service.d"
  printf '[Service]\nEnvironment=LIBGL_ALWAYS_SOFTWARE=1\nEnvironment=GALLIUM_DRIVER=llvmpipe\n' \
    > "$rootfs/etc/systemd/system/gdm.service.d/90-uavf-software.conf"
  chmod 0644 "$rootfs/etc/systemd/system/gdm.service.d/90-uavf-software.conf"
'''
    # This candidate is Live-only; do not stage an installer/ESP mutation.
    encoded = b'''
# Keep the isolated worker beside the encoded bridge if the release staged it.
for dest in "${rootmnt:-/root}/usr/local/lib/uavf-encoded" "${rootmnt:-/root}/usr/local/lib/uavf-encoded-payload"; do
  if [ -d "$dest" ]; then
    cp /usr/local/sbin/uavf-capture-supervisor.py "$dest/uavf-capture-supervisor.py"
    chmod 0755 "$dest/uavf-capture-supervisor.py"
  fi
done
'''
    return original.replace(anchor, anchor + addition) + encoded


def audit_delta(before, after, desired):
    changed = {key for key in before.keys() | after.keys() if before.get(key) != after.get(key)}
    if changed - WHITELIST:
        raise ValueError("Unexpected initrd delta: " + repr(sorted(changed - WHITELIST)))
    if before.keys() - after.keys():
        raise ValueError("Removed release initrd entry")
    for key, data in desired.items():
        if after.get(key) != data:
            raise ValueError("Payload readback mismatch: " + key)
    return sorted(changed)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--release-apk", required=True, type=Path)
    parser.add_argument("--output-dir", required=True, type=Path)
    parser.add_argument("--zstd", default=r"C:\msys64\usr\bin\zstd.exe")
    args = parser.parse_args()
    if sha(args.release_apk.read_bytes()) != RELEASE_SHA:
        raise ValueError("Not the pinned released APK")
    output = args.output_dir.resolve()
    if output == ROOT or ROOT in output.parents:
        raise ValueError("Output must be fresh and outside the repository")
    if output.exists():
        raise FileExistsError("Refusing existing output directory")
    output.mkdir(parents=True)
    from pyfatfs.PyFatFS import PyFatFS
    cpio = load("graphics_cpio", ROOT / "tools/generic-ubuntu/compare-p7-clean-p9.py")
    repack = load("graphics_repack", ROOT / "tools/generic-ubuntu/repack-p7-frame-bridge.py")
    with zipfile.ZipFile(args.release_apk) as apk:
        baseline = apk.read(BASE_ASSET)
    if len(baseline) != 134217728:
        raise ValueError("Release prefix size mismatch")
    source = output / "release-baseline-prefix.img"
    source.write_bytes(baseline)
    with PyFatFS(str(source), offset=1048576, read_only=True) as fat:
        initrd = fat.readbytes("/CASPER/INITRD")
        controls = {path: sha(fat.readbytes(path)) for path in fat.walk.files()
                    if path.upper() != "/CASPER/INITRD"}
    early = cpio.early_end(initrd)
    raw = subprocess.run([args.zstd, "-d", "-q", "-c"], input=initrd[early:],
                         capture_output=True, check=True).stdout
    before, _ = cpio.parse_cpio(raw)
    if "autoinstall.yaml" in before:
        raise ValueError("Release source is not Live-only")
    desired = {
        HOOK: patch_hook(before[HOOK]),
        "scripts/init-premount/winavf-frame-bridge.py": (GUEST / "winavf-frame-bridge.py").read_bytes(),
        "usr/local/sbin/winavf-frame-bridge": (GUEST / "winavf-frame-bridge.py").read_bytes(),
        "usr/local/sbin/winavf-frame-bridge.py": (GUEST / "winavf-frame-bridge.py").read_bytes(),
    }
    for name in ("uavf-control.py", "uavf-encoded-display.py", "uavf-capture-supervisor.py",
                 "uavf-graphics-profile.py"):
        desired["usr/local/sbin/" + name] = (GUEST / name).read_bytes()
    replacements = {key.encode(): data for key, data in desired.items() if key in before}
    additions = {key.encode(): data for key, data in desired.items() if key not in before}
    patched = repack.repack_main(raw, replacements, additions=additions)
    after, _ = cpio.parse_cpio(patched)
    changed = audit_delta(before, after, desired)
    # Nonselected entries retain their complete newc records, including metadata.
    compressed = subprocess.run([args.zstd, "-q", "-19", "-c"], input=patched,
                                capture_output=True, check=True).stdout
    new_initrd = initrd[:early] + compressed
    rebuilt = output / "software-initrd"
    rebuilt.write_bytes(new_initrd)
    candidate = output / ASSET
    subprocess.run([sys.executable, str(ROOT / "tools/linux-gnome/replace-esp-initrd.py"),
                    str(source), str(rebuilt), str(candidate),
                    "--source-sha256", sha(baseline), "--initrd-sha256", sha(new_initrd)], check=True)
    if candidate.read_bytes()[127 * 1024 * 1024:] != baseline[127 * 1024 * 1024:]:
        raise ValueError("Post-ESP prefix padding changed")
    with PyFatFS(str(candidate), offset=1048576, read_only=True) as fat:
        actual_controls = {path: sha(fat.readbytes(path)) for path in fat.walk.files()
                           if path.upper() != "/CASPER/INITRD"}
        if actual_controls != controls:
            raise ValueError("Unrelated ESP file changed")
        readback = fat.readbytes("/CASPER/INITRD")
    if readback[:early] != initrd[:early]:
        raise ValueError("Early CPIO changed")
    verified, _ = cpio.parse_cpio(subprocess.run(
        [args.zstd, "-d", "-q", "-c"], input=readback[early:], capture_output=True, check=True).stdout)
    audit_delta(before, verified, desired)
    entry = {"path": "assets/" + ASSET, "file": ASSET,
             "sha256": sha(candidate.read_bytes()), "bytes": candidate.stat().st_size}
    manifest = {"baseline_apk_sha256": RELEASE_SHA, "assets": [entry]}
    (output / "overlay-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    report = {"release_apk_sha256": RELEASE_SHA, "baseline_asset": BASE_ASSET,
              "baseline_prefix_sha256": sha(baseline), "candidate": entry,
              "changed_initrd_entries": changed, "unchanged_esp_files": controls,
              "gpt_pre_esp_early_cpio_preserved": True,
              "iso_or_user_disks_opened": False, "desktop_verified": False,
              "hardware_tested": False, "installed_profile_supported": False}
    (output / "graphics-build-report.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
