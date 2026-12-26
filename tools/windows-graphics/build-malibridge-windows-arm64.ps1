# SPDX-License-Identifier: LicenseRef-UAVF-1.0
[CmdletBinding()]
param(
    [string]$MaliBridgeSource = "$env:TEMP\uavf13-malibridge-source",
    [string]$StageDir = "$env:TEMP\uavf13-malibridge-win-stage",
    [string]$OutputDir = "$env:TEMP\uavf13-win-graphics",
    [switch]$QaDiagnostics,
    [switch]$Pdb
)

$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../..'))
$llvm = Join-Path $repoRoot 'tools/toolchains/llvm-mingw-20260826-clean-extract/llvm-mingw-20260826-ucrt-x86_64/bin'
$cc = Join-Path $llvm 'aarch64-w64-mingw32-clang.exe'
$prepareAvf = Join-Path $repoRoot 'Non-root-Windows-VM/tools/graphics/prepare-malibridge-avf-memory.py'
$prepareWin = Join-Path $PSScriptRoot 'prepare-malibridge-windows.py'
$ahbDir = Join-Path $repoRoot 'Mavk/adapters/android'

if (Test-Path -LiteralPath $StageDir) { Remove-Item -Recurse -Force -LiteralPath $StageDir }
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

python $prepareAvf $MaliBridgeSource $StageDir --ahb-import $ahbDir
if ($LASTEXITCODE -ne 0) { throw "prepare-malibridge-avf-memory.py failed" }

python $prepareWin $StageDir
if ($LASTEXITCODE -ne 0) { throw "prepare-malibridge-windows.py failed" }

# 1. Build uavf-vkb-relay.exe
$relayOptions = @()
if ($QaDiagnostics) {
    $relayOptions = @('-DUAVF_QA_DIAGNOSTICS', '-lwevtapi', '-lsetupapi', '-lwintrust', '-lcrypt32', '-luuid', '-luser32')
}
& $cc -std=c11 -O2 -Wall -Wextra -Werror -static `
    (Join-Path $PSScriptRoot 'uavf-vkb-relay.c') `
    -o (Join-Path $OutputDir 'uavf-vkb-relay.exe') `
    -lws2_32 -lbcrypt -ladvapi32 @relayOptions
if ($LASTEXITCODE -ne 0) { throw "uavf-vkb-relay.exe build failed" }

# 2. Build vulkan_malibridge.dll (Windows ARM64 Vulkan 1.3/1.4 ICD)
$clientSources = Get-ChildItem (Join-Path $StageDir 'client') -Filter '*.c' |
    Where-Object { $_.Name -notin @('wsi_wayland.c', 'wsi_x11.c') } |
    ForEach-Object { $_.FullName }

$allSources = @()
$allSources += $clientSources
$allSources += (Join-Path $StageDir 'common/vkb_wire.c')
$allSources += (Join-Path $StageDir 'common/vkb_caps.c')
$allSources += (Join-Path $StageDir 'common/gen/vkb_gen_structs.c')
$allSources += (Join-Path $StageDir 'common/gen/vkb_gen_client.c')

$cflags = @(
    '-std=c11', '-O2', '-Wall', '-Wno-unused-parameter', '-Wno-missing-field-initializers',
    '-Wno-unused-function', '-Wno-unused-variable',
    '-DVKB_CLIENT', '-DVKB_GIT="uavf-1.3-win-arm64"', '-DVK_USE_PLATFORM_WIN32_KHR=1',
    '-include', (Join-Path $StageDir 'client/vkb_win32_compat.h'),
    '-I', (Join-Path $StageDir 'third_party/Vulkan-Headers-1.4.341/include'),
    '-I', (Join-Path $StageDir 'common'),
    '-I', (Join-Path $StageDir 'common/gen'),
    '-I', (Join-Path $StageDir 'client'),
    '-I', (Join-Path $StageDir 'client/compat')
)
$icdLinkFlags = @()
if ($Pdb) {
    $cflags += @('-g', '-gcodeview')
    $icdLinkFlags += "-Wl,--pdb=$(Join-Path $OutputDir 'vulkan_malibridge.pdb')"
}

$objDir = Join-Path $OutputDir 'obj-icd'
New-Item -ItemType Directory -Force -Path $objDir | Out-Null
$objs = @()
foreach ($src in $allSources) {
    $obj = Join-Path $objDir (([IO.Path]::GetFileNameWithoutExtension($src)) + '.o')
    & $cc @cflags -c $src -o $obj
    if ($LASTEXITCODE -ne 0) { throw "Compile failed: $src" }
    $objs += $obj
}

$dllPath = Join-Path $OutputDir 'vulkan_malibridge.dll'
& $cc -shared -static-libgcc '-Wl,--no-undefined' @icdLinkFlags @objs -o $dllPath -lws2_32 -lgdi32 -luser32 '-Wl,-Bstatic' -lpthread '-Wl,-Bdynamic'
if ($LASTEXITCODE -ne 0) { throw "Link failed: vulkan_malibridge.dll" }

$icdJson = @'
{
    "file_format_version": "1.0.0",
    "ICD": {
        "library_path": ".\\vulkan_malibridge.dll",
        "api_version": "1.4.341"
    }
}
'@
Set-Content -Path (Join-Path $OutputDir 'uavf_malibridge_icd.json') -Value $icdJson -Encoding Ascii

Get-Item (Join-Path $OutputDir 'uavf-vkb-relay.exe'), $dllPath, (Join-Path $OutputDir 'uavf_malibridge_icd.json') |
    Select-Object Name, Length
Write-Host "BUILD_MALIBRIDGE_WINDOWS_ARM64=PASS"
