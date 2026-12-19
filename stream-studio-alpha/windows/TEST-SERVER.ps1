# Static regression checks for MediaMTX startup and its user-facing diagnostics.
$ErrorActionPreference = 'Stop'
$serverScript = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'server-only.ps1') -Raw
$config = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'mediamtx.yml') -Raw

foreach ($required in @(
    '--validate-conf=',
    'Get-NetTCPConnection -LocalPort $port -State Listen',
    'server-validate.log',
    'server-validate-error.log',
    'server.log',
    'server-error.log',
    '$server.ExitCode'
)) {
    if (-not $serverScript.Contains($required)) {
        throw "MediaMTX startup diagnostics are missing: $required"
    }
}
foreach ($setting in @(
    'rtsp: true',
    'rtmp: true',
    'hls: false',
    'webrtc: false',
    'srt: false',
    'rtspAddress: 127.0.0.1:8554',
    'rtmpAddress: 127.0.0.1:1935'
)) {
    if (-not $config.Contains($setting)) {
        throw "MediaMTX configuration is missing or changed unexpectedly: $setting"
    }
}
if ($config -match '(?m)^\s*(rtsp|rtmp|hls|webrtc|srt):\s*(yes|no)\s*$') {
    throw 'MediaMTX boolean settings must use explicit true/false values.'
}
Write-Host 'MediaMTX startup configuration and diagnostics tests passed.'
