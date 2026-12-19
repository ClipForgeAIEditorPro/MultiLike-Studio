# PowerShell 5.1 integration test: import and invoke the exact capture builder.
# Keep this test aligned with the production module-scope resolution path.
$ErrorActionPreference = 'Stop'
# Reproduce the exact import order and global-scope resolution of the app.
Import-Module (Join-Path $PSScriptRoot 'CaptureWgcPipeline.psm1') -Force -ErrorAction Stop
$modulePath = Join-Path $PSScriptRoot 'CaptureCommandBuilder.psm1'
$builderModule = Import-Module $modulePath -Global -Force -PassThru -ErrorAction Stop
$builderCommand = $builderModule.ExportedCommands['New-MultiLikeCaptureArguments']
if (-not $builderCommand) {
    throw 'CaptureCommandBuilder.psm1 did not export New-MultiLikeCaptureArguments.'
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

# WGC is the preferred backend for game/window sources. It must receive raw BGRA
# frames from the HWND capture helper, not use FFmpeg's foreground-dependent GDI grab.
$wgcArguments = @(
    New-MultiLikeWgcCaptureArguments `
        -Source $source `
        -RtspUrl $rtspUrl `
        -InputWidth 1280 `
        -InputHeight 720 `
        -OutputWidth 1280 `
        -OutputHeight 720 `
        -Fps 30 `
        -Height 720 `
        -VideoBitrateKbps 2500
)
foreach ($required in @('-f','rawvideo','-pixel_format','bgra','-video_size','1280x720','-i','pipe:0','h264_qsv',$rtspUrl)) {
    if ($wgcArguments -notcontains $required) {
        throw "WGC capture arguments are missing: $required"
    }
}
if ($wgcArguments -contains 'gdigrab' -or $wgcArguments -contains 'hwnd=1234') {
    throw 'WGC must capture through the native HWND helper, not the legacy GDI grabber.'
}
$wgcPipeline = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'CaptureWgcPipeline.psm1') -Raw
if (-not $wgcPipeline.Contains('--probe --hwnd')) {
    throw 'WGC must probe the selected HWND before starting its publisher.'
}
if (-not $wgcPipeline.Contains('--capture --hwnd')) {
    throw 'WGC must start the native capture helper for the selected HWND.'
}
$wgcSource = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'wgc-capture\main.cpp') -Raw
foreach ($required in @(
    'D3D11_QUERY_EVENT',
    'D3D11_MAP_FLAG_DO_NOT_WAIT',
    'D3D11_ASYNC_GETDATA_DONOTFLUSH',
    'submittedCommandsThisPoll',
    'const UINT queryFlags',
    'queryFlags',
    'readback_drops=',
    'readbackSlots',
    'std::find_if',
    'TryCreateVideoProcessorPipeline',
    'processInputTexture',
    'inputView',
    'CreateVideoProcessorInputView',
    'VideoProcessorBlt',
    'VideoProcessorSetStreamFrameFormat',
    'VideoProcessorSetStreamAutoProcessingMode',
    'VideoProcessorSetStreamSourceRect',
    'VideoProcessorSetStreamDestRect',
    'VideoProcessorSetOutputTargetRect',
    'CreateVideoProcessorInputView',
    'CreateVideoProcessorOutputView',
    '--out-width',
    '--out-height'
)) {
    if (-not $wgcSource.Contains($required)) {
        throw "WGC asynchronous readback is missing required implementation: $required"
    }
}
if (-not $wgcSource.Contains('submittedCommandsThisPoll = true;')) {
    throw 'WGC must submit pending GPU commands before polling event completion.'
}
$scaledWgcArguments = @(
    New-MultiLikeWgcCaptureArguments -Source $source -RtspUrl $rtspUrl -InputWidth 1920 -InputHeight 1080 -OutputWidth 1280 -OutputHeight 720 -Fps 30 -Height 720 -VideoBitrateKbps 2500
)
if ($scaledWgcArguments -notcontains '1280x720') {
    throw 'The WGC FFmpeg input must match the GPU-scaled raw pipe dimensions.'
}
if ($scaledWgcArguments -contains '1920x1080') {
    throw 'The WGC FFmpeg input must not expect the full-size frame after GPU downscaling.'
}

Import-Module (Join-Path $PSScriptRoot 'CaptureProgress.psm1') -Force -ErrorAction Stop
$readbackProgress = ConvertFrom-MultiLikeFfmpegProgress -Lines @(
    'frame=60',
    'captured_fps=29.5',
    'readback_drops=2',
    'progress=continue'
) -AgeSeconds 1 -CaptureAgeSeconds 1
if ($readbackProgress.readbackDrops -ne 2) {
    throw 'The WGC readback-drop diagnostic is not reaching the source progress model.'
}

Write-Host 'Capture command module, asynchronous WGC readback and diagnostics tests passed.'
