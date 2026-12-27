import os, shutil, hashlib, subprocess as sp
from pathlib import Path
import pefile

BASE = Path(r"C:\Users\denis\.gemini\antigravity\brain\f78bc133-690e-4465-92da-e0e2f2f51493\scratch\opt-149")
S6 = BASE / "stage6"
SRC_DRV = BASE / "driver175"
DST_DRV = BASE / "driver176"

MAKECAT = r"C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64\makecat.exe"
SIGNTOOL = r"C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64\signtool.exe"
SHA1 = "5B34EA0AB968491A57960DB3B3DD000003CB1F1B"
LLVM = Path(r"C:\Users\denis\MainProjects\win11ontab\tools\toolchains\llvm-mingw-20260826-clean-extract\llvm-mingw-20260826-ucrt-x86_64\bin")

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

# 2. Copy fresh driver176 ARM64/ARM64X binaries
shutil.copy2(S6 / "out_umd/uavfgpu_umd.dll",               DST_DRV / "uavfgpu_umd.dll")
shutil.copy2(S6 / "out_icd/arm64/vulkan-1.dll",            DST_DRV / "vulkan-1.dll")
shutil.copy2(S6 / "out_icd/arm64/vulkan_malibridge.dll",   DST_DRV / "vulkan_malibridge.dll")

# 3. Copy fresh x86 (WOW64) binaries (flat DIRID 13 with distinct x86_ prefix)
shutil.copy2(S6 / "out_umd/x86_uavfgpu_umd.dll",           DST_DRV / "x86_uavfgpu_umd.dll")
shutil.copy2(S6 / "dxvk-out-x86/x86_dxvk_d3d11.dll",       DST_DRV / "x86_dxvk_d3d11.dll")
shutil.copy2(S6 / "dxvk-out-x86/x86_dxvk_dxgi.dll",        DST_DRV / "x86_dxvk_dxgi.dll")
shutil.copy2(S6 / "out_icd/x86/vulkan-1.dll",              DST_DRV / "x86_vulkan-1.dll")
shutil.copy2(S6 / "out_icd/x86/vulkan_malibridge.dll",     DST_DRV / "x86_vulkan_malibridge.dll")

# 4. Copy fresh ARM64EC (x64 Prism) binaries (flat DIRID 13 with distinct ec_ prefix)
shutil.copy2(S6 / "dxvk-out-arm64ec/ec_dxvk_d3d11.dll",    DST_DRV / "ec_dxvk_d3d11.dll")
shutil.copy2(S6 / "dxvk-out-arm64ec/ec_dxvk_dxgi.dll",     DST_DRV / "ec_dxvk_dxgi.dll")
shutil.copy2(S6 / "out_icd/arm64ec/vulkan-1.dll",          DST_DRV / "ec_vulkan-1.dll")
shutil.copy2(S6 / "out_icd/arm64ec/vulkan_malibridge.dll", DST_DRV / "ec_vulkan_malibridge.dll")

# 5. Write uavfgpu.inf (DriverVer=12/27/2026,31.0.176.9, pure flat DIRID 13, ARM64X + WOW64)
inf_txt = ''';
; uavfgpu.inf - OpenAVF WDDM 2.2 Hardware Graphics Adapter for Windows ARM64
; Multi-arch D3D10/11 + Vulkan 1.4: ARM64 + ARM64X (x64 Prism) + WOW64 (x86)
;
[Version]
Signature="$Windows NT$"
Class=Display
ClassGUID={4d36e968-e325-11ce-bfc1-08002be10318}
Provider=%UAVF%
DriverVer=12/27/2026,31.0.176.9
CatalogFile=uavfgpu.cat
PnpLockdown=1

[DestinationDirs]
UavfGpu_Files.Driver = 13
UavfGpu_Files.Usermode = 13

[SourceDisksNames]
1 = %DiskId1%,,,""

[SourceDisksFiles]
uavfgpu.sys = 1,,
uavfgpu_umd.dll = 1,,
dxvk_d3d11.dll = 1,,
dxvk_dxgi.dll = 1,,
vulkan-1.dll = 1,,
vulkan_malibridge.dll = 1,,
uavf_malibridge_icd.json = 1,,
uavf-vkb-relay.exe = 1,,
x86_uavfgpu_umd.dll = 1,,
x86_dxvk_d3d11.dll = 1,,
x86_dxvk_dxgi.dll = 1,,
x86_vulkan-1.dll = 1,,
x86_vulkan_malibridge.dll = 1,,
ec_dxvk_d3d11.dll = 1,,
ec_dxvk_dxgi.dll = 1,,
ec_vulkan-1.dll = 1,,
ec_vulkan_malibridge.dll = 1,,

[Manufacturer]
%UAVF%=UAVF,NTARM64.10.0...16299

[UAVF.NTARM64.10.0...16299]
%UavfGpu.DeviceDesc% = UavfGpu_Inst, ACPI\\UAV0001
%UavfGpu.DeviceDesc% = UavfGpu_Inst, ACPI\\QCOM0A01

[UavfGpu_Files.Driver]
uavfgpu.sys,,,2

[UavfGpu_Files.Usermode]
uavfgpu_umd.dll,,,0
dxvk_d3d11.dll,,,0
dxvk_dxgi.dll,,,0
vulkan-1.dll,,,0
vulkan_malibridge.dll,,,0
uavf_malibridge_icd.json,,,0
uavf-vkb-relay.exe,,,0
x86_uavfgpu_umd.dll,,,0
x86_dxvk_d3d11.dll,,,0
x86_dxvk_dxgi.dll,,,0
x86_vulkan-1.dll,,,0
x86_vulkan_malibridge.dll,,,0
ec_dxvk_d3d11.dll,,,0
ec_dxvk_dxgi.dll,,,0
ec_vulkan-1.dll,,,0
ec_vulkan_malibridge.dll,,,0

[UavfGpu_Inst]
Include=msdv.inf
FeatureScore=F9
CopyFiles=UavfGpu_Files.Driver, UavfGpu_Files.Usermode
AddReg=UavfGpu_DeviceSettings

[UavfGpu_Inst.Services]
AddService = uavfgpu,0x00000002,UavfGpu_Service_Inst
AddService = UAVFMaliBridgeRelay,0x00000800,UavfGpu_Relay_Inst

[UavfGpu_Service_Inst]
DisplayName = %UavfGpu.ServiceDesc%
ServiceType = %SERVICE_KERNEL_DRIVER%
StartType = %SERVICE_DEMAND_START%
ErrorControl = %SERVICE_ERROR_IGNORE%
ServiceBinary = %13%\\uavfgpu.sys
AddReg = UavfGpu_Service_AddReg

[UavfGpu_Service_AddReg]
HKR,"Parameters","DebugLevel",%REG_DWORD%,0
HKR,,"VgpuBootGuard",%REG_DWORD%,0

[UavfGpu_Relay_Inst]
DisplayName = %UavfGpu.RelayDesc%
ServiceType = %SERVICE_WIN32_OWN_PROCESS%
StartType = %SERVICE_AUTO_START%
ErrorControl = %SERVICE_ERROR_NORMAL%
ServiceBinary = %13%\\uavf-vkb-relay.exe --service --gpu-crash-dumps --qa-display-primary

[UavfGpu_DeviceSettings]
HKR,, HWCursor,          %REG_DWORD%, 0
HKR,, FlexResolution,    %REG_DWORD%, 1
HKR,, UsePhysicalMemory, %REG_DWORD%, 0
HKR,, UserModeDriverName,    %REG_MULTI_SZ%, "<>",%13%\\uavfgpu_umd.dll,%13%\\uavfgpu_umd.dll,%13%\\uavfgpu_umd.dll
HKR,, UserModeDriverNameWow, %REG_MULTI_SZ%, "<>",%13%\\x86_uavfgpu_umd.dll,%13%\\x86_uavfgpu_umd.dll,%13%\\x86_uavfgpu_umd.dll
HKR,, VulkanDriverName,   %REG_SZ%,       %13%\\uavf_malibridge_icd.json
HKR,, InstalledDisplayDrivers, %REG_MULTI_SZ%, uavfgpu_umd
HKR,, HardwareInformation.MemorySize, %REG_DWORD%, 0x80000000

[Strings]
UAVF = "U-AVF Project"
DiskId1 = "U-AVF MaliBridge ARM64 Graphics Driver Disk"
UavfGpu.DeviceDesc = "U-AVF MaliBridge WDDM 2.2 Graphics Adapter"
UavfGpu.ServiceDesc = "U-AVF MaliBridge WDDM 2.2 Kernel Driver"
UavfGpu.RelayDesc = "U-AVF MaliBridge AVF Vsock Relay"
REG_DWORD = 0x00010001
REG_SZ = 0x00000000
REG_MULTI_SZ = 0x00010000
SERVICE_KERNEL_DRIVER = 1
SERVICE_WIN32_OWN_PROCESS = 0x10
SERVICE_AUTO_START = 2
SERVICE_DEMAND_START = 3
SERVICE_ERROR_IGNORE = 0
SERVICE_ERROR_NORMAL = 1
'''
(DST_DRV / "uavfgpu.inf").write_text(inf_txt, encoding="utf-8")

# 6. Sign all new/updated DLLs
to_sign = [
    "uavfgpu_umd.dll", "vulkan-1.dll", "vulkan_malibridge.dll",
    "x86_uavfgpu_umd.dll", "x86_dxvk_d3d11.dll", "x86_dxvk_dxgi.dll", "x86_vulkan-1.dll", "x86_vulkan_malibridge.dll",
    "ec_dxvk_d3d11.dll", "ec_dxvk_dxgi.dll", "ec_vulkan-1.dll", "ec_vulkan_malibridge.dll",
]
for fn in to_sign:
    run([SIGNTOOL, "sign", "/fd", "SHA256", "/sha1", SHA1, str(DST_DRV / fn)], label=f"sign {fn}")

# 7. Build and sign uavfgpu.cat covering ALL files
cdf_lines = [
    "[CatalogHeader]", "Name=uavfgpu.cat", "ResultDir=.", "PublicVersion=0x0000001",
    "CatalogVersion=2", "HashAlgorithms=SHA256", "PageHashes=false",
    "EncodingType=0x00010001", "CATATTR1=0x10010001:OSAttr:2:10.0", "", "[CatalogFiles]"
]
for f in sorted(DST_DRV.iterdir()):
    if f.is_file() and f.suffix.lower() not in (".cat", ".cdf"):
        cdf_lines.append(f"<HASH>{f.name}={f.name}")
cdf_p = DST_DRV / "uavfgpu.cdf"
cdf_p.write_text("\r\n".join(cdf_lines) + "\r\n", encoding="ascii")
run([MAKECAT, "-v", str(cdf_p)], cwd=DST_DRV, label="makecat uavfgpu.cat")
cdf_p.unlink()
run([SIGNTOOL, "sign", "/fd", "SHA256", "/sha1", SHA1, str(DST_DRV / "uavfgpu.cat")], label="sign uavfgpu.cat")

# 8. Also compile tiny x86, x64, and arm64 D3D11CreateDevice probe EXEs for live verification!
probe_c = S6 / "probe_d3d11.c"
probe_c.write_text('''#define COBJMACROS
#include <windows.h>
#include <d3d11.h>
#include <dxgi.h>
#include <stdio.h>

int main(void) {
#if defined(_M_IX86) || defined(__i386__)
    const char *arch = "x86-WOW64";
#elif defined(_M_X64) || defined(__x86_64__)
    const char *arch = "x64-Prism";
#else
    const char *arch = "ARM64";
#endif
    ID3D11Device *dev = NULL;
    ID3D11DeviceContext *ctx = NULL;
    D3D_FEATURE_LEVEL fl = 0;
    D3D_FEATURE_LEVEL fls[] = { D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0, D3D_FEATURE_LEVEL_10_1, D3D_FEATURE_LEVEL_10_0 };
    HRESULT hr = D3D11CreateDevice(NULL, D3D_DRIVER_TYPE_HARDWARE, NULL, 0, fls, 4, D3D11_SDK_VERSION, &dev, &fl, &ctx);
    if (FAILED(hr) || !dev) {
        printf("PROBE[%s] FAIL D3D11CreateDevice hr=0x%08lx\\n", arch, (unsigned long)hr);
        return 1;
    }
    IDXGIDevice *dxgiDev = NULL;
    IDXGIAdapter *adap = NULL;
    DXGI_ADAPTER_DESC desc;
    ZeroMemory(&desc, sizeof(desc));
    if (SUCCEEDED(ID3D11Device_QueryInterface(dev, &IID_IDXGIDevice, (void **)&dxgiDev)) && dxgiDev) {
        if (SUCCEEDED(IDXGIDevice_GetAdapter(dxgiDev, &adap)) && adap) {
            IDXGIAdapter_GetDesc(adap, &desc);
            IDXGIAdapter_Release(adap);
        }
        IDXGIDevice_Release(dxgiDev);
    }
    // Also test CreateTexture2D + CreateRenderTargetView + Clear + Flush!
    D3D11_TEXTURE2D_DESC td = {0};
    td.Width = 256; td.Height = 256; td.MipLevels = 1; td.ArraySize = 1;
    td.Format = DXGI_FORMAT_B8G8R8A8_UNORM; td.SampleDesc.Count = 1;
    td.Usage = D3D11_USAGE_DEFAULT; td.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    ID3D11Texture2D *tex = NULL;
    HRESULT thr = ID3D11Device_CreateTexture2D(dev, &td, NULL, &tex);
    ID3D11RenderTargetView *rtv = NULL;
    if (SUCCEEDED(thr) && tex) {
        ID3D11Device_CreateRenderTargetView(dev, (ID3D11Resource *)tex, NULL, &rtv);
        if (rtv) {
            float col[4] = {0.1f, 0.8f, 0.2f, 1.0f};
            ID3D11DeviceContext_ClearRenderTargetView(ctx, rtv, col);
            ID3D11DeviceContext_Flush(ctx);
            ID3D11RenderTargetView_Release(rtv);
        }
        ID3D11Texture2D_Release(tex);
    }
    printf("PROBE[%s] PASS fl=0x%x tex_hr=0x%08lx vendor=0x%04x dev=0x%04x adapter=%ls\\n",
           arch, (unsigned)fl, (unsigned long)thr, desc.VendorId, desc.DeviceId, desc.Description);
    ID3D11DeviceContext_Release(ctx);
    ID3D11Device_Release(dev);
    return 0;
}
''', encoding="ascii")

for tag, cc in [("x86", "i686-w64-mingw32-clang.exe"), ("x64", "x86_64-w64-mingw32-clang.exe"), ("arm64", "aarch64-w64-mingw32-clang.exe")]:
    run([LLVM / cc, "-O2", str(probe_c), "-ld3d11", "-ldxgi", "-ldxguid", "-o", str(S6 / f"probe_d3d11_{tag}.exe")], label=f"compile probe_{tag}")

print("DRIVER176_PACKAGED_AND_PROBES_OK", DST_DRV, flush=True)
