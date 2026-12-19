# PowerShell 5.1. Local source inventory; does not start capture or open network ports.
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'SourceCatalog.psm1') -Force

$sources = New-Object 'System.Collections.Generic.List[object]'
$windows = @(Get-Process | Where-Object {
    $_.MainWindowHandle -ne 0 -and -not [string]::IsNullOrWhiteSpace($_.MainWindowTitle)
} | Sort-Object Id)

foreach ($window in $windows) {
    $handle = [string]$window.MainWindowHandle.ToInt64()
    $identity = "window|$($window.Id)|$handle"
    $sources.Add([ordered]@{
        id = Get-MultiLikeStableSourceId -Identity $identity
        kind = 'window'
        mediaType = 'video'
        displayName = $window.MainWindowTitle
        processName = $window.ProcessName
        processId = $window.Id
        windowHandle = $handle
        backend = 'windows-window-capture'
        availability = 'detected'
    })
}

$ffmpeg = Join-Path $PSScriptRoot 'tools\ffmpeg.exe'
if (-not (Test-Path $ffmpeg)) {
    $command = Get-Command ffmpeg.exe -ErrorAction SilentlyContinue
    if ($command) { $ffmpeg = $command.Source } else { $ffmpeg = $null }
}

$dshowStatus = 'unavailable'
if ($ffmpeg) {
    $previousPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $deviceLines = @(& $ffmpeg -hide_banner -list_devices true -f dshow -i dummy 2>&1 |
            ForEach-Object { $_.ToString() })
    }
    finally {
        $ErrorActionPreference = $previousPreference
    }

    $deviceSources = @(ConvertFrom-MultiLikeDshowListing -Lines $deviceLines)
    foreach ($source in $deviceSources) { $sources.Add($source) }
    $dshowStatus = if ($deviceSources.Count -gt 0) { 'sources_found' } else { 'no_sources_detected' }
}

$loopback = Join-Path $PSScriptRoot 'tools\multilike-audio.exe'
$loopbackAvailable = Test-Path $loopback
if (-not $loopbackAvailable) {
    $loopbackCommand = Get-Command multilike-audio.exe -ErrorAction SilentlyContinue
    $loopbackAvailable = [bool]$loopbackCommand
}
if ($loopbackAvailable) {
    $sources.Add([ordered]@{
        id = Get-MultiLikeStableSourceId -Identity 'system-audio|wasapi|default-render-endpoint'
        kind = 'system_audio'
        mediaType = 'audio'
        displayName = 'Audio del sistema · salida predeterminada'
        deviceName = 'default-render-endpoint'
        backend = 'wasapi-loopback'
        availability = 'detected'
    })
}

[ordered]@{
    schemaVersion = 2
    generatedAtUtc = (Get-Date).ToUniversalTime().ToString('o')
    sources = @($sources.ToArray())
    diagnostics = [ordered]@{
        windowsDetected = $windows.Count
        ffmpegAvailable = [bool]$ffmpeg
        directShowStatus = $dshowStatus
        systemAudioAvailable = $loopbackAvailable
        note = 'Inventario local únicamente. No inicia capturas ni abre puertos de red.'
    }
} | ConvertTo-Json -Depth 7
