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
    "usr/local/sbin/uavf-renderer-proof.py",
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
  mkdir -p "$rootfs/etc/systemd/system/gdm.service.d"
  printf '[Service]\nEnvironment=LIBGL_ALWAYS_SOFTWARE=1\nUnsetEnvironment=GALLIUM_DRIVER\n' \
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


def configure_software_cursor(hook):
    return hook + b'''
# Only the disposable software Live image uses this Xorg configuration.
rootfs="${rootmnt:-/root}"
# Older software prefixes may still force a Gallium driver in their GDM unit.
printf '[Service]\nUnsetEnvironment=GALLIUM_DRIVER\n' \
  > "$rootfs/etc/systemd/system/gdm.service.d/91-uavf-mesa-autoselect.conf"
mkdir -p "$rootfs/etc/X11/xorg.conf.d"
cat > "$rootfs/etc/X11/xorg.conf.d/91-uavf-software-cursor.conf" <<'EOF'
Section "OutputClass"
    Identifier "U-AVF software cursor"
    MatchDriver "virtio_gpu"
    Driver "modesetting"
    Option "SWcursor" "true"
EndSection
EOF
'''


def configure_software_xvnc(hook, *, try_only=False):
    xvnc = b'''
# Start the unprivileged software desktop on the boot media.
rootfs="${rootmnt:-/root}"
runtime=/run/systemd/system
mkdir -p "$runtime/graphical.target.wants" "$rootfs/usr/local/sbin"
for name in winavf-Xtigervnc uavf-software-xvnc.sh uavf-llvmpipe-env.sh; do
  cp "/usr/local/sbin/$name" "$rootfs/usr/local/sbin/$name"
  chmod 0755 "$rootfs/usr/local/sbin/$name"
done
if [ -s /usr/local/sbin/uavf-xorg-dummy-arm64.deb ]; then
  cp /usr/local/sbin/uavf-xorg-dummy-arm64.deb "$rootfs/usr/local/sbin/"
fi
if [ -s /usr/local/sbin/uavf-renderer-proof.py ]; then
  install -m 0755 /usr/local/sbin/uavf-renderer-proof.py "$rootfs/usr/local/sbin/uavf-renderer-proof.py"
fi
touch /run/uavf-xvnc-enabled
for name in display-manager.service gdm.service gdm3.service winavf-xvnc.service; do
  ln -sf /dev/null "$runtime/$name"
done
cat > "$runtime/uavf-software-xvnc.service" <<'EOF'
[Unit]
Description=U-AVF software GNOME desktop
After=systemd-user-sessions.service

[Service]
User=ubuntu
PAMName=login
WorkingDirectory=/home/ubuntu
RuntimeDirectory=uavf-xvnc
RuntimeDirectoryMode=0700
ExecStart=/bin/sh /usr/local/sbin/uavf-software-xvnc.sh
StandardOutput=journal+console
StandardError=journal+console
EOF
ln -sf ../uavf-software-xvnc.service "$runtime/graphical.target.wants/uavf-software-xvnc.service"
cat > "$runtime/uavf-software-session-log.service" <<'EOF'
[Unit]
Description=U-AVF software desktop startup diagnostics
PartOf=uavf-software-xvnc.service
Before=uavf-software-xvnc.service

[Service]
ExecStart=/usr/bin/timeout 180 /usr/bin/journalctl -b -f -n 20 -o short-monotonic --no-pager SYSLOG_IDENTIFIER=gnome-shell SYSLOG_IDENTIFIER=gnome-session SYSLOG_IDENTIFIER=gnome-session-binary + _UID=1000 PRIORITY=0 PRIORITY=1 PRIORITY=2 PRIORITY=3 PRIORITY=4
StandardOutput=journal+console
StandardError=journal+console
SuccessExitStatus=124
EOF
mkdir -p "$runtime/uavf-software-xvnc.service.wants"
ln -sf ../uavf-software-session-log.service "$runtime/uavf-software-xvnc.service.wants/uavf-software-session-log.service"
cat > "$runtime/uavf-gnome-crash-summary.service" <<'EOF'
[Unit]
Description=U-AVF GNOME Shell crash summary
PartOf=uavf-software-xvnc.service

[Service]
ExecStart=/bin/sh /usr/local/sbin/uavf-gnome-crash-summary.sh
StandardOutput=journal+console
StandardError=journal+console
EOF
cat > "$rootfs/usr/local/sbin/uavf-gnome-crash-summary.sh" <<'EOF'
#!/bin/sh
# Crash reports can include the guest environment and a full core dump.
# Print only the signal and short stack generated for this Live process.
report=/var/crash/_usr_bin_gnome-shell.1000.crash
for attempt in $(seq 1 90); do
    if [ -s "$report" ]; then
        if summary=$(LC_ALL=C awk '
            /^Signal: / { signal = $2 }
            /^StacktraceTop:/ { stack = 1; next }
            stack && /^ / && count < 5 { frames = frames "\\n" substr($0, 1, 240); count++; next }
            stack && /^[^ ]/ { stack = 0 }
            END { if (!signal || !count) exit 1; print "GNOME_CRASH_SIGNAL=" signal frames }
        ' "$report"); then
            printf '%s\\n' "$summary"
            exit 0
        fi
    fi
    sleep 2
done
echo 'GNOME_CRASH_STACK=UNAVAILABLE'
EOF
ln -sf ../uavf-gnome-crash-summary.service "$runtime/uavf-software-xvnc.service.wants/uavf-gnome-crash-summary.service"
'''
    if try_only:
        command = b"ExecStart=/bin/sh /usr/local/sbin/uavf-software-xvnc.sh\n"
        xvnc = xvnc.replace(command, command.rstrip(b"\n") + b" --try-only\n")
    return hook + xvnc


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
    parser.add_argument("--prior-software-prefix", type=Path)
    parser.add_argument("--prior-software-sha256")
    parser.add_argument("--software-cursor", action="store_true",
                        help="Test the modesetting software cursor on the disposable Live image")
    parser.add_argument("--software-xvnc", action="store_true",
                        help="Test GNOME on the software Xvnc screen in the disposable Live image")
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
    if bool(args.prior_software_prefix) != bool(args.prior_software_sha256):
        parser.error("Supply both the prior prefix and its SHA-256")
    if args.prior_software_prefix:
        baseline = args.prior_software_prefix.read_bytes()
        if sha(baseline) != args.prior_software_sha256.upper():
            raise ValueError("Prior software prefix digest mismatch")
    else:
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
    hook = before[HOOK]
    if args.prior_software_prefix:
        if b"90-uavf-software.conf" not in hook or b"uavf-capture-supervisor.py" not in hook:
            raise ValueError("Prior software prefix is missing its guest staging hook")
    else:
        hook = patch_hook(hook)
    if args.software_cursor:
        hook = configure_software_cursor(hook)
    if args.software_xvnc:
        hook = configure_software_xvnc(hook, try_only=True)
    desired = {
        HOOK: hook,
        "scripts/init-premount/winavf-frame-bridge.py": (GUEST / "winavf-frame-bridge.py").read_bytes(),
        "usr/local/sbin/winavf-frame-bridge": (GUEST / "winavf-frame-bridge.py").read_bytes(),
        "usr/local/sbin/winavf-frame-bridge.py": (GUEST / "winavf-frame-bridge.py").read_bytes(),
    }
    for name in ("uavf-control.py", "uavf-encoded-display.py", "uavf-capture-supervisor.py",
                 "uavf-graphics-profile.py"):
        desired["usr/local/sbin/" + name] = (GUEST / name).read_bytes()
    if args.software_xvnc:
        desired["usr/local/sbin/uavf-software-xvnc.sh"] = (GUEST / "uavf-software-xvnc.sh").read_bytes()
        desired["usr/local/sbin/uavf-llvmpipe-env.sh"] = (GUEST / "uavf-llvmpipe-env.sh").read_bytes()
        desired["usr/local/sbin/uavf-renderer-proof.py"] = (GUEST / "uavf-renderer-proof.py").read_bytes()
        desired["usr/local/sbin/winavf-Xtigervnc"] = (
            ROOT / "android-app/assets/winavf-Xtigervnc-1.15-arm64").read_bytes()
        WHITELIST.update(("usr/local/sbin/uavf-software-xvnc.sh", "usr/local/sbin/uavf-llvmpipe-env.sh",
                          "usr/local/sbin/winavf-Xtigervnc"))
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
    report = {"release_apk_sha256": RELEASE_SHA,
              "baseline_asset": ASSET if args.prior_software_prefix else BASE_ASSET,
              "software_cursor": args.software_cursor,
              "software_xvnc": args.software_xvnc,
              "baseline_prefix_sha256": sha(baseline), "candidate": entry,
              "changed_initrd_entries": changed, "unchanged_esp_files": controls,
              "gpt_pre_esp_early_cpio_preserved": True,
              "iso_or_user_disks_opened": False, "desktop_verified": False,
              "hardware_tested": False, "installed_profile_supported": False}
    (output / "graphics-build-report.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
