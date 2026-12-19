Set-StrictMode -Version 2.0

function New-MultiLikeSourceStreamPath {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$SourceId)

    if ($SourceId -notmatch '^src-[0-9a-f]{20}$') {
        throw 'Invalid source identifier.'
    }
    return $SourceId
}

function Resolve-MultiLikeCaptureProfile {
    [CmdletBinding()]
    param([string]$CaptureProfile = 'balanced')

    switch ($CaptureProfile.ToLowerInvariant()) {
        'performance' {
            return [pscustomobject]@{ id='performance'; fps=30; height=540; videoBitrateKbps=1500 }
        }
        'balanced' {
            return [pscustomobject]@{ id='balanced'; fps=30; height=720; videoBitrateKbps=2500 }
        }
        'quality' {
            return [pscustomobject]@{ id='quality'; fps=30; height=1080; videoBitrateKbps=4500 }
        }
        default {
            throw 'Unsupported video capture profile.'
        }
    }
}

function Resolve-MultiLikeSourceCaptureSettings {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory=$true)][object]$Source,
        [string]$CaptureProfile = 'balanced'
    )

    switch ([string]$Source.mediaType) {
        'video' {
            return Resolve-MultiLikeCaptureProfile -CaptureProfile $CaptureProfile
        }
        'audio' {
            return [pscustomobject]@{ id='audio'; fps=30; height=720; videoBitrateKbps=2500 }
        }
        default {
            throw 'Unsupported source media type.'
        }
    }
}

function New-MultiLikeCaptureArguments {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory=$true)][object]$Source,
        [Parameter(Mandatory=$true)][string]$RtspUrl,
        [ValidateRange(10,60)][int]$Fps = 30,
        [ValidateRange(360,1080)][int]$Height = 720,
        [ValidateRange(500,8000)][int]$VideoBitrateKbps = 2500
    )

    if ($RtspUrl -notmatch '^rtsp://127\.0\.0\.1:8554/src-[0-9a-f]{20}$') {
        throw 'The capture output must use the local RTSP source path.'
    }

    $arguments = New-Object 'System.Collections.Generic.List[string]'
    $arguments.AddRange([string[]]@('-hide_banner','-loglevel','warning'))

    switch ([string]$Source.kind) {
        'window' {
            $handleText = [string]$Source.windowHandle
            [long]$windowHandle = 0
            if (-not [long]::TryParse($handleText, [ref]$windowHandle) -or $windowHandle -le 0) {
                throw 'The window source has no valid window handle.'
            }
            # HWND targets the selected window even when multiple windows share a title.
            $arguments.AddRange([string[]]@('-f','gdigrab','-framerate',"$Fps",'-draw_mouse','1','-i',"hwnd=$windowHandle"))
            $filter = "scale=-2:" + $Height + ":flags=fast_bilinear,format=nv12"
            $bitrate = "$VideoBitrateKbps" + "k"
            $arguments.AddRange([string[]]@(
                '-vf',$filter,'-c:v','h264_qsv','-preset','veryfast',
                '-b:v',$bitrate,'-maxrate',$bitrate,'-bufsize',$bitrate,
                '-g',"$($Fps * 2)",'-bf','0'
            ))
        }
        'camera' {
            $device = [string]$Source.deviceName
            if ([string]::IsNullOrWhiteSpace($device)) { throw 'The camera source has no device name.' }
            $arguments.AddRange([string[]]@('-f','dshow','-framerate',"$Fps",'-i',"video=$device"))
            $filter = "scale=-2:" + $Height + ":flags=fast_bilinear,format=nv12"
            $bitrate = "$VideoBitrateKbps" + "k"
            $arguments.AddRange([string[]]@(
                '-vf',$filter,'-c:v','h264_qsv','-preset','veryfast',
                '-b:v',$bitrate,'-maxrate',$bitrate,'-bufsize',$bitrate,
                '-g',"$($Fps * 2)",'-bf','0'
            ))
        }
        'microphone' {
            $device = [string]$Source.deviceName
            if ([string]::IsNullOrWhiteSpace($device)) { throw 'The microphone source has no device name.' }
            $arguments.AddRange([string[]]@('-f','dshow','-i',"audio=$device",'-vn','-ar','48000','-ac','2','-c:a','aac','-b:a','128k'))
        }
        'system_audio' {
            $arguments.AddRange([string[]]@('-thread_queue_size','512','-f','s16le','-ar','48000','-ac','2','-i','pipe:0','-vn','-c:a','aac','-ar','48000','-ac','2','-b:a','128k'))
        }
        default {
            throw "Unsupported source kind: $($Source.kind)"
        }
    }

    # FFmpeg exposes per-publisher encode health for the phone's source monitor.
    $arguments.AddRange([string[]]@('-progress','pipe:1','-stats_period','2','-nostats'))
    $arguments.AddRange([string[]]@('-f','rtsp','-rtsp_transport','tcp',$RtspUrl))
    return $arguments.ToArray()
}


function New-MultiLikeWgcCaptureArguments {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory=$true)][object]$Source,
        [Parameter(Mandatory=$true)][string]$RtspUrl,
        [Parameter(Mandatory=$true)][ValidateRange(1,8192)][int]$InputWidth,
        [Parameter(Mandatory=$true)][ValidateRange(1,8192)][int]$InputHeight,
        [Parameter(Mandatory=$true)][ValidateRange(1,8192)][int]$OutputWidth,
        [Parameter(Mandatory=$true)][ValidateRange(1,8192)][int]$OutputHeight,
        [ValidateRange(10,60)][int]$Fps = 30,
        [ValidateRange(360,1080)][int]$Height = 720,
        [ValidateRange(500,8000)][int]$VideoBitrateKbps = 2500,
        [bool]$UseQsvVpp = $false
    )
    if ([string]$Source.kind -ne 'window') {
        throw 'Windows Graphics Capture can only be used with window sources.'
    }
    [long]$windowHandle = 0
    if (-not [long]::TryParse([string]$Source.windowHandle, [ref]$windowHandle) -or $windowHandle -le 0) {
        throw 'The window source has no valid window handle.'
    }
    if ($RtspUrl -notmatch '^rtsp://127\.0\.0\.1:8554/src-[0-9a-f]{20}$') {
        throw 'The capture output must use the local RTSP source path.'
    }
    if ($OutputWidth -gt $InputWidth -or $OutputHeight -gt $InputHeight) {
        throw 'The WGC pipe dimensions cannot exceed the selected window dimensions.'
    }

    $arguments = New-Object 'System.Collections.Generic.List[string]'
    $arguments.AddRange([string[]]@('-hide_banner','-loglevel','warning'))
    if ($UseQsvVpp) {
        $arguments.AddRange([string[]]@(
            '-init_hw_device','qsv=hw',
            '-filter_hw_device','hw'
        ))
    }
    $arguments.AddRange([string[]]@(
        '-f','rawvideo',
        '-pixel_format','bgra',
        '-video_size',("$OutputWidth" + 'x' + "$OutputHeight"),
        '-framerate',"$Fps",
        '-i','pipe:0'
    ))
    if ($UseQsvVpp) {
        # The capability probe verifies BGRA -> QSV hardware frames on this laptop.
        $filter = "vpp_qsv=w=-1:h=" + $Height + ":format=qsv"
    }
    else {
        $filter = "scale=-2:" + $Height + ":flags=fast_bilinear,format=nv12"
    }
    $bitrate = "$VideoBitrateKbps" + 'k'
    $arguments.AddRange([string[]]@(
        '-vf',$filter,'-c:v','h264_qsv','-preset','veryfast',
        '-b:v',$bitrate,'-maxrate',$bitrate,'-bufsize',$bitrate,
        '-g',"$($Fps * 2)",'-bf','0'
    ))
    $arguments.AddRange([string[]]@('-progress','pipe:1','-stats_period','2','-nostats'))
    $arguments.AddRange([string[]]@('-f','rtsp','-rtsp_transport','tcp',$RtspUrl))
    return $arguments.ToArray()
}

Export-ModuleMember -Function New-MultiLikeSourceStreamPath, Resolve-MultiLikeCaptureProfile, Resolve-MultiLikeSourceCaptureSettings, New-MultiLikeCaptureArguments, New-MultiLikeWgcCaptureArguments
