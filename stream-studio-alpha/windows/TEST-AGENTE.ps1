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

try {
    $quote = [char]34
    $arguments = "-NoProfile -ExecutionPolicy Bypass -File $quote$agentScript$quote -Port $port"
    $agentProcess = Start-Process -FilePath $powershell -ArgumentList $arguments -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr

    $health = $null
    $deadline = (Get-Date).AddSeconds(10)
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
    if (-not $health.videoEncoder -or $health.videoEncoder.name -ne 'h264_qsv') {
        throw 'The health endpoint must report the exact video encoder used by source publishers.'
    }
    if ($health.videoEncoder.available -isnot [bool] -or
        [string]::IsNullOrWhiteSpace([string]$health.videoEncoder.reason) -or
        [string]::IsNullOrWhiteSpace([string]$health.videoEncoder.message)) {
        throw 'The Quick Sync diagnostic must always report availability, reason and a user-facing message.'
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

    Write-Host 'Local agent API integration tests passed.'
}
finally {
    if ($agentProcess -and -not $agentProcess.HasExited) {
        Stop-Process -Id $agentProcess.Id -Force -ErrorAction SilentlyContinue
        $agentProcess.WaitForExit()
    }
    if (Test-Path $tempRoot) { Remove-Item $tempRoot -Recurse -Force -ErrorAction SilentlyContinue }
}
