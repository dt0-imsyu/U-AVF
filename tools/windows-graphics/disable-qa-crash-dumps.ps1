# SPDX-License-Identifier: LicenseRef-UAVF-1.0
# Run in the QA guest after restoring the relay without --gpu-crash-dumps.
$ErrorActionPreference = 'Stop'
$adapter = Get-PnpDevice -PresentOnly | Where-Object InstanceId -Like 'ACPI\UAV0001\*'
if (!$adapter) { throw 'The U-AVF QA adapter is absent.' }

$service = Get-CimInstance Win32_Service -Filter "Name='UAVFMaliBridgeRelay'"
if ($service.PathName -match '(?:^|\s)--gpu-crash-dumps(?:\s|$)') {
    throw 'Restore the relay without the capture flag first.'
}

$machine = [Microsoft.Win32.RegistryKey]::OpenBaseKey(
    [Microsoft.Win32.RegistryHive]::LocalMachine, [Microsoft.Win32.RegistryView]::Registry64)
try {
    $root = $machine.OpenSubKey('SOFTWARE\Microsoft\Windows\Windows Error Reporting\LocalDumps', $true)
    if (!$root) { return }
    try {
        foreach ($name in @('dwm.exe', 'LogonUI.exe')) {
            $policy = $root.OpenSubKey($name)
            if (!$policy) { continue }
            $expected = @{
                DumpFolder = Join-Path $env:ProgramData "UAVF-GpuCrashDumps\$name"
                DumpCount = 3
                DumpType = 0
                CustomDumpFlags = 0x488
            }
            try {
                $ours = $policy.SubKeyCount -eq 0 -and $policy.ValueCount -eq $expected.Count
                foreach ($field in $expected.Keys) {
                    $ours = $ours -and $expected[$field] -eq $policy.GetValue(
                        $field, $null, [Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)
                }
            } finally {
                $policy.Dispose()
            }
            if ($ours) {
                $root.DeleteSubKey($name)
                Write-Output "Removed QA WER policy for $name"
            }
        }
    } finally {
        $root.Dispose()
    }
} finally {
    $machine.Dispose()
}
