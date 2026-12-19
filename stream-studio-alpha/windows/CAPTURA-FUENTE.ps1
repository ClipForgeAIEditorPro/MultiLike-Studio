# PowerShell 5.1. One independent source publisher per worker process.
param(
    [Parameter(Mandatory=$true)][ValidatePattern('^src-[0-9a-f]{20}$')][string]$SourceId,
    [ValidateRange(10,60)][int]$Fps = 30,
    [ValidateRange(360,1080)][int]$Height = 720,
    [ValidateRange(500,8000)][int]$VideoBitrateKbps = 2500,
    [ValidateSet('gdi','wgc')][string]$WindowCaptureBackend = 'gdi',
    [switch]$UseQsvVpp
)
$ErrorActionPreference = 'Stop'
# WGC imports the builder in its own module scope. Load WGC first, then
# import the builder again into this script scope for the standard GDI path.
Import-Module (Join-Path $PSScriptRoot 'CaptureWgcPipeline.psm1') -Force -ErrorAction Stop
Import-Module (Join-Path $PSScriptRoot 'CaptureCommandBuilder.psm1') -Force -ErrorAction Stop

# Verify the exported function by its command name and owning module.
# Get-Command does not consistently resolve the Module\Function-qualified form
# used for invocation, so checking that qualified string can reject a valid import.
$builderCommand = Get-Command -Name 'New-MultiLikeCaptureArguments' -ErrorAction SilentlyContinue
if (-not $builderCommand) {
    $loadedModules = @(Get-Module | ForEach-Object { $_.Name }) -join ', '
    throw ("No se pudo resolver New-MultiLikeCaptureArguments después de importar CaptureCommandBuilder.psm1. Módulos cargados: " + $loadedModules + ". Comprueba el archivo CaptureCommandBuilder.psm1.")
}

function Find-LocalTool([string]$Name) {
    $local = Join-Path $PSScriptRoot "tools\$Name.exe"
    if (Test-Path $local) { return $local }
    $command = Get-Command "$Name.exe" -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    throw "Missing $Name.exe."
}

function ConvertTo-WindowsArgument([string]$Value) {
    if ($Value -notmatch '[\s"]') { return $Value }
    $escaped = $Value.Replace('\','\\').Replace('"','\"')
    return '"' + $escaped + '"'
}

$ffmpeg = Find-LocalTool 'ffmpeg'
$catalogText = (& (Join-Path $PSScriptRoot 'FUENTES.ps1') | Out-String).Trim()
$catalog = $catalogText | ConvertFrom-Json -ErrorAction Stop
$source = @($catalog.sources | Where-Object { $_.id -eq $SourceId }) | Select-Object -First 1
if (-not $source) { throw 'The source is no longer available. Refresh the catalog.' }

 # SourceId is already validated by the mandatory parameter pattern above.
$rtspUrl = 'rtsp://127.0.0.1:8554/' + $SourceId
$ffmpegArguments = @(& $builderCommand -Source $source -RtspUrl $rtspUrl -Fps $Fps -Height $Height -VideoBitrateKbps $VideoBitrateKbps)

if ($source.kind -eq 'window' -and $WindowCaptureBackend -eq 'wgc') {
    $wgcHelper = Find-LocalTool 'multilike-capture-wgc'
    Write-Output ("Publishing window with Windows Graphics Capture to " + $rtspUrl)
    $wgcParameters = @{
        FfmpegPath = $ffmpeg
        HelperPath = $wgcHelper
        Source = $source
        RtspUrl = $rtspUrl
        Fps = $Fps
        Height = $Height
        VideoBitrateKbps = $VideoBitrateKbps
        UseQsvVpp = $UseQsvVpp.IsPresent
    }
    $wgcExitCode = Invoke-MultiLikeWgcPublisher @wgcParameters
    exit $wgcExitCode
}

if ($source.kind -ne 'system_audio') {
    Write-Output ("Publishing " + $source.kind + " to " + $rtspUrl)
    & $ffmpeg @ffmpegArguments
    exit $LASTEXITCODE
}

$loopback = Find-LocalTool 'multilike-audio'
$ffmpegInfo = New-Object System.Diagnostics.ProcessStartInfo
$ffmpegInfo.FileName = $ffmpeg
$ffmpegInfo.Arguments = (($ffmpegArguments | ForEach-Object { ConvertTo-WindowsArgument ([string]$_) }) -join ' ')
$ffmpegInfo.UseShellExecute = $false
$ffmpegInfo.RedirectStandardInput = $true
$ffmpegInfo.CreateNoWindow = $true

$audioInfo = New-Object System.Diagnostics.ProcessStartInfo
$audioInfo.FileName = $loopback
$audioInfo.UseShellExecute = $false
$audioInfo.RedirectStandardOutput = $true
$audioInfo.CreateNoWindow = $true

$ffmpegProcess = $null
$audioProcess = $null
$copyTask = $null
try {
    $ffmpegProcess = New-Object System.Diagnostics.Process
    $ffmpegProcess.StartInfo = $ffmpegInfo
    if (-not $ffmpegProcess.Start()) { throw 'FFmpeg did not start.' }

    $audioProcess = New-Object System.Diagnostics.Process
    $audioProcess.StartInfo = $audioInfo
    if (-not $audioProcess.Start()) { throw 'The WASAPI loopback helper did not start.' }

    $copyTask = $audioProcess.StandardOutput.BaseStream.CopyToAsync($ffmpegProcess.StandardInput.BaseStream)
    while (-not $ffmpegProcess.HasExited) {
        if ($audioProcess.HasExited) {
            if ($audioProcess.ExitCode -ne 0) {
                throw "WASAPI helper exited with code $($audioProcess.ExitCode)."
            }
            break
        }
        Start-Sleep -Milliseconds 200
    }

    if ($ffmpegProcess.HasExited) {
        exit $ffmpegProcess.ExitCode
    }
    try { $ffmpegProcess.StandardInput.Close() } catch { }
    $ffmpegProcess.WaitForExit()
    exit $ffmpegProcess.ExitCode
}
finally {
    if ($audioProcess -and -not $audioProcess.HasExited) {
        try { $audioProcess.Kill() } catch { }
    }
    if ($ffmpegProcess -and -not $ffmpegProcess.HasExited) {
        try { $ffmpegProcess.StandardInput.Close() } catch { }
        try { $ffmpegProcess.Kill() } catch { }
    }
}
