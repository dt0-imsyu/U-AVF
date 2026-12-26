# SPDX-License-Identifier: LicenseRef-UAVF-1.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Output,
    [ValidateRange(1, 60)][int]$Seconds = 15
)

$ErrorActionPreference = 'Stop'
if (!(Get-PnpDevice -PresentOnly | Where-Object InstanceId -Like 'ACPI\UAV0001\*')) {
    throw 'The U-AVF QA adapter is absent.'
}
$path = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Output)
if ([IO.Path]::GetExtension($path) -ne '.etl' -or (Test-Path -LiteralPath $path)) {
    throw 'Specify a new .etl output file.'
}
$wpr = Join-Path $env:SystemRoot 'System32\wpr.exe'
$session = 'UAVF-GPU-' + [guid]::NewGuid().ToString('N')
& $wpr -start GPU -start DesktopComposition -instancename $session
if ($LASTEXITCODE -ne 0) { throw "Cannot start the Windows GPU ETW profile: $LASTEXITCODE" }
$recorded = $false
try {
    Start-Sleep -Seconds $Seconds
    & $wpr -stop $path -instancename $session
    if ($LASTEXITCODE -ne 0) { throw "Cannot save the Windows GPU ETW profile: $LASTEXITCODE" }
    $recorded = $true
    Get-Item -LiteralPath $path
} finally {
    if (!$recorded) { & $wpr -cancel -instancename $session }
}
