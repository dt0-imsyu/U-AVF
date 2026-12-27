import os, shutil, hashlib, subprocess as sp
from pathlib import Path
import pefile

BASE = Path(r"C:\Users\denis\.gemini\antigravity\brain\f78bc133-690e-4465-92da-e0e2f2f51493\scratch\opt-149")
S6 = BASE / "stage6"
SRC_DRV = BASE / "driver175"
DST_DRV = BASE / "driver177"

MAKECAT = r"C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64\makecat.exe"
SIGNTOOL = r"C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64\signtool.exe"
SHA1 = "5B34EA0AB968491A57960DB3B3DD000003CB1F1B"

def run(cmd, cwd=None, label="cmd"):
    print(f"=== {label} ===", flush=True)
    p = sp.run(list(map(str, cmd)), cwd=cwd, capture_output=True, text=True)
    if p.returncode != 0:
        print("STDOUT:", p.stdout[-2000:])
        print("STDERR:", p.stderr[-2000:])
        raise RuntimeError(f"{label} failed rc={p.returncode}")

if DST_DRV.exists():
    shutil.rmtree(DST_DRV)
DST_DRV.mkdir(parents=True)

# 1. Copy base ARM64 files from driver175
for f in ("uavfgpu.sys", "dxvk_d3d11.dll", "dxvk_dxgi.dll", "uavf_malibridge_icd.json", "uavf-vkb-relay.exe"):
    shutil.copy2(SRC_DRV / f, DST_DRV / f)

# 2. Copy clean UMD (ARM64X + x86) from out_umd and fresh driver177 ICD/loader for all 3 archs!
shutil.copy2(S6 / "out_umd/uavfgpu_umd.dll",                 DST_DRV / "uavfgpu_umd.dll")
shutil.copy2(S6 / "out_icd177/arm64/vulkan-1.dll",           DST_DRV / "vulkan-1.dll")
shutil.copy2(S6 / "out_icd177/arm64/vulkan_malibridge.dll",  DST_DRV / "vulkan_malibridge.dll")

shutil.copy2(S6 / "out_umd/x86_uavfgpu_umd.dll",             DST_DRV / "x86_uavfgpu_umd.dll")
shutil.copy2(S6 / "dxvk-out-x86/x86_dxvk_d3d11.dll",         DST_DRV / "x86_dxvk_d3d11.dll")
shutil.copy2(S6 / "dxvk-out-x86/x86_dxvk_dxgi.dll",          DST_DRV / "x86_dxvk_dxgi.dll")
shutil.copy2(S6 / "out_icd177/x86/vulkan-1.dll",             DST_DRV / "x86_vulkan-1.dll")
shutil.copy2(S6 / "out_icd177/x86/vulkan_malibridge.dll",    DST_DRV / "x86_vulkan_malibridge.dll")

shutil.copy2(S6 / "dxvk-out-arm64ec/ec_dxvk_d3d11.dll",      DST_DRV / "ec_dxvk_d3d11.dll")
shutil.copy2(S6 / "dxvk-out-arm64ec/ec_dxvk_dxgi.dll",       DST_DRV / "ec_dxvk_dxgi.dll")
shutil.copy2(S6 / "out_icd177/arm64ec/vulkan-1.dll",         DST_DRV / "ec_vulkan-1.dll")
shutil.copy2(S6 / "out_icd177/arm64ec/vulkan_malibridge.dll",DST_DRV / "ec_vulkan_malibridge.dll")

# 3. Copy & bump uavfgpu.inf to 31.0.177.2
inf_txt = (BASE / "driver176/uavfgpu.inf").read_text(encoding="ascii")
assert "31.0.176.9" in inf_txt
inf_txt = inf_txt.replace("31.0.176.9", "31.0.177.2")
(DST_DRV / "uavfgpu.inf").write_text(inf_txt, encoding="ascii")

# 4. Sign all newly built binaries
to_sign = [
    "uavfgpu_umd.dll", "vulkan-1.dll", "vulkan_malibridge.dll",
    "x86_uavfgpu_umd.dll", "x86_dxvk_d3d11.dll", "x86_dxvk_dxgi.dll", "x86_vulkan-1.dll", "x86_vulkan_malibridge.dll",
    "ec_dxvk_d3d11.dll", "ec_dxvk_dxgi.dll", "ec_vulkan-1.dll", "ec_vulkan_malibridge.dll",
]
for rel in to_sign:
    run([SIGNTOOL, "sign", "/v", "/fd", "SHA256", "/sha1", SHA1, "/s", "My", str(DST_DRV / rel)], label=f"sign {rel}")

# 5. Build & sign uavfgpu.cat
all_files = sorted(p.name for p in DST_DRV.iterdir() if p.is_file() and p.name not in ("uavfgpu.cat", "uavfgpu.cdf"))
cdf = ["[CatalogHeader]", "Name=uavfgpu.cat", "ResultDir=.", "PublicVersion=0x0000001", "CatalogVersion=2", "HashAlgorithms=SHA256", "PageHashes=false", "", "[CatalogFiles]"]
for name in all_files:
    cdf.append(f"<hash>{name}={name}")
(DST_DRV / "uavfgpu.cdf").write_text("\r\n".join(cdf) + "\r\n", encoding="ascii")
run([MAKECAT, "-v", "uavfgpu.cdf"], cwd=DST_DRV, label="makecat uavfgpu.cat")
(DST_DRV / "uavfgpu.cdf").unlink()
run([SIGNTOOL, "sign", "/v", "/fd", "SHA256", "/sha1", SHA1, "/s", "My", str(DST_DRV / "uavfgpu.cat")], label="sign uavfgpu.cat")

print("DRIVER177_PACKAGED_OK", DST_DRV, flush=True)
