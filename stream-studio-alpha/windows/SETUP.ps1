$ErrorActionPreference='Stop'; $ProgressPreference='SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12
$tools=Join-Path $PSScriptRoot 'tools'; $tmp=Join-Path $tools 'tmp'
New-Item -ItemType Directory -Force $tmp | Out-Null
$urls=@{
 ffmpeg='https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-n8.1-latest-win64-gpl-8.1.zip'
 mediamtx='https://github.com/bluenviron/mediamtx/releases/download/v1.12.3/mediamtx_v1.12.3_windows_amd64.zip'
 adb='https://dl.google.com/android/repository/platform-tools-latest-windows.zip'}
foreach($n in $urls.Keys){
  if(Test-Path (Join-Path $tools "$n.exe")){continue}
  Write-Host "Descargando $n..."
  $zip=Join-Path $tmp "$n.zip"; Invoke-WebRequest $urls[$n] -OutFile $zip -UseBasicParsing
  Expand-Archive $zip (Join-Path $tmp $n) -Force
  $exe=Get-ChildItem (Join-Path $tmp $n) -Recurse -Filter "$n.exe" | Select-Object -First 1
  Copy-Item $exe.FullName $tools
  if($n -eq 'adb'){Copy-Item (Join-Path $exe.DirectoryName '*.dll') $tools}
}
Remove-Item $tmp -Recurse -Force
Write-Host 'Probando Intel Quick Sync...'
$ErrorActionPreference='Continue'
& (Join-Path $tools 'ffmpeg.exe') -hide_banner -loglevel error -f lavfi -i testsrc2=size=1280x720:rate=30 -t 2 -vf format=nv12 -c:v h264_qsv -f null NUL
if($LASTEXITCODE -eq 0){Write-Host 'OK: Quick Sync funciona.'}else{Write-Host 'FALLO Quick Sync: actualiza el driver Intel y copia este mensaje.'}
