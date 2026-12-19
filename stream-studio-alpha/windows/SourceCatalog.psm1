Set-StrictMode -Version 2.0

function Get-MultiLikeStableSourceId {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Identity)

    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($Identity)
        $hash = $sha.ComputeHash($bytes)
        $hex = ([System.BitConverter]::ToString($hash)).Replace('-', '').ToLowerInvariant()
        return "src-$($hex.Substring(0,20))"
    }
    finally {
        $sha.Dispose()
    }
}

function ConvertFrom-MultiLikeDshowListing {
    [CmdletBinding()]
    param([AllowEmptyCollection()][string[]]$Lines = @())

    $sources = New-Object 'System.Collections.Generic.List[object]'
    $seen = @{}
    $currentKind = $null

    foreach ($line in $Lines) {
        if ($line -match 'DirectShow\s+video\s+devices') {
            $currentKind = 'camera'
            continue
        }
        if ($line -match 'DirectShow\s+audio\s+devices') {
            $currentKind = 'microphone'
            continue
        }

        $deviceName = $null
        $kind = $currentKind

        if ($line -match '"(?<name>[^"]+)"\s+\((?<type>video|audio)\)') {
            $deviceName = $Matches['name'].Trim()
            if ($Matches['type'] -eq 'video') {
                $kind = 'camera'
            }
            else {
                $kind = 'microphone'
            }
        }
        elseif ($currentKind -and $line -notmatch 'Alternative name') {
            $firstQuote = $line.IndexOf('"')
            $lastQuote = $line.LastIndexOf('"')
            if ($firstQuote -ge 0 -and $lastQuote -gt $firstQuote) {
                $deviceName = $line.Substring($firstQuote + 1, $lastQuote - $firstQuote - 1).Trim()
            }
        }

        if ([string]::IsNullOrWhiteSpace($deviceName) -or -not $kind) { continue }

        if ($kind -eq 'camera') {
            $mediaType = 'video'
            $displayPrefix = 'Cámara'
        }
        else {
            $mediaType = 'audio'
            $displayPrefix = 'Micrófono'
        }

        $identity = "$kind|dshow|$deviceName"
        if ($seen.ContainsKey($identity)) { continue }
        $seen[$identity] = $true

        $sourceId = Get-MultiLikeStableSourceId -Identity $identity
        $sources.Add([ordered]@{
            id = $sourceId
            kind = $kind
            mediaType = $mediaType
            displayName = "$displayPrefix · $deviceName"
            deviceName = $deviceName
            backend = 'dshow'
            availability = 'detected'
        })
    }

    return $sources.ToArray()
}

Export-ModuleMember -Function Get-MultiLikeStableSourceId, ConvertFrom-MultiLikeDshowListing
