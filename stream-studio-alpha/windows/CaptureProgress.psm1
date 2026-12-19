# PowerShell 5.1; parses FFmpeg -progress key/value output without assuming locale.
function ConvertTo-MultiLikeProgressDouble([string]$Value) {
    if ([string]::IsNullOrWhiteSpace($Value)) { return $null }
    $normalized = $Value.Trim().TrimEnd([char]'x')
    $number = 0.0
    if ([double]::TryParse(
        $normalized,
        [System.Globalization.NumberStyles]::Float,
        [System.Globalization.CultureInfo]::InvariantCulture,
        [ref]$number
    )) {
        return $number
    }
    return $null
}

function ConvertTo-MultiLikeProgressLong([string]$Value) {
    if ([string]::IsNullOrWhiteSpace($Value)) { return $null }
    $number = [long]0
    if ([long]::TryParse($Value.Trim(), [ref]$number) -and $number -ge 0) {
        return $number
    }
    return $null
}

function ConvertTo-MultiLikeProgressBitrateKbps([string]$Value) {
    if ([string]::IsNullOrWhiteSpace($Value)) { return $null }
    $match = [regex]::Match(
        $Value.Trim(),
        '^(?<number>\d+(?:\.\d+)?)(?<unit>bits/s|kbits/s|Mbits/s|Gbits/s)$',
        [System.Text.RegularExpressions.RegexOptions]::IgnoreCase
    )
    if (-not $match.Success) { return $null }

    $number = ConvertTo-MultiLikeProgressDouble $match.Groups['number'].Value
    if ($null -eq $number) { return $null }
    $multiplier = switch ($match.Groups['unit'].Value.ToLowerInvariant()) {
        'bits/s'  { 0.001 }
        'kbits/s' { 1.0 }
        'mbits/s' { 1000.0 }
        'gbits/s' { 1000000.0 }
        default   { return $null }
    }
    return [math]::Round(($number * $multiplier), 1)
}

function ConvertFrom-MultiLikeFfmpegProgress {
    [CmdletBinding()]
    param(
        [AllowEmptyCollection()][string[]]$Lines = @(),
        [ValidateRange(0,86400)][int]$AgeSeconds = 0,
        [ValidateRange(0,86400)][int]$CaptureAgeSeconds = 86400
    )

    $values = @{}
    foreach ($line in $Lines) {
        if ($line -match '^\s*(?<key>[A-Za-z0-9_]+)=(?<value>.*)$') {
            $values[$matches['key']] = $matches['value'].Trim()
        }
    }
    if (-not $values.ContainsKey('progress')) { return $null }

    return [pscustomobject][ordered]@{
        frame = if ($values.ContainsKey('frame')) { ConvertTo-MultiLikeProgressLong $values['frame'] } else { $null }
        fps = if ($values.ContainsKey('fps')) { ConvertTo-MultiLikeProgressDouble $values['fps'] } else { $null }
        captureFps = if ($values.ContainsKey('captured_fps')) { ConvertTo-MultiLikeProgressDouble $values['captured_fps'] } else { $null }
        captureFpsAgeSeconds = if ($values.ContainsKey('captured_fps')) { $CaptureAgeSeconds } else { $null }
        readbackDrops = if ($values.ContainsKey('readback_drops')) { ConvertTo-MultiLikeProgressLong $values['readback_drops'] } else { $null }
        bitrateKbps = if ($values.ContainsKey('bitrate')) { ConvertTo-MultiLikeProgressBitrateKbps $values['bitrate'] } else { $null }
        speed = if ($values.ContainsKey('speed')) { ConvertTo-MultiLikeProgressDouble $values['speed'] } else { $null }
        dropFrames = if ($values.ContainsKey('drop_frames')) { ConvertTo-MultiLikeProgressLong $values['drop_frames'] } else { $null }
        dupFrames = if ($values.ContainsKey('dup_frames')) { ConvertTo-MultiLikeProgressLong $values['dup_frames'] } else { $null }
        ageSeconds = $AgeSeconds
    }
}

function Get-MultiLikeSourceState {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory=$true)][bool]$ProcessExited,
        [Parameter(Mandatory=$true)][bool]$HasFreshOutput,
        [ValidateRange(0,86400)][int]$StartupAgeSeconds,
        [ValidateRange(1,60)][int]$StartupGraceSeconds = 8
    )

    if ($ProcessExited) { return 'failed' }
    if ($HasFreshOutput) { return 'active' }
    if ($StartupAgeSeconds -le $StartupGraceSeconds) { return 'starting' }
    return 'stalled'
}

Export-ModuleMember -Function ConvertFrom-MultiLikeFfmpegProgress, Get-MultiLikeSourceState
