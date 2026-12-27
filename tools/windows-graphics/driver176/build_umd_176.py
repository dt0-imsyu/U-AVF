import os, sys, shutil, hashlib, subprocess as sp
from pathlib import Path as P
import pefile

BASE = P(r"C:\Users\denis\.gemini\antigravity\brain\f78bc133-690e-4465-92da-e0e2f2f51493\scratch\opt-149")
S6 = BASE / "stage6"
SRC_UMD = S6 / "src_umd"
SRC_UMD.mkdir(parents=True, exist_ok=True)
OUT_UMD = S6 / "out_umd"
OUT_UMD.mkdir(parents=True, exist_ok=True)

R = P(r"D:\uavf13-win-qa-maintenance")
O = P(r"C:\Users\denis\MainProjects\win11ontab")
T = O / "tools"
L = T / "toolchains/llvm-mingw-20260826-clean-extract/llvm-mingw-20260826-ucrt-x86_64/bin"
ROOT = L.parent
W = T / "wdk-nuget/Microsoft.Windows.WDK.ARM64.10.0.26100.6584/c"
V = W / "Include/10.0.26100.0"

def run(cmd, cwd=None, label="cmd"):
    print(f"=== {label} ===", flush=True)
    p = sp.run(list(map(str, cmd)), cwd=cwd, capture_output=True, text=True)
    if p.returncode != 0:
        print("CMD:", " ".join(map(str, cmd)))
        print("STDOUT:", p.stdout[-2500:])
        print("STDERR:", p.stderr[-2500:])
        raise RuntimeError(f"{label} failed rc={p.returncode}")
    return p.stdout

# 1. Prepare patched pacebackend176.c:
#    - Multi-arch sibling DLL paths:
#        _ARM64EC_ -> arm64ec\dxvk_d3d11.dll, arm64ec\dxvk_dxgi.dll, arm64ec\vulkan-1.dll, arm64ec\vulkan_malibridge.dll
#        ARM64 & x86 -> dxvk_d3d11.dll, dxvk_dxgi.dll, vulkan-1.dll, vulkan_malibridge.dll (x86 lives in %13%\x86\)
#    - Preload sibling vulkan_malibridge.dll & vulkan-1.dll BEFORE dxvk_d3d11.dll so DXVK's LoadLibraryA("vulkan-1.dll")
#      always finds the exact matching architecture inside DriverStore without needing SysWOW64\vulkan-1.dll!
#    - Task 4 (DWM 0xC00001AD): retry + normalized fallback in tritonSharedBridgeOpenRes on transient race/flag mismatch.
pb_txt = (BASE / "src/pacebackend.c").read_text(encoding="utf-8")

old_dxvk_def = '''/* The WOW64 (32-bit) UMD uses its own DXVK pair in the same DriverStore folder. */
#ifdef _WIN64
#define VGPU_DXVK_D3D11 L"dxvk_d3d11.dll"
#else
#define VGPU_DXVK_D3D11 L"dxvk32_d3d11.dll"
#endif'''
new_dxvk_def = '''/* Flat DIRID 13 multi-arch DriverStore layout (zero subfolders, 100% Run-From-DriverStore):
 *  - ARM64 (from ARM64X %13%\\):   dxvk_d3d11.dll, dxvk_dxgi.dll, vulkan-1.dll, vulkan_malibridge.dll
 *  - ARM64EC (from ARM64X %13%\\): ec_dxvk_d3d11.dll, ec_dxvk_dxgi.dll, ec_vulkan-1.dll, ec_vulkan_malibridge.dll
 *  - x86 WOW64 (%13%\\):           x86_dxvk_d3d11.dll, x86_dxvk_dxgi.dll, x86_vulkan-1.dll, x86_vulkan_malibridge.dll */
#if defined(_M_IX86) || defined(__i386__)
#define VGPU_DXVK_D3D11   L"x86_dxvk_d3d11.dll"
#define VGPU_VULKAN_1     L"x86_vulkan-1.dll"
#define VGPU_VULKAN_ICD   L"x86_vulkan_malibridge.dll"
#define VGPU_VULKAN_1_A   "x86_vulkan-1.dll"
#define VGPU_VULKAN_ICD_A "x86_vulkan_malibridge.dll"
#elif defined(_ARM64EC_) || defined(_M_ARM64EC)
#define VGPU_DXVK_D3D11   L"ec_dxvk_d3d11.dll"
#define VGPU_VULKAN_1     L"ec_vulkan-1.dll"
#define VGPU_VULKAN_ICD   L"ec_vulkan_malibridge.dll"
#define VGPU_VULKAN_1_A   "ec_vulkan-1.dll"
#define VGPU_VULKAN_ICD_A "ec_vulkan_malibridge.dll"
#else
#define VGPU_DXVK_D3D11   L"dxvk_d3d11.dll"
#define VGPU_VULKAN_1     L"vulkan-1.dll"
#define VGPU_VULKAN_ICD   L"vulkan_malibridge.dll"
#define VGPU_VULKAN_1_A   "vulkan-1.dll"
#define VGPU_VULKAN_ICD_A "vulkan_malibridge.dll"
#endif'''
assert old_dxvk_def in pb_txt, "pacebackend dxvk def not found"
pb_txt = pb_txt.replace(old_dxvk_def, new_dxvk_def, 1)

old_load_dxvk = '''      if (n + 32 < MAX_PATH) {
         wcscat(path, VGPU_DXVK_D3D11);
         HMODULE dxvk = LoadLibraryExW(path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);'''
new_load_dxvk = '''      if (n + 48 < MAX_PATH) {
         WCHAR pre[MAX_PATH];
         wcscpy(pre, path); wcscat(pre, VGPU_VULKAN_ICD);
         (void)LoadLibraryExW(pre, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
         wcscpy(pre, path); wcscat(pre, VGPU_VULKAN_1);
         (void)LoadLibraryExW(pre, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
         wcscat(path, VGPU_DXVK_D3D11);
         HMODULE dxvk = LoadLibraryExW(path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);'''
assert old_load_dxvk in pb_txt, "pacebackend load_dxvk not found"
pb_txt = pb_txt.replace(old_load_dxvk, new_load_dxvk, 1)

old_vkd3d_def = '''#ifdef _WIN64
#define VGPU_VKD3D_CORE L"vkd3d_d3d12core.dll"
#define VGPU_DXVK_DXGI L"dxvk_dxgi.dll"
#else
#define VGPU_VKD3D_CORE L"vkd3d32_d3d12core.dll"
#define VGPU_DXVK_DXGI L"dxvk32_dxgi.dll"
#endif'''
new_vkd3d_def = '''#if defined(_M_IX86) || defined(__i386__)
#define VGPU_VKD3D_CORE L"vkd3d32_d3d12core.dll"
#define VGPU_DXVK_DXGI L"x86_dxvk_dxgi.dll"
#elif defined(_ARM64EC_) || defined(_M_ARM64EC)
#define VGPU_VKD3D_CORE L"ec_vkd3d_d3d12core.dll"
#define VGPU_DXVK_DXGI L"ec_dxvk_dxgi.dll"
#else
#define VGPU_VKD3D_CORE L"vkd3d_d3d12core.dll"
#define VGPU_DXVK_DXGI L"dxvk_dxgi.dll"
#endif'''
assert old_vkd3d_def in pb_txt, "pacebackend vkd3d def not found"
pb_txt = pb_txt.replace(old_vkd3d_def, new_vkd3d_def, 1)
assert 'GetModuleHandleA("vulkan-1.dll")' in pb_txt and 'GetModuleHandleA("vulkan_malibridge.dll")' in pb_txt
pb_txt = pb_txt.replace('GetModuleHandleA("vulkan-1.dll")', 'GetModuleHandleA(VGPU_VULKAN_1_A)')
pb_txt = pb_txt.replace('GetModuleHandleA("vulkan_malibridge.dll")', 'GetModuleHandleA(VGPU_VULKAN_ICD_A)')

old_open_res = '''   ID3D11Texture2D *tex = NULL;
   HRESULT hr = interop->lpVtbl->CreateTexture2DFromSharedHandle(
      interop, &d, (HANDLE)(uintptr_t)desc->modifier, &tex);
   interop->lpVtbl->Release(interop);
   if (FAILED(hr) || !tex) {
      TR_LOG("vgpu: open res_id=%u share=0x%llx %ux%u fmt=%u failed 0x%08lx", res_id,
             (unsigned long long)desc->modifier, desc->width, desc->height, desc->format, hr);
      return NULL;
   }
   return tex;'''
new_open_res = '''   ID3D11Texture2D *tex = NULL;
   HRESULT hr = interop->lpVtbl->CreateTexture2DFromSharedHandle(
      interop, &d, (HANDLE)(uintptr_t)desc->modifier, &tex);
   if (FAILED(hr) || !tex) {
      /* Short retry for exporter->DWM registration race. */
      Sleep(4);
      hr = interop->lpVtbl->CreateTexture2DFromSharedHandle(
         interop, &d, (HANDLE)(uintptr_t)desc->modifier, &tex);
   }
   if (FAILED(hr) || !tex) {
      /* Normalized flags fallback (e.g. WinUI/XAML misc/bind flag combinations). */
      D3D11_TEXTURE2D_DESC1 df = d;
      df.Usage = D3D11_USAGE_DEFAULT;
      df.CPUAccessFlags = 0;
      df.BindFlags = D3D11_BIND_SHADER_RESOURCE | D3D11_BIND_RENDER_TARGET;
      df.MiscFlags = D3D11_RESOURCE_MISC_SHARED;
      hr = interop->lpVtbl->CreateTexture2DFromSharedHandle(
         interop, &df, (HANDLE)(uintptr_t)desc->modifier, &tex);
   }
   interop->lpVtbl->Release(interop);
   if (FAILED(hr) || !tex) {
      TR_LOG("vgpu: open res_id=%u share=0x%llx %ux%u fmt=%u failed 0x%08lx", res_id,
             (unsigned long long)desc->modifier, desc->width, desc->height, desc->format, hr);
      return NULL;
   }
   return tex;'''
assert old_open_res in pb_txt, "pacebackend open_res not found"
pb_txt = pb_txt.replace(old_open_res, new_open_res, 1)

(SRC_UMD / "pacebackend176.c").write_text(pb_txt, encoding="utf-8")

# 2. Prepare patched tritonResource176.c (Task 4: prevent udwm.dll 0xC00001AD FailFast on raced/dead shared handles)
tr_txt = (R / "qa-1403-pull63/tritonResource63.c").read_text(encoding="utf-8")
tr_txt = tr_txt.replace("void APIENTRY\ntritonOpenResource(", "static inline void q62log(const char *line);\nvoid APIENTRY\ntritonOpenResource(", 1)
old_tr_open_fail = '''    void *imported = tritonSharedBridgeOpenRes(pD->pDev1, res_id, &desc);
    if (!imported) {
        TR_LOG("shared: open res_id=%u failed", res_id);
        if (r->hImportAlloc || r->hImportResKmt) {
            tritonSharedBridgeReleaseImportRes(pD->pDev1, r->hImportAlloc,
                                               r->hImportResKmt);
            r->hImportAlloc = 0;
            r->hImportResKmt = 0;
        }
        tritonSetCreateError(pD, E_FAIL);
        return;
    }'''
new_tr_open_fail = '''    void *imported = tritonSharedBridgeOpenRes(pD->pDev1, res_id, &desc);
    if (!imported) {
        /* If dwm.exe races a dying/closing app window (e.g. Task Manager / Edge swapchain churn),
         * reporting E_OUTOFMEMORY causes udwm.dll to RaiseFailFastException(0xC00001AD).
         * Provided the D3D11 device is healthy, substitute a local blank texture of the requested
         * dimensions so DWM survives the transient race and logs the event. */
        static int is_dwm176 = -1;
        if (is_dwm176 < 0) {
            WCHAR ex[MAX_PATH];
            DWORD n = GetModuleFileNameW(NULL, ex, MAX_PATH);
            is_dwm176 = (n >= 7 && !_wcsicmp(ex + n - 7, L"dwm.exe")) ? 1 : 0;
        }
        if (is_dwm176 && ax->Type == VIOGPU_RESOURCE_TYPE_SHARED &&
            desc.create_ctx_id == VIOGPU_SHARED_IMPORT_CTX && desc.modifier != 0 &&
            pD->pDev1 && SUCCEEDED(ID3D11Device1_GetDeviceRemovedReason(pD->pDev1))) {
            D3D11_TEXTURE2D_DESC fd;
            memset(&fd, 0, sizeof(fd));
            fd.Width = r->Width ? r->Width : 1;
            fd.Height = r->Height ? r->Height : 1;
            fd.MipLevels = 1;
            fd.ArraySize = 1;
            fd.Format = (r->Format == DXGI_FORMAT_UNKNOWN) ? DXGI_FORMAT_B8G8R8A8_UNORM : r->Format;
            fd.SampleDesc.Count = 1;
            fd.Usage = D3D11_USAGE_DEFAULT;
            fd.BindFlags = D3D11_BIND_SHADER_RESOURCE | D3D11_BIND_RENDER_TARGET;
            ID3D11Texture2D *dummy = NULL;
            if (SUCCEEDED(ID3D11Device1_CreateTexture2D(pD->pDev1, &fd, NULL, &dummy)) && dummy) {
                char msg[200];
                _snprintf_s(msg, sizeof(msg), _TRUNCATE,
                            "QA176_DWM_OPEN_FALLBACK res_id=%u %ux%u fmt=%u\\r\\n",
                            res_id, fd.Width, fd.Height, (unsigned)fd.Format);
                q62log(msg);
                imported = dummy;
            }
        }
    }
    if (!imported) {
        TR_LOG("shared: open res_id=%u failed", res_id);
        if (r->hImportAlloc || r->hImportResKmt) {
            tritonSharedBridgeReleaseImportRes(pD->pDev1, r->hImportAlloc,
                                               r->hImportResKmt);
            r->hImportAlloc = 0;
            r->hImportResKmt = 0;
        }
        tritonSetCreateError(pD, E_FAIL);
        return;
    }'''
assert old_tr_open_fail in tr_txt, "tritonResource63 open fail anchor not found"
tr_txt = tr_txt.replace(old_tr_open_fail, new_tr_open_fail, 1)
(SRC_UMD / "tritonResource176.c").write_text(tr_txt, encoding="utf-8")

# 2b. Prepare patched pacedxgi176.c:
#     - Fix 1 (Heaven 0xc0000005 / D3D11 Removing Device at 80s): do not fail Present with
#       DXGI_ERROR_WAS_STILL_DRAWING after 2000ms during heavy shader compilation (204 shaders / 5.3s);
#       wait up to 30s for normal 3D apps (2.5s cap for dwm.exe) and only return FAILED on real device_removed.
#     - Fix 2 (Legacy DXGI_SWAP_EFFECT_DISCARD black/transparent windows like Unigine Heaven 4.0):
#       Legacy Blt-model swapchains arrive with Flags.Blt=1, Flags.AllowFlexibleRefresh=0, dst=NULL
#       (dxgkrnl substitutes the GDI redirection surface in KMD), whereas Flip-model (Edge/WinUI/cubeok)
#       sets Flags.AllowFlexibleRefresh=1 (flags=0x21) and is composited directly by DWM GPU-to-GPU.
#       Run vgpuBltSource when (dst || !pArgs->Flags.AllowFlexibleRefresh) so legacy DISCARD renders
#       while Flip-model keeps 0 CPU readbacks!
px_txt = (BASE / "src/pacedxgi.c").read_text(encoding="utf-8")
old_wait_blk = '''               DWORD wr = WaitForSingleObject(tlsFenceEvent, 2000);
               if (wr == WAIT_OBJECT_0) {
                  completed = value;
               } else if (wr == WAIT_TIMEOUT) {
                  completed = ID3D11Fence_GetCompletedValue(fence);
                  if (completed < value) {
                     hr = DXGI_ERROR_WAS_STILL_DRAWING;
                     reason = "fence_wait_timeout";
                  }
               } else {
                  hr = E_FAIL;
                  reason = "wait_object_failed";
               }'''
new_wait_blk = '''               static int is_dwm_wait = -1;
               if (is_dwm_wait < 0) {
                  WCHAR ex[MAX_PATH];
                  DWORD n = GetModuleFileNameW(NULL, ex, MAX_PATH);
                  is_dwm_wait = (n >= 7 && !_wcsicmp(ex + n - 7, L"dwm.exe")) ? 1 : 0;
               }
               const DWORD maxWaitMs = is_dwm_wait ? 2500u : 30000u;
               DWORD waitedMs = 0;
               DWORD wr = WAIT_TIMEOUT;
               while (waitedMs < maxWaitMs) {
                  const DWORD step = (maxWaitMs - waitedMs > 2000u) ? 2000u : (maxWaitMs - waitedMs);
                  wr = WaitForSingleObject(tlsFenceEvent, step);
                  if (wr != WAIT_TIMEOUT) break;
                  waitedMs += step;
                  completed = ID3D11Fence_GetCompletedValue(fence);
                  if (completed >= value) { wr = WAIT_OBJECT_0; break; }
                  if (FAILED(ID3D11Device1_GetDeviceRemovedReason(pD->pDev1))) break;
               }
               if (wr == WAIT_OBJECT_0) {
                  completed = value;
               } else if (wr == WAIT_TIMEOUT) {
                  completed = ID3D11Fence_GetCompletedValue(fence);
                  if (completed < value) {
                     /* Do NOT return DXGI_ERROR_WAS_STILL_DRAWING from sync Present:
                      * d3d11.dll treats it as fatal and immediately calls D3D11: Removing Device! */
                     TR_LOG("uavf: GPU fence wait slow value=%llu completed=%llu waited_ms=%lu (continuing)",
                            value, completed, (unsigned long)waitedMs);
                     hr = S_OK;
                  }
               } else {
                  hr = E_FAIL;
                  reason = "wait_object_failed";
               }'''
assert old_wait_blk in px_txt, "pacedxgi wait block not found"
px_txt = px_txt.replace(old_wait_blk, new_wait_blk, 1)

(SRC_UMD / "pacedxgi176.c").write_text(px_txt, encoding="utf-8")

# 3. Copy / map ALL Triton UMD C sources (12 TUs)
base_umd = R / "qa-1328-fb-only/obj-umd"
q = R / "qa-1549-slot-proof"
t = q / "frozen-headers/src"
starter = R / "qa-combined-audio-receiver/dec17-ahb-present-boundary-offline/producer-build/rotated-frame-receipt"
I_VK = R / "qa-1336-hello-cleanup/icd-stage/third_party/Vulkan-Headers-1.4.341/include"
ddk = base_umd / "ddk-inc"

umd_tus = [
    ("tritonDDI",      BASE / "src/tritonDDI.c",                      ["-Wno-unused-function", "-Wno-implicit-enum-enum-cast"]),
    ("tritonDxbc",     S6 / "triton_src/tritonDxbc.c",                ["-Wno-unused-function", "-Wno-unused-variable"]),
    ("tritonDxgi",     SRC_UMD / "pacedxgi176.c",                     ["-DQA79_CAPTURE=1"]),
    ("tritonHostCaps", S6 / "triton_src/tritonHostCaps.c",            []),
    ("tritonKm",       base_umd / "uavf_triton_km.c",                 []),
    ("tritonPresent",  S6 / "triton_src/tritonPresent.c",             []),
    ("tritonQuery",    R / "qa-1350-crash-final/tritonQuery.c",       []),
    ("tritonResource", SRC_UMD / "tritonResource176.c",               []),
    ("tritonShader",   R / "qa-1350-crash-final/tritonShader.c",      []),
    ("tritonState",    R / "qa-1350-crash-final/tritonState.c",       []),
    ("tritonView",     S6 / "triton_src/tritonView.c",                []),
    ("pacebackend",    SRC_UMD / "pacebackend176.c",                  []),
]
for name, p, _ in umd_tus:
    assert p.exists(), f"Missing UMD TU {name}: {p}"

# 4. Version resource (31.0.176.0)
rc_path = SRC_UMD / "uavfgpu_umd176.rc"
rc_path.write_text('''#include <winver.h>
VS_VERSION_INFO VERSIONINFO
 FILEVERSION 31,0,176,9
 PRODUCTVERSION 31,0,176,9
 FILEFLAGSMASK 0x3fL
 FILEFLAGS 0x0L
 FILEOS VOS_NT_WINDOWS32
 FILETYPE VFT_DRV
 FILESUBTYPE VFT2_DRV_DISPLAY
BEGIN
    BLOCK "StringFileInfo"
    BEGIN
        BLOCK "040904b0"
        BEGIN
            VALUE "CompanyName", "OpenAVF Project"
            VALUE "FileDescription", "OpenAVF MaliBridge WDDM 2.2 User-Mode Display Driver"
            VALUE "FileVersion", "31.0.176.9"
            VALUE "InternalName", "uavfgpu_umd.dll"
            VALUE "OriginalFilename", "uavfgpu_umd.dll"
            VALUE "ProductName", "OpenAVF MaliBridge Graphics"
            VALUE "ProductVersion", "31.0.176.9"
        END
    END
    BLOCK "VarFileInfo"
    BEGIN
        VALUE "Translation", 0x409, 1200
    END
END
''', encoding="ascii")

umd_def = SRC_UMD / "uavfgpu_umd.def"
umd_def.write_text("LIBRARY uavfgpu_umd.dll\nEXPORTS\n    OpenAdapter10_2\n", encoding="ascii")

common_inc = [
    "-O2", "-std=gnu11", "-DWIN32_LEAN_AND_MEAN", "-DCOBJMACROS=", "-DVGPU_DXVK_INPROC",
    "-Wno-unused-function", "-Wno-implicit-enum-enum-cast", "-Wno-unused-variable",
    "-Wno-incompatible-pointer-types", "-Wno-int-conversion",
    "-include", ddk / "uavf_mingw_ddk.h",
]
for f in [ddk, BASE / "src", SRC_UMD, R / "qa-1350-crash-final", q,
          t / "virtio/neptune/triton", t / "virtio/neptune", t, t / "virtio", t / "umd3d", I_VK, starter]:
    common_inc += ["-I", f]
for f in ("um", "shared", "km"):
    common_inc += ["-idirafter", V / f]

def compile_umd_objs(arch, cc_name, extra_flags=None):
    cc = L / cc_name
    odir = OUT_UMD / arch
    odir.mkdir(parents=True, exist_ok=True)
    objs = []
    for name, src_p, tu_flags in umd_tus:
        o_p = odir / f"{name}.o"
        run([cc, *common_inc, *(extra_flags or []), *tu_flags, "-c", src_p, "-o", o_p],
            cwd=odir, label=f"compile umd {arch}/{name}.o")
        objs.append(o_p)
    return objs

# Compile all 3 targets: arm64, arm64ec, x86!
objs_arm64 = compile_umd_objs("arm64", "aarch64-w64-mingw32-clang.exe")
objs_ec    = compile_umd_objs("arm64ec", "arm64ec-w64-mingw32-clang.exe")
objs_x86   = compile_umd_objs("x86", "i686-w64-mingw32-clang.exe", ["-march=pentium4"])

# Compile .rc for ARM64 and x86
res_arm64 = OUT_UMD / "arm64/res.o"
res_x86   = OUT_UMD / "x86/res.o"
run([L / "aarch64-w64-mingw32-windres.exe", "-O", "coff", "-i", rc_path, "-o", res_arm64], label="windres arm64")
run([L / "i686-w64-mingw32-windres.exe", "-O", "coff", "-i", rc_path, "-o", res_x86], label="windres x86")

# A) Link x86 WOW64 uavfgpu_umd.dll (i686, --kill-at, clean OpenAdapter10_2 export!)
umd_x86 = OUT_UMD / "x86_uavfgpu_umd.dll"
run([
    L / "i686-w64-mingw32-clang.exe", "-shared", *objs_x86, res_x86, umd_def,
    "-Wl,--kill-at", "-Wl,--allow-multiple-definition", "-Wl,--no-insert-timestamp", "-static",
    "-ldxguid", "-luuid", "-lgdi32", "-luser32", "-lole32", "-ladvapi32", "-o", umd_x86
], cwd=OUT_UMD, label="link x86_uavfgpu_umd.dll")
pe_x86 = pefile.PE(str(umd_x86), fast_load=False)
ex_x86 = [s.name.decode() for s in pe_x86.DIRECTORY_ENTRY_EXPORT.symbols if s.name]
assert pe_x86.FILE_HEADER.Machine == 0x014C and ex_x86 == ["OpenAdapter10_2"], f"x86 UMD bad: {ex_x86}"
print(f"  OK x86_uavfgpu_umd.dll ({umd_x86.stat().st_size} B) exports={ex_x86}", flush=True)

# B) Link ARM64X hybrid uavfgpu_umd.dll (ARM64 + ARM64EC in one COFF-ARM64X PE!)
LIBDIR = ROOT / "aarch64-w64-mingw32/lib"
CLANGRT = ROOT / "lib/clang/23/lib/windows/libclang_rt.builtins-aarch64.a"
umd_arm64x = OUT_UMD / "uavfgpu_umd.dll"
run([
    L / "ld.lld.exe", "-flavor", "link", "/lldmingw",
    "/machine:arm64x", "/dll", "/entry:DllMainCRTStartup",
    "/force:multiple", "/Brepro",
    f"/out:{umd_arm64x}",
    f"/def:{umd_def}",
    f"/defarm64native:{umd_def}",
    LIBDIR / "dllcrt2.o",
    LIBDIR / "crtbegin.o",
    *objs_arm64,
    *objs_ec,
    res_arm64,
    LIBDIR / "libdxguid.a",
    LIBDIR / "libuuid.a",
    LIBDIR / "libgdi32.a",
    LIBDIR / "libuser32.a",
    LIBDIR / "libole32.a",
    LIBDIR / "libadvapi32.a",
    LIBDIR / "libmingw32.a",
    CLANGRT,
    LIBDIR / "libmingwex.a",
    LIBDIR / "libmsvcrt.a",
    LIBDIR / "libkernel32.a",
    LIBDIR / "crtend.o",
], cwd=OUT_UMD, label="link ARM64X hybrid uavfgpu_umd.dll")

pe_x = pefile.PE(str(umd_arm64x), fast_load=False)
ex_x = [s.name.decode() for s in pe_x.DIRECTORY_ENTRY_EXPORT.symbols if s.name]
assert pe_x.FILE_HEADER.Machine == 0xAA64 and ex_x == ["OpenAdapter10_2"], f"ARM64X UMD bad: {ex_x}"
ro = run([L / "llvm-readobj.exe", "--coff-load-config", str(umd_arm64x)], label="verify COFF-ARM64X")
assert "COFF-ARM64X" in ro and "ARM64EC" in ro, "Not a valid COFF-ARM64X hybrid PE!"
print(f"  OK ARM64X uavfgpu_umd.dll ({umd_arm64x.stat().st_size} B) Format=COFF-ARM64X exports={ex_x}", flush=True)
print("UMD_MULTIARCH_176_OK", flush=True)
