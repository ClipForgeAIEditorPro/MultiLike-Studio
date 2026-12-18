# Windows PowerShell 5.1+. Run from a normal user account.
param([ValidateSet('dup','gdi','test')][string]$Capture='dup', [ValidateSet(30,60)][int]$Fps=30, [ValidateSet(720,1080)][int]$Height=720, [ValidateRange(0,7)][int]$Monitor=0, [string]$AudioDevice='', [switch]$Software, [switch]$GpuDirect, [string]$WindowTitle='', [ValidateRange(1000,20000)][int]$BitrateKbps=0)
$ErrorActionPreference='Stop'
$root=$PSScriptRoot
if($WindowTitle -and $Capture -ne 'gdi'){throw 'WindowTitle requiere captura gdi.'}
if($GpuDirect -and ($Capture -ne 'dup' -or $Software)){throw 'GpuDirect requiere captura dup y codificador QSV.'}
function Find-Tool([string]$name) {
  $local=Join-Path $root "tools\$name.exe"
  if(Test-Path $local){return $local}
  $cmd=Get-Command "$name.exe" -ErrorAction SilentlyContinue
  if($cmd){return $cmd.Source}
  throw "Falta $name.exe. Colocalo en windows\tools o en PATH."
}
$ff=Find-Tool ffmpeg; $mtx=Find-Tool mediamtx; $adb=Find-Tool adb
$logs=Join-Path $root 'logs'; New-Item -ItemType Directory -Force $logs | Out-Null
& $adb get-state
if($LASTEXITCODE -ne 0){throw 'Conecta un solo telefono, activa depuracion USB y acepta la autorizacion.'}
& $adb reverse tcp:8554 tcp:8554
if($LASTEXITCODE -ne 0){throw 'No se pudo crear el tunel USB.'}
$server=$null
try {
  $cfg=Join-Path $root 'mediamtx.yml'
  $server=Start-Process -FilePath $mtx -ArgumentList ('"'+$cfg+'"') -PassThru -NoNewWindow -RedirectStandardOutput (Join-Path $logs 'server.log') -RedirectStandardError (Join-Path $logs 'server-error.log')
  Start-Sleep -Seconds 2
  if($server.HasExited){throw 'MediaMTX no pudo arrancar. Revisa logs/server-error.log y server.log.'}
  $width=if($Height -eq 720){1280}else{1920}
  $bitrate=if($Height -eq 720){'3500k'}else{'6000k'}
  if($BitrateKbps -gt 0){$bitrate="${BitrateKbps}k"}
  $a=@('-hide_banner','-loglevel','info')
  if($Capture -eq 'dup'){
    # Desktop Duplication; provisional copy to CPU for format conversion.
    $a+=@('-f','lavfi','-i',"ddagrab=output_idx=${Monitor}:framerate=${Fps}:draw_mouse=1")
    $filter="hwdownload,format=bgra,scale=${width}:${Height}:force_original_aspect_ratio=decrease:force_divisible_by=2,pad=${width}:${Height}:(ow-iw)/2:(oh-ih)/2,setsar=1,format=nv12"
    if($GpuDirect){
      # Experimental: keep desktop frames on GPU, derive QSV device from D3D11.
      # Preserve the original CPU conversion path as the default.
      $filter="hwmap=derive_device=qsv,vpp_qsv=w=${width}:h=${Height}:format=nv12"
    }
  } elseif($Capture -eq 'gdi'){
    if($Monitor -ne 0){throw 'GDI captura el escritorio virtual; usa dup para seleccionar un monitor.'}
    $target=if($WindowTitle){"title=$WindowTitle"}else{'desktop'}
    $a+=@('-f','gdigrab','-framerate',"$Fps",'-i',$target)
    $filter="scale=${width}:${Height}:force_original_aspect_ratio=decrease:force_divisible_by=2,pad=${width}:${Height}:(ow-iw)/2:(oh-ih)/2,setsar=1,format=nv12"
  } else {
    $a+=@('-re','-f','lavfi','-i',"testsrc2=size=${width}x${Height}:rate=$Fps")
    $filter='format=nv12'
  }
  if($AudioDevice){$a+=@('-thread_queue_size','512','-f','dshow','-i',"audio=$AudioDevice")}
  elseif($Capture -eq 'test'){$a+=@('-re','-f','lavfi','-i','sine=frequency=440:sample_rate=48000')}
  $a+=@('-map','0:v:0','-vf',$filter)
  if($Software){$a+=@('-c:v','libx264','-preset','ultrafast','-tune','zerolatency')}else{$a+=@('-c:v','h264_qsv','-preset','veryfast','-async_depth','1')}
  $a+=@('-b:v',$bitrate,'-maxrate',$bitrate,'-bufsize',$bitrate,'-g',"$Fps",'-bf','0')
  if(-not $GpuDirect){$a+=@('-pix_fmt','nv12')}
  if($AudioDevice -or $Capture -eq 'test'){$a+=@('-map','1:a:0','-c:a','aac','-ar','48000','-b:a','128k')}else{$a+=@('-an')}
  $a+=@('-f','rtsp','-rtsp_transport','tcp','rtsp://127.0.0.1:8554/pc')
  Write-Host "Capture=$Capture FPS=$Fps Height=$Height Bitrate=$bitrate GPU-direct=$GpuDirect"
  Write-Host 'En Android conecta a rtsp://127.0.0.1:8554/pc. Ctrl+C para detener.'
  # Keep stderr visible; tee the merged output without treating FFmpeg stderr as a PowerShell exception.
  $ErrorActionPreference='Continue'
  & $ff @a 2>&1 | ForEach-Object { $_.ToString() } | Tee-Object -FilePath (Join-Path $logs 'capture.log')
  $exit=$LASTEXITCODE
  $ErrorActionPreference='Stop'
  if($exit -ne 0){throw "FFmpeg termino con codigo $exit. Consulta windows/logs/capture.log."}
} finally {
  if($server -and -not $server.HasExited){Stop-Process -Id $server.Id -ErrorAction SilentlyContinue}
  & $adb reverse --remove tcp:8554 | Out-Null
}
