@echo off
cd /d "%~dp0"

rem WGC is the supported default for game/window capture. GDI is legacy only.
if "%~1"=="" goto launch_server
if /I "%~1"=="wgc" goto launch_server

echo.
echo MultiLike usa Windows Graphics Capture (WGC) para capturar juegos y ventanas.
echo No uses el modo GDI antiguo para esta prueba.
echo Uso: INICIAR-SERVIDOR-LOCAL.cmd [wgc]
pause
exit /b 1

:launch_server
set "WINDOW_CAPTURE_BACKEND=wgc"
echo Captura seleccionada: Windows Graphics Capture (WGC)
echo La ventana puede quedar detras de otras; no la minimices.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0server-only.ps1" -WindowCaptureBackend "%WINDOW_CAPTURE_BACKEND%"
set "SERVER_EXIT=%ERRORLEVEL%"
pause
exit /b %SERVER_EXIT%
