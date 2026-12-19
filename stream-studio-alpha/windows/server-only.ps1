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
    if (-not (Test-Path -LiteralPath $config)) {
        throw "No se encontró la configuración de MediaMTX: $config"
    }

    # Fail early with the exact owner of a conflicting RTSP/RTMP listener.
    $mtxPorts = @(8554, 1935)
    $portConflicts = @(
        foreach ($port in $mtxPorts) {
            $listeners = @(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue)
            foreach ($listener in $listeners) {
                $owner = Get-Process -Id $listener.OwningProcess -ErrorAction SilentlyContinue
                $ownerName = if ($owner) { $owner.ProcessName } else { 'proceso desconocido' }
                '{0} (PID {1}, {2})' -f $port, $listener.OwningProcess, $ownerName
            }
        }
    )
    if ($portConflicts.Count -gt 0) {
        throw ('No se puede iniciar MediaMTX porque estos puertos ya están ocupados: ' +
            ($portConflicts -join ', ') +
            '. Cierra la otra instancia o aplicación y vuelve a iniciar MultiLike.')
    }

    # Validate the exact config before opening listeners. MediaMTX writes most
    # diagnostics to stdout, therefore both streams are captured separately.
    $validationLog = Join-Path $logs 'server-validate.log'
    $validationErrorLog = Join-Path $logs 'server-validate-error.log'
    foreach ($logPath in @($validationLog, $validationErrorLog)) {
        if (Test-Path -LiteralPath $logPath) {
            Remove-Item -LiteralPath $logPath -Force -ErrorAction SilentlyContinue
        }
    }
    $validationArgs = '--validate-conf="' + $config + '"'
    $validation = Start-Process -FilePath $mtx -ArgumentList $validationArgs -PassThru -Wait -WindowStyle Hidden -RedirectStandardOutput $validationLog -RedirectStandardError $validationErrorLog
    if ($validation.ExitCode -ne 0) {
        $validationDetails = @()
        foreach ($logPath in @($validationLog, $validationErrorLog)) {
            if (Test-Path -LiteralPath $logPath) {
                $lines = @(Get-Content -LiteralPath $logPath -Tail 30 -ErrorAction SilentlyContinue)
                if ($lines.Count -gt 0) {
                    $validationDetails += ('--- ' + [IO.Path]::GetFileName($logPath) + ' ---')
                    $validationDetails += $lines
                }
            }
        }
        if ($validationDetails.Count -eq 0) {
            $validationDetails = @('MediaMTX no devolvió detalles adicionales.')
        }
        throw ("La configuración de MediaMTX no es válida (código " + $validation.ExitCode + ")." +
            [Environment]::NewLine + ($validationDetails -join [Environment]::NewLine))
    }

    $serverLog = Join-Path $logs 'server.log'
    $serverErrorLog = Join-Path $logs 'server-error.log'
    foreach ($logPath in @($serverLog, $serverErrorLog)) {
        if (Test-Path -LiteralPath $logPath) {
            Remove-Item -LiteralPath $logPath -Force -ErrorAction SilentlyContinue
        }
    }
    $server = Start-Process -FilePath $mtx -ArgumentList ('"' + $config + '"') -PassThru -NoNewWindow -RedirectStandardOutput $serverLog -RedirectStandardError $serverErrorLog
    Start-Sleep -Seconds 2
    if ($server.HasExited) {
        $startupDetails = @()
        foreach ($logPath in @($serverLog, $serverErrorLog)) {
            if (Test-Path -LiteralPath $logPath) {
                $lines = @(Get-Content -LiteralPath $logPath -Tail 40 -ErrorAction SilentlyContinue)
                if ($lines.Count -gt 0) {
                    $startupDetails += ('--- ' + [IO.Path]::GetFileName($logPath) + ' ---')
                    $startupDetails += $lines
                }
            }
        }
        if ($startupDetails.Count -eq 0) {
            $startupDetails = @('MediaMTX terminó sin escribir detalles en sus registros.')
        }
        throw ("MediaMTX no pudo arrancar (código " + $server.ExitCode + ")." +
            [Environment]::NewLine + ($startupDetails -join [Environment]::NewLine) +
            [Environment]::NewLine + "Registros: $serverLog y $serverErrorLog")
    }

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
