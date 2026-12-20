@echo off
setlocal EnableExtensions
title Silan IME Uninstaller

net session >nul 2>&1
if %errorlevel% neq 0 (
  echo [Silan IME] Requesting Administrator permission...
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)

set "DEST=%ProgramFiles%\SilanIME"

echo [1/4] Stopping Silan IME background service...
taskkill /F /IM silan_ime_server.exe >nul 2>&1
timeout /t 1 /nobreak >nul

echo [2/4] Disabling & unregistering TSF COM Text Service...
if exist "%DEST%\register-tip-user.ps1" (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%DEST%\register-tip-user.ps1" -Action disable
) else if exist "%~dp0register-tip-user.ps1" (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0register-tip-user.ps1" -Action disable
)
if exist "%DEST%\silan_tsf.dll" (
  regsvr32 /u /s "%DEST%\silan_tsf.dll"
) else if exist "%~dp0silan_tsf.dll" (
  regsvr32 /u /s "%~dp0silan_tsf.dll"
)

echo [3/4] Removing auto-start entry...
reg delete "HKCU\Software\Microsoft\Windows\CurrentVersion\Run" /v "SilanIME" /f >nul 2>&1

echo [4/4] Cleaning installation directory "%DEST%"...
if exist "%DEST%" (
  rmdir /s /q "%DEST%" 2>nul
)

echo.
echo [Silan IME] Uninstalled cleanly.
echo (If silan_tsf.dll was loaded by open apps, sign out or reboot to release the file lock.)
pause
