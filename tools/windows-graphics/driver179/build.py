"""Build all three QA ICDs with native Vulkan features.

The default 179.1 package retains the signed 178.4 miniport. For 179.2,
pass --vidpn720 pointing to vidpn720.sys from build-vidpn720.py.
"""
from pathlib import Path
import argparse
import hashlib
import json
import shutil
import subprocess as sp

import pefile

parser = argparse.ArgumentParser()
parser.add_argument("base", type=Path, help="QA workspace with driver178, driver179, stage6 and work169")
parser.add_argument("tools", type=Path)
parser.add_argument("maintenance", type=Path)
parser.add_argument("output", type=Path)
parser.add_argument("--publisher", required=True, help="QA signing certificate thumbprint")
parser.add_argument("--vidpn720", type=Path, metavar="SYS",
                    help="Package the verified unsigned 720p miniport from build-vidpn720.py as 179.2")
args = parser.parse_args()
BASE, T, R = args.base.resolve(), args.tools.resolve(), args.maintenance.resolve()
S6 = BASE / "stage6"
SRC_179 = S6 / "src_icd179"
OUT_179 = args.output.resolve()
version = "179_5" if args.vidpn720 else "179_1"
DST_DRV = OUT_179 / f"driver{version}"
DST_DRV.mkdir(parents=True, exist_ok=False)
SHA1 = args.publisher
LLVM = T / "toolchains/llvm-mingw-20260826-clean-extract/llvm-mingw-20260826-ucrt-x86_64/bin"
MAKECAT = r"C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64\makecat.exe"
SIGNTOOL = r"C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64\signtool.exe"


def run(cmd, cwd=None, label="cmd"):
    print(f"=== {label} ===", flush=True)
    p = sp.run(list(map(str, cmd)), cwd=cwd, capture_output=True, text=True)
    if p.returncode != 0:
        print("CMD:", " ".join(map(str, cmd)))
        print("STDOUT:", p.stdout[-3000:])
        print("STDERR:", p.stderr[-3000:])
        raise RuntimeError(f"{label} failed rc={p.returncode}")
    return p.stdout

spec = json.loads((BASE / "work169/inputs.json").read_text())
base_flags = [
    "-iquote", str(SRC_179),
    "-iquote", str(S6 / "src_icd177"),
    "-iquote", str(BASE / "work168"),
    "-iquote", str(BASE / "work162"),
    "-iquote", str(R / "qa-1584-ledger133"),
    "-iquote", str(R / "qa-1421-pull81"),
    "-I", str(SRC_179),
    "-I", str(S6 / "src_icd177"),
    "-I", str(BASE / "work168"),
    "-I", str(BASE / "work162"),
    "-I", str(R / "qa-1589-format134"),
    "-I", str(R / "qa-1584-ledger133"),
    "-I", str(R / "qa-1571-direct129/lib"),
    "-I", str(R / "qa-combined-audio-receiver/dec17-ahb-present-boundary-offline/producer-build/rotated-frame-receipt"),
    *[f for f in spec["flags"] if f != "-Werror"],
    "-Wno-pointer-to-int-cast",
    "-Wno-int-to-pointer-cast",
    "-Wno-incompatible-pointer-types",
]

# Recompile user-mode ICD units with 179.5 optimizations across all 3 arches:
# - phys179.c: 2000ms memory budget cache
# - descriptor177.c: overflow pool leak safeguard (p->grown < 0)
# - wsi179_3.c: retire completed writes for unmapped/freed allocations in q1390_publish_exact_all
# - queue179_3.c: MAX_REFS=256, 96ms q76_join window, and q1390_sem_signal_submitted()
# - icd179_5.c / query179_5.c: bypass cross-thread async barrier (VKB_CALL_POLL) on
#   vkWaitSemaphores and vkGetQueryPoolResults(WAIT_BIT) when already submitted, plus
#   cache-hit shortcut for already-ready WAIT_BIT queries
RECOMPILE_179 = {
    "physdev": Path(__file__).with_name("phys179.c"),
    "descriptor": Path(__file__).with_name("descriptor177.c"),
    "wsi_win32": Path(__file__).with_name("wsi179_3.c"),
    "queue1390": Path(__file__).with_name("queue179_3.c"),
    "icd": Path(__file__).with_name("icd179_5.c"),
    "query": Path(__file__).with_name("query179_5.c"),
}


def build_icd_arch(arch, cc_name, extra_cflags, extra_ldflags, expect_machine):
    cc = LLVM / cc_name
    adir = OUT_179 / arch
    adir.mkdir(parents=True, exist_ok=True)
    arm_obj = dict(spec["obj"]) if arch == "arm64" else {}
    objs = []
    for order_o in spec["order"]:
        stem = order_o[:-2]
        if stem in RECOMPILE_179:
            o_path = adir / order_o
            run([cc, *base_flags, *extra_cflags, "-c", str(RECOMPILE_179[stem]), "-o", str(o_path)],
                label=f"icd179 {arch}/{order_o}")
            objs.append(str(o_path))
            continue
        for p in (S6 / "out_icd179" / arch / order_o, S6 / "out_icd178" / arch / order_o, S6 / "out_icd177" / arch / order_o, S6 / "out_icd" / arch / order_o):
            if p.exists():
                objs.append(str(p))
                break
        else:
            if arch == "arm64" and order_o in arm_obj and Path(arm_obj[order_o]).exists():
                objs.append(arm_obj[order_o])
            else:
                raise RuntimeError(f"Missing {arch}/{order_o}")
    icd_dll = adir / "vulkan_malibridge.dll"
    run([
        cc, "-shared", "-static-libgcc", "-Wl,--no-undefined", "-Wl,--no-insert-timestamp",
        *extra_ldflags, *objs, str(SRC_179 / "vulkan_malibridge.def"),
        "-lws2_32", "-ladvapi32", "-lgdi32", "-luser32",
        "-Wl,-Bstatic", "-lpthread", "-Wl,-Bdynamic", "-o", str(icd_dll)
    ], label=f"link icd179 {arch}")
    pe = pefile.PE(str(icd_dll), fast_load=False)
    if pe.FILE_HEADER.Machine != expect_machine:
        raise ValueError(f"Wrong PE machine for {arch}")

build_icd_arch("arm64", "aarch64-w64-mingw32-clang.exe", [], [], 0xAA64)
build_icd_arch("arm64ec", "arm64ec-w64-mingw32-clang.exe", [], [], 0x8664)
build_icd_arch("x86", "i686-w64-mingw32-clang.exe", ["-march=pentium4"], ["-Wl,--kill-at"], 0x014C)


def copy_pinned(src, name, digest):
    if hashlib.sha256(src.read_bytes()).hexdigest() != digest:
        raise ValueError(f"Unexpected QA input: {src}")
    shutil.copy2(src, DST_DRV / name)


# Reuse only the signed QA baseline payloads, never arbitrary files in the input folder.
for row in Path(__file__).with_name("baseline.sha256").read_text(encoding="ascii").splitlines():
    digest, name = row.split()
    copy_pinned(BASE / "driver179" / name, name, digest)
if args.vidpn720:
    kmd_sha = hashlib.sha256(args.vidpn720.read_bytes()).hexdigest()
    if kmd_sha == "aba081b0573c037c70faacf87656a91ea72cfaf315daf9d4ccf243f9c02c46e7":
        shutil.copy2(args.vidpn720, DST_DRV / "uavfgpu.sys")
        run([SIGNTOOL, "sign", "/v", "/fd", "SHA256", "/sha1", SHA1, "/s", "My",
             str(DST_DRV / "uavfgpu.sys")], label="sign 720p KMD")
    elif kmd_sha == "8bb3d7fc64f946e96b0120183400486af0f4775ce8a44444ee6d6fdd2693cffc":
        shutil.copy2(args.vidpn720, DST_DRV / "uavfgpu.sys")
    else:
        raise ValueError(f"Unexpected vidpn720 KMD SHA256: {kmd_sha}")
else:
    copy_pinned(BASE / "driver178/uavfgpu.sys", "uavfgpu.sys",
                "4e79e17384870e05162234961f84a16feed8c7636b3d81b63819c9600f846262")
copy_pinned(S6 / "uavf-vkb-relay179.exe", "uavf-vkb-relay.exe",
            "d7d7060b816b23dad6b4217685a6c070fe8bd8231de6f82491db3bc0f6535c65")
inf = Path(__file__).with_name("uavfgpu.inf").read_text(encoding="ascii")
if args.vidpn720:
    if inf.count("31.0.179.1") != 1:
        raise ValueError("Unexpected baseline INF version")
    inf = inf.replace("31.0.179.1", "31.0.179.5")
(DST_DRV / "uavfgpu.inf").write_text(inf, encoding="ascii", newline="\r\n")
for arch, prefix in [("arm64", ""), ("arm64ec", "ec_"), ("x86", "x86_")]:
    rel = prefix + "vulkan_malibridge.dll"
    shutil.copy2(OUT_179 / arch / "vulkan_malibridge.dll", DST_DRV / rel)
    run([SIGNTOOL, "sign", "/v", "/fd", "SHA256", "/sha1", SHA1, "/s", "My", str(DST_DRV / rel)], label=f"sign {rel}")

all_files = sorted(p.name for p in DST_DRV.iterdir() if p.is_file() and p.name not in ("uavfgpu.cat", "uavfgpu.cdf"))
cdf = ["[CatalogHeader]", "Name=uavfgpu.cat", "ResultDir=.", "PublicVersion=0x0000001", "CatalogVersion=2", "HashAlgorithms=SHA256", "PageHashes=false", "", "[CatalogFiles]"]
for name in all_files:
    cdf.append(f"<hash>{name}={name}")
(DST_DRV / "uavfgpu.cdf").write_text("\n".join(cdf) + "\n", encoding="ascii", newline="\r\n")
run([MAKECAT, "-v", "uavfgpu.cdf"], cwd=DST_DRV, label="makecat uavfgpu.cat")
(DST_DRV / "uavfgpu.cdf").unlink()
run([SIGNTOOL, "sign", "/v", "/fd", "SHA256", "/sha1", SHA1, "/s", "My", str(DST_DRV / "uavfgpu.cat")], label="sign uavfgpu.cat")
print(f"DRIVER{version}_READY:", DST_DRV, flush=True)
