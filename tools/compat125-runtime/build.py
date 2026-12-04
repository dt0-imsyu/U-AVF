"""Build versioned probe assets exclusively from the pinned released APK and a new init."""
import argparse
import gzip
import hashlib
import json
import posixpath
import struct
import tarfile
from pathlib import Path
from zipfile import ZipFile

from pyfatfs.PyFatFS import PyFatFS

BASE_SHA = "A2D177F49A91B8BA767445EBFC2DE8D905C848DC657593B8C0894FE0CABE6C63"
PREFIX = "uavf-compat125-v1"
MODULES = ("vsock.ko", "vmw_vsock_virtio_transport_common.ko", "vmw_vsock_virtio_transport.ko")


def digest(data):
    return hashlib.sha256(data).hexdigest().upper()


def records(data):
    if data[:2] == b"\x1f\x8b":
        data = gzip.decompress(data)
    cursor = 0
    while cursor < len(data):
        if cursor + 110 > len(data) or data[cursor:cursor + 6] != b"070701":
            raise ValueError("Expected newc archive")
        fields = [int(data[cursor + 6 + i * 8:cursor + 14 + i * 8], 16) for i in range(13)]
        start = cursor + 110
        if fields[11] < 1 or start + fields[11] > len(data) or data[start + fields[11] - 1] != 0:
            raise ValueError("Truncated newc name")
        name = data[start:start + fields[11] - 1].decode("ascii")
        start = (start + fields[11] + 3) & ~3
        if start + fields[6] > len(data):
            raise ValueError("Truncated newc content")
        content = data[start:start + fields[6]]
        cursor = (start + fields[6] + 3) & ~3
        if name == "TRAILER!!!":
            return
        while name.startswith("./"):
            name = name[2:]
        if not name or name.startswith("/") or ".." in name.split("/"):
            raise ValueError("Unsafe newc path")
        yield name, fields[1], content
    raise ValueError("Missing newc trailer")


def validate_init(binary):
    """Require a static Linux AArch64 executable, never an NDK dynamic loader."""
    if len(binary) < 64 or len(binary) > 2 * 1024 * 1024 or binary[:7] != b"\x7fELF\x02\x01\x01":
        raise ValueError("Expected a small static Linux ARM64 ELF init")
    if struct.unpack_from("<HH", binary, 16) != (2, 183):
        raise ValueError("Expected an ARM64 ET_EXEC init")
    phoff = struct.unpack_from("<Q", binary, 32)[0]
    phsize, count = struct.unpack_from("<HH", binary, 54)
    if phsize != 56 or not count or phoff + phsize * count > len(binary):
        raise ValueError("Invalid ELF program headers")
    loads = 0
    for index in range(count):
        kind, flags, offset, address, physical, size, memory, alignment = struct.unpack_from(
            "<IIQQQQQQ", binary, phoff + index * phsize)
        if kind in (2, 3):
            raise ValueError("Guest init must be static: PT_DYNAMIC/PT_INTERP forbidden")
        if offset + size > len(binary):
            raise ValueError("Truncated ELF segment")
        if kind == 1:
            loads += 1
    if not loads or b".note.android.ident\0" in binary:
        raise ValueError("Expected Linux load segments, not an Android NDK binary")
    return {"machine": "AArch64", "type": "ET_EXEC", "linkage": "static",
            "program_headers": count, "load_segments": loads}


def validate_witness_gap(disk):
    """The challenge and witness must not overlap any GPT partition or backup table."""
    if disk[512:520] != b"EFI PART":
        raise ValueError("Expected GPT probe disk")
    table_lba, count, size = struct.unpack_from("<QII", disk, 512 + 72)
    last_usable = struct.unpack_from("<Q", disk, 512 + 48)[0]
    start, end = 127 * 1024 * 1024, 127 * 1024 * 1024 + 4096 + 32
    if not count or size < 128 or table_lba * 512 + count * size > len(disk) or end > (last_usable + 1) * 512:
        raise ValueError("Invalid GPT geometry for witness")
    for index in range(count):
        entry = disk[table_lba * 512 + index * size:table_lba * 512 + (index + 1) * size]
        if entry[:16] != bytes(16):
            first, last = struct.unpack_from("<QQ", entry, 32)
            if first > last or start < (last + 1) * 512 and first * 512 < end:
                raise ValueError("Witness overlaps a GPT partition")


def record(name, content=b"", directory=False, *, mode=None):
    name = name.encode("ascii") + b"\0"
    if mode is None:
        mode = 0o40755 if directory else 0o100755
    fields = (1, mode, 0, 0, 1, 0, len(content), 0, 0, 0, 0, len(name), 0)
    result = b"070701" + b"".join(f"{v:08x}".encode() for v in fields) + name
    result += bytes(-len(result) % 4)
    result += content
    return result + bytes(-len(result) % 4)


def pack_renderer_archive(runtime):
    """Translate a validated runtime tar into a private initrd subtree."""
    prefix = "renderer-runtime"
    output = bytearray(record(prefix, directory=True))
    with tarfile.open(runtime, "r:") as source:
        entries = {}
        for member in source:
            path = member.name
            if (not path or path == "." or path.startswith("/") or path != posixpath.normpath(path)
                    or path == ".." or path.startswith("../") or path in entries):
                raise ValueError("Invalid renderer runtime member: " + path)
            entries[path] = member
        emitted_directories = set()
        regular_bytes = 0
        for path, member in entries.items():
            directory = posixpath.dirname(path)
            parents = []
            while directory and directory not in emitted_directories:
                if directory in entries and not entries[directory].isdir():
                    raise ValueError("Renderer runtime member has a non-directory parent")
                parents.append(directory)
                directory = posixpath.dirname(directory)
            for parent in reversed(parents):
                output += record(prefix + "/" + parent, directory=True)
                emitted_directories.add(parent)
            name = prefix + "/" + path
            if member.isdir():
                if path not in emitted_directories:
                    output += record(name, directory=True)
                    emitted_directories.add(path)
            elif member.issym():
                target = member.linkname
                if target.startswith("/"):
                    target = posixpath.relpath(target.lstrip("/"), posixpath.dirname(path) or ".")
                resolved = posixpath.normpath(posixpath.join(posixpath.dirname(path), target))
                if resolved == ".." or resolved.startswith("../") or resolved.startswith("/"):
                    raise ValueError("Renderer runtime link escapes its root")
                output += record(name, target.encode("ascii"), mode=0o120777)
            elif member.isfile() or member.islnk():
                if member.islnk() and (member.linkname not in entries or not entries[member.linkname].isfile()):
                    raise ValueError("Renderer runtime hard link lacks a regular source")
                size = entries[member.linkname].size if member.islnk() else member.size
                regular_bytes += size
                if regular_bytes > 384 * 1024 * 1024:
                    raise ValueError("Renderer runtime exceeds its initrd budget")
                with source.extractfile(member) as data:
                    output += record(name, data.read(), mode=0o100000 | (member.mode & 0o755))
            else:
                raise ValueError("Unsupported renderer runtime member: " + path)
    return output


def build(base_apk, init, output, init_provenance=None, renderer_runtime=None, base_sha=BASE_SHA):
    # Output must be a fresh external candidate directory; never rewrite workspace assets.
    repo = Path(__file__).resolve().parents[2]
    output = output.resolve()
    if output == repo or repo in output.parents:
        raise ValueError("Output must be outside the repository")
    binary = init.read_bytes()
    elf = validate_init(binary)
    source_hash = digest((repo / "tools/linux-gnome/guest/uavf-avf-compat-init.c").read_bytes())
    provenance = json.loads(init_provenance.read_text(encoding="utf-8-sig")) if init_provenance else None
    if provenance and provenance.get("binary_sha256", "").upper() != digest(binary):
        raise ValueError("Init provenance binary SHA-256 mismatch")
    if provenance and provenance.get("source_sha256", "").upper() != source_hash:
        raise ValueError("Init provenance source SHA-256 mismatch")
    with base_apk.open("rb") as stream:
        actual_base_sha = hashlib.file_digest(stream, "sha256").hexdigest().upper()
    if actual_base_sha != base_sha.upper():
        raise ValueError("Released APK SHA-256 mismatch")
    output.mkdir(parents=True, exist_ok=False)
    assets = {}
    def save(suffix, data):
        name = PREFIX + suffix
        (output / name).write_bytes(data)
        assets[name] = {"sha256": digest(data), "bytes": len(data)}
        return output / name
    with ZipFile(base_apk) as apk:
        if actual_base_sha == BASE_SHA:
            baseline = apk.read("assets/uavf-compat-boot.img")
            expected = apk.read("assets/uavf-compat-boot.img.sha256").decode().strip()
        else:
            manifest_name = "assets/" + PREFIX + "-manifest.json"
            previous = json.loads(apk.read(manifest_name))
            candidate_name = PREFIX + "-boot.img"
            expected = previous["assets"][candidate_name]["sha256"]
            baseline = apk.read("assets/" + candidate_name)
        if digest(baseline) != expected.upper() or len(baseline) != 128 * 1024 * 1024:
            raise ValueError("Released probe failed verification")
        wrapper = apk.read("assets/u-boot-wrapper-v24.Image")
    validate_witness_gap(baseline)
    boot = save("-boot.img", baseline)
    save("-wrapper.Image", wrapper)
    with PyFatFS(str(boot), offset=1048576, read_only=True) as fs:
        filesystem_hashes = {name: digest(fs.readbytes(name)) for name in fs.walk.files()}
        old_initrd = fs.readbytes("/CASPER/INITRD")
        components = {name: fs.readbytes(name) for name in (
            "/CASPER/VMLINUZ", "/EFI/BOOT/BOOTAA64.EFI", "/EFI/EDK2/QEMU_EFI.fd")}
    entries = {name: content for name, mode, content in records(old_initrd)}
    archive = bytearray(record("dev", directory=True) + record("proc", directory=True) + record("sys", directory=True))
    archive += record("modules", directory=True) + record("init", binary)
    module_hashes = {}
    for name in MODULES:
        data = entries["modules/" + name]
        module_hashes[name] = digest(data)
        archive += record("modules/" + name, data)
    runtime_identity = None
    if renderer_runtime:
        runtime = pack_renderer_archive(renderer_runtime)
        runtime_identity = digest(runtime)
        archive += runtime
        del runtime
    archive += record("TRAILER!!!")
    archive += bytes(-len(archive) % 512)
    compressed = gzip.compress(archive, compresslevel=9, mtime=0)
    save("-initrd.gz", compressed)
    save("-kernel.Image", components["/CASPER/VMLINUZ"])
    with PyFatFS(str(boot), offset=1048576) as fs:
        # pyfatfs cannot safely shrink an existing file in place on this volume.
        fs.remove("/CASPER/INITRD")
        fs.writebytes("/CASPER/INITRD", compressed)
    with PyFatFS(str(boot), offset=1048576, read_only=True) as fs:
        if fs.readbytes("/CASPER/INITRD") != compressed:
            raise ValueError("Candidate initrd readback mismatch")
        for name, data in components.items():
            if fs.readbytes(name) != data:
                raise ValueError("Baseline boot component changed: " + name)
        changed_hashes = {name: digest(fs.readbytes(name)) for name in fs.walk.files()}
        expected_hashes = dict(filesystem_hashes)
        expected_hashes["/CASPER/INITRD"] = digest(compressed)
        if changed_hashes != expected_hashes:
            raise ValueError("Probe filesystem changed beyond /CASPER/INITRD")
    candidate = boot.read_bytes()
    if candidate[:1048576] != baseline[:1048576] or candidate[127 * 1024 * 1024:] != baseline[127 * 1024 * 1024:]:
        raise ValueError("Probe GPT or witness gap changed")
    assets[boot.name] = {"sha256": digest(boot.read_bytes()), "bytes": boot.stat().st_size}
    manifest = {
        "schema": 1, "version": "U-AVF-1.2.5-compat-v1", "baseline_apk_sha256": BASE_SHA,
        "source_apk_sha256": actual_base_sha,
        "baseline_probe_sha256": digest(baseline), "baseline_initrd_sha256": digest(old_initrd),
        "init_sha256": digest(binary), "guest_source_sha256": source_hash,
        "source_binary_correspondence": "COMPILER_PROVENANCE" if provenance else "NOT_VERIFIED",
        "builder_sha256": digest(Path(__file__).read_bytes()),
        "components": {name: digest(data) for name, data in components.items()},
        "modules": module_hashes, "assets": assets,
        "init_elf": elf, "init_build_provenance": provenance,
        "unchanged_filesystem_components": {name: value for name, value in filesystem_hashes.items()
                                             if name != "/CASPER/INITRD"},
        "initial_memory_bytes": 4 * 1024 * 1024 * 1024,
        "memory_attempts_bytes": [gib << 30 for gib in (4, 3, 2)],
        "ram_base": "0x80000000", "firmware_placement": "0x90000000",
        "placement_scope": "Pinned baseline candidate only; RAM base/placement are not universal platform constants.",
        "memory_rationale": (
            "Pinned wrapper control: 4 GiB reached Linux, memory, disk and vsock on "
            "SM-X736B; 512 MiB with the same released FD stopped in early U-Boot. "
            "This is a verified control configuration, not a universal minimum."),
        "disk_bytes": len(baseline), "challenge_offset": 127 * 1024 * 1024,
        "witness_offset": 127 * 1024 * 1024 + 4096,
        "hardware_validation": "NOT_TESTED", "vm_launched": False,
    }
    if runtime_identity:
        manifest["renderer_runtime_sha256"] = runtime_identity
    manifest["entries"] = [
        {"name": name, "path": name, "sha256": value["sha256"], "bytes": value["bytes"]}
        for name, value in sorted(assets.items())
    ]
    runtime_name = PREFIX + "-manifest.json"
    runtime = (json.dumps(manifest, indent=2) + "\n").encode("utf-8")
    (output / runtime_name).write_bytes(runtime)
    overlay_assets = dict(assets)
    overlay_assets[runtime_name] = {"sha256": digest(runtime), "bytes": len(runtime)}
    overlay = {"baseline_apk_sha256": actual_base_sha, "assets": [
        {"path": "assets/" + name, "file": name, "sha256": value["sha256"], "bytes": value["bytes"]}
        for name, value in sorted(overlay_assets.items())
    ]}
    (output / "overlay-manifest.json").write_text(json.dumps(overlay, indent=2) + "\n")
    print(json.dumps(manifest, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-apk", type=Path, required=True)
    parser.add_argument("--init", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--init-provenance", type=Path)
    parser.add_argument("--renderer-runtime", type=Path)
    parser.add_argument("--base-apk-sha256", default=BASE_SHA)
    args = parser.parse_args()
    build(args.base_apk, args.init, args.output, args.init_provenance,
          args.renderer_runtime, args.base_apk_sha256)
