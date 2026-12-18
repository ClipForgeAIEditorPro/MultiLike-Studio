# Windows PowerShell 5.1. Enumerate real sources for the future editor.
$ErrorActionPreference='Stop'
$windows=@(Get-Process | Where-Object { $_.MainWindowHandle -ne 0 -and $_.MainWindowTitle } | ForEach-Object {
 [ordered]@{kind='window';pid=$_.Id;handle=$_.MainWindowHandle.ToInt64().ToString();title=$_.MainWindowTitle;process=$_.ProcessName}
})
$ff=Join-Path $PSScriptRoot 'tools\ffmpeg.exe'
if(-not (Test-Path $ff)){
 $cmd=Get-Command ffmpeg.exe -ErrorAction SilentlyContinue
 if($cmd){$ff=$cmd.Source}else{$ff=$null}
}
$audio=@()
$audioProbe='unavailable'
if($ff){
 $ErrorActionPreference='Continue'
 $lines=@(& $ff -hide_banner -list_devices true -f dshow -i dummy 2>&1 | ForEach-Object {$_.ToString()})
 $ErrorActionPreference='Stop'
 foreach($line in $lines){
  if($line -match '"([^"]+)"\s*\(audio\)'){
   $audio+= [ordered]@{kind='audio';backend='dshow';name=$Matches[1]}
  }
 }
 $audioProbe=if($audio.Count -gt 0){'sources_found'}else{'no_sources_detected'}
}
[ordered]@{schema=1;windows=$windows;audio=$audio;audio_probe=$audioProbe} | ConvertTo-Json -Depth 5
