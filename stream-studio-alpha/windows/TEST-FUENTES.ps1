# PowerShell 5.1. Deterministic tests for the source catalog parser.
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'SourceCatalog.psm1') -Force

$fixture = @(
    '[dshow @ 000001] "Integrated Camera" (video)',
    '[dshow @ 000001] "Microphone Array (Realtek)" (audio)',
    '[dshow @ 000001] "USB Microphone" (audio)',
    '[dshow @ 000001] "Integrated Camera" (video)',
    '[dshow @ 000001] Alternative name "@device_pnp_\\?\usb#camera"',
    '  "Secondary Webcam" (video)'
)

$sources = @(ConvertFrom-MultiLikeDshowListing -Lines $fixture)
if ($sources.Count -ne 4) {
    throw "Expected 4 unique DirectShow sources; received $($sources.Count)."
}

$camera = $sources | Where-Object { $_.kind -eq 'camera' -and $_.deviceName -eq 'Integrated Camera' }
$mic = $sources | Where-Object { $_.kind -eq 'microphone' -and $_.deviceName -eq 'Microphone Array (Realtek)' }
if (-not $camera) { throw 'Camera source was not identified.' }
if (-not $mic) { throw 'Microphone source was not identified.' }
if ($camera.mediaType -ne 'video' -or $mic.mediaType -ne 'audio') {
    throw 'A source was assigned the wrong media type.'
}

$id1 = Get-MultiLikeStableSourceId -Identity 'camera|dshow|Integrated Camera'
$id2 = Get-MultiLikeStableSourceId -Identity 'camera|dshow|Integrated Camera'
$id3 = Get-MultiLikeStableSourceId -Identity 'microphone|dshow|Integrated Camera'
if ($id1 -ne $id2) { throw 'Stable source IDs are not deterministic.' }
if ($id1 -eq $id3) { throw 'Different source kinds must not share an ID.' }
if ($id1 -notmatch '^src-[0-9a-f]{20}$') { throw "Unexpected source ID format: $id1" }

Write-Host 'Source catalog tests passed.'
