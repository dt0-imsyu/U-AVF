# OpenAVF Windows 11 ARM64 - Reproducible Lite Performance & Boot Optimization Script
# Safe profile for OpenAVF installer: keeps MS Store, WebClient (Z:\), Defender, and all UAVF* services intact.
$ErrorActionPreference = 'Continue'
$log = @()
function Log($s) { $script:log += $s; Write-Host $s }

Log "=== OpenAVF Lite Boot & Stability Optimization ($(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')) ==="

# 0. Capture BEFORE Event ID 100/101
Log "--- BEFORE: Diagnostics-Performance Event ID 100 ---"
try {
    Get-WinEvent -FilterHashtable @{LogName='Microsoft-Windows-Diagnostics-Performance/Operational'; Id=100} -MaxEvents 3 -ErrorAction Stop | ForEach-Object {
        $x = [xml]$_.ToXml()
        $d = @{}; foreach ($n in $x.Event.EventData.Data) { $d[$n.Name] = $n.'#text' }
        Log ("BOOT100 $($_.TimeCreated): Total=$($d['BootTime'])ms MainPath=$($d['MainPathBootTime'])ms PostBoot=$($d['BootPostBootTime'])ms Kernel=$($d['BootKernelInitTime'])ms Driver=$($d['BootDriverInitTime'])ms Smss=$($d['BootSmssInitTime'])ms Explorer=$($d['BootExplorerInitTime'])ms")
    }
} catch { Log "Event100 err: $($_.Exception.Message)" }

# 1. GPU TDR Delay (10s) to prevent false browser/shader TDR resets on Mali
New-Item -Path 'HKLM:\SYSTEM\CurrentControlSet\Control\GraphicsDrivers' -Force | Out-Null
New-ItemProperty -Path 'HKLM:\SYSTEM\CurrentControlSet\Control\GraphicsDrivers' -Name 'TdrDelay' -PropertyType DWord -Value 10 -Force | Out-Null
New-ItemProperty -Path 'HKLM:\SYSTEM\CurrentControlSet\Control\GraphicsDrivers' -Name 'TdrDdiDelay' -PropertyType DWord -Value 10 -Force | Out-Null
Log "Set GraphicsDrivers TdrDelay=10, TdrDdiDelay=10"

# 2. Fixed 4096 MB pagefile.sys (avoids 1024 MB OOM / dynamic grow stalls under Edge & MS Store)
try {
    $cs = Get-CimInstance Win32_ComputerSystem
    if ($cs.AutomaticManagedPagefile) {
        Set-CimInstance -InputObject $cs -Property @{AutomaticManagedPagefile=$false}
    }
    $pf = Get-CimInstance Win32_PageFileSetting -Filter "Name='C:\\pagefile.sys'" -ErrorAction SilentlyContinue
    if ($pf) {
        Set-CimInstance -InputObject $pf -Property @{InitialSize=4096; MaximumSize=4096}
    } else {
        New-CimInstance -ClassName Win32_PageFileSetting -Property @{Name='C:\pagefile.sys'; InitialSize=4096; MaximumSize=4096} | Out-Null
    }
    Log "Configured fixed C:\pagefile.sys = 4096 MB"
} catch { Log "Pagefile err: $($_.Exception.Message)" }

# 3. Power, No-Idle-Sleep & Filesystem tuning
powercfg /h off | Out-Null
powercfg /setactive SCHEME_MIN 2>$null
powercfg /change monitor-timeout-ac 0
powercfg /change monitor-timeout-dc 0
powercfg /change standby-timeout-ac 0
powercfg /change standby-timeout-dc 0
powercfg /change hibernate-timeout-ac 0
powercfg /change hibernate-timeout-dc 0
powercfg /change disk-timeout-ac 0
powercfg /change disk-timeout-dc 0
$scheme = (powercfg /getactivescheme) -replace '.*GUID:\s*([0-9a-fA-F-]+).*','$1'
if ($scheme) {
    powercfg /setacvalueindex $scheme SUB_VIDEO VIDEOIDLE 0 2>$null
    powercfg /setdcvalueindex $scheme SUB_VIDEO VIDEOIDLE 0 2>$null
    powercfg /setacvalueindex $scheme SUB_VIDEO 8EC4B3A5-6868-48c2-BE75-4F3044BE88A7 0 2>$null
    powercfg /setdcvalueindex $scheme SUB_VIDEO 8EC4B3A5-6868-48c2-BE75-4F3044BE88A7 0 2>$null
    powercfg /setacvalueindex $scheme SUB_SLEEP STANDBYIDLE 0 2>$null
    powercfg /setdcvalueindex $scheme SUB_SLEEP STANDBYIDLE 0 2>$null
    powercfg /setacvalueindex $scheme SUB_SLEEP HIBERNATEIDLE 0 2>$null
    powercfg /setdcvalueindex $scheme SUB_SLEEP HIBERNATEIDLE 0 2>$null
    powercfg /setacvalueindex $scheme SUB_SLEEP UNATTENDSLEEP 0 2>$null
    powercfg /setdcvalueindex $scheme SUB_SLEEP UNATTENDSLEEP 0 2>$null
    # Prefer performant big/prime cores (X4 / X925) for foreground & single-threaded work on AC and DC
    powercfg /setacvalueindex $scheme SUB_PROCESSOR 93b8b6dc-0698-4d1c-9ee4-0644e900c85d 2 2>$null
    powercfg /setdcvalueindex $scheme SUB_PROCESSOR 93b8b6dc-0698-4d1c-9ee4-0644e900c85d 2 2>$null
    powercfg /setacvalueindex $scheme SUB_PROCESSOR 7f2f5cfa-f10c-4823-b5e1-e93ae85f46b5 0 2>$null
    powercfg /setdcvalueindex $scheme SUB_PROCESSOR 7f2f5cfa-f10c-4823-b5e1-e93ae85f46b5 0 2>$null
    powercfg /setactive $scheme 2>$null
}
Set-ItemProperty -Path 'HKCU:\Control Panel\Desktop' -Name 'ScreenSaveActive' -Value '0' -Type String -ErrorAction SilentlyContinue
Set-ItemProperty -Path 'HKCU:\Control Panel\Desktop' -Name 'ScreenSaverIsSecure' -Value '0' -Type String -ErrorAction SilentlyContinue
Set-ItemProperty -Path 'HKCU:\Control Panel\Desktop' -Name 'ScreenSaveTimeOut' -Value '0' -Type String -ErrorAction SilentlyContinue
Set-ItemProperty -Path 'HKCU:\Control Panel\Desktop' -Name 'MenuShowDelay' -Value '0' -Type String -ErrorAction SilentlyContinue
New-Item -Path 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System' -Force -ErrorAction SilentlyContinue | Out-Null
Set-ItemProperty -Path 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System' -Name 'InactivityTimeoutSecs' -Value 0 -Type DWord -ErrorAction SilentlyContinue
New-Item -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\Personalization' -Force -ErrorAction SilentlyContinue | Out-Null
Set-ItemProperty -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\Personalization' -Name 'NoLockScreen' -Value 1 -Type DWord -ErrorAction SilentlyContinue
fsutil behavior set disablelastaccess 1 | Out-Null
fsutil behavior set encryptpagingfile 0 | Out-Null
Log "Applied powercfg /h off, High Performance plan, zero idle/display/sleep timeouts, disablelastaccess=1"

# 4. Safe service trimming (NEVER touches BITS, AppXSvc, InstallService, wuauserv, ClipSVC, WebClient, WinDefend, UAVF*)
$disableSvcs = @('WSearch', 'SysMain', 'DiagTrack', 'MapsBroker', 'dmwappushservice', 'RetailDemo')
foreach ($svc in $disableSvcs) {
    $s = Get-Service -Name $svc -ErrorAction SilentlyContinue
    if ($s) {
        Stop-Service -Name $svc -Force -ErrorAction SilentlyContinue
        Set-Service -Name $svc -StartupType Disabled -ErrorAction SilentlyContinue
        Log "Disabled service: $svc"
    }
}
$manualSvcs = @('WerSvc')
foreach ($svc in $manualSvcs) {
    $s = Get-Service -Name $svc -ErrorAction SilentlyContinue
    if ($s) {
        Stop-Service -Name $svc -Force -ErrorAction SilentlyContinue
        Set-Service -Name $svc -StartupType Manual -ErrorAction SilentlyContinue
        Log "Set Manual service: $svc"
    }
}
# Delivery Optimization: keep functional for MS Store (HTTP-only, no P2P) + Manual start
New-Item -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\DeliveryOptimization' -Force | Out-Null
New-ItemProperty -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\DeliveryOptimization' -Name 'DODownloadMode' -PropertyType DWord -Value 0 -Force | Out-Null
Set-ItemProperty -Path 'HKLM:\SYSTEM\CurrentControlSet\Services\DoSvc' -Name 'Start' -Value 3 -ErrorAction SilentlyContinue
Log "Configured DoSvc HTTP-only (DODownloadMode=0) + Manual start"

# 5. Disable heavy startup bloat (Edge Startup Boost, Widgets/WebView2, OneDrive)
New-Item -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Edge' -Force | Out-Null
New-ItemProperty -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Edge' -Name 'StartupBoostEnabled' -PropertyType DWord -Value 0 -Force | Out-Null
New-ItemProperty -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Edge' -Name 'BackgroundModeEnabled' -PropertyType DWord -Value 0 -Force | Out-Null

New-Item -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Dsh' -Force | Out-Null
New-ItemProperty -Path 'HKLM:\SOFTWARE\Policies\Microsoft\Dsh' -Name 'AllowNewsAndInterests' -PropertyType DWord -Value 0 -Force | Out-Null

# Remove OneDrive & EdgeAutoLaunch from HKCU Run (and current user / default)
$runKeys = @(
    'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run',
    'Registry::HKEY_USERS\S-1-5-19\SOFTWARE\Microsoft\Windows\CurrentVersion\Run',
    'Registry::HKEY_USERS\S-1-5-20\SOFTWARE\Microsoft\Windows\CurrentVersion\Run'
)
foreach ($rk in $runKeys) {
    if (Test-Path $rk) {
        $props = (Get-ItemProperty -Path $rk).PSObject.Properties
        foreach ($p in $props) {
            if ($p.Name -like 'OneDrive*' -or $p.Name -like 'MicrosoftEdgeAutoLaunch*') {
                Remove-ItemProperty -Path $rk -Name $p.Name -ErrorAction SilentlyContinue
                Log "Removed startup entry: $rk -> $($p.Name)"
            }
        }
    }
}
New-Item -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\Advanced' -Force | Out-Null
New-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\Advanced' -Name 'TaskbarDa' -PropertyType DWord -Value 0 -Force | Out-Null
New-Item -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\Serialize' -Force | Out-Null
New-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\Serialize' -Name 'StartupDelayInMSec' -PropertyType DWord -Value 0 -Force | Out-Null
New-ItemProperty -Path 'HKCU:\Control Panel\Desktop' -Name 'MenuShowDelay' -PropertyType String -Value '0' -Force | Out-Null
Log "Disabled Edge Startup Boost, Widgets, OneDrive autostart, and Explorer StartupDelay"

# 6. Inspect virtio-blk / viostor settings
Log "--- viostor / disk info ---"
try {
    $vs = Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Services\viostor\Parameters' -ErrorAction SilentlyContinue
    Log "viostor Parameters: $($vs | Out-String)"
    Get-PhysicalDisk | ForEach-Object { Log "Disk: $($_.FriendlyName) Media=$($_.MediaType) Bus=$($_.BusType) SizeGB=$([math]::Round($_.Size/1GB,1))" }
} catch { Log "viostor check err: $($_.Exception.Message)" }

# Verify critical services still enabled
foreach ($svc in @('BITS','AppXSvc','InstallService','wuauserv','ClipSVC','WebClient','WinDefend','UavfVkbRelay')) {
    $s = Get-Service -Name $svc -ErrorAction SilentlyContinue
    if ($s) { Log "KEEP_SVC $svc : Status=$($s.Status) StartType=$($s.StartType)" }
}


Log "--- BEFORE: Event ID 101/102/103 degradations ---"
try {
    Get-WinEvent -FilterHashtable @{LogName='Microsoft-Windows-Diagnostics-Performance/Operational'; Id=101,102,103} -MaxEvents 12 -ErrorAction Stop | ForEach-Object {
        $x = [xml]$_.ToXml()
        $d = @{}; foreach ($n in $x.Event.EventData.Data) { $d[$n.Name] = $n.'#text' }
        Log ("DEG ID=$($_.Id) $($_.TimeCreated): Name=$($d['Name']) Total=$($d['TotalTime'])ms Deg=$($d['DegradationTime'])ms")
    }
} catch { Log "Deg err: $($_.Exception.Message)" }
Log "--- BCD / Boot Policy ---"
try { Log (bcdedit /enum '{current}' | Out-String) } catch {}
try { Log (bcdedit /enum '{bootmgr}' | Out-String) } catch {}
# Set bcdedit bootmgr timeout=0 & quietboot if applicable
try { bcdedit /timeout 0 | Out-Null; Log "Set bcdedit /timeout 0" } catch {}

$log | Out-File -FilePath 'C:\Windows\Temp\opt_applied.txt' -Encoding utf8
Log "=== DONE ==="
