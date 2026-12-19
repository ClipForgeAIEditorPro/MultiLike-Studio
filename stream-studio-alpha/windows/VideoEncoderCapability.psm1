# PowerShell 5.1; bounded runtime probe for the exact Intel Quick Sync encoder used by capture.
Set-StrictMode -Version 2.0

function Get-MultiLikeVideoEncoderStatus {
    [CmdletBinding()]
    param([string]$FfmpegPath)

    if ([string]::IsNullOrWhiteSpace($FfmpegPath)) {
        $local = Join-Path $PSScriptRoot 'tools\ffmpeg.exe'
        if (Test-Path -LiteralPath $local) {
            $FfmpegPath = $local
        }
        else {
            $command = Get-Command 'ffmpeg.exe' -ErrorAction SilentlyContinue
            if ($command) { $FfmpegPath = $command.Source }
        }
    }

    $checkedAt = (Get-Date).ToUniversalTime().ToString('o')
    if ([string]::IsNullOrWhiteSpace($FfmpegPath) -or -not (Test-Path -LiteralPath $FfmpegPath)) {
        return [pscustomobject][ordered]@{
            name = 'h264_qsv'
            available = $false
            reason = 'ffmpeg_missing'
            message = 'No se encontró FFmpeg en la laptop.'
            checkedAtUtc = $checkedAt
        }
    }

    $arguments = @(
        '-hide_banner','-loglevel','error',
        '-f','lavfi','-i','testsrc2=size=1280x720:rate=30',
        '-frames:v','30','-vf','format=nv12',
        '-c:v','h264_qsv','-f','null','-'
    )
    $process = $null
    try {
        $startInfo = New-Object System.Diagnostics.ProcessStartInfo
        $startInfo.FileName = $FfmpegPath
        $startInfo.Arguments = [string]::Join(' ', $arguments)
        $startInfo.UseShellExecute = $false
        $startInfo.CreateNoWindow = $true
        $startInfo.RedirectStandardOutput = $true
        $startInfo.RedirectStandardError = $true

        $process = New-Object System.Diagnostics.Process
        $process.StartInfo = $startInfo
        if (-not $process.Start()) { throw 'FFmpeg did not start.' }

        $stdoutTask = $process.StandardOutput.ReadToEndAsync()
        $stderrTask = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(12000)) {
            try { $process.Kill() } catch { }
            try { $process.WaitForExit() } catch { }
            return [pscustomobject][ordered]@{
                name = 'h264_qsv'
                available = $false
                reason = 'probe_timeout'
                message = 'La comprobación de Intel Quick Sync superó el límite de 12 segundos.'
                checkedAtUtc = $checkedAt
            }
        }

        $process.WaitForExit()
        $details = ''
        try { $details = [string]$stderrTask.Result } catch { }
        if ($process.ExitCode -eq 0) {
            return [pscustomobject][ordered]@{
                name = 'h264_qsv'
                available = $true
                reason = 'ready'
                message = 'Intel Quick Sync está disponible para codificar vídeo por hardware.'
                checkedAtUtc = $checkedAt
            }
        }

        return [pscustomobject][ordered]@{
            name = 'h264_qsv'
            available = $false
            reason = 'encode_test_failed'
            message = 'Intel Quick Sync no superó la prueba. Revisa el controlador Intel y la versión de FFmpeg.'
            detail = $details.Trim().Substring(0, [math]::Min(240, $details.Trim().Length))
            checkedAtUtc = $checkedAt
        }
    }
    catch {
        return [pscustomobject][ordered]@{
            name = 'h264_qsv'
            available = $false
            reason = 'probe_error'
            message = 'No se pudo comprobar Intel Quick Sync. Revisa FFmpeg y el controlador de vídeo.'
            detail = $_.Exception.Message
            checkedAtUtc = $checkedAt
        }
    }
    finally {
        if ($process) { $process.Dispose() }
    }
}




function Get-MultiLikeQsvVppStatus {
    [CmdletBinding()]
    param([string]$FfmpegPath)

    if ([string]::IsNullOrWhiteSpace($FfmpegPath)) {
        $local = Join-Path $PSScriptRoot 'tools\ffmpeg.exe'
        if (Test-Path -LiteralPath $local) {
            $FfmpegPath = $local
        }
        else {
            $command = Get-Command 'ffmpeg.exe' -ErrorAction SilentlyContinue
            if ($command) { $FfmpegPath = $command.Source }
        }
    }

    $checkedAt = (Get-Date).ToUniversalTime().ToString('o')
    if ([string]::IsNullOrWhiteSpace($FfmpegPath) -or -not (Test-Path -LiteralPath $FfmpegPath)) {
        return [pscustomobject][ordered]@{
            name = 'qsv_vpp'
            available = $false
            reason = 'ffmpeg_missing'
            message = 'No se pudo comprobar el procesamiento adicional por GPU porque falta FFmpeg.'
            checkedAtUtc = $checkedAt
        }
    }

    # Same BGRA input, Quick Sync VPP filter, QSV hardware output and H.264 encoder
    # that the optional Windows Graphics Capture publisher will use.
    $arguments = @(
        '-hide_banner','-loglevel','error',
        '-init_hw_device','qsv=hw',
        '-filter_hw_device','hw',
        '-f','lavfi','-i','testsrc2=size=1920x1080:rate=30,format=bgra',
        '-frames:v','30',
        '-vf','vpp_qsv=w=-1:h=720:format=qsv',
        '-c:v','h264_qsv',
        '-f','null','-'
    )
    $process = $null
    try {
        $startInfo = New-Object System.Diagnostics.ProcessStartInfo
        $startInfo.FileName = $FfmpegPath
        $startInfo.Arguments = [string]::Join(' ', $arguments)
        $startInfo.UseShellExecute = $false
        $startInfo.CreateNoWindow = $true
        $startInfo.RedirectStandardOutput = $true
        $startInfo.RedirectStandardError = $true

        $process = New-Object System.Diagnostics.Process
        $process.StartInfo = $startInfo
        if (-not $process.Start()) { throw 'FFmpeg did not start.' }

        $stdoutTask = $process.StandardOutput.ReadToEndAsync()
        $stderrTask = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(12000)) {
            try { $process.Kill() } catch { }
            try { $process.WaitForExit() } catch { }
            return [pscustomobject][ordered]@{
                name = 'qsv_vpp'
                available = $false
                reason = 'probe_timeout'
                message = 'La prueba de escalado por GPU superó el límite de 12 segundos; se usará el modo compatible.'
                checkedAtUtc = $checkedAt
            }
        }

        $process.WaitForExit()
        $details = ''
        try { $details = [string]$stderrTask.Result } catch { }
        if ($process.ExitCode -eq 0) {
            return [pscustomobject][ordered]@{
                name = 'qsv_vpp'
                available = $true
                reason = 'ready'
                message = 'Intel Quick Sync puede escalar y convertir el color de la ventana por GPU.'
                checkedAtUtc = $checkedAt
            }
        }

        $trimmedDetails = $details.Trim()
        return [pscustomobject][ordered]@{
            name = 'qsv_vpp'
            available = $false
            reason = 'vpp_test_failed'
            message = 'El escalado adicional por GPU no superó la prueba; se mantendrá el procesamiento compatible.'
            detail = $trimmedDetails.Substring(0, [math]::Min(240, $trimmedDetails.Length))
            checkedAtUtc = $checkedAt
        }
    }
    catch {
        return [pscustomobject][ordered]@{
            name = 'qsv_vpp'
            available = $false
            reason = 'probe_error'
            message = 'No se pudo comprobar el escalado por GPU; se mantendrá el procesamiento compatible.'
            detail = $_.Exception.Message
            checkedAtUtc = $checkedAt
        }
    }
    finally {
        if ($process) { $process.Dispose() }
    }
}

Export-ModuleMember -Function Get-MultiLikeVideoEncoderStatus, Get-MultiLikeQsvVppStatus
