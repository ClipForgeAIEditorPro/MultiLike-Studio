# PowerShell 5.1. Loopback-only source control API; phone reaches it through ADB reverse USB.
param(
    [ValidateRange(1024,65535)][int]$Port = 8766,
    [ValidateSet('gdi','wgc')][string]$WindowCaptureBackend = 'wgc'
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'CaptureCommandBuilder.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'CaptureProgress.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'VideoEncoderCapability.psm1') -Force
$videoEncoderStatus = Get-MultiLikeVideoEncoderStatus
$qsvVppStatus = [pscustomobject][ordered]@{
    name = 'qsv_vpp'
    available = $false
    reason = 'not_requested'
    message = 'El procesamiento adicional por GPU se comprueba cuando WGC está activo.'
    checkedAtUtc = (Get-Date).ToUniversalTime().ToString('o')
}
if ($WindowCaptureBackend -eq 'wgc') {
    if ($videoEncoderStatus.available) {
        $qsvVppStatus = Get-MultiLikeQsvVppStatus
    }
    else {
        $qsvVppStatus = [pscustomobject][ordered]@{
            name = 'qsv_vpp'
            available = $false
            reason = 'qsv_encoder_unavailable'
            message = 'La aceleración Intel Quick Sync no está disponible; WGC usará el procesamiento compatible.'
            checkedAtUtc = (Get-Date).ToUniversalTime().ToString('o')
        }
    }
}
$activeStreams = @{}
$listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $Port)

function Read-HttpRequest([System.Net.Sockets.NetworkStream]$Stream) {
    $headerBuffer = New-Object 'System.Collections.Generic.List[byte]'
    while ($headerBuffer.Count -lt 32768) {
        $value = $Stream.ReadByte()
        if ($value -lt 0) { break }
        $headerBuffer.Add([byte]$value)
        $count = $headerBuffer.Count
        if ($count -ge 4 -and
            $headerBuffer[$count - 4] -eq 13 -and
            $headerBuffer[$count - 3] -eq 10 -and
            $headerBuffer[$count - 2] -eq 13 -and
            $headerBuffer[$count - 1] -eq 10) { break }
    }

    if ($headerBuffer.Count -eq 0) { return $null }
    if ($headerBuffer.Count -ge 32768) { throw 'HTTP headers too large.' }

    $headerText = [System.Text.Encoding]::ASCII.GetString($headerBuffer.ToArray())
    $lines = [regex]::Split($headerText, '\r\n')
    $requestParts = $lines[0].Split(' ')
    if ($requestParts.Length -lt 2) { throw 'Malformed HTTP request line.' }

    $headers = @{}
    foreach ($line in ($lines | Select-Object -Skip 1)) {
        $separator = $line.IndexOf(':')
        if ($separator -gt 0) {
            $name = $line.Substring(0, $separator).Trim().ToLowerInvariant()
            $value = $line.Substring($separator + 1).Trim()
            $headers[$name] = $value
        }
    }

    $contentLength = 0
    if ($headers.ContainsKey('content-length')) {
        if (-not [int]::TryParse($headers['content-length'], [ref]$contentLength)) {
            throw 'Invalid Content-Length.'
        }
    }
    if ($contentLength -lt 0 -or $contentLength -gt 16384) { throw 'HTTP body too large.' }

    $bodyText = ''
    if ($contentLength -gt 0) {
        $bodyBytes = New-Object byte[] $contentLength
        $offset = 0
        while ($offset -lt $contentLength) {
            $read = $Stream.Read($bodyBytes, $offset, $contentLength - $offset)
            if ($read -le 0) { throw 'Incomplete HTTP request body.' }
            $offset += $read
        }
        $bodyText = [System.Text.Encoding]::UTF8.GetString($bodyBytes)
    }

    return [pscustomobject]@{
        Method = $requestParts[0].ToUpperInvariant()
        Path = $requestParts[1].Split('?')[0]
        Body = $bodyText
    }
}

function Send-HttpResponse([System.Net.Sockets.NetworkStream]$Stream, [int]$Status, [string]$Reason, [string]$Body) {
    $bodyBytes = [System.Text.Encoding]::UTF8.GetBytes($Body)
    $crlf = [string][char]13 + [string][char]10
    $headerText = "HTTP/1.1 $Status $Reason" + $crlf +
        "Content-Type: application/json; charset=utf-8" + $crlf +
        "Content-Length: $($bodyBytes.Length)" + $crlf +
        "Cache-Control: no-store" + $crlf +
        "Connection: close" + $crlf + $crlf
    $headerBytes = [System.Text.Encoding]::ASCII.GetBytes($headerText)
    $Stream.Write($headerBytes, 0, $headerBytes.Length)
    if ($bodyBytes.Length -gt 0) { $Stream.Write($bodyBytes, 0, $bodyBytes.Length) }
    $Stream.Flush()
}

function Get-SourceCatalog {
    $catalogScript = Join-Path $PSScriptRoot 'FUENTES.ps1'
    $catalogText = (& $catalogScript | Out-String).Trim()
    return ($catalogText | ConvertFrom-Json -ErrorAction Stop)
}

function Stop-SourceWorkerProcess([System.Diagnostics.Process]$Process) {
    if (-not $Process) { return }
    try {
        $Process.Refresh()
        if (-not $Process.HasExited) {
            $taskkill = Join-Path $env:SystemRoot 'System32\taskkill.exe'
            & $taskkill /PID $Process.Id /T /F | Out-Null
            $exited = $Process.WaitForExit(4000)
            if (-not $exited) {
                # Fall back to terminating the worker parent if taskkill could
                # not confirm that the complete process tree stopped.
                try { $Process.Kill() } catch { }
                try { $Process.WaitForExit(2000) | Out-Null } catch { }
            }
        }
    }
    catch {
        # Cleanup is best effort; the RTSP server remains loopback-only.
    }
    finally {
        # Every removed worker releases its native process handle.
        try { $Process.Dispose() } catch { }
    }
}

function Start-SourceProcess([string]$SourceId, [string]$CaptureProfile = 'balanced') {
    if ($SourceId -notmatch '^src-[0-9a-f]{20}$') {
        return @{ Status = 400; Reason = 'Bad Request'; Body = @{ ok = $false; error = 'invalid_source_id' } }
    }

    if ($activeStreams.ContainsKey($SourceId)) {
        $current = $activeStreams[$SourceId]
        $current.Process.Refresh()
        if (-not $current.Process.HasExited) {
            return @{ Status = 409; Reason = 'Conflict'; Body = @{ ok = $false; error = 'source_already_running'; sourceId = $SourceId } }
        }
        $activeStreams.Remove($SourceId)
        try { $current.Process.Dispose() } catch { }
    }

    $catalog = Get-SourceCatalog
    $source = @($catalog.sources | Where-Object { $_.id -eq $SourceId }) | Select-Object -First 1
    if (-not $source) {
        return @{ Status = 404; Reason = 'Not Found'; Body = @{ ok = $false; error = 'source_not_found' } }
    }

    try {
        $captureSettings = Resolve-MultiLikeSourceCaptureSettings -Source $source -CaptureProfile $CaptureProfile
    }
    catch {
        $errorCode = if ([string]$source.mediaType -eq 'video') { 'invalid_capture_profile' } else { 'unsupported_source_media_type' }
        return @{ Status = 400; Reason = 'Bad Request'; Body = @{ ok = $false; error = $errorCode } }
    }

    $workerScript = Join-Path $PSScriptRoot 'CAPTURA-FUENTE.ps1'
    $powershell = Join-Path $PSHOME 'powershell.exe'
    $logs = Join-Path $PSScriptRoot 'logs'
    New-Item -ItemType Directory -Force $logs | Out-Null
    $stdout = Join-Path $logs ("source-" + $SourceId + ".out.log")
    $stderr = Join-Path $logs ("source-" + $SourceId + ".err.log")
    $quote = [char]34
    $arguments = "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File $quote$workerScript$quote -SourceId $SourceId -Fps $($captureSettings.fps) -Height $($captureSettings.height) -VideoBitrateKbps $($captureSettings.videoBitrateKbps) -WindowCaptureBackend $WindowCaptureBackend"
    $useQsvVpp = (
        [string]$source.kind -eq 'window' -and
        $WindowCaptureBackend -eq 'wgc' -and
        [bool]$qsvVppStatus.available
    )
    if ($useQsvVpp) { $arguments += ' -UseQsvVpp' }

    $process = $null
    try {
        $process = Start-Process -FilePath $powershell -ArgumentList $arguments -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr

        # Wait for actual FFmpeg media output; a live worker alone is not a usable source.
        $ready = $false
        $startupDeadline = (Get-Date).AddSeconds(15)
        while ((Get-Date) -lt $startupDeadline) {
            $process.Refresh()
            if ($process.HasExited) { break }
            if (Test-Path -LiteralPath $stdout) {
                $progressLines = @(Get-Content -LiteralPath $stdout -Tail 80 -ErrorAction SilentlyContinue)
                if ([string]$source.mediaType -eq 'video') {
                    $ready = [bool]($progressLines | Where-Object { $_ -match '^frame=[1-9][0-9]*$' } | Select-Object -First 1)
                } else {
                    $ready = [bool]($progressLines | Where-Object { $_ -match '^progress=continue$' } | Select-Object -First 1)
                }
            }
            if ($ready) { break }
            Start-Sleep -Milliseconds 200
        }
        $process.Refresh()
        if ($process.HasExited) {
            $exitCode = $process.ExitCode
            $diagnostic = if (Test-Path -LiteralPath $stderr) { (Get-Content -LiteralPath $stderr -Tail 8 -ErrorAction SilentlyContinue) -join ' ' } else { '' }
            Stop-SourceWorkerProcess -Process $process
            return @{ Status = 422; Reason = 'Unprocessable Entity'; Body = @{ ok = $false; error = 'La captura terminó antes de generar medios. Revisa ' + [IO.Path]::GetFileName($stderr) + '. ' + $diagnostic; exitCode = $exitCode; log = [IO.Path]::GetFileName($stderr) } }
        }
        if (-not $ready) {
            Stop-SourceWorkerProcess -Process $process
            $diagnostic = if (Test-Path -LiteralPath $stderr) { (Get-Content -LiteralPath $stderr -Tail 8 -ErrorAction SilentlyContinue) -join ' ' } else { '' }
            return @{ Status = 422; Reason = 'Unprocessable Entity'; Body = @{ ok = $false; error = 'La fuente no entregó fotogramas o audio en 15 segundos. Comprueba que la ventana no esté minimizada y que el juego esté en modo ventana sin bordes. ' + $diagnostic; log = [IO.Path]::GetFileName($stderr) } }
        }

        $activeStreams[$SourceId] = [pscustomobject]@{
            SourceId = $SourceId
            Kind = [string]$source.kind
            DisplayName = [string]$source.displayName
            CaptureProfile = [string]$captureSettings.id
            CaptureFps = [int]$captureSettings.fps
            CaptureHeight = [int]$captureSettings.height
            CaptureVideoBitrateKbps = [int]$captureSettings.videoBitrateKbps
            CaptureBackend = if ([string]$source.kind -eq 'window') { $WindowCaptureBackend } else { [string]$source.backend }
            ProcessingBackend = if ($useQsvVpp) { 'qsv-vpp' } elseif ([string]$source.kind -eq 'window' -and $WindowCaptureBackend -eq 'wgc') { 'compatible-fallback' } else { 'default' }
            Process = $process
            ProgressLogPath = $stdout
            DiagnosticsLogPath = $stderr
            StartedAtUtc = (Get-Date).ToUniversalTime().ToString('o')
            StreamUrl = 'rtsp://127.0.0.1:8554/' + $SourceId
        }
        return @{ Status = 202; Reason = 'Accepted'; Body = @{ ok = $true; sourceId = $SourceId; state = 'starting'; streamUrl = $activeStreams[$SourceId].StreamUrl; captureProfile = $activeStreams[$SourceId].CaptureProfile } }
    }
    catch {
        if ($process) {
            Stop-SourceWorkerProcess -Process $process
        }
        return @{ Status = 500; Reason = 'Internal Server Error'; Body = @{ ok = $false; error = 'capture_start_failed' } }
    }
}

function Stop-SourceProcess([string]$SourceId) {
    if ($SourceId -notmatch '^src-[0-9a-f]{20}$') {
        return @{ Status = 400; Reason = 'Bad Request'; Body = @{ ok = $false; error = 'invalid_source_id' } }
    }
    if (-not $activeStreams.ContainsKey($SourceId)) {
        return @{ Status = 404; Reason = 'Not Found'; Body = @{ ok = $false; error = 'source_not_running' } }
    }

    $entry = $activeStreams[$SourceId]
    Stop-SourceWorkerProcess -Process $entry.Process
    $activeStreams.Remove($SourceId)
    return @{ Status = 200; Reason = 'OK'; Body = @{ ok = $true; sourceId = $SourceId; state = 'stopped' } }
}

function Get-SourceProgress([object]$Entry) {
    $path = [string]$Entry.ProgressLogPath
    if ([string]::IsNullOrWhiteSpace($path) -or -not (Test-Path -LiteralPath $path)) {
        return $null
    }

    try {
        $file = Get-Item -LiteralPath $path -ErrorAction Stop
        $age = [int][math]::Floor(((Get-Date).ToUniversalTime() - $file.LastWriteTimeUtc).TotalSeconds)
        $age = [math]::Max(0, [math]::Min(86400, $age))
        $tail = @(Get-Content -LiteralPath $path -Tail 40 -ErrorAction Stop)
        $captureAge = 86400
        $captureLines = @()
        $diagnosticsPath = [string]$Entry.DiagnosticsLogPath
        if (-not [string]::IsNullOrWhiteSpace($diagnosticsPath) -and
            (Test-Path -LiteralPath $diagnosticsPath)) {
            $diagnosticsFile = Get-Item -LiteralPath $diagnosticsPath -ErrorAction Stop
            $captureAge = [int][math]::Floor(
                ((Get-Date).ToUniversalTime() - $diagnosticsFile.LastWriteTimeUtc).TotalSeconds
            )
            $captureAge = [math]::Max(0, [math]::Min(86400, $captureAge))
            $diagnosticTail = @(Get-Content -LiteralPath $diagnosticsPath -Tail 40 -ErrorAction Stop)
            $captureLines = @(
                $diagnosticTail |
                    Where-Object { $_ -match '^\s*(captured_fps|readback_drops)=' } |
                    Select-Object -Last 2
            )
        }
        $progressParameters = @{
            Lines = @($tail + $captureLines)
            AgeSeconds = $age
            CaptureAgeSeconds = $captureAge
        }
        return ConvertFrom-MultiLikeFfmpegProgress @progressParameters
    }
    catch {
        return $null
    }
}

function Get-MediaMtxPathHealth([string]$SourceId) {
    $result = [ordered]@{
        checked = $false
        ready = $false
        readerCount = 0
        tracks = @()
        bytesReceived = 0L
        error = $null
    }
    try {
        if ($SourceId -notmatch '^src-[0-9a-f]{20}$') {
            $result.error = 'invalid_source_id'
            return [pscustomobject]$result
        }
        $uri = 'http://127.0.0.1:9997/v3/paths/get/' + [Uri]::EscapeDataString($SourceId)
        $request = [System.Net.HttpWebRequest]::Create($uri)
        $request.Method = 'GET'
        $request.Timeout = 650
        $request.ReadWriteTimeout = 650
        $request.Proxy = $null
        $response = $request.GetResponse()
        try {
            $reader = New-Object System.IO.StreamReader($response.GetResponseStream())
            try { $payload = $reader.ReadToEnd() } finally { $reader.Dispose() }
        }
        finally { $response.Dispose() }

        $path = $payload | ConvertFrom-Json -ErrorAction Stop
        $result.checked = $true
        $result.ready = [bool]$path.ready
        $result.readerCount = @($path.readers).Count
        $result.tracks = @($path.tracks | ForEach-Object { [string]$_ })
        $result.bytesReceived = [long]$path.bytesReceived
        return [pscustomobject]$result
    }
    catch [System.Net.WebException] {
        $webError = $_.Exception
        if ($webError.Response -and [int]$webError.Response.StatusCode -eq 404) {
            $result.checked = $true
            $result.error = 'path_not_ready'
        }
        else {
            $result.error = 'api_unavailable'
        }
        if ($webError.Response) { $webError.Response.Dispose() }
        return [pscustomobject]$result
    }
    catch {
        $result.error = 'invalid_api_response'
        return [pscustomobject]$result
    }
}

function Get-ActiveStreams {
    $items = New-Object 'System.Collections.Generic.List[object]'
    foreach ($sourceId in @($activeStreams.Keys)) {
        $entry = $activeStreams[$sourceId]
        $entry.Process.Refresh()
        $progress = Get-SourceProgress -Entry $entry
        $hasFreshOutput = $progress -and $progress.ageSeconds -le 8 -and (
            $entry.Kind -notin @('window','camera') -or
            ($null -ne $progress.frame -and $progress.frame -gt 0)
        )
        $startedAt = [DateTime]::MinValue
        $startedAtValid = [DateTime]::TryParse(
            [string]$entry.StartedAtUtc,
            [System.Globalization.CultureInfo]::InvariantCulture,
            [System.Globalization.DateTimeStyles]::AssumeUniversal,
            [ref]$startedAt
        )
        $startupAgeSeconds = if ($startedAtValid) {
            [math]::Max(0, ((Get-Date).ToUniversalTime() - $startedAt.ToUniversalTime()).TotalSeconds)
        } else {
            86400
        }
        # A live FFmpeg worker is not enough: report the publisher, server path,
        # USB RTSP reader and rendered Android frame as distinct stages.
        $state = Get-MultiLikeSourceState -ProcessExited $entry.Process.HasExited -HasFreshOutput ([bool]$hasFreshOutput) -StartupAgeSeconds ([int][math]::Floor($startupAgeSeconds))
        $mediaServer = Get-MediaMtxPathHealth -SourceId $entry.SourceId
        $exitCode = $null
        if ($entry.Process.HasExited) { $exitCode = $entry.Process.ExitCode }
        $items.Add([ordered]@{
            sourceId = $entry.SourceId
            kind = $entry.Kind
            displayName = $entry.DisplayName
            captureProfile = $entry.CaptureProfile
            captureFps = $entry.CaptureFps
            captureHeight = $entry.CaptureHeight
            captureVideoBitrateKbps = $entry.CaptureVideoBitrateKbps
            captureBackend = $entry.CaptureBackend
            captureProcessing = $entry.ProcessingBackend
            state = $state
            processId = $entry.Process.Id
            exitCode = $exitCode
            startedAtUtc = $entry.StartedAtUtc
            streamUrl = $entry.StreamUrl
            progress = $progress
            mediaServerChecked = [bool]$mediaServer.checked
            mediaServerReady = [bool]$mediaServer.ready
            mediaServerReaderCount = [int]$mediaServer.readerCount
            mediaServerTracks = @($mediaServer.tracks)
            mediaServerBytesReceived = [long]$mediaServer.bytesReceived
            mediaServerError = $mediaServer.error
        })
    }
    return @{ schemaVersion = 1; streams = $items.ToArray() }
}

$listener.Start()
Write-Output "MultiLike local agent listening on 127.0.0.1:$Port"

try {
    while ($true) {
        $client = $listener.AcceptTcpClient()
        try {
            $client.ReceiveTimeout = 4000
            $client.SendTimeout = 4000
            $stream = $client.GetStream()
            $request = Read-HttpRequest -Stream $stream
            if (-not $request) { continue }

            $status = 200
            $reason = 'OK'
            $response = @{ ok = $false; error = 'not_found' }

            if ($request.Method -eq 'GET' -and $request.Path -eq '/v1/health') {
                $response = @{ ok = $true; agent = 'multilike-windows'; apiVersion = 2; transport = 'adb-reverse-loopback'; videoEncoder = $videoEncoderStatus; videoProcessing = $qsvVppStatus; windowCaptureBackend = $WindowCaptureBackend }
            }
            elseif ($request.Method -eq 'GET' -and $request.Path -eq '/v1/sources') {
                try {
                    $response = Get-SourceCatalog
                }
                catch {
                    $status = 500
                    $reason = 'Internal Server Error'
                    $response = @{ ok = $false; error = 'source_catalog_unavailable' }
                }
            }
            elseif ($request.Method -eq 'GET' -and $request.Path -eq '/v1/streams') {
                $response = Get-ActiveStreams
            }
            elseif ($request.Method -eq 'POST' -and ($request.Path -eq '/v1/source/start' -or $request.Path -eq '/v1/source/stop')) {
                try {
                    $payload = $request.Body | ConvertFrom-Json -ErrorAction Stop
                    $sourceId = [string]$payload.sourceId
                    if ($request.Path -eq '/v1/source/start') {
                        $captureProfile = if ($null -ne $payload.captureProfile) { [string]$payload.captureProfile } else { 'balanced' }
                        $result = Start-SourceProcess -SourceId $sourceId -CaptureProfile $captureProfile
                    }
                    else {
                        $result = Stop-SourceProcess -SourceId $sourceId
                    }
                    $status = $result.Status
                    $reason = $result.Reason
                    $response = $result.Body
                }
                catch {
                    $status = 400
                    $reason = 'Bad Request'
                    $response = @{ ok = $false; error = 'invalid_request_body' }
                }
            }
            else {
                $status = if ($request.Method -eq 'GET' -or $request.Method -eq 'POST') { 404 } else { 405 }
                $reason = if ($status -eq 404) { 'Not Found' } else { 'Method Not Allowed' }
            }

            $json = ConvertTo-Json -InputObject $response -Depth 8 -Compress
            Send-HttpResponse -Stream $stream -Status $status -Reason $reason -Body $json
        }
        catch {
            # A malformed or disconnected client does not stop the local agent.
        }
        finally {
            if ($client) { $client.Close() }
        }
    }
}
finally {
    foreach ($sourceId in @($activeStreams.Keys)) {
        Stop-SourceWorkerProcess -Process $activeStreams[$sourceId].Process
    }
    $listener.Stop()
}
) {
            $result.error = 'invalid_source_id'
            return [pscustomobject]$result
        }
        $uri = 'http://127.0.0.1:9997/v3/paths/get/' + [Uri]::EscapeDataString($SourceId)
        $request = [System.Net.HttpWebRequest]::Create($uri)
        $request.Method = 'GET'
        $request.Timeout = 650
        $request.ReadWriteTimeout = 650
        $request.Proxy = $null
        $response = $request.GetResponse()
        try {
            $reader = New-Object System.IO.StreamReader($response.GetResponseStream())
            try { $payload = $reader.ReadToEnd() } finally { $reader.Dispose() }
        }
        finally { $response.Dispose() }

        $path = $payload | ConvertFrom-Json -ErrorAction Stop
        $result.checked = $true
        $result.ready = [bool]$path.ready
        $result.readerCount = @($path.readers).Count
        $result.tracks = @($path.tracks | ForEach-Object { [string]$_ })
        $result.bytesReceived = [long]$path.bytesReceived
        return [pscustomobject]$result
    }
    catch [System.Net.WebException] {
        $webError = $_.Exception
        if ($webError.Response -and [int]$webError.Response.StatusCode -eq 404) {
            $result.checked = $true
            $result.error = 'path_not_ready'
        }
        else {
            $result.error = 'api_unavailable'
        }
        if ($webError.Response) { $webError.Response.Dispose() }
        return [pscustomobject]$result
    }
    catch {
        $result.error = 'invalid_api_response'
        return [pscustomobject]$result
    }
}

function Get-ActiveStreams {
    $items = New-Object 'System.Collections.Generic.List[object]'
    foreach ($sourceId in @($activeStreams.Keys)) {
        $entry = $activeStreams[$sourceId]
        $entry.Process.Refresh()
        $progress = Get-SourceProgress -Entry $entry
        $hasFreshOutput = $progress -and $progress.ageSeconds -le 8 -and (
            $entry.Kind -notin @('window','camera') -or
            ($null -ne $progress.frame -and $progress.frame -gt 0)
        )
        $startedAt = [DateTime]::MinValue
        $startedAtValid = [DateTime]::TryParse(
            [string]$entry.StartedAtUtc,
            [System.Globalization.CultureInfo]::InvariantCulture,
            [System.Globalization.DateTimeStyles]::AssumeUniversal,
            [ref]$startedAt
        )
        $startupAgeSeconds = if ($startedAtValid) {
            [math]::Max(0, ((Get-Date).ToUniversalTime() - $startedAt.ToUniversalTime()).TotalSeconds)
        } else {
            86400
        }
        # Keep a live but silent worker controllable: "starting" is temporary,
        # while "stalled" means its process survived but media progress went stale.
        $state = Get-MultiLikeSourceState -ProcessExited $entry.Process.HasExited -HasFreshOutput ([bool]$hasFreshOutput) -StartupAgeSeconds ([int][math]::Floor($startupAgeSeconds))
        $exitCode = $null
        if ($entry.Process.HasExited) { $exitCode = $entry.Process.ExitCode }
        $items.Add([ordered]@{
            sourceId = $entry.SourceId
            kind = $entry.Kind
            displayName = $entry.DisplayName
            captureProfile = $entry.CaptureProfile
            captureFps = $entry.CaptureFps
            captureHeight = $entry.CaptureHeight
            captureVideoBitrateKbps = $entry.CaptureVideoBitrateKbps
            captureBackend = $entry.CaptureBackend
            captureProcessing = $entry.ProcessingBackend
            state = $state
            processId = $entry.Process.Id
            exitCode = $exitCode
            startedAtUtc = $entry.StartedAtUtc
            streamUrl = $entry.StreamUrl
            progress = $progress
        })
    }
    return @{ schemaVersion = 1; streams = $items.ToArray() }
}

$listener.Start()
Write-Output "MultiLike local agent listening on 127.0.0.1:$Port"

try {
    while ($true) {
        $client = $listener.AcceptTcpClient()
        try {
            $client.ReceiveTimeout = 4000
            $client.SendTimeout = 4000
            $stream = $client.GetStream()
            $request = Read-HttpRequest -Stream $stream
            if (-not $request) { continue }

            $status = 200
            $reason = 'OK'
            $response = @{ ok = $false; error = 'not_found' }

            if ($request.Method -eq 'GET' -and $request.Path -eq '/v1/health') {
                $response = @{ ok = $true; agent = 'multilike-windows'; apiVersion = 2; transport = 'adb-reverse-loopback'; videoEncoder = $videoEncoderStatus; videoProcessing = $qsvVppStatus; windowCaptureBackend = $WindowCaptureBackend }
            }
            elseif ($request.Method -eq 'GET' -and $request.Path -eq '/v1/sources') {
                try {
                    $response = Get-SourceCatalog
                }
                catch {
                    $status = 500
                    $reason = 'Internal Server Error'
                    $response = @{ ok = $false; error = 'source_catalog_unavailable' }
                }
            }
            elseif ($request.Method -eq 'GET' -and $request.Path -eq '/v1/streams') {
                $response = Get-ActiveStreams
            }
            elseif ($request.Method -eq 'POST' -and ($request.Path -eq '/v1/source/start' -or $request.Path -eq '/v1/source/stop')) {
                try {
                    $payload = $request.Body | ConvertFrom-Json -ErrorAction Stop
                    $sourceId = [string]$payload.sourceId
                    if ($request.Path -eq '/v1/source/start') {
                        $captureProfile = if ($null -ne $payload.captureProfile) { [string]$payload.captureProfile } else { 'balanced' }
                        $result = Start-SourceProcess -SourceId $sourceId -CaptureProfile $captureProfile
                    }
                    else {
                        $result = Stop-SourceProcess -SourceId $sourceId
                    }
                    $status = $result.Status
                    $reason = $result.Reason
                    $response = $result.Body
                }
                catch {
                    $status = 400
                    $reason = 'Bad Request'
                    $response = @{ ok = $false; error = 'invalid_request_body' }
                }
            }
            else {
                $status = if ($request.Method -eq 'GET' -or $request.Method -eq 'POST') { 404 } else { 405 }
                $reason = if ($status -eq 404) { 'Not Found' } else { 'Method Not Allowed' }
            }

            $json = ConvertTo-Json -InputObject $response -Depth 8 -Compress
            Send-HttpResponse -Stream $stream -Status $status -Reason $reason -Body $json
        }
        catch {
            # A malformed or disconnected client does not stop the local agent.
        }
        finally {
            if ($client) { $client.Close() }
        }
    }
}
finally {
    foreach ($sourceId in @($activeStreams.Keys)) {
        Stop-SourceWorkerProcess -Process $activeStreams[$sourceId].Process
    }
    $listener.Stop()
}
