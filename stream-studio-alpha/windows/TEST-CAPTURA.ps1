# PowerShell 5.1. Deterministic capture command construction tests; no hardware needed.
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'CaptureCommandBuilder.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'CaptureProgress.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'VideoEncoderCapability.psm1') -Force

$missingFfmpeg = Join-Path $env:TEMP ("multilike-missing-ffmpeg-" + [Guid]::NewGuid().ToString('N') + ".exe")
$missingEncoder = Get-MultiLikeVideoEncoderStatus -FfmpegPath $missingFfmpeg
if ($missingEncoder.available -ne $false -or $missingEncoder.reason -ne 'ffmpeg_missing' -or
    [string]::IsNullOrWhiteSpace([string]$missingEncoder.message)) {
    throw 'Missing FFmpeg must produce a safe, explicit encoder diagnostic without crashing the agent.'
}

$id = 'src-0123456789abcdefabcd'
$path = New-MultiLikeSourceStreamPath -SourceId $id

$performance = Resolve-MultiLikeCaptureProfile -CaptureProfile 'performance'
$balanced = Resolve-MultiLikeCaptureProfile -CaptureProfile 'balanced'
$quality = Resolve-MultiLikeCaptureProfile -CaptureProfile 'quality'
if ($performance.height -ne 540 -or $performance.fps -ne 30 -or $performance.videoBitrateKbps -ne 1500) {
    throw 'Performance profile values changed unexpectedly.'
}
if ($balanced.height -ne 720 -or $balanced.fps -ne 30 -or $balanced.videoBitrateKbps -ne 2500) {
    throw 'Balanced profile values changed unexpectedly.'
}
if ($quality.height -ne 1080 -or $quality.fps -ne 30 -or $quality.videoBitrateKbps -ne 4500) {
    throw 'Quality profile values changed unexpectedly.'
}

$windowSource = [pscustomobject]@{ kind='window'; mediaType='video' }
$cameraSource = [pscustomobject]@{ kind='camera'; mediaType='video' }
$videoSettings = Resolve-MultiLikeSourceCaptureSettings -Source $windowSource -CaptureProfile 'quality'
if ($videoSettings.id -ne 'quality' -or $videoSettings.height -ne 1080 -or $videoSettings.videoBitrateKbps -ne 4500) {
    throw 'The source resolver did not apply the selected video profile.'
}
$cameraSettings = Resolve-MultiLikeSourceCaptureSettings -Source $cameraSource -CaptureProfile 'performance'
if ($cameraSettings.id -ne 'performance' -or $cameraSettings.height -ne 540) {
    throw 'The source resolver did not apply the selected camera profile.'
}
$audioSource = [pscustomobject]@{ kind='microphone'; mediaType='audio' }
$audioSettings = Resolve-MultiLikeSourceCaptureSettings -Source $audioSource -CaptureProfile 'ignored-for-audio'
if ($audioSettings.id -ne 'audio') {
    throw 'Audio sources must not inherit a video capture profile.'
}

$unsupportedMediaTypeRejected = $false
try {
    Resolve-MultiLikeSourceCaptureSettings -Source ([pscustomobject]@{ mediaType='unknown' }) | Out-Null
}
catch {
    $unsupportedMediaTypeRejected = $true
}
if (-not $unsupportedMediaTypeRejected) {
    throw 'Unknown media types must be rejected before starting a worker.'
}

$agentText = Get-Content (Join-Path $PSScriptRoot 'AGENTE-LOCAL.ps1') -Raw
if ($agentText -notmatch 'startupDeadline' -or $agentText -notmatch 'frame=\[1-9\]' -or $agentText -notmatch 'Stop-SourceWorkerProcess -Process \$process') {
    throw 'A source must produce its first media frames before the API reports it as active.'
}
if ($agentText -notmatch 'Resolve-MultiLikeSourceCaptureSettings\s+-Source\s+\$source\s+-CaptureProfile\s+\$CaptureProfile') {
    throw 'The local agent must use the tested source capture settings resolver.'
}

$invalidProfile = $false
try { Resolve-MultiLikeCaptureProfile -CaptureProfile 'ultra' | Out-Null } catch { $invalidProfile = $true }
if (-not $invalidProfile) { throw 'Unknown capture profiles must be rejected.' }
if ($path -ne $id) { throw 'Source RTSP path is not stable.' }

$window = [pscustomobject]@{ kind='window'; displayName='Game Window - Test'; windowHandle='123456' }
$windowArgs = @(New-MultiLikeCaptureArguments -Source $window -RtspUrl "rtsp://127.0.0.1:8554/$path")
if ($windowArgs -notcontains 'gdigrab' -or $windowArgs -notcontains 'hwnd=123456') {
    throw 'Window capture must target the exact catalogued HWND.'
}
if ($windowArgs -contains 'title=Game Window - Test') {
    throw 'Window capture must not fall back to ambiguous title matching.'
}
$invalidWindowHandleRejected = $false
try {
    $invalidWindow = [pscustomobject]@{ kind='window'; displayName='Invalid'; windowHandle='not-a-handle' }
    New-MultiLikeCaptureArguments -Source $invalidWindow -RtspUrl "rtsp://127.0.0.1:8554/$path" | Out-Null
}
catch {
    $invalidWindowHandleRejected = $true
}
if (-not $invalidWindowHandleRejected) {
    throw 'Invalid window handles must be rejected before capture starts.'
}
if ($windowArgs -notcontains 'h264_qsv') { throw 'Video sources must use the hardware encoder.' }

$wgcParameters = @{
    Source = $window
    RtspUrl = "rtsp://127.0.0.1:8554/$path"
    InputWidth = 1920
    InputHeight = 1080
    Fps = 30
    Height = 720
    VideoBitrateKbps = 2500
}
$wgcArgs = @(New-MultiLikeWgcCaptureArguments @wgcParameters)
if ($wgcArgs -notcontains 'rawvideo' -or $wgcArgs -notcontains 'bgra' -or
    $wgcArgs -notcontains '1920x1080' -or $wgcArgs -notcontains 'pipe:0' -or
    $wgcArgs -notcontains 'h264_qsv' -or $wgcArgs -notcontains '2500k' -or
    $wgcArgs -notcontains 'pipe:1' -or
    $wgcArgs -notcontains 'scale=-2:720:flags=fast_bilinear,format=nv12') {
    throw 'WGC compatible fallback must retain the existing BGRA-to-Quick-Sync publisher pipeline.'
}

$wgcQsvParameters = @{
    Source = $window
    RtspUrl = "rtsp://127.0.0.1:8554/$path"
    InputWidth = 1920
    InputHeight = 1080
    Fps = 30
    Height = 720
    VideoBitrateKbps = 2500
    UseQsvVpp = $true
}
$wgcQsvArgs = @(New-MultiLikeWgcCaptureArguments @wgcQsvParameters)
if ($wgcQsvArgs -notcontains '-init_hw_device' -or
    $wgcQsvArgs -notcontains 'qsv=hw' -or
    $wgcQsvArgs -notcontains '-filter_hw_device' -or
    $wgcQsvArgs -notcontains 'hw' -or
    $wgcQsvArgs -notcontains 'vpp_qsv=w=-1:h=720:format=qsv' -or
    $wgcQsvArgs -notcontains 'h264_qsv') {
    throw 'The optional GPU processing path must use QSV VPP and retain QSV frames for H.264 encoding.'
}

$missingQsvProbe = Get-MultiLikeQsvVppStatus -FfmpegPath (Join-Path $env:TEMP 'multilike-no-such-ffmpeg.exe')
if ($missingQsvProbe.available -or $missingQsvProbe.reason -ne 'ffmpeg_missing') {
    throw 'A missing FFmpeg binary must disable optional QSV VPP without breaking the compatible fallback.'
}
$wgcNonWindowRejected = $false
try {
    $cameraWgcParameters = @{
        Source = $camera
        RtspUrl = "rtsp://127.0.0.1:8554/$path"
        InputWidth = 1280
        InputHeight = 720
    }
    New-MultiLikeWgcCaptureArguments @cameraWgcParameters | Out-Null
}
catch { $wgcNonWindowRejected = $true }
if (-not $wgcNonWindowRejected) { throw 'WGC must reject non-window sources.' }

$wgcPipeline = Get-Content (Join-Path $PSScriptRoot 'CaptureWgcPipeline.psm1') -Raw
if ($wgcPipeline -notmatch 'CopyToAsync' -or $wgcPipeline -notmatch 'StandardOutput\.BaseStream') {
    throw 'WGC raw frames must be copied as bytes, never passed through a PowerShell text pipeline.'
}
if ($windowArgs -notcontains '-progress' -or $windowArgs -notcontains 'pipe:1' -or
    $windowArgs -notcontains '-stats_period' -or $windowArgs -notcontains '2' -or
    $windowArgs -notcontains '-nostats') {
    throw 'Every independent publisher must emit low-overhead FFmpeg progress telemetry.'
}

$sampleProgress = @(
    'frame=120',
    'fps=29.97',
    'captured_fps=27.5',
    'bitrate=2.5Mbits/s',
    'speed=0.98x',
    'drop_frames=2',
    'dup_frames=1',
    'progress=continue'
)
$parsedProgress = ConvertFrom-MultiLikeFfmpegProgress -Lines $sampleProgress -AgeSeconds 4 -CaptureAgeSeconds 3
if ($parsedProgress.frame -ne 120 -or [math]::Abs($parsedProgress.fps - 29.97) -gt 0.001 -or
    [math]::Abs($parsedProgress.captureFps - 27.5) -gt 0.001 -or
    $parsedProgress.captureFpsAgeSeconds -ne 3 -or
    [math]::Abs($parsedProgress.bitrateKbps - 2500) -gt 0.1 -or
    [math]::Abs($parsedProgress.speed - 0.98) -gt 0.001 -or
    $parsedProgress.dropFrames -ne 2 -or $parsedProgress.dupFrames -ne 1 -or
    $parsedProgress.ageSeconds -ne 4) {
    throw 'FFmpeg progress metrics were not parsed into the expected per-source values.'
}
if ($null -ne (ConvertFrom-MultiLikeFfmpegProgress -Lines @('frame=12','fps=N/A'))) {
    throw 'Incomplete FFmpeg output must not be treated as a complete progress report.'
}

$qualityArgs = @(New-MultiLikeCaptureArguments -Source $window -RtspUrl "rtsp://127.0.0.1:8554/$path" -Fps $quality.fps -Height $quality.height -VideoBitrateKbps $quality.videoBitrateKbps)
if ($qualityArgs -notcontains 'scale=-2:1080:flags=fast_bilinear,format=nv12' -or $qualityArgs -notcontains '4500k') {
    throw 'The selected quality profile was not applied to the video publisher.'
}
if ($qualityArgs -notcontains 'h264_qsv') { throw 'Quality profile must keep hardware encoding.' }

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
