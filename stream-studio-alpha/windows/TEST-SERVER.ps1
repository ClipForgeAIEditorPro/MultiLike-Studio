# Static regression checks for MediaMTX startup and its user-facing diagnostics.
$ErrorActionPreference = 'Stop'
$serverScript = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'server-only.ps1') -Raw
$config = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'mediamtx.yml') -Raw
$setup = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'SETUP.ps1') -Raw
$workflowPath = Join-Path $PSScriptRoot '..\..\.github\workflows\core-windows.yml'
$workflow = Get-Content -LiteralPath $workflowPath -Raw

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
if ($config -match '(?m)^\s*(rtsp|rtmp|hls|webrtc|srt):\s*(yes|no)\s*Write-Host 'MediaMTX startup configuration and diagnostics tests passed.'
) {
    throw 'MediaMTX boolean settings must use explicit true/false values.'
}
if ($setup -notmatch 'Update-PublishedAsset .*studio-core-windows-latest/mediamtx\.yml') {
    throw 'The Windows installer must refresh mediamtx.yml on existing installations.'
}
if ($workflow -notmatch 'stream-studio-alpha/windows/mediamtx\.yml') {
    throw 'The Windows release workflow must publish mediamtx.yml for the installer.'
}
Write-Host 'MediaMTX startup configuration and diagnostics tests passed.'
