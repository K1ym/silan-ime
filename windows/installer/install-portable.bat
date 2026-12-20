@echo off
setlocal
cd /d "%~dp0"

net session >nul 2>&1
if %errorlevel% neq 0 (
  echo [Silan IME] Please right-click install-portable.bat and select "Run as administrator".
  pause
  exit /b 1
)

echo [Silan IME] Stopping existing silan_ime_server.exe if running...
taskkill /F /IM silan_ime_server.exe >nul 2>&1

echo [Silan IME] Registering TSF COM Text Service (silan_tsf.dll)...
regsvr32 /s "%~dp0silan_tsf.dll"
if %errorlevel% neq 0 (
  echo [Silan IME] ERROR: regsvr32 failed (code %errorlevel%).
  pause
  exit /b 1
)

echo [Silan IME] Starting silan_ime_server.exe...
start "" "%~dp0silan_ime_server.exe"

echo [Silan IME] Done! Press Win+Space to switch to "Silan IME".
pause
