# SPDX-License-Identifier: BSD-3-Clause
[CmdletBinding()]
param(
    [string]$Vgpu3dDir = "$env:TEMP\uavf13-wddm-research\vgpu3d",
    [string]$StageDir = "$env:TEMP\uavf13-uavfgpu-kmd-stage",
    [string]$OutputDir = "$env:TEMP\uavf13-win-graphics",
    [switch]$Pdb
)

$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../..'))
$wdk = Join-Path $repoRoot 'tools/wdk-nuget/Microsoft.Windows.WDK.ARM64.10.0.26100.6584/c'
$sdkShared = Join-Path $repoRoot 'tools/wdk-nuget/Microsoft.Windows.SDK.CPP.10.0.26100.9169/c/Include/10.0.26100.0/shared'
$sdkUm = Join-Path $repoRoot 'tools/wdk-nuget/Microsoft.Windows.SDK.CPP.10.0.26100.9169/c/Include/10.0.26100.0/um'
$llvm = Join-Path $repoRoot 'tools/toolchains/llvm-mingw-20260826-clean-extract/llvm-mingw-20260826-ucrt-x86_64/bin'
$clang = Join-Path $llvm 'clang.exe'
$lld = Join-Path $llvm 'ld.lld.exe'

$includes = "$wdk/Include/10.0.26100.0"
$libs = "$wdk/Lib/10.0.26100.0/km/ARM64"

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
python (Join-Path $PSScriptRoot 'prepare-uavfgpu-kmd.py') $Vgpu3dDir $StageDir
if ($LASTEXITCODE -ne 0) { throw "prepare-uavfgpu-kmd.py failed" }

$objDir = Join-Path $OutputDir 'obj-kmd'
if (Test-Path -LiteralPath $objDir) { Remove-Item -Recurse -Force -LiteralPath $objDir }
New-Item -ItemType Directory -Force -Path $objDir | Out-Null

$commonFlags = @(
    '--target=aarch64-pc-windows-msvc', '-O2', '-ffreestanding', '-fno-exceptions', '-fno-rtti', '-fno-aligned-allocation',
    '-mgeneral-regs-only', '-fms-extensions', '-fms-compatibility', '-Wno-everything',
    '-D_ARM64_', '-DARM64', '-D_WIN64', '-D_KERNEL_MODE=1', '-DPOOL_NX_OPTIN=1',
    '-DWINNT=1', '-DNT_UP=1', '-DVIOGPU_3D=1', '-DUAVF_ACPI_BUS=1', '-DNDEBUG', '-DDBG=0',
    '-DNTDDI_VERSION=0x0A000010', '-D_WIN32_WINNT=0x0A00',
    '-isystem', "$includes/km", '-isystem', "$includes/shared", '-isystem', "$includes/km/crt",
    '-isystem', $sdkShared, '-isystem', $sdkUm,
    '-I', "$StageDir/stubs",
    '-I', "$StageDir/viogpu/common",
    '-I', "$StageDir/viogpu/shared",
    '-I', "$StageDir/viogpu/viogpu3d",
    '-I', "$StageDir/VirtIO",
    '-I', "$StageDir/VirtIO/windows",
    '-I', "$StageDir/VirtIO/linux",
    '-I', "$StageDir"
)
$linkFlags = @()
if ($Pdb) {
    $commonFlags += @('-g', '-gcodeview')
    $linkFlags += @('/debug:full', "/pdb:$(Join-Path $OutputDir 'uavfgpu.pdb')")
}

$sources = @()
$sources += Get-ChildItem "$StageDir/VirtIO" -Filter '*.c' | ForEach-Object { $_.FullName }
if (Test-Path "$StageDir/VirtIO/windows") {
    $sources += Get-ChildItem "$StageDir/VirtIO/windows" -Filter '*.c' | ForEach-Object { $_.FullName }
}
$sources += @(
    "$StageDir/viogpu/common/edid.cpp",
    "$StageDir/viogpu/common/viogpu_idr.cpp",
    "$StageDir/viogpu/common/viogpu_pci.cpp",
    "$StageDir/viogpu/common/viogpu_pnp_fixup.cpp",
    "$StageDir/viogpu/common/viogpu_queue.cpp",
    "$StageDir/viogpu/common/baseobj.cpp",
    "$StageDir/viogpu/common/bitops.cpp",
    "$StageDir/viogpu/viogpu3d/driver.cpp",
    "$StageDir/viogpu/viogpu3d/viogpu_command.cpp",
    "$StageDir/viogpu/viogpu3d/viogpu_device.cpp",
    "$StageDir/viogpu/viogpu3d/viogpu_allocation.cpp",
    "$StageDir/viogpu/viogpu3d/viogpu_adapter.cpp",
    "$StageDir/viogpu/viogpu3d/viogpu_vidpn.cpp",
    (Join-Path $PSScriptRoot 'kshim_arm64.c')
)

$objs = @()
foreach ($src in $sources) {
    $base = [IO.Path]::GetFileNameWithoutExtension($src)
    $obj = Join-Path $objDir "$base.obj"
    $lang = if ($src.EndsWith('.cpp')) { @('-x', 'c++', '-std=c++17') } else { @('-x', 'c', '-std=c11') }
    & $clang @commonFlags @lang -c $src -o $obj
    if ($LASTEXITCODE -ne 0) { throw "KMD compile failed: $src" }
    $objs += $obj
}

$sysOut = Join-Path $OutputDir 'uavfgpu.sys'
& $lld -flavor link /nologo /driver /subsystem:native,10.0 /tsaware:no /entry:DriverEntry `
    /nodefaultlib /machine:arm64 /dynamicbase /nxcompat /opt:ref /opt:icf /align:4096 /release `
    "/out:$sysOut" @linkFlags @objs `
    "$libs/ntoskrnl.lib" "$libs/hal.lib" "$libs/wmilib.lib" "$libs/displib.lib" `
    "$libs/wdmsec.lib" "$libs/bufferoverflowfastfailk.lib" "$libs/libcntpr.lib"
if ($LASTEXITCODE -ne 0) { throw "KMD link failed: uavfgpu.sys" }

Get-Item $sysOut | Select-Object Name, Length
Write-Host "BUILD_UAVFGPU_KMD_ARM64=PASS"
