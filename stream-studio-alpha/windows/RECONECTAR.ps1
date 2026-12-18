# Windows PowerShell 5.1. Opt-in supervisor for the existing capture engine.
param(
 [ValidateSet('dup','gdi','test')][string]$Capture='dup',
 [ValidateSet(30,60)][int]$Fps=30,
 [ValidateSet(720,1080)][int]$Height=720,
 [ValidateRange(0,7)][int]$Monitor=0,
 [string]$AudioDevice='',
 [switch]$SystemAudio,
 [string]$WindowTitle='',
 [ValidateRange(0,20000)][int]$BitrateKbps=0,
 [switch]$Software,
 [switch]$GpuDirect,
 [ValidateRange(0,20)][int]$MaxRetries=5
)
$ErrorActionPreference='Stop'
$adb=Join-Path $PSScriptRoot 'tools\adb.exe'
if(-not (Test-Path $adb)){
 $cmd=Get-Command adb.exe -ErrorAction Stop
 $adb=$cmd.Source
}
if($GpuDirect -and ($Software -or $Capture -ne 'dup')){throw 'GpuDirect requiere dup y QSV.'}
if($WindowTitle -and $Capture -ne 'gdi'){throw 'WindowTitle requiere gdi.'}
if($BitrateKbps -gt 0 -and $BitrateKbps -lt 1000){throw 'Bitrate minimo 1000 kbps.'}
$opts=@{Capture=$Capture;Fps=$Fps;Height=$Height;Monitor=$Monitor;AudioDevice=$AudioDevice;SystemAudio=$SystemAudio;Software=$Software;GpuDirect=$GpuDirect;WindowTitle=$WindowTitle}
if($BitrateKbps -gt 0){$opts.BitrateKbps=$BitrateKbps}
for($attempt=0;$attempt -le $MaxRetries;$attempt++){
 if($attempt -gt 0){
  $delay=[int][Math]::Min(30,[Math]::Pow(2,$attempt))
  Write-Host "Reintento $attempt/$MaxRetries en $delay segundos. Ctrl+C para cancelar."
  Start-Sleep -Seconds $delay
 }
 $ErrorActionPreference='Continue'
 $state=& $adb get-state 2>$null
 $adbExit=$LASTEXITCODE
 $ErrorActionPreference='Stop'
 if($adbExit -ne 0 -or "$state".Trim() -ne 'device'){
  Write-Warning 'USB no disponible o no autorizado.'
  continue
 }
 try {
  & (Join-Path $PSScriptRoot 'start.ps1') @opts
  Write-Host 'Captura finalizada normalmente.'
  exit 0
 } catch {
  Write-Warning $_.Exception.Message
 }
}
throw 'Se agotaron los reintentos. Revisa USB y windows/logs.'
