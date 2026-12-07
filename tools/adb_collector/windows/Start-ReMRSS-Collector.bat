@echo off
setlocal
set "ROOT=%~dp0"
set "ADB=%ROOT%platform-tools\adb.exe"
if not exist "%ADB%" (
  where adb.exe >nul 2>nul
  if errorlevel 1 (
    echo 未找到同目录 platform-tools\adb.exe，也未发现系统 adb.exe。
    echo 请使用维护者提供的完整 Windows 免安装便携包。
    pause
    exit /b 2
  )
  set "ADB=adb.exe"
)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%ROOT%remrss-adb-collect.ps1" -AdbPath "%ADB%"
set "EXIT_CODE=%ERRORLEVEL%"
if errorlevel 1 (
  echo 采集未完成。请查看上方提示，正式版隔离已由脚本的 finally 清理。
)
echo 请先检查终端中的 ZIP 路径和文件清单，再按任意键关闭窗口。
pause
endlocal
exit /b %EXIT_CODE%
