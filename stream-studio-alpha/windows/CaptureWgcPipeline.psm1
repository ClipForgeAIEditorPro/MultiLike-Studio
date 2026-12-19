# PowerShell 5.1; bridges WGC BGRA frames into FFmpeg stdin without PowerShell object pipelines.
Set-StrictMode -Version 2.0
Import-Module (Join-Path $PSScriptRoot 'CaptureCommandBuilder.psm1') -Force

function ConvertTo-MultiLikeWgcProcessArgument([string]$Value) {
    if ($Value -notmatch '[\s"]') { return $Value }
    $escaped = $Value.Replace('\','\\').Replace('"','\"')
    return '"' + $escaped + '"'
}

function Invoke-MultiLikeWgcPublisher {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory=$true)][string]$FfmpegPath,
        [Parameter(Mandatory=$true)][string]$HelperPath,
        [Parameter(Mandatory=$true)][object]$Source,
        [Parameter(Mandatory=$true)][string]$RtspUrl,
        [ValidateRange(10,60)][int]$Fps = 30,
        [ValidateRange(360,1080)][int]$Height = 720,
        [ValidateRange(500,8000)][int]$VideoBitrateKbps = 2500,
        [bool]$UseQsvVpp = $false
    )
    if ([string]$Source.kind -ne 'window') { throw 'WGC solo se admite para fuentes de ventana o juego.' }
    [long]$windowHandle = 0
    if (-not [long]::TryParse([string]$Source.windowHandle, [ref]$windowHandle) -or $windowHandle -le 0) {
        throw 'La ventana seleccionada no tiene un identificador HWND válido.'
    }
    if (-not (Test-Path -LiteralPath $FfmpegPath)) { throw 'No se encontró FFmpeg.' }
    if (-not (Test-Path -LiteralPath $HelperPath)) { throw 'Falta multilike-capture-wgc.exe en windows\tools.' }

    $probeInfo = New-Object System.Diagnostics.ProcessStartInfo
    $probeInfo.FileName = $HelperPath
    $probeInfo.Arguments = "--probe --hwnd $windowHandle --target-height $Height"
    $probeInfo.UseShellExecute = $false
    $probeInfo.CreateNoWindow = $true
    $probeInfo.RedirectStandardOutput = $true
    $probeInfo.RedirectStandardError = $true
    $probeProcess = New-Object System.Diagnostics.Process
    $probeProcess.StartInfo = $probeInfo
    try {
        if (-not $probeProcess.Start()) { throw 'No se pudo iniciar el diagnóstico WGC.' }
        $probeOutTask = $probeProcess.StandardOutput.ReadToEndAsync()
        $probeErrorTask = $probeProcess.StandardError.ReadToEndAsync()
        if (-not $probeProcess.WaitForExit(10000)) {
            try { $probeProcess.Kill() } catch { }
            try { $probeProcess.WaitForExit() } catch { }
            throw 'La comprobación de Windows Graphics Capture superó 10 segundos.'
        }
        $probeProcess.WaitForExit()
        $probeOutput = $probeOutTask.GetAwaiter().GetResult().Trim()
        $probeError = $probeErrorTask.GetAwaiter().GetResult().Trim()
        if ($probeProcess.ExitCode -ne 0) {
            if ($probeError) { [Console]::Error.WriteLine($probeError) }
            throw 'Windows no pudo abrir la ventana para captura WGC. Comprueba que siga abierta y no esté minimizada.'
        }
        $sizeMatch = [regex]::Match(
            $probeOutput,
            '^(?<width>\d+)\s+(?<height>\d+)\s+(?<outputWidth>\d+)\s+(?<outputHeight>\d+)$'
        )
        if (-not $sizeMatch.Success) { throw 'El diagnóstico WGC devolvió tamaños de entrada/salida no válidos.' }
        $inputWidth = [int]$sizeMatch.Groups['width'].Value
        $inputHeight = [int]$sizeMatch.Groups['height'].Value
        $outputWidth = [int]$sizeMatch.Groups['outputWidth'].Value
        $outputHeight = [int]$sizeMatch.Groups['outputHeight'].Value
        if ($inputWidth -lt 1 -or $inputHeight -lt 1 -or
            $outputWidth -lt 1 -or $outputHeight -lt 1 -or
            $inputWidth -gt 8192 -or $inputHeight -gt 8192 -or
            $outputWidth -gt $inputWidth -or $outputHeight -gt $inputHeight) {
            throw 'El tamaño de la ventana está fuera del rango admitido por WGC.'
        }
    }
    finally { $probeProcess.Dispose() }

    $builderParameters = @{
        Source = $Source
        RtspUrl = $RtspUrl
        InputWidth = $inputWidth
        InputHeight = $inputHeight
        OutputWidth = $outputWidth
        OutputHeight = $outputHeight
        Fps = $Fps
        Height = $Height
        VideoBitrateKbps = $VideoBitrateKbps
        UseQsvVpp = $UseQsvVpp
    }
    $ffmpegArguments = @(New-MultiLikeWgcCaptureArguments @builderParameters)

    $ffmpegInfo = New-Object System.Diagnostics.ProcessStartInfo
    $ffmpegInfo.FileName = $FfmpegPath
    $ffmpegInfo.Arguments = (($ffmpegArguments | ForEach-Object {
        ConvertTo-MultiLikeWgcProcessArgument ([string]$_)
    }) -join ' ')
    $ffmpegInfo.UseShellExecute = $false
    $ffmpegInfo.CreateNoWindow = $true
    $ffmpegInfo.RedirectStandardInput = $true

    $helperInfo = New-Object System.Diagnostics.ProcessStartInfo
    $helperInfo.FileName = $HelperPath
    $helperInfo.Arguments = "--capture --hwnd $windowHandle --fps $Fps --width $inputWidth --height $inputHeight --out-width $outputWidth --out-height $outputHeight"
    $helperInfo.UseShellExecute = $false
    $helperInfo.CreateNoWindow = $true
    $helperInfo.RedirectStandardOutput = $true

    $ffmpegProcess = New-Object System.Diagnostics.Process
    $ffmpegProcess.StartInfo = $ffmpegInfo
    $helperProcess = New-Object System.Diagnostics.Process
    $helperProcess.StartInfo = $helperInfo
    $copyTask = $null
    try {
        if (-not $ffmpegProcess.Start()) { throw 'FFmpeg no pudo iniciar la publicación WGC.' }
        if (-not $helperProcess.Start()) { throw 'Windows Graphics Capture no pudo iniciar la ventana.' }
        $copyTask = $helperProcess.StandardOutput.BaseStream.CopyToAsync(
            $ffmpegProcess.StandardInput.BaseStream
        )
        while (-not $copyTask.IsCompleted -and -not $ffmpegProcess.HasExited) {
            Start-Sleep -Milliseconds 100
        }
        if ($ffmpegProcess.HasExited -and -not $copyTask.IsCompleted) {
            throw 'FFmpeg cerró la entrada de vídeo antes de que terminara la captura WGC.'
        }
        $copyTask.GetAwaiter().GetResult()
        try { $ffmpegProcess.StandardInput.Close() } catch { }
        $helperProcess.WaitForExit()
        $ffmpegProcess.WaitForExit()
        if ($helperProcess.ExitCode -ne 0) {
            throw "La captura WGC terminó con código $($helperProcess.ExitCode)."
        }
        return $ffmpegProcess.ExitCode
    }
    finally {
        if ($helperProcess -and -not $helperProcess.HasExited) {
            try { $helperProcess.Kill() } catch { }
            try { $helperProcess.WaitForExit(2000) | Out-Null } catch { }
        }
        if ($ffmpegProcess -and -not $ffmpegProcess.HasExited) {
            try { $ffmpegProcess.StandardInput.Close() } catch { }
            try { $ffmpegProcess.Kill() } catch { }
            try { $ffmpegProcess.WaitForExit(2000) | Out-Null } catch { }
        }
        if ($helperProcess) { $helperProcess.Dispose() }
        if ($ffmpegProcess) { $ffmpegProcess.Dispose() }
    }
}

Export-ModuleMember -Function Invoke-MultiLikeWgcPublisher
