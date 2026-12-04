#!/usr/bin/env python3
"""Stage an ARM64 Mesa/Python runtime from downloaded Ubuntu debs. Run on Linux."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tarfile
import tempfile


FILES = (
    "usr/bin/python3.12",
    "usr/lib/ld-linux-aarch64.so.1",
    "usr/lib/aarch64-linux-gnu",
    "usr/lib/python3.12",
    "usr/share/glvnd/egl_vendor.d",
)


def portable_metadata(info):
    info.uid = info.gid = info.mtime = 0
    info.uname = info.gname = "root"
    return info


def package_version(package):
    return subprocess.check_output(["dpkg-deb", "-f", str(package), "Version"], text=True).strip()


def build_avc_probe(source, runtime_package, root):
    headers = list(runtime_package.parent.glob("libx264-dev_*_arm64.deb"))
    library = list((root / "usr/lib/aarch64-linux-gnu").glob("libx264.so.*"))
    if len(headers) != 1 or len(library) != 1:
        raise ValueError("Provide one ARM64 libx264 runtime and matching development package")
    if package_version(headers[0]) != package_version(runtime_package):
        raise ValueError("The x264 development and runtime packages must match")
    with tempfile.TemporaryDirectory(prefix="uavf-x264-headers-") as directory:
        subprocess.run(["dpkg-deb", "-x", str(headers[0]), directory], check=True)
        subprocess.run(["aarch64-linux-gnu-gcc", "-Os", "-Wall", "-Wextra", "-Werror",
                        "-I", str(Path(directory) / "usr/include"), str(source), str(library[0]),
                        "-o", str(root / "uavf-h264-proof")], check=True)


def pack(debs, output, codec_debs=None):
    repo = Path(__file__).resolve().parents[2]
    packages = sorted(debs.glob("*.deb"))
    if not packages:
        raise ValueError("Provide the resolved Ubuntu ARM64 runtime packages")
    codec_package = None
    if codec_debs:
        codecs = list(codec_debs.glob("libx264-[0-9]*_arm64.deb"))
        if len(codecs) != 1:
            raise ValueError("Provide exactly one ARM64 libx264 runtime package")
        codec_package = codecs[0]
        packages.append(codec_package)
    output.mkdir()
    provenance = []
    with tempfile.TemporaryDirectory(prefix="uavf-renderer-") as directory:
        root = Path(directory)
        for package in packages:
            fields = subprocess.check_output(
                ["dpkg-deb", "-f", str(package), "Package", "Architecture", "Version", "Source"], text=True
            )
            description = dict(line.split(": ", 1) for line in fields.splitlines() if ": " in line)
            if description.get("Architecture") not in {"arm64", "all"}:
                raise ValueError("Unexpected package architecture: " + package.name)
            with package.open("rb") as stream:
                description["sha256"] = hashlib.file_digest(stream, "sha256").hexdigest()
            provenance.append(description)
            subprocess.run(["dpkg-deb", "-x", str(package), str(root)], check=True)
        for path in FILES:
            if not (root / path).exists():
                raise ValueError("Incomplete renderer dependencies: " + path)
        (root / "packages.json").write_text(json.dumps(provenance, indent=2) + "\n", encoding="utf-8")
        (root / "lib").symlink_to("usr/lib")
        proof = repo / "tools/linux-gnome/guest/uavf-renderer-proof.py"
        if codec_package:
            build_avc_probe(proof.with_name("uavf-h264-proof.c"), codec_package, root)
        with tarfile.open(output / "renderer-runtime.tar", "x", format=tarfile.PAX_FORMAT) as archive:
            for name in (*FILES, "lib", "packages.json"):
                archive.add(root / name, arcname=name, filter=portable_metadata)
            for notice in sorted((root / "usr/share/doc").glob("*/copyright")):
                if notice.is_file():
                    # Preserve notices even when a deb symlinks one to another package.
                    info = portable_metadata(tarfile.TarInfo(notice.relative_to(root).as_posix()))
                    info.size = notice.stat().st_size
                    info.mode = 0o644
                    with notice.open("rb") as data:
                        archive.addfile(info, data)
            archive.add(proof, arcname="uavf-renderer-proof.py", filter=portable_metadata)
            if codec_package:
                archive.add(root / "uavf-h264-proof", arcname="uavf-h264-proof", filter=portable_metadata)
    print(output / "renderer-runtime.tar")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--debs", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--codec-debs", type=Path, help="ARM64 libx264 runtime and matching headers")
    args = parser.parse_args()
    pack(args.debs, args.output, args.codec_debs)
