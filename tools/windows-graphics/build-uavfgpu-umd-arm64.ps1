# SPDX-License-Identifier: MIT
[CmdletBinding()]
param(
    [string]$TritonMesaDir = "$env:TEMP\uavf13-wddm-research\triton-mesa",
    [string]$Vgpu3dDir = "$env:TEMP\uavf13-wddm-research\vgpu3d",
    [string]$MaliBridgeDir = "$env:TEMP\uavf13-malibridge-source",
    [string]$OutputDir = "$env:TEMP\uavf13-win-graphics",
    [switch]$Pdb
)

$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../..'))
$wdk = Join-Path $repoRoot 'tools/wdk-nuget/Microsoft.Windows.WDK.ARM64.10.0.26100.6584/c'
$sdkShared = Join-Path $repoRoot 'tools/wdk-nuget/Microsoft.Windows.SDK.CPP.10.0.26100.9169/c/Include/10.0.26100.0/shared'
$sdkUm = Join-Path $repoRoot 'tools/wdk-nuget/Microsoft.Windows.SDK.CPP.10.0.26100.9169/c/Include/10.0.26100.0/um'
$llvm = Join-Path $repoRoot 'tools/toolchains/llvm-mingw-20260826-clean-extract/llvm-mingw-20260826-ucrt-x86_64/bin'
$cc = Join-Path $llvm 'aarch64-w64-mingw32-clang.exe'

$neptune = Join-Path $TritonMesaDir 'src/virtio/neptune'
$triton = Join-Path $neptune 'triton'
$objDir = Join-Path $OutputDir 'obj-umd'
if (Test-Path -LiteralPath $objDir) { Remove-Item -Recurse -Force -LiteralPath $objDir }
New-Item -ItemType Directory -Force -Path $objDir | Out-Null

# Create a tiny WDK header overlay for llvm-mingw (exposes WDK d3d10umddi.h, d3dkmthk.h, dxgiddi.h, etc.)
$ddkOverlay = Join-Path $objDir 'ddk-inc'
New-Item -ItemType Directory -Force -Path $ddkOverlay | Out-Null
foreach ($hdr in @('d3d10umddi.h', 'd3dukmdt.h', 'd3dkmdt.h', 'd3dkmthk.h', 'dxgiddi.h', 'd3dumddi.h', 'd3dhal.h', 'd3dhalex.h', 'd3dnthal.h')) {
    foreach ($dir in @("$wdk/Include/10.0.26100.0/um", "$wdk/Include/10.0.26100.0/shared", "$wdk/Include/10.0.26100.0/km", $sdkShared, $sdkUm)) {
        $src = Join-Path $dir $hdr
        if (Test-Path -LiteralPath $src) {
            Copy-Item -LiteralPath $src -Destination (Join-Path $ddkOverlay $hdr) -Force
            break
        }
    }
}

# Sync wddm_hw.h with vgpu3d's viogpum.h (matches our uavfgpu.sys KMD ABI)
Copy-Item -LiteralPath (Join-Path $Vgpu3dDir 'src/kmd3d/viogpu/shared/viogpum.h') `
          -Destination (Join-Path $TritonMesaDir 'src/virtio/virtio-gpu/wddm_hw.h') -Force
# Create minimal dxmini.h shim
Set-Content -Path (Join-Path $ddkOverlay 'dxmini.h') -Encoding Ascii -Value '/* stub */'

# Override triton_log.h to mirror TR_LOG into C:\Windows\Temp\uavf_umd.log (bounded)
Set-Content -Path (Join-Path $ddkOverlay 'triton_log.h') -Encoding Ascii -Value @'
#ifndef TRITON_LOG_H_INCLUDED
#define TRITON_LOG_H_INCLUDED
#include <windows.h>
#include <stdio.h>
#ifdef __cplusplus
extern "C" {
#endif
static inline void triton_log_raw(const char *line)
{
    OutputDebugStringA(line);
    HANDLE h = CreateFileA("C:\\Windows\\Temp\\uavf_umd.log", FILE_APPEND_DATA | FILE_READ_ATTRIBUTES,
                           FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_ALWAYS,
                           FILE_FLAG_OPEN_REPARSE_POINT, NULL);
    if (h == INVALID_HANDLE_VALUE) return;
    BY_HANDLE_FILE_INFORMATION info;
    if (GetFileType(h) == FILE_TYPE_DISK && GetFileInformationByHandle(h, &info) &&
        !(info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) &&
        !info.nFileSizeHigh && info.nFileSizeLow < 8u * 1024u * 1024u) {
        char record[600];
        int size = _snprintf_s(record, sizeof(record), _TRUNCATE, "[%llu pid=%lu tid=%lu] %s",
                              (unsigned long long)GetTickCount64(), (unsigned long)GetCurrentProcessId(),
                              (unsigned long)GetCurrentThreadId(), line);
        DWORD written;
        if (size > 0) WriteFile(h, record, (DWORD)size, &written, NULL);
    }
    CloseHandle(h);
}
#define TR_LOG(fmt, ...) do {                                         \
        char _trbuf[512];                                             \
        _snprintf_s(_trbuf, sizeof(_trbuf), _TRUNCATE,                \
                    "Triton: " fmt "\n", ##__VA_ARGS__);              \
        triton_log_raw(_trbuf);                                       \
    } while (0)
#ifdef TRITON_HOT_LOG
#define TR_LOG_HOT TR_LOG
#else
#define TR_LOG_HOT(fmt, ...) do { } while (0)
#endif
#define TR_LOG_HR(hr, fmt, ...) do {                                  \
        if (FAILED(hr))                                               \
            TR_LOG(fmt, ##__VA_ARGS__);                               \
        else                                                          \
            TR_LOG_HOT(fmt, ##__VA_ARGS__);                           \
    } while (0)
#define TR_STUB(name) do {                                            \
        static LONG _once = 0;                                        \
        if (InterlockedExchange(&_once, 1) == 0)                      \
            TR_LOG("STUB %s", name);                                  \
    } while (0)
#ifdef __cplusplus
}
#endif
#endif
'@

$shimH = Join-Path $ddkOverlay 'uavf_mingw_ddk.h'
Set-Content -Path $shimH -Encoding Ascii -Value @'
#ifndef UAVF_MINGW_DDK_H
#define UAVF_MINGW_DDK_H
#include <stddef.h>
#include <stdint.h>
#include <windows.h>
#include <winternl.h>
typedef struct _MDL MDL, *PMDL;
#ifndef _In_
#define _In_
#define _In_opt_
#define _Out_
#define _Out_opt_
#define _Inout_
#define _Inout_opt_
#define _In_reads_(x)
#define _In_reads_opt_(x)
#define _In_reads_bytes_(x)
#define _In_reads_bytes_opt_(x)
#define _Out_writes_(x)
#define _Out_writes_opt_(x)
#define _Out_writes_bytes_(x)
#define _Out_writes_bytes_opt_(x)
#define _Out_writes_bytes_to_opt_(x,y)
#define _Field_size_(x)
#define _Field_size_opt_(x)
#define _Field_size_bytes_(x)
#define _Field_size_bytes_opt_(x)
#define _Field_size_full_(x)
#define _Field_size_full_opt_(x)
#define _Check_return_
#define _Ret_maybenull_
#define _Ret_notnull_
#define _Success_(x)
#define _Always_(x)
#define _Must_inspect_result_
#define _Null_terminated_
#define _Reserved_
#define _Use_decl_annotations_
#define _Strict_type_match_
#define _Analysis_assume_(x)
#define _In_range_(a,b)
#define _Outptr_
#define _Outptr_opt_
#define _COM_Outptr_
#define _Deref_out_
#define _Post_equal_to_(x)
#define _When_(a,b)
#define _Writable_bytes_(x)
#define _Readable_bytes_(x)
#define _Field_range_(a,b)
#define _Maybenull_
#define __in
#define __out
#define __inout
#define __in_opt
#define __out_opt
#define __inout_opt
#define __in_ecount(x)
#define __out_ecount(x)
#define __in_ecount_opt(x)
#define __out_ecount_opt(x)
#define __in_bcount(x)
#define __out_bcount(x)
#define __in_bcount_opt(x)
#define __out_bcount_opt(x)
#define __deref_out
#define __deref_opt_out
#endif
#ifndef NT_SUCCESS
#define NT_SUCCESS(Status) (((NTSTATUS)(Status)) >= 0)
#endif
#ifndef STATUS_SUCCESS
#define STATUS_SUCCESS ((NTSTATUS)0x00000000L)
#endif
#ifndef STATUS_UNSUCCESSFUL
#define STATUS_UNSUCCESSFUL ((NTSTATUS)0xC0000001L)
#endif
#ifndef STATUS_INVALID_PARAMETER
#define STATUS_INVALID_PARAMETER ((NTSTATUS)0xC000000DL)
#endif
#ifndef STATUS_NO_MEMORY
#define STATUS_NO_MEMORY ((NTSTATUS)0xC0000017L)
#endif
#ifndef RRF_SUBKEY_WOW6464KEY
#define RRF_SUBKEY_WOW6464KEY 0x00010000
#endif
#ifndef STATUS_NOT_SUPPORTED
#define STATUS_NOT_SUPPORTED ((NTSTATUS)0xC00000BBL)
#endif
#endif
'@

$cflags = @(
    '-O2', '-std=gnu11', '-DWIN32_LEAN_AND_MEAN', '-DCOBJMACROS', '-DVGPU_DXVK_INPROC',
    '-Wno-everything',
    '-include', $shimH,
    '-I', $ddkOverlay,
    '-I', $triton,
    '-I', $neptune,
    '-I', (Join-Path $TritonMesaDir 'src'),
    '-I', (Join-Path $TritonMesaDir 'src/virtio'),
    '-I', (Join-Path $TritonMesaDir 'include'),
    '-I', (Join-Path $MaliBridgeDir 'third_party/Vulkan-Headers-1.4.341/include'),
    '-I', (Join-Path $Vgpu3dDir 'src/umd3d'),
    '-I', (Join-Path $Vgpu3dDir 'src/kmd3d/viogpu/shared'),
    '-idirafter', "$wdk/Include/10.0.26100.0/um",
    '-idirafter', "$wdk/Include/10.0.26100.0/shared",
    '-idirafter', "$wdk/Include/10.0.26100.0/km"
)
$linkFlags = @()
if ($Pdb) {
    $cflags += @('-g', '-gcodeview')
    $linkFlags += "-Wl,--pdb=$(Join-Path $OutputDir 'uavfgpu_umd.pdb')"
}

$tritonFiles = @(
    'tritonDDI', 'tritonResource', 'tritonView', 'tritonState', 'tritonShader',
    'tritonDxbc', 'tritonQuery', 'tritonDxgi', 'tritonPresent', 'tritonKm', 'tritonHostCaps'
)

$objs = @()
foreach ($f in $tritonFiles) {
    $src = Join-Path $triton "$f.c"
    if ($f -eq 'tritonDxgi') {
        $dxgiSource = Join-Path $objDir 'uavf_triton_dxgi.c'
        & python (Join-Path $PSScriptRoot 'prepare-uavfgpu-umd.py') --dxgi $src $dxgiSource
        if ($LASTEXITCODE -ne 0) { throw "Preparing Triton DXGI failed" }
        $src = $dxgiSource
    } elseif ($f -eq 'tritonKm') {
        $kmSource = Join-Path $objDir 'uavf_triton_km.c'
        & python (Join-Path $PSScriptRoot 'prepare-uavfgpu-umd.py') --km $src $kmSource
        if ($LASTEXITCODE -ne 0) { throw 'Preparing Triton paging waits failed' }
        $src = $kmSource
    }
    $obj = Join-Path $objDir "$f.o"
    & $cc @cflags -c $src -o $obj
    if ($LASTEXITCODE -ne 0) { throw "UMD compile failed: $src" }
    $objs += $obj
}

$backendSrc = Join-Path $objDir 'uavf_triton_backend.c'
& python (Join-Path $PSScriptRoot 'prepare-uavfgpu-umd.py') (Join-Path $Vgpu3dDir 'src/umd3d/vgpu_triton_backend.c') $backendSrc
if ($LASTEXITCODE -ne 0) { throw "prepare-uavfgpu-umd.py failed" }
$backendObj = Join-Path $objDir 'vgpu_triton_backend.o'
& $cc @cflags -c $backendSrc -o $backendObj
if ($LASTEXITCODE -ne 0) { throw "UMD compile failed: $backendSrc" }
$objs += $backendObj

$defPath = Join-Path $objDir 'uavfgpu_umd.def'
Set-Content -Path $defPath -Encoding Ascii -Value "LIBRARY uavfgpu_umd.dll`nEXPORTS`n    OpenAdapter10_2`n"

$dllOut = Join-Path $OutputDir 'uavfgpu_umd.dll'
& $cc -shared -o $dllOut @objs $defPath @linkFlags '-Wl,--allow-multiple-definition' -static -ldxguid -luuid -lgdi32 -luser32 -lole32 -ladvapi32
if ($LASTEXITCODE -ne 0) { throw "UMD link failed: uavfgpu_umd.dll" }

Get-Item $dllOut | Select-Object Name, Length
Write-Host "BUILD_UAVFGPU_UMD_ARM64=PASS"
