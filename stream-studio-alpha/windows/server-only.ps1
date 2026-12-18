# Start the local MediaMTX RTSP/RTMP receiver and USB reverse tunnels.
$ErrorActionPreference = 'Stop'
function Find-Tool([string]$name) {
    $local = Join-Path $PSScriptRoot "tools\$name.exe"
    if (Test-Path $local) { return $local }
    $cmd = Get-Command "$name.exe" -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "Falta $name.exe. Colócalo en windows\tools o en PATH."
}
$adb = Find-Tool 'adb'
$mtx = Find-Tool 'mediamtx'
$logs = Join-Path $PSScriptRoot 'logs'
New-Item -ItemType Directory -Force $logs | Out-Null
& $adb get-state
if ($LASTEXITCODE -ne 0) { throw 'Conecta el teléfono por USB, activa depuración y acepta la autorización.' }
& $adb reverse tcp:8554 tcp:8554
if ($LASTEXITCODE -ne 0) { throw 'No se pudo preparar el túnel RTSP.' }
& $adb reverse tcp:1935 tcp:1935
if ($LASTEXITCODE -ne 0) {
    & $adb reverse --remove tcp:8554 | Out-Null
    throw 'No se pudo preparar el túnel RTMP.'
}
$server = $null
try {
    $config = Join-Path $PSScriptRoot 'mediamtx.yml'
    $server = Start-Process -FilePath $mtx -ArgumentList ('"' + $config + '"') -PassThru -NoNewWindow -RedirectStandardOutput (Join-Path $logs 'server.log') -RedirectStandardError (Join-Path $logs 'server-error.log')
    Start-Sleep -Seconds 2
    if ($server.HasExited) { throw 'MediaMTX no pudo arrancar. Consulta windows\logs\server-error.log.' }
    Write-Host 'Servidor local listo. RTSP: 127.0.0.1:8554 | RTMP: 127.0.0.1:1935'
    Write-Host 'En Android: servidor rtmp://127.0.0.1:1935/live, clave test.'
    Write-Host 'Para comprobar la salida en PC: rtsp://127.0.0.1:8554/live/test'
    Write-Host 'Mantén esta ventana abierta. Ctrl+C detiene el servidor y los túneles USB.'
    while (-not $server.HasExited) { Start-Sleep -Milliseconds 500 }
    throw "MediaMTX terminó con código $($server.ExitCode). Consulta los registros."
}
finally {
    if ($server -and -not $server.HasExited) { Stop-Process -Id $server.Id -ErrorAction SilentlyContinue }
    & $adb reverse --remove tcp:8554 | Out-Null
    & $adb reverse --remove tcp:1935 | Out-Null
}
