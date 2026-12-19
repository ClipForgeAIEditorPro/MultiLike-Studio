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

    foreach ($line in $Lines) {
        if ($line -match '"(?<name>[^"]+)"\s*\((?<type>video|audio)\)') {
            $deviceName = $Matches['name'].Trim()
            $deviceType = $Matches['type'].ToLowerInvariant()
            if ([string]::IsNullOrWhiteSpace($deviceName)) { continue }

            if ($deviceType -eq 'video') {
                $kind = 'camera'
                $mediaType = 'video'
                $displayPrefix = 'Cámara'
            }
            else {
                $kind = 'microphone'
                $mediaType = 'audio'
                $displayPrefix = 'Micrófono'
            }

            $identity = "$kind|dshow|$deviceName"
            if ($seen.ContainsKey($identity)) { continue }
            $seen[$identity] = $true

            $sources.Add([ordered]@{
                id = Get-MultiLikeStableSourceId -Identity $identity
                kind = $kind
                mediaType = $mediaType
                displayName = "$displayPrefix · $deviceName"
                deviceName = $deviceName
                backend = 'dshow'
                availability = 'detected'
            })
        }
    }

    return $sources.ToArray()
}

Export-ModuleMember -Function Get-MultiLikeStableSourceId, ConvertFrom-MultiLikeDshowListing
