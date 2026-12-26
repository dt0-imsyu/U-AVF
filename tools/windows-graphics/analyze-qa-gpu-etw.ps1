# SPDX-License-Identifier: LicenseRef-UAVF-1.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Path,
    [ValidateRange(1, [uint32]::MaxValue)][uint32[]]$GuestProcessId = @()
)

$ErrorActionPreference = 'Stop'
$trace = Get-Item -LiteralPath $Path
if ($trace.PSIsContainer -or $trace.Extension -ne '.etl') { throw 'Expected a Windows QA ETL file.' }

$queueStarts = 178, 244, 245
$waitIds = 100, 231, 295, 297
$ids = $queueStarts + $waitIds + @(175, 176, 180)
$dxgKrnl = [guid]'802ec45a-1e99-4b83-9920-87c98277ba9d'
$threadProvider = [guid]'3d6fa8d1-fe05-11d0-9dda-00c04fd7ba7c'
$stackProvider = [guid]'def2fe46-7bd6-4b80-bd94-f57fe20d0ce3'
$threadOwners = @{}
$switchIns = @{}
$switchOuts = @{}
$stackCounts = @{}
$pending = @{}
$counts = @{}
$waits = @{}
$matched = 0
$unmatchedStops = 0
$last = $null

function Get-ClassicPayload($Event) {
    if ($Event.ToXml() -match '<EventPayload>([a-fA-F0-9]+)</EventPayload>' -and
            $Matches[1].Length % 2 -eq 0) {
        return ,([Convert]::FromHexString($Matches[1]))
    }
}

try {
    # Windows can read the ETL records but reject the same provider on a
    # manifest-backed FilterHashtable query. Match the actual provider GUID.
    Get-WinEvent -Path $trace.FullName -Oldest | ForEach-Object {
        $event = $_
        if ($GuestProcessId.Length -and $event.ProviderId -eq $threadProvider) {
            if ($event.Opcode -eq 36 -and $event.Version -eq 5) {
                $payload = Get-ClassicPayload $event
                if ($payload.Length -in 24, 28) {
                    $nextThread = [BitConverter]::ToUInt32($payload, 0)
                    $oldThread = [BitConverter]::ToUInt32($payload, 4)
                    $switchIns[$nextThread] = 1 + $switchIns[$nextThread]
                    $switchOuts[$oldThread] = 1 + $switchOuts[$oldThread]
                }
            } elseif ($event.Opcode -in 1, 2, 3, 4 -and $event.Version -in 3, 4) {
                $payload = Get-ClassicPayload $event
                if ($payload.Length -ge 8) {
                    $owner = [BitConverter]::ToUInt32($payload, 0)
                    $thread = [BitConverter]::ToUInt32($payload, 4)
                    if (!$threadOwners.ContainsKey($thread)) {
                        $threadOwners[$thread] = $owner
                    } elseif ($threadOwners[$thread] -ne $owner) {
                        # A recycled TID cannot be attributed from counters alone.
                        $threadOwners[$thread] = $null
                    }
                }
            }
            return
        }
        if ($GuestProcessId.Length -and $event.ProviderId -eq $stackProvider -and
                $event.Opcode -eq 32 -and $event.Version -eq 2) {
            $payload = Get-ClassicPayload $event
            if ($payload.Length -ge 24 -and ($payload.Length - 16) % 8 -eq 0) {
                $owner = [BitConverter]::ToUInt32($payload, 8)
                if ($owner -in $GuestProcessId) { $stackCounts[$owner] = 1 + $stackCounts[$owner] }
            }
            return
        }
        if ($event.ProviderId -ne $dxgKrnl -or $event.Id -notin $ids) { return }
        if ($event.TimeCreated) { $last = $event.TimeCreated }
        $counts[[string]$event.Id] = 1 + $counts[[string]$event.Id]
        [xml]$xml = $event.ToXml()
        $data = @{}
        foreach ($field in $xml.Event.EventData.Data) {
            if ($field.Name) { $data[[string]$field.Name] = [string]$field.'#text' }
        }
        if ($event.Id -in $waitIds) {
            $device = if ($data.hContext) { $data.hContext } else { $data.hDevice }
            $key = "$($event.Id):$($event.ProcessId):$device"
            if (!$waits.ContainsKey($key)) {
                $waits[$key] = [pscustomobject]@{EventId = $event.Id; ProcessId = $event.ProcessId
                    ContextOrDevice = $device; Count = 0; LastFence = $null }
            }
            $waits[$key].Count++
            $waits[$key].LastFence = if ($data.MonitoredFenceValue) { $data.MonitoredFenceValue } else { $data.FenceValue }
            return
        }
        $dma = $event.Id -in @(175, 176)
        $sequence = if ($dma) { $data.ulQueueSubmitSequence } else { $data.SubmitSequence }
        if (!$data.hContext -or !$sequence) { return }
        $key = '{0}:{1}:{2}' -f $dma, $data.hContext, $sequence
        if ($event.Id -eq 175 -or $event.Id -in $queueStarts) {
            $pending[$key] = [pscustomobject]@{Kind = if ($dma) { 'DMA' } else { 'Queue' }
                ProcessId = $event.ProcessId; Context = $data.hContext; Sequence = $sequence
                Started = $event.TimeCreated; Fence = $data.ProgressFenceValue }
        } elseif ($pending.ContainsKey($key)) {
            $pending.Remove($key)
            $matched++
        } else {
            $unmatchedStops++
        }
    }
} catch {
    if ($_.FullyQualifiedErrorId -notlike 'NoMatchingEventsFound,*') { throw }
}

$scheduling = foreach ($guest in $GuestProcessId) {
    $threads = @($threadOwners.Keys | Where-Object { $threadOwners[$_] -eq $guest })
    $ins = 0
    $outs = 0
    foreach ($thread in $threads) {
        $ins += $switchIns[$thread]
        $outs += $switchOuts[$thread]
    }
    [pscustomobject]@{ ProcessId = $guest; IdentifiedThreads = $threads.Count
        AttributedSwitchIns = $ins; AttributedSwitchOuts = $outs; StackRecords = [int]$stackCounts[$guest] }
}

$oldest = $pending.Values | Sort-Object Started | Select-Object -First 20 | ForEach-Object {
    $observed = if ($last -and $_.Started) { [Math]::Round(($last - $_.Started).TotalMilliseconds, 2) }
    $_ | Add-Member -NotePropertyName ObservedToLastEventMs -NotePropertyValue $observed -PassThru
}
[pscustomobject]@{
    Source = $trace.Name
    EventCounts = $counts
    MatchedPackets = $matched
    UnmatchedStops = $unmatchedStops
    UnmatchedStarts = $pending.Count
    OldestUnmatchedStarts = @($oldest)
    SynchronizationWaitEvents = @($waits.Values | Sort-Object Count -Descending | Select-Object -First 20)
    Scheduling = @($scheduling)
} | ConvertTo-Json -Depth 5
