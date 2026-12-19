# PowerShell 5.1. Integration smoke test for the loopback control API.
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
    if (-not $health -or -not $health.ok -or $health.apiVersion -ne 1) {
        throw 'The local agent health endpoint returned an invalid response.'
    }

    $catalog = Invoke-RestMethod -Uri "http://127.0.0.1:$port/v1/sources" -TimeoutSec 10
    if ($catalog.schemaVersion -ne 2 -or $null -eq $catalog.sources -or $null -eq $catalog.diagnostics) {
        throw 'The local agent did not return a valid source catalog.'
    }

    Write-Host 'Local agent HTTP integration test passed.'
}
finally {
    if ($agentProcess -and -not $agentProcess.HasExited) {
        Stop-Process -Id $agentProcess.Id -Force -ErrorAction SilentlyContinue
        $agentProcess.WaitForExit()
    }
    if (Test-Path $tempRoot) { Remove-Item $tempRoot -Recurse -Force -ErrorAction SilentlyContinue }
}
