import os, sys, shutil, subprocess as sp
from pathlib import Path

S6 = Path(r"C:\Users\denis\.gemini\antigravity\brain\f78bc133-690e-4465-92da-e0e2f2f51493\scratch\opt-149\stage6")
S6.mkdir(parents=True, exist_ok=True)
LLVM = Path(r"C:/Users/denis/MainProjects/win11ontab/tools/toolchains/llvm-mingw-20260826-clean-extract/llvm-mingw-20260826-ucrt-x86_64/bin")
MESON = r"C:\Users\denis\AppData\Local\Programs\Python\Python314\Scripts\meson.exe"
NINJA_DIR = r"C:\Users\denis\AppData\Local\Android\Sdk\cmake\3.22.1\bin"
DXVK_ORIG = Path(r"D:\uavf13-win-qa-maintenance\dxvk-completion-e102f230-src")
SPV_CACHE = Path(r"D:\uavf13-win-qa-maintenance\dxvk-completion-e102f230-build-ready")

# 1. Create cached glslangValidator shim that serves the precompiled SPIR-V .h headers
shim_dir = S6 / "tools_bin"
shim_dir.mkdir(exist_ok=True)
(shim_dir / "glslang_cache.py").write_text(f'''import sys, shutil
from pathlib import Path
cache = Path(r"{SPV_CACHE}")
args = sys.argv[1:]
if "--version" in args or "-v" in args:
    print("Glslang Version: 11:15.0.0")
    sys.exit(0)
out_p = None
for i, a in enumerate(args):
    if a == "-o" and i + 1 < len(args):
        out_p = Path(args[i + 1])
        break
if not out_p:
    sys.exit(0)
matches = list(cache.rglob(out_p.name))
if not matches:
    sys.stderr.write(f"glslang_cache: missing precompiled header {{out_p.name}}\\n")
    sys.exit(1)
out_p.parent.mkdir(parents=True, exist_ok=True)
shutil.copy2(matches[0], out_p)
''', encoding="utf-8")
(shim_dir / "glslangValidator.bat").write_text(
    f'@echo off\r\npython "{shim_dir / "glslang_cache.py"}" %*\r\n', encoding="ascii"
)

# 2. Prepare patched DXVK source copy in stage6/dxvk-src (non-destructive)
dxvk_src = S6 / "dxvk-src"
if not dxvk_src.exists():
    print("Copying DXVK source tree...", flush=True)
    shutil.copytree(DXVK_ORIG, dxvk_src, ignore=shutil.ignore_patterns(".git"))
    # Apply latest QA patches: d3d11_device.cpp (qa-1589) + dxvk_queue/cmdlist (dxvk-queue-status-local) + notify_all
    shutil.copy2(r"D:\uavf13-win-qa-maintenance\qa-1589-format134\d3d11_device.cpp", dxvk_src / "src/d3d11/d3d11_device.cpp")
    q_dir = Path(r"D:\uavf13-win-qa-maintenance\dxvk-queue-status-local\src\dxvk")
    for fn in ("dxvk_queue.cpp", "dxvk_cmdlist.cpp", "dxvk_cmdlist.h", "uavf-dxvk-queue-log.h"):
        shutil.copy2(q_dir / fn, dxvk_src / "src/dxvk" / fn)
    cs_p = dxvk_src / "src/dxvk/dxvk_cs.cpp"
    cs_txt = cs_p.read_text(encoding="utf-8")
    if "m_condOnSync.notify_one();" in cs_txt:
        cs_p.write_text(cs_txt.replace("m_condOnSync.notify_one();", "m_condOnSync.notify_all();"), encoding="utf-8")
        print("Applied dxvk_cs.cpp notify_all fix", flush=True)

sp.run([sys.executable, str(Path(__file__).resolve().parents[1] / "prepare-uavf-dxvk.py"),
        "--mali-only", str(dxvk_src)], check=True)

env = os.environ.copy()
env["PATH"] = f"{shim_dir};{NINJA_DIR};{LLVM};{env.get('PATH', '')}"

def build_arch(tag, prefix, cpu_family, cpu, extra_args=None):
    cross = S6 / f"cross-{tag}.txt"
    c_args = extra_args or []
    c_args_str = ", ".join(f"'{a}'" for a in c_args)
    cross.write_text(f"""[binaries]
c = '{(LLVM / (prefix + "-clang.exe")).as_posix()}'
cpp = '{(LLVM / (prefix + "-clang++.exe")).as_posix()}'
ar = '{(LLVM / (prefix + "-ar.exe")).as_posix()}'
strip = '{(LLVM / (prefix + "-strip.exe")).as_posix()}'
windres = '{(LLVM / (prefix + "-windres.exe")).as_posix()}'

[built-in options]
c_args = [{c_args_str}]
cpp_args = [{c_args_str}]

[properties]
needs_exe_wrapper = true

[host_machine]
system = 'windows'
cpu_family = '{cpu_family}'
cpu = '{cpu}'
endian = 'little'
""", encoding="ascii")

    bdir = S6 / f"dxvk-build-{tag}"
    pfx = "x86_dxvk_" if cpu_family == "x86" else ("ec_dxvk_" if cpu_family == "x86_64" else "dxvk_")
    if (bdir / "build.ninja").exists():
        print(f"=== MESON RECONFIGURE {tag} ===", flush=True)
        sp.run([MESON, "setup", "--reconfigure", str(bdir), str(dxvk_src)], env=env, check=True)
    else:
        print(f"=== MESON SETUP {tag} ===", flush=True)
        sp.run([
            MESON, "setup", str(bdir), str(dxvk_src),
            "-Dbuildtype=release", "-Dbuild_id=false",
            "-Denable_d3d9=false", "-Denable_d3d8=false", "-Denable_d3d10=false",
            f"--cross-file={cross.as_posix()}"
        ], env=env, check=True)
    targets = [f"src/dxgi/{pfx}dxgi.dll", f"src/d3d11/{pfx}d3d11.dll"]
    print(f"=== NINJA BUILD {tag} ({targets}) ===", flush=True)
    sp.run([str(Path(NINJA_DIR) / "ninja.exe"), "-C", str(bdir), *targets], env=env, check=True)
    out = S6 / f"dxvk-out-{tag}"
    out.mkdir(exist_ok=True)
    for rel in targets:
        src_f = bdir / rel
        shutil.copy2(src_f, out / src_f.name)
        print(f"  BUILT {tag}/{src_f.name}: {src_f.stat().st_size} B", flush=True)

build_arch("x86", "i686-w64-mingw32", "x86", "i686")
build_arch("arm64ec", "arm64ec-w64-mingw32", "x86_64", "x86_64")
print("DXVK_MULTIARCH_ALL_OK", flush=True)
