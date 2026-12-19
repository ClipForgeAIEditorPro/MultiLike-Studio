# PowerShell 5.1 integration test: import and invoke the exact capture builder.
$ErrorActionPreference = 'Stop'
# Reproduce the exact import order used by CAPTURA-FUENTE.ps1.
Import-Module (Join-Path $PSScriptRoot 'CaptureWgcPipeline.psm1') -Force -ErrorAction Stop
$modulePath = Join-Path $PSScriptRoot 'CaptureCommandBuilder.psm1'
Import-Module $modulePath -Force -ErrorAction Stop

# Resolve the exported command by its public name. Do not filter on Module:
# PowerShell versions can report imported script-module names differently.
$builderCommand = Get-Command -Name 'New-MultiLikeCaptureArguments' -ErrorAction Stop
if (-not $builderCommand) {
    throw 'CaptureCommandBuilder.psm1 did not expose New-MultiLikeCaptureArguments.'
}

$source = [pscustomobject]@{
    kind = 'window'
    windowHandle = '1234'
}
$rtspUrl = 'rtsp://127.0.0.1:8554/src-63e713ba2901f6dde911'
$arguments = @(& $builderCommand -Source $source -RtspUrl $rtspUrl -Fps 30 -Height 720 -VideoBitrateKbps 2500)

if ($arguments.Count -lt 10) {
    throw "The capture builder returned too few FFmpeg arguments: $($arguments.Count)."
}
if ($arguments -notcontains 'hwnd=1234') {
    throw 'The window capture arguments do not target the selected window handle.'
}
if ($arguments -notcontains 'h264_qsv') {
    throw 'The capture builder did not select Intel Quick Sync.'
}
if ($arguments[-1] -ne $rtspUrl) {
    throw 'The capture builder did not preserve the expected RTSP output URL.'
}

Write-Host 'Capture command module import and invocation tests passed.'
