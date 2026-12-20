# Static regression checks for MediaMTX startup, diagnostics and package delivery.
$ErrorActionPreference = 'Stop'
$serverScript = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'server-only.ps1') -Raw
$launcherScript = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'INICIAR-SERVIDOR-LOCAL.cmd') -Raw
$config = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'mediamtx.yml') -Raw
$setup = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'SETUP.ps1') -Raw
$workflowPath = Join-Path $PSScriptRoot '..\..\.github\workflows\core-windows.yml'
$workflow = Get-Content -LiteralPath $workflowPath -Raw

foreach ($required in @(
    '--validate-conf=',
    'Get-NetTCPConnection -LocalPort 8554 -State Listen',
    'Get-NetTCPConnection -LocalPort 9997 -State Listen',
    'apiListeners.Count -gt 0',
    'LocalAddress -ne ''127.0.0.1''',
    'sameConfig',
    'server-validate.log',
    'server-validate-error.log',
    'server.log',
    'server-error.log',
    '$server.ExitCode',
    'MediaMTX existente detectado y validado',
    'Get-CimInstance -ClassName Win32_Process',
    '$serverReused = $true',
    '$serverOwned = $true',
    'if ($serverOwned -and $server -and -not $server.HasExited)'
)) {
    if (-not $serverScript.Contains($required)) {
        throw "MediaMTX startup diagnostics are missing: $required"
    }
}
foreach ($setting in @(
    'rtsp: true',
    'rtmp: false',
    'hls: false',
    'webrtc: false',
    'srt: false',
    'rtspAddress: 127.0.0.1:8554',
    'api: true',
    'apiAddress: 127.0.0.1:9997'
)) {
    if (-not $config.Contains($setting)) {
        throw "MediaMTX configuration is missing or changed unexpectedly: $setting"
    }
}
if ($config -match '(?m)^\s*(rtsp|rtmp|hls|webrtc|srt):\s*(yes|no)\s*$') {
    throw 'MediaMTX boolean settings must use explicit true/false values.'
}
if ($setup -notmatch 'Update-PublishedAsset .*studio-core-windows-latest/mediamtx\.yml') {
    throw 'The Windows installer must refresh mediamtx.yml on existing installations.'
}
if ($workflow -notmatch 'stream-studio-alpha/windows/mediamtx\.yml') {
    throw 'The Windows release workflow must publish mediamtx.yml for the installer.'
}
if (-not $launcherScript.Contains('set "WINDOW_CAPTURE_BACKEND=wgc"')) {
    throw 'The user-facing Windows launcher must select WGC by default.'
}
if (-not $launcherScript.Contains('if /I "%~1"=="wgc" goto launch_server')) {
    throw 'The Windows launcher must accept the explicit WGC mode.'
}
if ($launcherScript.Contains('if /I "%~1"=="gdi" goto launch_server')) {
    throw 'The user-facing launcher must not silently select legacy GDI.'
}
if (-not $serverScript.Contains("WindowCaptureBackend = 'wgc'")) {
    throw 'The local server script must default to WGC.'
}
if ($config -match '(?m)^\s*rtmp:\s*true\s*
) { throw 'RTMP must remain disabled; TikTok owns publishing.' }
if ($serverScript -match '1935|rtmpListeners|rtmpOwners') { throw 'The Windows source bridge must not create or reserve an RTMP tunnel.' }
Write-Host 'MediaMTX RTSP-only startup, WGC-by-default launcher, diagnostics and package tests passed.'
