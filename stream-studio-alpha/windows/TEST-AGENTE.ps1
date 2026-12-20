# PowerShell 5.1. Integration smoke tests for the loopback source-control API.
$ErrorActionPreference = 'Stop'
$port = Get-Random -Minimum 18000 -Maximum 19000
$agentScript = Join-Path $PSScriptRoot 'AGENTE-LOCAL.ps1'
$powershell = (Get-Process -Id $PID).Path
$tempRoot = Join-Path $env:TEMP ("multilike-agent-test-" + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
$stdout = Join-Path $tempRoot 'agent.out.log'
$stderr = Join-Path $tempRoot 'agent.err.log'
$agentProcess = $null
$wgcAgentProcess = $null

try {
    $quote = [char]34
    $arguments = "-NoProfile -ExecutionPolicy Bypass -File $quote$agentScript$quote -Port $port"
    $agentProcess = Start-Process -FilePath $powershell -ArgumentList $arguments -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr

    $health = $null
    $deadline = (Get-Date).AddSeconds(20)
    while ((Get-Date) -lt $deadline -and -not $health) {
        if ($agentProcess.HasExited) { throw 'The local agent exited before becoming ready.' }
        try {
            $health = Invoke-RestMethod -Uri "http://127.0.0.1:$port/v1/health" -TimeoutSec 2
        }
        catch {
            Start-Sleep -Milliseconds 200
        }
    }
    if (-not $health -or -not $health.ok -or $health.apiVersion -ne 2) {
        throw 'The local agent health endpoint returned an invalid response.'
    }
    if ($health.windowCaptureBackend -ne 'wgc') {
        throw 'The local agent must use WGC as the default game/window capture backend.'
    }

    Import-Module (Join-Path $PSScriptRoot 'CaptureProgress.psm1') -Force
    $stateCases = @(
        @{ Name = 'dead worker'; ProcessExited = $true; Fresh = $false; Age = 20; Expected = 'failed' },
        @{ Name = 'fresh media'; ProcessExited = $false; Fresh = $true; Age = 20; Expected = 'active' },
        @{ Name = 'startup grace'; ProcessExited = $false; Fresh = $false; Age = 7; Expected = 'starting' },
        @{ Name = 'silent worker'; ProcessExited = $false; Fresh = $false; Age = 9; Expected = 'stalled' }
    )
    foreach ($case in $stateCases) {
        $actual = Get-MultiLikeSourceState -ProcessExited $case.ProcessExited -HasFreshOutput $case.Fresh -StartupAgeSeconds $case.Age
        if ($actual -ne $case.Expected) {
            throw ("Source-state policy failed for " + $case.Name + ": expected " + $case.Expected + ", got " + $actual)
        }
    }

    $agentSource = Get-Content -LiteralPath $agentScript -Raw
    foreach ($requiredText in @(
        'if ($process) {',
        'Stop-SourceWorkerProcess -Process $process',
        '$Process.Dispose()',
        '$Process.WaitForExit(4000)',
        'Get-MultiLikeSourceState',
        'Get-MediaMtxPathHealth',
        '/v3/paths/get/',
        'mediaServerReady = [bool]$mediaServer.ready',
        'mediaServerReaderCount = [int]$mediaServer.readerCount',
        'startupAgeSeconds',
        '(Get-Date).AddSeconds(15)',
        'La fuente no entregó fotogramas o audio en 15 segundos.'
    )) {
        if (-not $agentSource.Contains($requiredText)) {
            throw "The local agent is missing worker lifecycle protection: $requiredText"
        }
    }
    if (-not $health.videoEncoder -or $health.videoEncoder.name -ne 'h264_qsv') {
        throw 'The health endpoint must report the exact video encoder used by source publishers.'
    }
    if ($health.videoEncoder.available -isnot [bool] -or
        [string]::IsNullOrWhiteSpace([string]$health.videoEncoder.reason) -or
        [string]::IsNullOrWhiteSpace([string]$health.videoEncoder.message)) {
        throw 'The Quick Sync diagnostic must always report availability, reason and a user-facing message.'
    }
    if (-not $health.videoProcessing -or $health.videoProcessing.name -ne 'qsv_vpp' -or
        $health.videoProcessing.available -isnot [bool] -or
        [string]::IsNullOrWhiteSpace([string]$health.videoProcessing.reason) -or
        [string]::IsNullOrWhiteSpace([string]$health.videoProcessing.message)) {
        throw 'The agent must report whether optional GPU video processing was verified.'
    }

    $catalog = Invoke-RestMethod -Uri "http://127.0.0.1:$port/v1/sources" -TimeoutSec 10
    if ($catalog.schemaVersion -ne 2 -or $null -eq $catalog.sources -or $null -eq $catalog.diagnostics) {
        throw 'The local agent did not return a valid source catalog.'
    }

    $streams = Invoke-RestMethod -Uri "http://127.0.0.1:$port/v1/streams" -TimeoutSec 3
    if ($streams.schemaVersion -ne 1 -or $streams.streams.Count -ne 0) {
        throw 'The active stream status endpoint returned an invalid initial state.'
    }

    $badRequestObserved = $false
    try {
        Invoke-RestMethod -Uri "http://127.0.0.1:$port/v1/source/start" -Method Post -ContentType 'application/json' -Body '{"sourceId":"../invalid"}' -TimeoutSec 3 | Out-Null
    }
    catch [System.Net.WebException] {
        $statusCode = [int]$_.Exception.Response.StatusCode
        $badRequestObserved = ($statusCode -eq 400)
    }
    if (-not $badRequestObserved) { throw 'The source start endpoint must reject unsafe IDs with HTTP 400.' }

    $wgcPort = Get-Random -Minimum 20000 -Maximum 21000
    $wgcStdout = Join-Path $tempRoot 'agent-wgc.out.log'
    $wgcStderr = Join-Path $tempRoot 'agent-wgc.err.log'
    $wgcArguments = "-NoProfile -ExecutionPolicy Bypass -File $quote$agentScript$quote -Port $wgcPort -WindowCaptureBackend wgc"
    $wgcAgentProcess = Start-Process -FilePath $powershell -ArgumentList $wgcArguments -PassThru -WindowStyle Hidden -RedirectStandardOutput $wgcStdout -RedirectStandardError $wgcStderr
    $wgcHealth = $null
    $wgcDeadline = (Get-Date).AddSeconds(35)
    while ((Get-Date) -lt $wgcDeadline -and -not $wgcHealth) {
        if ($wgcAgentProcess.HasExited) { throw 'The WGC-mode agent exited before becoming ready.' }
        try {
            $wgcHealth = Invoke-RestMethod -Uri "http://127.0.0.1:$wgcPort/v1/health" -TimeoutSec 2
        }
        catch {
            Start-Sleep -Milliseconds 200
        }
    }
    if (-not $wgcHealth -or $wgcHealth.windowCaptureBackend -ne 'wgc') {
        throw 'The local agent must report the optional WGC mode when explicitly selected.'
    }

    $wgcInstallerPath = Join-Path $PSScriptRoot 'PREPARAR-WGC.ps1'
    $wgcLauncherPath = Join-Path $PSScriptRoot 'PREPARAR-WGC.cmd'
    if (-not (Test-Path -LiteralPath $wgcInstallerPath) -or
        -not (Test-Path -LiteralPath $wgcLauncherPath)) {
        throw 'The one-click WGC installer and launcher must be included in the Windows package.'
    }
    $installerText = Get-Content -LiteralPath $wgcInstallerPath -Raw
    foreach ($requiredText in @(
        'actions/runs',
        'actions/artifacts',
        'multilike-capture-wgc-windows-x64',
        'Invoke-WebRequest',
        'Expand-Archive',
        'multilike-capture-wgc.exe',
        'windows\tools',
        '--version',
        'WGC es el método predeterminado'
    )) {
        if (-not $installerText.Contains($requiredText)) {
            throw "The WGC installer is missing required step: $requiredText"
        }
    }
    if ($installerText.Contains('INICIAR-SERVIDOR-LOCAL.cmd gdi')) {
        throw 'The WGC installer must not advertise the disabled legacy GDI launcher argument.'
    }
    if (-not (Get-Content -LiteralPath $wgcLauncherPath -Raw).Contains('PREPARAR-WGC.ps1')) {
        throw 'The WGC double-click launcher must call PREPARAR-WGC.ps1.'
    }

    # The Windows installer must refresh (not preserve) the latest Android lab APK
    # and reject it before installation if the published SHA-256 does not match.
    $setupPath = Join-Path $PSScriptRoot 'SETUP.ps1'
    $setupText = Get-Content -LiteralPath $setupPath -Raw
    foreach ($requiredText in @(
        'studio-core-android-latest/app-debug.apk',
        'studio-core-android-latest/SHA256SUMS.txt',
        'Update-PublishedAsset',
        'Update-PublishedAsset "$releaseBase/studio-core-windows-latest/multilike-audio.exe"',
        'Update-PublishedAsset "$releaseBase/studio-core-windows-latest/multilike-capture-wgc.exe"',
        'Get-FileHash -LiteralPath $apkPath -Algorithm SHA256',
        'El SHA-256 del APK no coincide',
        'install -r',
        'INSTALL_FAILED_UPDATE_INCOMPATIBLE',
        'No se desinstaló ni se borró ningún dato.'
    )) {
        if (-not $setupText.Contains($requiredText)) {
            throw "The Windows setup is missing APK update/integrity protection: $requiredText"
        }
    }
    if ($setupText -match '(?i)adb\s+uninstall') {
        throw 'Windows setup must never uninstall the existing Android app or erase its data automatically.'
    }
    foreach ($requiredAsset in @('SETUP.ps1','SETUP.cmd','FUENTES.ps1','PREPARAR-WGC.ps1','PREPARAR-WGC.cmd')) {
        if (-not (Test-Path -LiteralPath (Join-Path $PSScriptRoot $requiredAsset))) {
            throw "The Windows package is missing runtime asset: $requiredAsset"
        }
    }

    Write-Host 'Local agent API and installer integration tests passed.'
}
finally {
    if ($wgcAgentProcess -and -not $wgcAgentProcess.HasExited) {
        Stop-Process -Id $wgcAgentProcess.Id -Force -ErrorAction SilentlyContinue
        $wgcAgentProcess.WaitForExit()
    }
    if ($agentProcess -and -not $agentProcess.HasExited) {
        Stop-Process -Id $agentProcess.Id -Force -ErrorAction SilentlyContinue
        $agentProcess.WaitForExit()
    }
    if (Test-Path $tempRoot) { Remove-Item $tempRoot -Recurse -Force -ErrorAction SilentlyContinue }
}
