# SPDX-License-Identifier: LicenseRef-UAVF-1.0
# Run elevated inside the Windows QA guest after the experimental adapter enumerates.
$ErrorActionPreference = 'Stop'
$adapter = Get-PnpDevice -PresentOnly | Where-Object InstanceId -Like 'ACPI\UAV0001\*'
if (!$adapter) { throw 'The U-AVF QA adapter is absent.' }

$dumpRoot = $env:ProgramData
foreach ($component in @('UAVF', 'GpuCrashDumps')) {
    $dumpRoot = Join-Path $dumpRoot $component
    if (!(Test-Path -LiteralPath $dumpRoot)) { New-Item -Path $dumpRoot -ItemType Directory | Out-Null }
    $parent = Get-Item -LiteralPath $dumpRoot -Force
    if (!$parent.PSIsContainer -or ($parent.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Invalid dump location: $dumpRoot"
    }
}
$root = 'HKLM:\SOFTWARE\Microsoft\Windows\Windows Error Reporting\LocalDumps'
if (!(Test-Path -LiteralPath $root)) { New-Item -Path $root | Out-Null }
foreach ($process in @('dwm.exe', 'LogonUI.exe')) {
    $path = Join-Path $root $process
    if (Test-Path -LiteralPath $path) {
        Write-Warning "Keeping the existing WER settings for $process."
        continue
    }
    $directory = Join-Path $dumpRoot $process
    New-Item -Path $directory -ItemType Directory -Force | Out-Null
    $item = Get-Item -LiteralPath $directory -Force
    if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Invalid dump location: $directory" }

    $acl = [Security.AccessControl.DirectorySecurity]::new()
    $acl.SetAccessRuleProtection($true, $false)
    $principals = @{'S-1-5-18' = 'FullControl'; 'S-1-5-32-544' = 'FullControl'}
    if ($process -eq 'dwm.exe') { $principals['S-1-5-90-0'] = 'Modify' }
    foreach ($sid in $principals.Keys) {
        $identity = [Security.Principal.SecurityIdentifier]::new($sid)
        $rule = [Security.AccessControl.FileSystemAccessRule]::new(
            $identity, $principals[$sid], 'ContainerInherit, ObjectInherit', 'None', 'Allow')
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $directory -AclObject $acl

    New-Item -Path $path | Out-Null
    New-ItemProperty -LiteralPath $path -Name DumpFolder -PropertyType ExpandString -Value $directory | Out-Null
    New-ItemProperty -LiteralPath $path -Name DumpCount -PropertyType DWord -Value 3 | Out-Null
    New-ItemProperty -LiteralPath $path -Name DumpType -PropertyType DWord -Value 0 | Out-Null
    # MiniDumpFilterMemory, MiniDumpWithoutOptionalData, MiniDumpFilterModulePaths.
    New-ItemProperty -LiteralPath $path -Name CustomDumpFlags -PropertyType DWord -Value 0x488 | Out-Null
    Write-Output "WER minidumps enabled for $process in $directory"
}
