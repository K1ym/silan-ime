@echo off
setlocal
cd /d "%~dp0"

net session >nul 2>&1
if %errorlevel% neq 0 (
  echo [Silan IME] Requesting Administrator permission...
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)

echo [Silan IME] Stopping silan_ime_server.exe...
taskkill /F /IM silan_ime_server.exe >nul 2>&1

if exist "%~dp0register-tip-user.ps1" (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0register-tip-user.ps1" -Action disable
)

echo [Silan IME] Unregistering TSF COM Text Service (silan_tsf.dll)...
regsvr32 /u /s "%~dp0silan_tsf.dll"

echo [Silan IME] Unregistered cleanly.
pause
