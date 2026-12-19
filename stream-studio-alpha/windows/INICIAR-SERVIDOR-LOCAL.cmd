@echo off
cd /d "%~dp0"

if "%~1"=="" goto launch_server
if /I "%~1"=="gdi" goto launch_server
if /I "%~1"=="wgc" goto launch_server

echo Uso: INICIAR-SERVIDOR-LOCAL.cmd [wgc^|gdi]
pause
exit /b 1

:launch_server
set "WINDOW_CAPTURE_BACKEND=wgc"
if /I "%~1"=="wgc" set "WINDOW_CAPTURE_BACKEND=wgc"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0server-only.ps1" -WindowCaptureBackend "%WINDOW_CAPTURE_BACKEND%"
pause
