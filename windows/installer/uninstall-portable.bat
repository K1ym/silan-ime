@echo off
setlocal
cd /d "%~dp0"

net session >nul 2>&1
if %errorlevel% neq 0 (
  echo [Silan IME] Please right-click uninstall-portable.bat and select "Run as administrator".
  pause
  exit /b 1
)

echo [Silan IME] Stopping silan_ime_server.exe...
taskkill /F /IM silan_ime_server.exe >nul 2>&1

echo [Silan IME] Unregistering TSF COM Text Service (silan_tsf.dll)...
regsvr32 /u /s "%~dp0silan_tsf.dll"

echo [Silan IME] Unregistered cleanly.
pause
