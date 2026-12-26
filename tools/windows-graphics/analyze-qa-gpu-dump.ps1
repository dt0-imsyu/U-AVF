# SPDX-License-Identifier: LicenseRef-UAVF-1.0
[CmdletBinding(DefaultParameterSetName = 'File')]
param(
    [Parameter(Mandatory, ParameterSetName = 'File')][string]$Dump,
    [Parameter(Mandatory, ParameterSetName = 'Directory')][string]$DumpDirectory,
    [Parameter(Mandatory)][string]$SymbolPath,
    [string]$Debugger = 'cdb.exe'
)

$ErrorActionPreference = 'Stop'
if ($PSCmdlet.ParameterSetName -eq 'Directory') {
    $files = foreach ($process in @('dwm', 'LogonUI')) {
        $folder = Join-Path $DumpDirectory "$process.exe"
        if (Test-Path -LiteralPath $folder -PathType Container) {
            Get-ChildItem -LiteralPath $folder -File -Filter "$process.exe.*.dmp" |
                Where-Object Name -Match "^$process\.exe\.\d+\.dmp$" |
                Sort-Object LastWriteTimeUtc | Select-Object -Last 1
        }
    }
} else {
    $files = Get-Item -LiteralPath $Dump
}
if (!$files) { throw 'No Windows QA WER minidumps were found.' }
foreach ($file in $files) {
    if ($file.PSIsContainer -or $file.Name -notmatch '^(dwm|LogonUI)\.exe\.\d+\.dmp$' -or
            ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Expected a regular Windows QA WER minidump for DWM or LogonUI.'
    }
    $stream = $file.OpenRead()
    try {
        if ($stream.Length -lt 32 -or $stream.Length -gt 32MB) { throw 'Unexpected minidump size.' }
        $magic = [byte[]]::new(4)
        if ($stream.Read($magic, 0, 4) -ne 4 -or [Text.Encoding]::ASCII.GetString($magic) -ne 'MDMP') {
            throw 'The selected file is not a minidump.'
        }
    } finally {
        $stream.Dispose()
    }

    # The Windows debugger matches symbols against each module's PDB identity.
    & $Debugger -z $file.FullName -y $SymbolPath -c '.reload; !analyze -v; .ecxr; kP; q'
    if ($LASTEXITCODE -ne 0) { throw "Debugger failed with exit code $LASTEXITCODE" }
}
