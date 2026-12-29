#!/usr/bin/env python3
"""
Rebuild libmavk_runtime_probe.so with the Step 2 :mavk errata/replay patch
against an existing MaliBridge Android CMake/Ninja build tree, verify 100%
exported symbol parity against a reference .so, and optionally repack an
existing APK cleanly (preserving all UI/resources/payloads).

Usage:
  python build_mavk_step2.py \
      --ninja-build <android-codec-build-dir> \
      --src-dir <patched-server-src-dir> \
      --out-so <output-libmavk_runtime_probe.so> \
      [--ref-so <baseline-libmavk_runtime_probe.so>] \
      [--in-apk <base.apk> --out-apk <repacked-unsigned.apk>]
"""

import argparse
import hashlib
import os
import shutil
import subprocess as sp
import zipfile
from pathlib import Path


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest().upper()


def find_tool(explicit: str | None, fallback_rel: str) -> Path:
    if explicit:
        return Path(explicit)
    local_app = os.environ.get("LOCALAPPDATA", "")
    if local_app:
        cand = Path(local_app) / fallback_rel
        if cand.exists():
            return cand
    found = shutil.which(Path(fallback_rel).name)
    if found:
        return Path(found)
    raise FileNotFoundError(f"Tool not found: {fallback_rel}")


def ninja_cmd(ninja: Path, build_dir: Path, target: str) -> str:
    out = sp.check_output([str(ninja), "-C", str(build_dir), "-t", "commands", target], text=True)
    return out.splitlines()[-1]


def build_so(
    ninja: Path,
    nm: Path | None,
    build_dir: Path,
    src_dir: Path,
    obj_dir: Path,
    out_so: Path,
    ref_so: Path | None,
) -> Path:
    obj_dir.mkdir(parents=True, exist_ok=True)
    out_so.parent.mkdir(parents=True, exist_ok=True)

    units = [
        ("CMakeFiles/vkbridge_jni.dir/server/uavf_avf_present.c.o", "uavf_avf_present.c", "uavf_avf_present.o"),
        ("CMakeFiles/vkbridge_jni.dir/server/server_main.c.o", "server_main.c", "server_main.o"),
        ("CMakeFiles/vkbridge_jni.dir/server/server_conn.c.o", "server_conn.c", "server_conn.o"),
        ("CMakeFiles/vkbridge_jni.dir/server/server_errata.c.o", "server_errata.c", "server_errata.o"),
        ("CMakeFiles/vkbridge_jni.dir/server/server_errata_cmd.c.o", "server_errata_cmd.c", "server_errata_cmd.o"),
        ("CMakeFiles/vkbridge_jni.dir/server/server_pcache.c.o", "server_pcache.c", "server_pcache.o"),
        ("CMakeFiles/vkbridge_jni.dir/server/server_memory.c.o", "server_memory.c", "server_memory.o"),
        ("CMakeFiles/vkbridge_jni.dir/server/server_instance.c.o", "server_instance.c", "server_instance.o"),
        ("CMakeFiles/vkbridge_jni.dir/server/server_presets.c.o", "server_presets.c", "server_presets.o"),
    ]
    replaced_units = []
    for unit, src_name, obj_name in units:
        src_file = src_dir / src_name
        if not src_file.exists():
            continue
        obj_file = obj_dir / obj_name
        cc = ninja_cmd(ninja, build_dir, unit)
        if cc.count(" -MD -MT ") != 1:
            raise RuntimeError(f"Unexpected ninja compile command for {unit}: {cc}")
        prefix = cc.split(" -MD -MT ")[0]
        idx = prefix.find(" -I")
        if idx <= 0:
            raise RuntimeError(f"No -I flag found in compile command: {prefix}")
        cc_cmd = f'{prefix[:idx]} -I"{src_dir}"{prefix[idx:]} -c "{src_file}" -o "{obj_file}"'
        print(f"=== compile {src_file.name} ===", flush=True)
        p = sp.run(cc_cmd, cwd=build_dir, shell=True, capture_output=True, text=True)
        if p.returncode != 0:
            print("CMD:", cc_cmd)
            print("STDOUT:", p.stdout)
            print("STDERR:", p.stderr)
            raise SystemExit(p.returncode)
        if p.stderr.strip():
            print("WARN:", p.stderr.strip())
        replaced_units.append((unit, obj_file))

    link = ninja_cmd(ninja, build_dir, "libvkbridge_jni.so")
    for pfx in ('cmd.exe /C "cd . && ', 'C:\\WINDOWS\\system32\\cmd.exe /C "cd . && '):
        if link.startswith(pfx):
            link = link[len(pfx):]
            break
    if link.endswith(' && cd ."'):
        link = link[:-len(' && cd ."')]
    if " -o libvkbridge_jni.so " not in link:
        raise RuntimeError(f"Unexpected link command: {link[:200]}")
    link = link.replace(" -o libvkbridge_jni.so ", f' -o "{out_so}" ')
    for unit, obj_file in replaced_units:
        if unit not in link:
            raise RuntimeError(f"{unit} not found in link command")
        link = link.replace(unit, f'"{obj_file}"')

    print(f"=== link {out_so.name} ===", flush=True)
    p = sp.run(link, cwd=build_dir, shell=True, capture_output=True, text=True)
    if p.returncode != 0:
        print("STDOUT:", p.stdout)
        print("STDERR:", p.stderr)
        raise SystemExit(p.returncode)
    print(f"BUILT {out_so.name}: {out_so.stat().st_size} bytes SHA256={sha256_file(out_so)}", flush=True)

    if ref_so and nm:
        def syms(so_path: Path) -> set[str]:
            out = sp.check_output([str(nm), "-D", "--defined-only", str(so_path)], text=True)
            return {line.split()[-1] for line in out.splitlines() if line.strip()}

        s_ref = syms(ref_so)
        s_new = syms(out_so)
        missing = sorted(s_ref - s_new)
        extra = sorted(s_new - s_ref)
        print(f"Symbol parity: ref={len(s_ref)} new={len(s_new)} missing={len(missing)} extra={len(extra)}", flush=True)
        if missing:
            print("MISSING SYMBOLS:", missing[:20])
            raise SystemExit(1)

    return out_so


def repack_apk(in_apk: Path, out_apk: Path, so_out: Path) -> Path:
    print(f"=== repack APK from {in_apk.name} ===", flush=True)
    replaced = False
    with zipfile.ZipFile(in_apk, "r") as zin, zipfile.ZipFile(out_apk, "w", allowZip64=True) as zout:
        for info in zin.infolist():
            name = info.filename
            if name.startswith("META-INF/") and (
                name.endswith(".SF")
                or name.endswith(".RSA")
                or name.endswith(".DSA")
                or name.endswith(".EC")
                or name == "META-INF/MANIFEST.MF"
            ):
                continue
            if name == "lib/arm64-v8a/libmavk_runtime_probe.so":
                zi = zipfile.ZipInfo(name, date_time=info.date_time)
                zi.compress_type = info.compress_type
                zi.external_attr = info.external_attr
                zout.writestr(zi, so_out.read_bytes(), compress_type=info.compress_type)
                replaced = True
                print(f"  replaced {name} (comp={info.compress_type})", flush=True)
                continue
            zi = zipfile.ZipInfo(name, date_time=info.date_time)
            zi.compress_type = info.compress_type
            zi.external_attr = info.external_attr
            with zin.open(info, "r") as src, zout.open(zi, "w") as dst:
                shutil.copyfileobj(src, dst, length=4 * 1024 * 1024)
    if not replaced:
        raise RuntimeError("lib/arm64-v8a/libmavk_runtime_probe.so not found in input APK")
    print(f"REPACKED {out_apk.name}: {out_apk.stat().st_size} bytes", flush=True)
    return out_apk


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--ninja-build", required=True, type=Path)
    ap.add_argument("--src-dir", required=True, type=Path)
    ap.add_argument("--out-so", required=True, type=Path)
    ap.add_argument("--obj-dir", type=Path, default=None)
    ap.add_argument("--ref-so", type=Path, default=None)
    ap.add_argument("--ninja", default=None)
    ap.add_argument("--llvm-nm", default=None)
    ap.add_argument("--in-apk", type=Path, default=None)
    ap.add_argument("--out-apk", type=Path, default=None)
    args = ap.parse_args()

    ninja = find_tool(args.ninja, "Android/Sdk/cmake/3.22.1/bin/ninja.exe")
    nm = None
    if args.ref_so:
        nm = find_tool(args.llvm_nm, "Android/Sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-nm.exe")
    obj_dir = args.obj_dir or (args.out_so.parent / "obj")

    so = build_so(ninja, nm, args.ninja_build, args.src_dir, obj_dir, args.out_so, args.ref_so)
    if args.in_apk and args.out_apk:
        repack_apk(args.in_apk, args.out_apk, so)


if __name__ == "__main__":
    main()
