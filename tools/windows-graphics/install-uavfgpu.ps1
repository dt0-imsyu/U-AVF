# SPDX-License-Identifier: LicenseRef-UAVF-1.0
# Install or update U-AVF 1.3 MaliBridge + WDDM 2.2 graphics stack inside Windows 11 ARM64 guest.
[CmdletBinding()]
param(
    [switch]$RelayOnly,
    [switch]$SkipRelay,
    [switch]$SkipRebootCheck,
    [switch]$UpdateInstalledQaAdapter
)

$ErrorActionPreference = 'Stop'
$src = $PSScriptRoot
$dst = 'C:\Program Files\U-AVF\Graphics'
$data = 'C:\ProgramData\U-AVF'
if ($UpdateInstalledQaAdapter) {
    if ($RelayOnly -or $SkipRelay) { throw 'The QA upgrade requires the matching driver and relay.' }
    if (!(Get-PnpDevice -PresentOnly | Where-Object InstanceId -Like 'ACPI\UAV0001\*')) {
        throw 'The installed U-AVF QA adapter is absent.'
    }
    foreach ($file in @('uavfgpu.inf', 'uavfgpu.cat', 'uavfgpu.sys', 'uavfgpu_umd.dll',
                         'uavf-vkb-relay.exe', 'vulkan-1.dll', 'vulkan_malibridge.dll',
                         'uavf_malibridge_icd.json', 'dxvk_d3d11.dll', 'dxvk_dxgi.dll')) {
        if (!(Test-Path -LiteralPath (Join-Path $src $file) -PathType Leaf)) {
            throw "QA driver bundle is missing $file."
        }
    }
    $catalog = Get-AuthenticodeSignature -LiteralPath (Join-Path $src 'uavfgpu.cat')
    if ($catalog.Status -ne 'Valid' -or
        $catalog.SignerCertificate.Thumbprint -ne '5B34EA0AB968491A57960DB3B3DD000003CB1F1B') {
        throw 'The QA catalog signature was rejected.'
    }
    $inf = Get-ChildItem -LiteralPath $src -Filter *.inf -File
    if (@($inf).Count -ne 1 -or $inf.Name -ne 'uavfgpu.inf' -or
        -not (Select-String -LiteralPath $inf.FullName -Pattern '^CatalogFile\s*=\s*uavfgpu\.cat\s*$' -Quiet)) {
        throw 'Expected a single U-AVF driver using the verified catalog.'
    }
    Add-Type -Namespace Uavf.Qa -Name DriverStore -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("newdev.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode, SetLastError = true)]
public static extern bool DiInstallDriver(System.IntPtr parent, string directory, uint flags, out bool restart);
'@
    # INSTALL_AS_SET makes the package eligible at the next boot.
    $restart = $false
    if (-not [Uavf.Qa.DriverStore]::DiInstallDriver([IntPtr]::Zero, $src, 0x40, [ref]$restart)) {
        throw (New-Object ComponentModel.Win32Exception ([Runtime.InteropServices.Marshal]::GetLastWin32Error()))
    }
    Write-Output "UAVF_WDDM_QA_UPGRADE=STAGED"
    Write-Host 'Restart Windows to activate the staged driver and relay.'
    return
}
New-Item -ItemType Directory -Force -Path $dst, $data | Out-Null

# 1. Stage MaliBridge relay + Vulkan ICD + Loader + DXVK
$svcName = 'UAVFMaliBridgeRelay'
$svc = Get-Service -Name $svcName -ErrorAction SilentlyContinue
if (-not $SkipRelay -and $svc -and $svc.Status -ne 'Stopped') {
    Stop-Service -Name $svcName -Force -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 500
}
$stageFiles = @('vulkan-1.dll', 'vulkan_malibridge.dll', 'uavf_malibridge_icd.json', 'dxvk_d3d11.dll', 'dxvk_dxgi.dll', 'uavf-vk-smoke.exe', 'd3d11-draw.exe')
if (-not $SkipRelay) { $stageFiles = @('uavf-vkb-relay.exe') + $stageFiles }
foreach ($f in $stageFiles) {
    $fp = Join-Path $src $f
    if (Test-Path -LiteralPath $fp) {
        Copy-Item -LiteralPath $fp -Destination (Join-Path $dst $f) -Force
    }
}
if (Test-Path -LiteralPath (Join-Path $src 'vulkan-1.dll')) {
    Copy-Item -LiteralPath (Join-Path $src 'vulkan-1.dll') -Destination 'C:\Windows\System32\vulkan-1.dll' -Force
}

# Register MaliBridge Vulkan ICD system-wide (accessible to Session 0 / DWM / all users)
$icdReg = 'HKLM:\SOFTWARE\Khronos\Vulkan\Drivers'
New-Item -Path $icdReg -Force | Out-Null
New-ItemProperty -Path $icdReg -Name "$dst\uavf_malibridge_icd.json" -PropertyType DWord -Value 0 -Force | Out-Null

# Install/update UAVFMaliBridgeRelay Windows Service (LocalSystem, auto-start) without delete-pending races
if (-not $SkipRelay) {
    if ($svc) {
        sc.exe config $svcName binPath= "`"$dst\uavf-vkb-relay.exe`" --service" start= auto | Out-Null
    } else {
        sc.exe create $svcName binPath= "`"$dst\uavf-vkb-relay.exe`" --service" start= auto DisplayName= "U-AVF MaliBridge Vsock Relay" | Out-Null
    }
    sc.exe start $svcName | Out-Null
    Start-Sleep -Milliseconds 800
    Get-Service -Name $svcName | Format-Table Name, Status, StartType
}

if ($RelayOnly) {
    Write-Host "UAVF_RELAY_INSTALL=PASS"
    exit 0
}

# 2. Trust test-signing certificate & enable test-signing + ACPI\UAV0001 SSDT
$cer = Join-Path $src 'uavfgpu-test.cer'
if (Test-Path -LiteralPath $cer) {
    certutil.exe -addstore -f Root $cer | Out-Null
    certutil.exe -addstore -f TrustedPublisher $cer | Out-Null
}

bcdedit.exe /set testsigning on | Out-Null

$acpitabl = Join-Path $src 'acpitabl.dat'
if (Test-Path -LiteralPath $acpitabl) {
    Copy-Item -LiteralPath $acpitabl -Destination 'C:\Windows\System32\acpitabl.dat' -Force
}

# 3. Stage WDDM 2.2 driver package into DriverStore
pnputil.exe /add-driver (Join-Path $src 'uavfgpu.inf') /install

Write-Host "UAVF_WDDM_INSTALL=PASS"
if (-not $SkipRebootCheck) {
    Write-Host "Reboot Windows once to enumerate ACPI\UAV0001 and activate uavfgpu.sys + hardware DWM."
}
