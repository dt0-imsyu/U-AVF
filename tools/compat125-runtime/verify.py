"""Independently read back a baseline-FD diagnostic candidate; never boots or modifies it."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
from zipfile import ZipFile

from pyfatfs.PyFatFS import PyFatFS

SPEC = importlib.util.spec_from_file_location("compat125_builder", Path(__file__).with_name("build.py"))
builder = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(builder)
OVERLAY_SPEC = importlib.util.spec_from_file_location(
    "compatibility_assets", Path(__file__).parents[1] / "release/compatibility-assets.py")
overlay = importlib.util.module_from_spec(OVERLAY_SPEC)
OVERLAY_SPEC.loader.exec_module(overlay)


def verify(base, assets, base_sha=builder.BASE_SHA):
    manifest = json.loads((assets / (builder.PREFIX + "-manifest.json")).read_text(encoding="utf-8"))
    if base_sha.upper() == builder.BASE_SHA:
        validated = overlay.validate(base, assets)
        boot_asset = "assets/uavf-compat-boot.img"
    else:
        if overlay.sha(base) != base_sha.upper() or manifest.get("source_apk_sha256") != base_sha.upper():
            raise ValueError("Candidate and approved base APK differ")
        allowed = {overlay.PROBE_IMAGE, *overlay.PROBE_PAYLOAD}
        validated = manifest["assets"]
        if set(validated) != allowed:
            raise ValueError("Unexpected candidate probe assets")
        for name, metadata in validated.items():
            file = assets / name
            if file.stat().st_size != metadata["bytes"] or overlay.sha(file) != metadata["sha256"]:
                raise ValueError("Probe asset fingerprint mismatch: " + name)
        boot_asset = "assets/" + overlay.PROBE_IMAGE
    if manifest.get("baseline_apk_sha256") != builder.BASE_SHA:
        raise ValueError("Diagnostic release lineage does not match the Android probe")
    with ZipFile(base) as apk:
        baseline = apk.read(boot_asset)
        wrapper = apk.read("assets/u-boot-wrapper-v24.Image")
    disk = (assets / (builder.PREFIX + "-boot.img")).read_bytes()
    if builder.digest(baseline) != manifest["baseline_probe_sha256"]:
        raise ValueError("Baseline probe mismatch")
    if wrapper != (assets / (builder.PREFIX + "-wrapper.Image")).read_bytes():
        raise ValueError("Wrapper was changed")
    builder.validate_witness_gap(disk)
    if disk[:1048576] != baseline[:1048576] or disk[127 * 1024 * 1024:] != baseline[127 * 1024 * 1024:]:
        raise ValueError("GPT or witness gap was changed")
    # Extract only a disposable copy of the released image, outside the repository.
    with tempfile.TemporaryDirectory(prefix="verify-baseline-", dir=assets.parent) as temporary:
        extracted = Path(temporary) / "released-boot.img"
        extracted.write_bytes(baseline)
        with PyFatFS(str(extracted), offset=1048576, read_only=True) as fs:
            expected = {name: builder.digest(fs.readbytes(name)) for name in fs.walk.files()
                        if name != "/CASPER/INITRD"}
            baseline_modules = {name: content for name, mode, content in builder.records(
                fs.readbytes("/CASPER/INITRD")) if name.startswith("modules/")}
    with PyFatFS(str(assets / (builder.PREFIX + "-boot.img")), offset=1048576, read_only=True) as fs:
        found = {name: builder.digest(fs.readbytes(name)) for name in fs.walk.files()
                 if name != "/CASPER/INITRD"}
        if (found != expected or found != manifest["unchanged_filesystem_components"]
                or found != manifest["components"]):
            raise ValueError("Unchanged baseline component inventory mismatch")
        compressed = fs.readbytes("/CASPER/INITRD")
        if compressed != (assets / (builder.PREFIX + "-initrd.gz")).read_bytes():
            raise ValueError("Direct and UEFI initrds differ")
        if fs.readbytes("/CASPER/VMLINUZ") != (assets / (builder.PREFIX + "-kernel.Image")).read_bytes():
            raise ValueError("Direct and UEFI kernels differ")
    entries = {name: (mode, content) for name, mode, content in builder.records(compressed)}
    runtime = {name: item for name, item in entries.items()
               if name == "renderer-runtime" or name.startswith("renderer-runtime/")}
    if set(entries) - runtime.keys() != {"dev", "proc", "sys", "modules", "init"} | {"modules/" + n for n in builder.MODULES}:
        raise ValueError("Unexpected candidate initrd entries")
    if runtime:
        expected = manifest.get("renderer_runtime_sha256", "")
        digest_runtime = hashlib.sha256()
        for name, (mode, content) in runtime.items():
            digest_runtime.update(builder.record(name, content, mode=mode))
        if digest_runtime.hexdigest().upper() != expected:
            raise ValueError("Renderer runtime content differs from its manifest")
        if not {"renderer-runtime/usr/bin/python3.12", "renderer-runtime/uavf-renderer-proof.py",
                "renderer-runtime/packages.json"} <= runtime.keys():
            raise ValueError("Renderer runtime is incomplete")
    elif "renderer_runtime_sha256" in manifest:
        raise ValueError("Renderer runtime is missing")
    mode, binary = entries["init"]
    if mode != 0o100755 or builder.digest(binary) != manifest["init_sha256"]:
        raise ValueError("Init mode/hash mismatch")
    builder.validate_init(binary)
    for name in builder.MODULES:
        if (entries["modules/" + name][1] != baseline_modules["modules/" + name]
                or builder.digest(entries["modules/" + name][1]) != manifest["modules"][name]):
            raise ValueError("Vsock module changed: " + name)
    print(json.dumps({"result": "PASS_HOST_READBACK", "validated_additive_assets": len(validated),
                      "renderer_runtime_entries": len(runtime),
                      "baseline_fd_unchanged": True, "vm_launched": False,
                      "hardware_validation": "NOT_TESTED"}, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-apk", type=Path, required=True)
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--base-apk-sha256", default=builder.BASE_SHA)
    args = parser.parse_args()
    verify(args.base_apk, args.assets, args.base_apk_sha256)
