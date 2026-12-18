# PowerShell 5.1; read-only preflight, no installation or tunnel changes.
$ErrorActionPreference = 'Stop'
function Resolve-Tool([string]$Name) {
    $local = Join-Path $PSScriptRoot "tools\$Name.exe"
    if (Test-Path $local) { return $local }
    $cmd = Get-Command "$Name.exe" -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}
function Invoke-Probe([string]$Exe, [string[]]$Arguments) {
    if (-not $Exe) { return @{ ok = $false; output = 'Tool missing' } }
    $ErrorActionPreference = 'Continue'
    $lines = & $Exe @Arguments 2>&1 | ForEach-Object { $_.ToString() }
    return @{ ok = ($LASTEXITCODE -eq 0); output = ($lines -join "`n") }
}
$ff = Resolve-Tool 'ffmpeg'
$adb = Resolve-Tool 'adb'
$mtx = Resolve-Tool 'mediamtx'
$filters = Invoke-Probe $ff @('-hide_banner','-filters')
$encoders = Invoke-Probe $ff @('-hide_banner','-encoders')
$qsv = Invoke-Probe $ff @('-hide_banner','-loglevel','error','-f','lavfi','-i','testsrc2=size=1280x720:rate=30','-frames:v','30','-vf','format=nv12','-c:v','h264_qsv','-f','null','-')
$state = Invoke-Probe $adb @('get-state')
$report = [ordered]@{
    timestamp = (Get-Date).ToString('o')
    ffmpeg = [bool]$ff
    mediamtx = [bool]$mtx
    adb = [bool]$adb
    system_audio_helper = (Test-Path (Join-Path $PSScriptRoot 'tools\multilike-audio.exe'))
    usb_ready = ($state.ok -and $state.output.Trim() -eq 'device')
    desktop_duplication_available = ($filters.ok -and $filters.output -match '\bddagrab\b')
    qsv_listed = ($encoders.ok -and $encoders.output -match '\bh264_qsv\b')
    qsv_encode_test = $qsv.ok
    qsv_error = $(if (-not $qsv.ok) { $qsv.output } else { '' })
    graphics = @(Get-CimInstance Win32_VideoController | Select-Object Name,DriverVersion)
}
$dir = Join-Path $PSScriptRoot 'logs'
New-Item -ItemType Directory -Force $dir | Out-Null
$json = $report | ConvertTo-Json -Depth 5
$json | Set-Content -Encoding UTF8 (Join-Path $dir 'preflight.json')
$json
if (-not ($report.ffmpeg -and $report.mediamtx -and $report.usb_ready)) { exit 1 }
