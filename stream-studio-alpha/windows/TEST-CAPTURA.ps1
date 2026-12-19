# PowerShell 5.1. Deterministic capture command construction tests; no hardware needed.
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'CaptureCommandBuilder.psm1') -Force

$id = 'src-0123456789abcdefabcd'
$path = New-MultiLikeSourceStreamPath -SourceId $id
if ($path -ne $id) { throw 'Source RTSP path is not stable.' }

$window = [pscustomobject]@{ kind='window'; displayName='Game Window - Test' }
$windowArgs = @(New-MultiLikeCaptureArguments -Source $window -RtspUrl "rtsp://127.0.0.1:8554/$path")
if ($windowArgs -notcontains 'gdigrab' -or $windowArgs -notcontains 'title=Game Window - Test') {
    throw 'Window capture arguments are incomplete.'
}
if ($windowArgs -notcontains 'h264_qsv') { throw 'Video sources must use the hardware encoder.' }

$camera = [pscustomobject]@{ kind='camera'; deviceName='USB Webcam (HD)' }
$cameraArgs = @(New-MultiLikeCaptureArguments -Source $camera -RtspUrl "rtsp://127.0.0.1:8554/$path")
if ($cameraArgs -notcontains 'video=USB Webcam (HD)') { throw 'Camera device was not passed as a single input argument.' }

$microphone = [pscustomobject]@{ kind='microphone'; deviceName='USB Microphone' }
$micArgs = @(New-MultiLikeCaptureArguments -Source $microphone -RtspUrl "rtsp://127.0.0.1:8554/$path")
if ($micArgs -notcontains 'audio=USB Microphone' -or $micArgs -notcontains 'aac' -or $micArgs -notcontains '128k') {
    throw 'Microphone capture must publish a separate AAC stream.'
}

$system = [pscustomobject]@{ kind='system_audio' }
$systemArgs = @(New-MultiLikeCaptureArguments -Source $system -RtspUrl "rtsp://127.0.0.1:8554/$path")
if ($systemArgs -notcontains 'pipe:0' -or $systemArgs -notcontains 's16le') {
    throw 'WASAPI PCM pipe arguments are missing.'
}

$invalid = $false
try { New-MultiLikeSourceStreamPath -SourceId '../secret' | Out-Null } catch { $invalid = $true }
if (-not $invalid) { throw 'Unsafe source IDs must be rejected.' }

$invalid = $false
try { New-MultiLikeCaptureArguments -Source $camera -RtspUrl 'rtsp://example.com/live' | Out-Null } catch { $invalid = $true }
if (-not $invalid) { throw 'Non-loopback capture destinations must be rejected.' }

Write-Host 'Independent source capture command tests passed.'
