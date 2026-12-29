@echo off
setlocal
set "ROOT=%~dp0"
set "ADB=%ROOT%platform-tools\adb.exe"
if not exist "%ADB%" set "ADB=adb.exe"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%ROOT%remrss-adb-collect.ps1" -AdbPath "%ADB%"
set "EXIT_CODE=%ERRORLEVEL%"
echo Review the ZIP path and file list before sharing. Press any key to close.
pause
endlocal & exit /b %EXIT_CODE%
