# PowerShell 5.1. Loopback-only control API. USB ADB reverse is the only supported client path in this iteration.
param([ValidateRange(1024,65535)][int]$Port = 8766)
$ErrorActionPreference = 'Stop'

$listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $Port)
$listener.Start()
Write-Output "MultiLike local agent listening on 127.0.0.1:$Port"

try {
    while ($true) {
        $client = $listener.AcceptTcpClient()
        try {
            $client.ReceiveTimeout = 4000
            $client.SendTimeout = 4000
            $stream = $client.GetStream()
            $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::ASCII, $false, 1024, $true)
            $requestLine = $reader.ReadLine()
            while ($null -ne ($header = $reader.ReadLine()) -and $header -ne '') { }

            $method = ''
            $path = ''
            if (-not [string]::IsNullOrWhiteSpace($requestLine)) {
                $parts = $requestLine.Split(' ')
                if ($parts.Length -ge 2) {
                    $method = $parts[0].ToUpperInvariant()
                    $path = $parts[1].Split('?')[0]
                }
            }

            $status = 200
            $reason = 'OK'
            $body = ''
            if ($method -ne 'GET') {
                $status = 405
                $reason = 'Method Not Allowed'
                $body = '{"error":"method_not_allowed"}'
            }
            elseif ($path -eq '/v1/health') {
                $body = '{"ok":true,"agent":"multilike-windows","apiVersion":1,"transport":"adb-reverse-loopback"}'
            }
            elseif ($path -eq '/v1/sources') {
                try {
                    $catalogScript = Join-Path $PSScriptRoot 'FUENTES.ps1'
                    $catalogText = (& $catalogScript | Out-String).Trim()
                    $catalogObject = $catalogText | ConvertFrom-Json -ErrorAction Stop
                    $body = ConvertTo-Json -InputObject $catalogObject -Depth 7 -Compress
                }
                catch {
                    $status = 500
                    $reason = 'Internal Server Error'
                    $body = '{"error":"source_catalog_unavailable"}'
                }
            }
            else {
                $status = 404
                $reason = 'Not Found'
                $body = '{"error":"not_found"}'
            }

            $bodyBytes = [System.Text.Encoding]::UTF8.GetBytes($body)
            $crlf = [string][char]13 + [string][char]10
            $headerText = "HTTP/1.1 $status $reason" + $crlf +
                "Content-Type: application/json; charset=utf-8" + $crlf +
                "Content-Length: $($bodyBytes.Length)" + $crlf +
                "Cache-Control: no-store" + $crlf +
                "Connection: close" + $crlf + $crlf
            $headerBytes = [System.Text.Encoding]::ASCII.GetBytes($headerText)
            $stream.Write($headerBytes, 0, $headerBytes.Length)
            if ($bodyBytes.Length -gt 0) {
                $stream.Write($bodyBytes, 0, $bodyBytes.Length)
            }
            $stream.Flush()
        }
        catch {
            # A disconnected client must not take down the source agent.
        }
        finally {
            if ($client) { $client.Close() }
        }
    }
}
finally {
    $listener.Stop()
}
