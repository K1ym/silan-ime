@echo off
setlocal EnableExtensions
title Silan IME Installer (Windows x64)

net session >nul 2>&1
if %errorlevel% neq 0 (
  echo [Silan IME] Requesting Administrator permission...
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)

set "SRC=%~dp0"
if "%SRC:~-1%"=="\" set "SRC=%SRC:~0,-1%"
set "DEST=%ProgramFiles%\SilanIME"

echo ============================================================
echo   Silan IME (Windows x64 TSF) Installer
echo ============================================================
echo.
echo [1/6] Stopping any running Silan IME server...
taskkill /F /IM silan_ime_server.exe >nul 2>&1
timeout /t 1 /nobreak >nul

echo [2/6] Copying files to "%DEST%"...
if not exist "%DEST%" mkdir "%DEST%"
robocopy "%SRC%" "%DEST%" /E /R:3 /W:1 /NFL /NDL /NJH /NJS /NC /NS >nul
if %errorlevel% GEQ 8 (
  echo [ERROR] Failed to copy files to "%DEST%" (robocopy code %errorlevel%).
  pause
  exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -Command "Get-ChildItem '%DEST%' -Recurse -ErrorAction SilentlyContinue | Unblock-File -ErrorAction SilentlyContinue" >nul 2>&1

echo [3/6] Granting Windows AppContainer read/execute permissions...
icacls "%DEST%" /grant "*S-1-15-2-1:(OI)(CI)RX" /T /Q >nul 2>&1

echo [4/6] Registering TSF COM Text Service (silan_tsf.dll)...
regsvr32 /s "%DEST%\silan_tsf.dll"
if %errorlevel% neq 0 (
  echo [ERROR] regsvr32 failed with code %errorlevel%.
  pause
  exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%DEST%\register-tip-user.ps1" -Action enable

echo [5/6] Configuring auto-start on sign-in...
reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Run" /v "SilanIME" /t REG_SZ /d "\"%DEST%\silan_ime_server.exe\"" /f >nul

echo [6/6] Launching Silan IME background service...
start "" "%DEST%\silan_ime_server.exe"

echo.
echo ============================================================
echo   Installation complete!
echo   Press Win + Space to switch to "Silan IME".
echo ============================================================
echo.
pause
