@echo off
setlocal EnableExtensions DisableDelayedExpansion

rem Stage a signed graphics driver from the QA media into the installed QA guest.
if /i not "%SystemDrive%"=="X:" goto usage
vol %~d0 | findstr /I /R /C:" UAVFGPU$" >nul || goto usage
if not exist "%~dp0uavfgpu.inf" goto usage
if not exist "%~dp0uavfgpu.cat" goto usage
set "target="
set /a matches=0
for %%D in (C D E F G H I J K L M N O P Q R S T U V W Y Z) do call :inspect %%D:
if not "%matches%"=="1" goto usage

dism.exe /English /Image:%target%\ /Get-Drivers /Format:Table > "%TEMP%\uavf-offline-drivers.txt"
if errorlevel 1 goto driver_error
findstr /I /C:"uavfgpu.inf" "%TEMP%\uavf-offline-drivers.txt" >nul || goto driver_error
dism.exe /English /Image:%target%\ /Add-Driver /Driver:"%~dp0uavfgpu.inf"
if errorlevel 1 goto driver_error
dism.exe /English /Image:%target%\ /Get-Drivers /Format:Table
exit /b %ERRORLEVEL%

:inspect
if not exist "%~1\Windows\System32\Config\SYSTEM" exit /b 0
vol %~1 | findstr /I /R /C:" UAVFWindows$" >nul || exit /b 0
set /a matches+=1
set "target=%~1"
exit /b 0

:driver_error
echo Offline driver servicing failed. Review the DISM output before restarting.
exit /b 1

:usage
echo WinPE must see the UAVFGPU QA media and exactly one installed UAVFWindows volume.
exit /b 2
