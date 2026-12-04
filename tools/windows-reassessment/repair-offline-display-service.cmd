@echo off
setlocal EnableExtensions DisableDelayedExpansion
rem Run in WinPE with the offline Windows partition mounted by Windows.
if "%~1"=="" exit /b 2
set "Offline=%~f1"
if /i "%Offline%"=="%SystemRoot%" exit /b 2
if not exist "%Offline%\System32\uavf-display-broker.exe" exit /b 3
set "Hive=%Offline%\System32\config\SYSTEM"
if not exist "%Hive%" exit /b 3

set "Mount=HKLM\UAVFDisplayRepair"
reg query "%Mount%" >nul 2>&1
if not errorlevel 1 exit /b 4
reg load "%Mount%" "%Hive%" >nul || exit /b 4
set "Result=0"
call :repair || set "Result=5"
reg unload "%Mount%" >nul || exit /b 6
exit /b %Result%

:repair
set "Current="
set "Default="
for /f "tokens=1,3" %%A in ('reg query "%Mount%\Select" ^| find "REG_DWORD"') do (
    if /i "%%A"=="Current" set "Current=%%B"
    if /i "%%A"=="Default" set "Default=%%B"
)
set "CurrentSet="
set "DefaultSet="
for %%N in (1 2 3) do (
    if /i "%Current%"=="0x%%N" set "CurrentSet=ControlSet00%%N"
    if /i "%Default%"=="0x%%N" set "DefaultSet=ControlSet00%%N"
)
if not defined CurrentSet exit /b 1
if not defined DefaultSet exit /b 1
call :check "%CurrentSet%" || exit /b 1
if /i not "%DefaultSet%"=="%CurrentSet%" call :check "%DefaultSet%" || exit /b 1
call :update "%CurrentSet%" || exit /b 1
if /i "%DefaultSet%"=="%CurrentSet%" exit /b 0
set "CurrentBackup=%UpdatedBackup%"
call :update "%DefaultSet%" || goto restore_current
exit /b 0

:restore_current
if defined CurrentBackup reg import "%CurrentBackup%" >nul
exit /b 1

:check
set "Key=%Mount%\%~1\Services\UAVFWindowsDisplay"
set "Image="
for /f "tokens=2,*" %%A in ('reg query "%Key%" /v ImagePath 2^>nul') do (
    if /i "%%A"=="REG_EXPAND_SZ" set "Image=%%B"
)
if /i "%Image%"=="\SystemRoot\System32\uavf-display-broker.exe --display-service" exit /b 0
if /i "%Image%"=="%%SystemRoot%%\System32\uavf-display-broker.exe --display-service" exit /b 0
exit /b 1

:update
set "UpdatedBackup="
call :check "%~1" || exit /b 1
if /i "%Image%"=="%%SystemRoot%%\System32\uavf-display-broker.exe --display-service" exit /b 0
set "Backup=%Offline%\System32\config\UAVF-display-%~1-before.reg"
if exist "%Backup%" exit /b 1
reg export "%Key%" "%Backup%" >nul || exit /b 1
reg add "%Key%" /v ImagePath /t REG_EXPAND_SZ /d "%%SystemRoot%%\System32\uavf-display-broker.exe --display-service" /f >nul || goto restore
call :check "%~1" || goto restore
if /i not "%Image%"=="%%SystemRoot%%\System32\uavf-display-broker.exe --display-service" goto restore
set "UpdatedBackup=%Backup%"
echo Repaired %~1. Backup: "%Backup%"
exit /b 0

:restore
reg import "%Backup%" >nul
exit /b 1
