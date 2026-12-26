# SPDX-License-Identifier: LicenseRef-UAVF-1.0
# Package and test-sign the complete U-AVF 1.3 Windows ARM64 WDDM 2.2 + MaliBridge driver bundle.
[CmdletBinding()]
param(
    [string]$BinDir = "$env:TEMP\uavf13-win-graphics",
    [string]$PackageDir = "$env:TEMP\uavf13-win-graphics\driver-pkg",
    [ValidatePattern('^\d+\.\d+\.\d+\.\d+$')][string]$DriverVersion,
    [ValidatePattern('^[0-9a-fA-F]{40}$')][string]$SigningThumbprint,
    [ValidatePattern('^\d{2}/\d{2}/\d{4}$')][string]$DriverDate,
    [switch]$QaCrashDumps,
    [switch]$QaPrimaryTrial,
    [switch]$QaEarlyTrace
)

$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../..'))
$wdkBin = Join-Path $repoRoot 'tools/wdk-nuget/Microsoft.Windows.WDK.x64.10.0.26100.6584/c/bin/10.0.26100.0/x64'
$sdkBin = Join-Path $repoRoot 'tools/wdk-nuget/Microsoft.Windows.SDK.CPP.10.0.26100.9169/c/bin/10.0.26100.0/x64'

if ($QaCrashDumps -and (!$DriverVersion -or !$DriverDate -or !$SigningThumbprint -or (Test-Path -LiteralPath $PackageDir))) {
    throw 'QA capture requires a fresh package directory, a version, a date and the existing QA publisher.'
}
if ($QaPrimaryTrial -and !$QaCrashDumps) { throw 'The temporary display trial requires the signed QA package.' }
if ($QaEarlyTrace -and !$QaCrashDumps) { throw 'The early trace requires the signed QA package.' }
if (Test-Path -LiteralPath $PackageDir) { Remove-Item -Recurse -Force -LiteralPath $PackageDir }
New-Item -ItemType Directory -Force -Path $PackageDir | Out-Null

$required = @(
    'uavfgpu.sys', 'uavfgpu_umd.dll', 'dxvk_d3d11.dll', 'dxvk_dxgi.dll',
    'vulkan-1.dll', 'vulkan_malibridge.dll', 'uavf_malibridge_icd.json', 'uavf-vkb-relay.exe'
)
foreach ($f in $required) {
    $src = Join-Path $BinDir $f
    if (!(Test-Path -LiteralPath $src)) { throw "Missing built artifact: $src" }
    Copy-Item -LiteralPath $src -Destination (Join-Path $PackageDir $f) -Force
}
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'uavfgpu.inf') -Destination (Join-Path $PackageDir 'uavfgpu.inf') -Force
if ($DriverVersion -or $DriverDate -or $QaCrashDumps) {
    $infPath = Join-Path $PackageDir 'uavfgpu.inf'
    $inf = [IO.File]::ReadAllText($infPath)
    $driverVerLine = [regex]'(?m)^DriverVer=([^,\r\n]+),(\d+\.\d+\.\d+\.\d+)(?=\r?$)'
    if ($driverVerLine.Matches($inf).Count -ne 1) { throw 'Expected one DriverVer in the staged INF' }
    $version = $driverVerLine.Match($inf)
    $dateValue = if ($DriverDate) { $DriverDate } else { $version.Groups[1].Value }
    $versionValue = if ($DriverVersion) { $DriverVersion } else { $version.Groups[2].Value }
    $inf = $driverVerLine.Replace($inf, "DriverVer=$dateValue,$versionValue", 1)
    if ($QaCrashDumps) {
        $relay = [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes((Join-Path $PackageDir 'uavf-vkb-relay.exe')))
        if (!$relay.Contains('--gpu-crash-dumps') -or !$relay.Contains('UAVF_GPU_DUMPS 1')) {
            throw 'The package needs an opt-in QA GPU crash relay.'
        }
        $service = [regex]'(?m)^ServiceBinary = %13%\\uavf-vkb-relay\.exe --service(?=\r?$)'
        if ($service.Matches($inf).Count -ne 1) { throw 'Expected one Windows graphics relay service.' }
        $serviceFlags = '$0 --gpu-crash-dumps'
        if ($QaPrimaryTrial) {
            if (!$relay.Contains('--qa-display-primary') -or !$relay.Contains('--qa-display-agent')) {
                throw 'The QA relay does not support the temporary display trial.'
            }
            $serviceFlags += ' --qa-display-primary'
        }
        if ($QaEarlyTrace) {
            if (!$relay.Contains('--qa-early-trace')) { throw 'The QA relay does not support early tracing.' }
            $serviceFlags += ' --qa-early-trace'
        }
        $inf = $service.Replace($inf, $serviceFlags, 1)
    }
    [IO.File]::WriteAllText($infPath, $inf, [Text.Encoding]::ASCII)
}

# Locate inf2cat.exe, makecat.exe, and signtool.exe
$inf2cat = @("$wdkBin\inf2cat.exe", "C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x86\inf2cat.exe") |
    Where-Object { Test-Path $_ } | Select-Object -First 1
$makecat = @("C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64\makecat.exe", "$sdkBin\makecat.exe") |
    Where-Object { Test-Path $_ } | Select-Object -First 1
$signtool = @("$sdkBin\signtool.exe", "$wdkBin\signtool.exe", "C:\Program Files (x86)\Windows Kits\10\bin\10.0.26100.0\x64\signtool.exe") |
    Where-Object { Test-Path $_ } | Select-Object -First 1

if ($inf2cat) {
    & $inf2cat "/driver:$PackageDir" /os:10_VB_ARM64 /uselocaltime
    if ($LASTEXITCODE -ne 0) { throw "inf2cat failed" }
} elseif ($makecat) {
    $cdfPath = Join-Path $BinDir 'uavfgpu.cdf'
    $catOut = Join-Path $PackageDir 'uavfgpu.cat'
    $cdfLines = @(
        '[CatalogHeader]',
        'Name=uavfgpu.cat',
        "ResultDir=$PackageDir",
        'PublicVersion=0x0000001',
        'CatalogVersion=2',
        'HashAlgorithms=SHA256',
        'PageHashes=false',
        'EncodingType=0x00010001',
        'CATATTR1=0x10010001:OSAttr:2:10.0',
        '',
        '[CatalogFiles]'
    )
    foreach ($f in (@('uavfgpu.inf') + $required)) {
        $fp = Join-Path $PackageDir $f
        $cdfLines += "<HASH>$f=$fp"
    }
    Set-Content -Path $cdfPath -Encoding Ascii -Value ($cdfLines -join "`r`n")
    & $makecat -v $cdfPath
    if ($LASTEXITCODE -ne 0) { throw "makecat failed" }
} else {
    Write-Warning "Neither inf2cat.exe nor makecat.exe found; skipping catalog generation"
}

if ($signtool) {
    $subject = 'CN=U-AVF MaliBridge ARM64 WDDM Test'
    $cert = Get-ChildItem Cert:\CurrentUser\My | Where-Object {
        $_.Subject -eq $subject -and (!$SigningThumbprint -or $_.Thumbprint -eq $SigningThumbprint)
    } | Select-Object -First 1
    if ($SigningThumbprint -and (!$cert -or !$cert.HasPrivateKey)) {
        throw 'The selected QA signing certificate is unavailable'
    }
    if (!$cert) {
        $cert = New-SelfSignedCertificate -Type CodeSigningCert -Subject $subject -CertStoreLocation Cert:\CurrentUser\My -HashAlgorithm SHA256 -KeyLength 3072
    }
    Export-Certificate -Cert $cert -FilePath (Join-Path $PackageDir 'uavfgpu-test.cer') -Force | Out-Null
    $miniport = Join-Path $PackageDir 'uavfgpu.sys'
    if ($QaCrashDumps) {
        $signature = Get-AuthenticodeSignature -LiteralPath $miniport
        if ($signature.SignerCertificate.Thumbprint -ne $SigningThumbprint) {
            throw 'QA crash capture must reuse a miniport signed by the specified publisher.'
        }
        $toSign = @()
    } else {
        $toSign = @($miniport)
    }
    if (Test-Path (Join-Path $PackageDir 'uavfgpu.cat')) { $toSign += (Join-Path $PackageDir 'uavfgpu.cat') }
    foreach ($file in $toSign) {
        & $signtool sign /v /fd SHA256 /s My /sha1 $cert.Thumbprint $file
        if ($LASTEXITCODE -ne 0) { throw "signtool failed for $file" }
    }
} elseif ($QaCrashDumps) {
    throw 'Signing tools are required for the QA crash package.'
} else {
    Write-Warning "signtool.exe not found; driver binaries are unsigned"
}

Get-ChildItem $PackageDir | Select-Object Name, Length
Write-Host "PACKAGE_UAVFGPU_DRIVER=PASS"
