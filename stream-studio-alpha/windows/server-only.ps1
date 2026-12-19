# Start the local MediaMTX receiver, loopback control agent and USB reverse tunnels.
param([ValidateSet('gdi','wgc')][string]$WindowCaptureBackend = 'wgc')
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
if ($WindowCaptureBackend -eq 'wgc') {
    try {
        $null = Find-Tool 'multilike-capture-wgc'
    }
    catch {
        throw 'Falta el capturador experimental WGC. Haz doble clic en PREPARAR-WGC.cmd y vuelve a iniciar el servidor.'
    }
}
$logs = Join-Path $PSScriptRoot 'logs'
New-Item -ItemType Directory -Force $logs | Out-Null
& $adb get-state
if ($LASTEXITCODE -ne 0) { throw 'Conecta el teléfono por USB, activa depuración y acepta la autorización.' }

$ports = @(8554, 1935, 8766)
foreach ($port in $ports) {
    & $adb reverse "tcp:$port" "tcp:$port"
    if ($LASTEXITCODE -ne 0) {
        foreach ($cleanupPort in $ports) { & $adb reverse --remove "tcp:$cleanupPort" | Out-Null }
        throw "No se pudo preparar el túnel USB del puerto $port."
    }
}

$server = $null
$agent = $null
try {
    $agentScript = Join-Path $PSScriptRoot 'AGENTE-LOCAL.ps1'
    $agentLog = Join-Path $logs 'agent.log'
    $agentErrorLog = Join-Path $logs 'agent-error.log'
    $powershell = Join-Path $PSHOME 'powershell.exe'
    $quote = [char]34
    $agentArgs = "-NoProfile -ExecutionPolicy Bypass -File $quote$agentScript$quote -Port 8766 -WindowCaptureBackend $WindowCaptureBackend"
    # Reuse a healthy agent left running by an earlier launch instead of
    # trying to bind the same loopback port a second time.
    $agent = $null
    $agentOwned = $false
    $health = $null
    try {
        $health = Invoke-RestMethod -Uri 'http://127.0.0.1:8766/v1/health' -TimeoutSec 2
    }
    catch {
        $health = $null
    }

    if ($health -and $health.ok -and $health.agent -eq 'multilike-windows') {
        if ($health.windowCaptureBackend -ne $WindowCaptureBackend) {
            throw 'Ya hay un agente MultiLike activo en el puerto 8766 con otro método de captura. Cierra la ventana anterior del servidor local y vuelve a iniciar.'
        }
        $listenerConnection = Get-NetTCPConnection -LocalPort 8766 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($listenerConnection) {
            $agent = Get-Process -Id $listenerConnection.OwningProcess -ErrorAction SilentlyContinue
        }
        Write-Host 'Agente local existente detectado; se reutilizará.'
    }
    else {
        $portOwner = Get-NetTCPConnection -LocalPort 8766 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($portOwner) {
            throw "El puerto 8766 ya está ocupado por otro programa (PID $($portOwner.OwningProcess)). Cierra ese programa antes de iniciar MultiLike."
        }

        $agent = Start-Process -FilePath $powershell -ArgumentList $agentArgs -PassThru -WindowStyle Hidden -RedirectStandardOutput $agentLog -RedirectStandardError $agentErrorLog
        $agentOwned = $true
        $health = $null
        $agentDeadline = (Get-Date).AddSeconds(35)
        while ((Get-Date) -lt $agentDeadline -and -not $health) {
            if ($agent.HasExited) { throw 'El agente local no pudo arrancar. Consulta logs\agent-error.log.' }
            try {
                $health = Invoke-RestMethod -Uri 'http://127.0.0.1:8766/v1/health' -TimeoutSec 2
            }
            catch {
                Start-Sleep -Milliseconds 200
            }
        }
    }
    if (-not $health -or -not $health.ok) { throw 'El agente local no respondió dentro del límite de 35 segundos.' }
    if ($health.windowCaptureBackend -ne $WindowCaptureBackend) {
        throw 'El agente informó un método de captura distinto al solicitado.'
    }

    $config = Join-Path $PSScriptRoot 'mediamtx.yml'
    $server = Start-Process -FilePath $mtx -ArgumentList ('"' + $config + '"') -PassThru -NoNewWindow -RedirectStandardOutput (Join-Path $logs 'server.log') -RedirectStandardError (Join-Path $logs 'server-error.log')
    Start-Sleep -Seconds 2
    if ($server.HasExited) { throw 'MediaMTX no pudo arrancar. Consulta windows\logs\server-error.log.' }

    Write-Host 'Servidor local listo.'
    if ($WindowCaptureBackend -eq 'wgc') {
        Write-Host 'Captura de ventanas: Windows Graphics Capture (experimental).'
        Write-Host 'Para volver al modo normal ejecuta INICIAR-SERVIDOR-LOCAL.cmd gdi.'
    } else {
        Write-Host 'Captura de ventanas: GDI (modo normal).'
    }
    Write-Host 'Control del catálogo: http://127.0.0.1:8766/v1/sources (solo USB ADB).'
    Write-Host 'RTSP: 127.0.0.1:8554 | RTMP: 127.0.0.1:1935'
    Write-Host 'En Android: RTMP de prueba rtmp://127.0.0.1:1935/live, clave test.'
    Write-Host 'Para comprobar la salida en PC: rtsp://127.0.0.1:8554/live/test'
    Write-Host 'Mantén esta ventana abierta. Ctrl+C detiene los servicios y los túneles USB.'
    while (-not $server.HasExited) {
        if ($agent.HasExited) { throw 'El agente local se detuvo. Consulta logs\agent-error.log.' }
        Start-Sleep -Milliseconds 500
    }
    throw "MediaMTX terminó con código $($server.ExitCode). Consulta los registros."
}
finally {
    if ($server -and -not $server.HasExited) { Stop-Process -Id $server.Id -Force -ErrorAction SilentlyContinue }
    if ($agentOwned -and $agent -and -not $agent.HasExited) { Stop-Process -Id $agent.Id -Force -ErrorAction SilentlyContinue }
    foreach ($port in $ports) { & $adb reverse --remove "tcp:$port" | Out-Null }
}
