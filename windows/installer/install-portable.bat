@echo off
setlocal
cd /d "%~dp0"

net session >nul 2>&1
if %errorlevel% neq 0 (
  echo [Silan IME] Requesting Administrator permission...
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)

echo [Silan IME] Stopping existing silan_ime_server.exe if running...
taskkill /F /IM silan_ime_server.exe >nul 2>&1
powershell -NoProfile -ExecutionPolicy Bypass -Command "Get-ChildItem '%~dp0' -Recurse -ErrorAction SilentlyContinue | Unblock-File -ErrorAction SilentlyContinue" >nul 2>&1
icacls "%~dp0." /grant "*S-1-15-2-1:(OI)(CI)RX" /T /Q >nul 2>&1

echo [Silan IME] Registering TSF COM Text Service (silan_tsf.dll)...
regsvr32 /s "%~dp0silan_tsf.dll"
if %errorlevel% neq 0 (
  echo [Silan IME] ERROR: regsvr32 failed (code %errorlevel%).
  pause
  exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0register-tip-user.ps1" -Action enable

echo [Silan IME] Starting silan_ime_server.exe...
start "" "%~dp0silan_ime_server.exe"

echo [Silan IME] Done! Press Win+Space to switch to "Silan IME".
pause
