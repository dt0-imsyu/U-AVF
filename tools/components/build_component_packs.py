#!/usr/bin/env python3
"""Build OpenAVF modular component packs, compute SHA-256 manifests, and publish to GitHub Releases.

Packages real runtime assets into 4 modular `.zip` component archives:
  1. diagnostics-pack     (also kept built-in inside the APK for offline diagnostics)
  2. ubuntu-runtime-pack  (UEFI/EDK2 loader, boot overlays, guest scripts)
  3. windows-runtime-pack (Windows ARM64 WinPE/UEFI/setup runtime + wrapper)
  4. windows-driver-pack  (MaliBridge/VirtIO Windows ARM64 driver archive, base 31.0.179.6)

Generates `components.json` and optionally uploads all packs to the pre-release tag
`components-staging` on `dt0-imsyu/U-AVF` via `gh release` (never touches `main` or creates a 1.3 release).
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import shutil
import struct
import subprocess
import sys
import zipfile
from pathlib import Path
from typing import Any

DEFAULT_REPO = "dt0-imsyu/U-AVF"
DEFAULT_TAG = "components-staging"
DEFAULT_OUT_DIR = Path("scratch/component_packs")
DEFAULT_BASE_APK = Path("scratch/releaseqa-base.apk")
DEFAULT_DRIVER_DIR = Path("tools/windows-graphics/driver179")

DIAGNOSTICS_ASSETS = [
    "uavf-compat125-v1-boot.img",
    "uavf-compat125-v1-wrapper.Image",
    "uavf-compat125-v1-manifest.json",
]

UBUNTU_DEDUP_IMAGES = [
    "uavf-install-platform-prefix-gdm-share.img",
    "uavf-install-platform-mavk-r2.img",
    "uavf-compat125-ubuntu-installer.img",
    "uavf-compat125-software-x11-prefix.img",
    "p7-platform-prefix-virgl-gbm-linux-first-cu120-xdamage-composite-overlay.img",
    "p7-platform-prefix-mavk-live.img",
    "uavf-live-encoded-geometry-prefix.img",
]

UBUNTU_NON_IMAGE_ASSETS = [
    "u-boot-wrapper-v24.Image",
    "p33-gpt-trailer.bin",
    "uavf-mavk-runtime.json",
    "winavf-frame-bridge.py",
    "uavf-encoded-capture.py",
    "uavf-encoded-display.py",
    "uavf-control.py",
    "uavf-clipboard.py",
    "uavf-safe-jit.py",
    "install-uavf-clipboard-addon.sh",
    "install-uavf-clipboard-user.sh",
    "install-uavf-control-addon.sh",
    "install-uavf-encoded-addon.sh",
    "stage-uavf-safe-jit.sh",
    "uavf-encoded@.service",
    "uavf-encoded.socket",
    "uavf-control@.service",
    "uavf-control.socket",
    "uavf-clipboard@.service",
    "uavf-clipboard.socket",
]

WINDOWS_RUNTIME_PREFIX = "windows-setup/"
WINDOWS_RUNTIME_EXTRA = ["u-boot-wrapper-v24.Image"]

# Strictly runtime driver/package files only — exclude markdown notes (e.g. heaven/submit-handoff.md),
# build/test scripts (.py), and source (.c/.inc) from windows-driver-pack.
DRIVER_EXTENSIONS = {".inf", ".cat", ".sys", ".dll", ".exe", ".conf", ".json", ".cer"}
EXCLUDED_DRIVER_FILENAMES = {"submit-handoff.md", "driver-manifest.json"}


def parse_inf_requirements(inf_text: str) -> tuple[list[str], str]:
    """Parse `[SourceDisksFiles]` and `CatalogFile=` from a Windows `.inf` file."""
    required: list[str] = []
    catalog = ""
    in_source_files = False
    for raw in inf_text.splitlines():
        line = raw.split(";", 1)[0].strip()
        if not line:
            continue
        if line.startswith("[") and line.endswith("]"):
            sec = line[1:-1].strip().lower()
            in_source_files = sec.startswith("sourcedisksfiles")
            continue
        if "=" in line:
            lhs, rhs = line.split("=", 1)
            key = lhs.strip()
            val = rhs.strip().strip('"')
            if key.lower() == "catalogfile" and val:
                catalog = val
            elif in_source_files and key:
                fname = key.strip('"')
                if fname and fname not in required:
                    required.append(fname)
    if catalog and catalog not in required:
        required.append(catalog)
    return required, catalog


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def write_zip_from_entries(
    dest: Path,
    meta: dict[str, Any],
    entries: list[tuple[str, bytes]],
    compresslevel: int = 6,
) -> tuple[int, int, str]:
    dest.parent.mkdir(parents=True, exist_ok=True)
    unpacked = 0
    meta_bytes = (json.dumps(meta, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    with zipfile.ZipFile(dest, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=compresslevel) as zout:
        zout.writestr("component-meta.json", meta_bytes)
        unpacked += len(meta_bytes)
        for rel_name, payload in entries:
            zout.writestr(rel_name, payload)
            unpacked += len(payload)
    archive_bytes = dest.stat().st_size
    digest = sha256_file(dest)
    return archive_bytes, unpacked, digest


def build_pack_from_apk(
    apk: zipfile.ZipFile,
    dest: Path,
    comp_id: str,
    version: str,
    asset_names: list[str],
    compresslevel: int = 6,
) -> tuple[int, int, str, int]:
    dest.parent.mkdir(parents=True, exist_ok=True)
    apk_names = set(apk.namelist())
    meta = {
        "id": comp_id,
        "version": version,
        "builtAtUtc": dt.datetime.now(tz=dt.timezone.utc).isoformat(),
        "source": "build_component_packs.py",
    }
    meta_bytes = (json.dumps(meta, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    unpacked = len(meta_bytes)
    count = 0
    with zipfile.ZipFile(dest, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=compresslevel) as zout:
        zout.writestr("component-meta.json", meta_bytes)
        for rel in asset_names:
            apk_key = "assets/" + rel
            if apk_key not in apk_names:
                continue
            info = apk.getinfo(apk_key)
            # Stream chunk-by-chunk so large images do not spike host RAM.
            with apk.open(info, "r") as src, zout.open(rel, "w") as dst:
                while True:
                    chunk = src.read(1 << 20)
                    if not chunk:
                        break
                    dst.write(chunk)
                    unpacked += len(chunk)
            count += 1
    if count == 0:
        raise RuntimeError(f"No matching assets found in APK for {comp_id}")
    return dest.stat().st_size, unpacked, sha256_file(dest), count


def build_ubuntu_dedup_pack(
    apk: zipfile.ZipFile,
    dest: Path,
    version: str,
) -> tuple[int, int, str, int]:
    """Build a bit-exact content-addressed deduplicated `ubuntu-runtime-pack` archive.

    Deduplicates identical 512-byte sectors (content-addressed by exact byte value / SHA-256)
    across all 7 Ubuntu 128 MiB FAT32 boot images into `dedup/pool.bin` + compact run-length
    indices (`dedup/<name>.idx`) + `dedup/manifest.json` with exact whole-image SHA-256 digests.
    Drops unused diagnostics-only `uavf-compat125-v1-kernel.Image`/`initrd.gz` (110 MB).
    """
    dest.parent.mkdir(parents=True, exist_ok=True)
    apk_names = set(apk.namelist())
    sector = 512
    zero_sec = b"\x00" * sector

    pool_map: dict[bytes, int] = {}
    pool_chunks: list[bytes] = []
    image_entries: list[dict[str, Any]] = []
    index_blobs: list[tuple[str, bytes]] = []
    unpacked_total = 0

    for rel in UBUNTU_DEDUP_IMAGES:
        apk_key = "assets/" + rel
        if apk_key not in apk_names:
            continue
        data = apk.read(apk_key)
        if len(data) % sector != 0:
            raise RuntimeError(f"Ubuntu image {rel} length {len(data)} is not sector-aligned")
        img_sha = hashlib.sha256(data).hexdigest()
        runs: list[tuple[int, int]] = []
        cur_start = -1
        cur_len = 0
        for off in range(0, len(data), sector):
            blk = data[off : off + sector]
            if blk == zero_sec:
                idx = 0
            else:
                idx = pool_map.get(blk)
                if idx is None:
                    pool_chunks.append(blk)
                    idx = len(pool_chunks)
                    pool_map[blk] = idx
            if cur_len == 0:
                cur_start = idx
                cur_len = 1
            elif idx == 0 and cur_start == 0:
                cur_len += 1
            elif idx > 0 and cur_start > 0 and idx == cur_start + cur_len:
                cur_len += 1
            else:
                runs.append((cur_start, cur_len))
                cur_start = idx
                cur_len = 1
        if cur_len > 0:
            runs.append((cur_start, cur_len))

        idx_buf = bytearray(len(runs) * 8)
        for i, (s_idx, r_len) in enumerate(runs):
            struct.pack_into(">II", idx_buf, i * 8, s_idx, r_len)
        idx_rel = f"dedup/{rel}.idx"
        index_blobs.append((idx_rel, bytes(idx_buf)))
        image_entries.append({
            "name": rel,
            "indexFile": idx_rel,
            "sizeBytes": len(data),
            "sha256": img_sha,
        })
        unpacked_total += len(data)

    if not image_entries:
        raise RuntimeError("No Ubuntu .img assets found in base APK")

    dedup_manifest = {
        "format": "uavf-sector-dedup-v1",
        "sectorBytes": sector,
        "poolFile": "dedup/pool.bin",
        "uniqueSectors": len(pool_chunks),
        "images": image_entries,
    }
    dedup_manifest_bytes = (json.dumps(dedup_manifest, indent=2) + "\n").encode("utf-8")

    meta = {
        "id": "ubuntu-runtime-pack",
        "version": version,
        "builtAtUtc": dt.datetime.now(tz=dt.timezone.utc).isoformat(),
        "source": "build_component_packs.py",
        "dedupFormat": "uavf-sector-dedup-v1",
    }
    meta_bytes = (json.dumps(meta, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    unpacked_total += len(meta_bytes)

    non_img_count = 0
    with zipfile.ZipFile(dest, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zout:
        zout.writestr("component-meta.json", meta_bytes)
        zout.writestr("dedup/manifest.json", dedup_manifest_bytes)
        for idx_rel, idx_bytes in index_blobs:
            zout.writestr(idx_rel, idx_bytes)
        # Store pool.bin with ZIP_STORED (high-entropy compressed kernel/zstd sectors: ~0.6% delta,
        # 5x faster extraction on mobile devices with zero CPU overhead).
        pool_info = zipfile.ZipInfo("dedup/pool.bin")
        pool_info.compress_type = zipfile.ZIP_STORED
        with zout.open(pool_info, "w") as pout:
            for chunk in pool_chunks:
                pout.write(chunk)
        for rel in UBUNTU_NON_IMAGE_ASSETS:
            apk_key = "assets/" + rel
            if apk_key not in apk_names:
                continue
            payload = apk.read(apk_key)
            zout.writestr(rel, payload)
            unpacked_total += len(payload)
            non_img_count += 1

    # Reserve temporary space for pool.bin during on-device assembly in unpackedBytes estimate.
    pool_bytes = len(pool_chunks) * sector
    required_unpacked = unpacked_total + pool_bytes
    return dest.stat().st_size, required_unpacked, sha256_file(dest), len(image_entries) + non_img_count


def build_driver_pack(driver_dir: Path, dest: Path, version: str) -> tuple[int, int, str, int]:
    if not driver_dir.is_dir():
        raise RuntimeError(f"Driver directory not found: {driver_dir}")
    entries: list[tuple[str, bytes]] = []
    present_by_lower: dict[str, str] = {}
    inf_files: list[tuple[str, str]] = []
    file_records: list[dict[str, Any]] = []

    for path in sorted(driver_dir.rglob("*")):
        if not path.is_file():
            continue
        if path.name.lower() in EXCLUDED_DRIVER_FILENAMES:
            continue
        if path.suffix.lower() not in DRIVER_EXTENSIONS:
            continue
        rel = "windows-drivers/" + path.relative_to(driver_dir).as_posix()
        data = path.read_bytes()
        entries.append((rel, data))
        present_by_lower[path.name.lower()] = rel
        file_records.append({
            "path": rel,
            "name": path.name,
            "bytes": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
        })
        if path.suffix.lower() == ".inf":
            inf_files.append((rel, data.decode("utf-8", errors="replace")))

    required_all: list[str] = []
    missing_all: list[str] = []
    present_required: list[str] = []
    modules: list[dict[str, Any]] = []

    for inf_rel, inf_text in inf_files:
        req, _ = parse_inf_requirements(inf_text)
        mod_missing = []
        mod_present = []
        for fname in req:
            if fname not in required_all:
                required_all.append(fname)
            if fname.lower() in present_by_lower:
                mod_present.append(fname)
                if fname not in present_required:
                    present_required.append(fname)
            else:
                mod_missing.append(fname)
                if fname not in missing_all:
                    missing_all.append(fname)
        inf_lower = inf_rel.lower()
        category = (
            "gpu" if "gpu" in inf_lower
            else "input" if ("vhf" in inf_lower or "hid" in inf_lower or "input" in inf_lower)
            else "audio" if ("snd" in inf_lower or "audio" in inf_lower)
            else "network" if ("net" in inf_lower or "kvm" in inf_lower)
            else "gpu"
        )
        mod_completeness = (
            "complete" if (req and not mod_missing)
            else "manifest_only" if not mod_present
            else "incomplete"
        )
        modules.append({
            "id": f"{category}-{Path(inf_rel).stem.lower()}",
            "category": category,
            "type": "inf",
            "version": version,
            "infPath": inf_rel,
            "completeness": mod_completeness,
            "requiredFiles": req,
            "presentFiles": mod_present,
            "missingFiles": mod_missing,
        })

    if not required_all:
        completeness = "manifest_only"
    elif not missing_all:
        completeness = "complete"
    elif not present_required:
        completeness = "manifest_only"
    else:
        completeness = "incomplete"

    manifest_info = {
        "schemaVersion": 2,
        "driverVersion": version,
        "architecture": "ARM64",
        "completeness": completeness,
        "requiredFiles": required_all,
        "presentFiles": present_required,
        "missingFiles": missing_all,
        "modules": modules,
        "files": file_records,
    }
    entries.append((
        "windows-drivers/driver-manifest.json",
        (json.dumps(manifest_info, indent=2) + "\n").encode("utf-8"),
    ))
    meta = {
        "id": "windows-driver-pack",
        "version": version,
        "completeness": completeness,
        "missingFilesCount": len(missing_all),
        "builtAtUtc": dt.datetime.now(tz=dt.timezone.utc).isoformat(),
        "source": "build_component_packs.py",
    }
    arch, unp, sha = write_zip_from_entries(dest, meta, entries, compresslevel=9)
    print(
        f"  [driver-audit] completeness={completeness} present={len(present_required)}/{len(required_all)} "
        f"missing={len(missing_all)}"
    )
    return arch, unp, sha, len(entries)


def find_gh() -> str:
    for candidate in (
        shutil.which("gh"),
        r"C:\Program Files\GitHub CLI\gh.exe",
    ):
        if candidate and Path(candidate).is_file():
            return candidate
    raise RuntimeError("GitHub CLI (`gh`) not found")


def publish_to_github(repo: str, tag: str, target_branch: str, files: list[Path]) -> None:
    gh = find_gh()
    view = subprocess.run(
        [gh, "release", "view", tag, "--repo", repo],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    if view.returncode != 0:
        notes = (
            "Staging pre-release channel for OpenAVF 1.3 modular components (`components.json`).\n\n"
            "Do not use as a public 1.3 release."
        )
        subprocess.run(
            [
                gh, "release", "create", tag,
                "--repo", repo,
                "--target", target_branch,
                "--prerelease",
                "--title", f"OpenAVF Components ({tag})",
                "--notes", notes,
            ],
            check=True,
        )
    cmd = [gh, "release", "upload", tag, "--repo", repo, "--clobber"] + [str(f) for f in files]
    subprocess.run(cmd, check=True)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-apk", type=Path, default=DEFAULT_BASE_APK,
                        help="Fat APK containing real guest assets (default: scratch/releaseqa-base.apk)")
    parser.add_argument("--driver-dir", type=Path, default=DEFAULT_DRIVER_DIR,
                        help="Directory with Windows ARM64 driver files (default: tools/windows-graphics/driver179)")
    parser.add_argument("--output-dir", type=Path, default=DEFAULT_OUT_DIR,
                        help="Output directory for packs and components.json")
    parser.add_argument("--repo", default=DEFAULT_REPO, help="GitHub repo owner/name")
    parser.add_argument("--tag", default=DEFAULT_TAG, help="Release tag (default: components-staging)")
    parser.add_argument("--target-branch", default="staging", help="Branch for pre-release tag creation")
    parser.add_argument("--diag-version", default="1.2.5")
    parser.add_argument("--ubuntu-version", default="1.3.0")
    parser.add_argument("--windows-version", default="1.3.0")
    parser.add_argument("--driver-version", default="31.0.179.6")
    parser.add_argument("--packs", nargs="*",
                        default=["diagnostics-pack", "ubuntu-runtime-pack", "windows-runtime-pack", "windows-driver-pack"],
                        help="Subset of packs to build")
    parser.add_argument("--publish", action="store_true",
                        help="Upload built packs and components.json to the GitHub pre-release tag")
    args = parser.parse_args(argv)

    if not args.base_apk.is_file():
        print(f"ERROR: base APK not found: {args.base_apk}", file=sys.stderr)
        return 2

    out_dir: Path = args.output_dir
    out_dir.mkdir(parents=True, exist_ok=True)
    base_url = f"https://github.com/{args.repo}/releases/download/{args.tag}/"

    built_files: list[Path] = []
    manifest_components: list[dict[str, Any]] = []

    with zipfile.ZipFile(args.base_apk, "r") as apk:
        apk_all = apk.namelist()
        win_setup_assets = sorted(
            n[len("assets/"):] for n in apk_all if n.startswith("assets/" + WINDOWS_RUNTIME_PREFIX)
        ) + WINDOWS_RUNTIME_EXTRA

        if "diagnostics-pack" in args.packs:
            fname = f"diagnostics-pack-{args.diag_version}.zip"
            dest = out_dir / fname
            arch, unp, sha, nfiles = build_pack_from_apk(
                apk, dest, "diagnostics-pack", args.diag_version, DIAGNOSTICS_ASSETS, compresslevel=6
            )
            print(f"[diagnostics-pack] {fname}: {arch/1e6:.2f} MB zip / {unp/1e6:.2f} MB raw ({nfiles} files) sha256={sha[:16]}...")
            built_files.append(dest)
            manifest_components.append({
                "id": "diagnostics-pack",
                "name": "Diagnostics Probe",
                "nameRu": "Диагностический зонд",
                "description": "Compact AVF probe for Ubuntu and Windows SMP/ACPI verification",
                "descriptionRu": "Компактный AVF-зонд для полного VM-теста Ubuntu и Windows SMP/ACPI",
                "version": args.diag_version,
                "bundledVersion": "1.2.5",
                "archiveBytes": arch,
                "unpackedBytes": unp,
                "url": base_url + fname,
                "sha256": sha,
                "minAppVersion": "1.3.0",
                "icon": "shield",
            })

        if "ubuntu-runtime-pack" in args.packs:
            fname = f"ubuntu-runtime-pack-{args.ubuntu_version}.zip"
            dest = out_dir / fname
            arch, unp, sha, nfiles = build_ubuntu_dedup_pack(apk, dest, args.ubuntu_version)
            print(f"[ubuntu-runtime-pack] {fname}: {arch/(1024*1024):.2f} MiB zip / {unp/(1024*1024):.2f} MiB est-space ({nfiles} logical files, dedup v1) sha256={sha[:16]}...")
            built_files.append(dest)
            manifest_components.append({
                "id": "ubuntu-runtime-pack",
                "name": "Ubuntu Runtime",
                "nameRu": "Среда Ubuntu",
                "description": "UEFI/EDK2 loader, boot overlays, and guest services for Ubuntu ARM64",
                "descriptionRu": "Загрузчик UEFI/EDK2, системные образы и службы для запуска Ubuntu ARM64",
                "version": args.ubuntu_version,
                "bundledVersion": "",
                "archiveBytes": arch,
                "unpackedBytes": unp,
                "url": base_url + fname,
                "sha256": sha,
                "minAppVersion": "1.3.0",
                "icon": "ubuntu",
            })

        if "windows-runtime-pack" in args.packs:
            fname = f"windows-runtime-pack-{args.windows_version}.zip"
            dest = out_dir / fname
            arch, unp, sha, nfiles = build_pack_from_apk(
                apk, dest, "windows-runtime-pack", args.windows_version, win_setup_assets, compresslevel=9
            )
            print(f"[windows-runtime-pack] {fname}: {arch/1e6:.2f} MB zip / {unp/1e6:.2f} MB raw ({nfiles} files) sha256={sha[:16]}...")
            built_files.append(dest)
            manifest_components.append({
                "id": "windows-runtime-pack",
                "name": "Windows Runtime",
                "nameRu": "Среда Windows",
                "description": "UEFI/EDK2, EFI shim, and WinPE setup runtime for Windows 11 ARM64",
                "descriptionRu": "UEFI/EDK2, EFI-шим и рантайм установки и загрузки Windows 11 ARM64",
                "version": args.windows_version,
                "bundledVersion": args.windows_version,
                "archiveBytes": arch,
                "unpackedBytes": unp,
                "url": base_url + fname,
                "sha256": sha,
                "minAppVersion": "1.3.0",
                "icon": "windows",
            })

    if "windows-driver-pack" in args.packs:
        fname = f"windows-driver-pack-{args.driver_version}.zip"
        dest = out_dir / fname
        arch, unp, sha, nfiles = build_driver_pack(args.driver_dir, dest, args.driver_version)
        print(f"[windows-driver-pack] {fname}: {arch/1e6:.2f} MB zip / {unp/1e6:.2f} MB raw ({nfiles} files) sha256={sha[:16]}...")
        built_files.append(dest)
        manifest_components.append({
            "id": "windows-driver-pack",
            "name": "Windows Drivers",
            "nameRu": "Драйверы Windows",
            "description": "MaliBridge GPU & VirtIO ARM64 driver archive with rollback support",
            "descriptionRu": "Архив драйверов графики и VirtIO для Windows ARM64 с поддержкой отката",
            "version": args.driver_version,
            "bundledVersion": "",
            "archiveBytes": arch,
            "unpackedBytes": unp,
            "url": base_url + fname,
            "sha256": sha,
            "minAppVersion": "1.3.0",
            "icon": "gpu",
        })

    # Preserve previously published versions in each component's `versions` array when rebuilding
    manifest_path = out_dir / "components.json"
    existing_versions: dict[str, list[dict[str, Any]]] = {}
    if manifest_path.is_file():
        try:
            prev = json.loads(manifest_path.read_text(encoding="utf-8"))
            for item in prev.get("components", []):
                cid = item.get("id", "")
                if not cid:
                    continue
                vlist = list(item.get("versions", []))
                if not vlist and item.get("version") and item.get("url"):
                    vlist.append({
                        "version": item["version"],
                        "archiveBytes": item.get("archiveBytes", 0),
                        "unpackedBytes": item.get("unpackedBytes", 0),
                        "url": item["url"],
                        "sha256": item.get("sha256", ""),
                        "minAppVersion": item.get("minAppVersion", "1.3.0"),
                    })
                existing_versions[cid] = vlist
        except Exception:
            pass

    for comp in manifest_components:
        cid = comp["id"]
        by_ver: dict[str, dict[str, Any]] = {}
        for old_v in existing_versions.get(cid, []):
            if old_v.get("version") and old_v.get("url"):
                by_ver[old_v["version"]] = old_v
        by_ver[comp["version"]] = {
            "version": comp["version"],
            "archiveBytes": comp["archiveBytes"],
            "unpackedBytes": comp["unpackedBytes"],
            "url": comp["url"],
            "sha256": comp["sha256"],
            "minAppVersion": comp["minAppVersion"],
        }
        comp["versions"] = list(by_ver.values())

    manifest = {
        "schemaVersion": 1,
        "channel": args.tag,
        "generatedAt": dt.datetime.now(tz=dt.timezone.utc).isoformat(),
        "components": manifest_components,
    }
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    built_files.append(manifest_path)
    print(f"Wrote manifest: {manifest_path}")

    if args.publish:
        print(f"Publishing {len(built_files)} files to {args.repo} pre-release tag `{args.tag}`...")
        publish_to_github(args.repo, args.tag, args.target_branch, built_files)
        print("Publish complete.")

    return 0


if __name__ == "__main__":
    sys.exit(main())
