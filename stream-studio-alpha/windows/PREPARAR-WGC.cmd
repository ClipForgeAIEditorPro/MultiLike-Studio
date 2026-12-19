@echo off
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0PREPARAR-WGC.ps1"
if errorlevel 1 (
    echo.
    echo No se pudo completar la instalacion automatica. Sigue las instrucciones que se abrieron en GitHub.
)
pause
