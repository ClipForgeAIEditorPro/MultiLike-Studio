# MultiLike Studio — preparación de instalación para Windows PowerShell 5.1+
# Conserva dependencias pesadas, actualiza el código y verifica el APK antes de instalarlo.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$owner = 'ClipForgeAIEditorPro'
$repository = 'MultiLike-Studio'
$releaseBase = "https://github.com/$owner/$repository/releases/download"
$toolsPath = Join-Path $PSScriptRoot 'tools'
$downloadsPath = Join-Path $PSScriptRoot 'downloads'
$tempRoot = Join-Path $env:TEMP ("MultiLike-Setup-" + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $toolsPath,$downloadsPath,$tempRoot -Force | Out-Null

function Download-File([string]$Url, [string]$Destination, [string]$Label, [long]$MinimumBytes = 1024) {
    $lastError = $null
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        Write-Host ("Descargando " + $Label + " (intento " + $attempt + " de 3)...")
        try {
            if (Test-Path -LiteralPath $Destination) {
                Remove-Item -LiteralPath $Destination -Force -ErrorAction SilentlyContinue
            }
            Invoke-WebRequest -Uri $Url -OutFile $Destination -UseBasicParsing -MaximumRedirection 10 -TimeoutSec 90
            if (-not (Test-Path -LiteralPath $Destination) -or (Get-Item -LiteralPath $Destination).Length -lt $MinimumBytes) {
                throw ("La descarga de " + $Label + " está incompleta.")
            }
            return
        }
        catch {
            $lastError = $_.Exception.Message
            if (Test-Path -LiteralPath $Destination) {
                Remove-Item -LiteralPath $Destination -Force -ErrorAction SilentlyContinue
            }
            if ($attempt -lt 3) {
                Write-Warning ("No se completó la descarga de " + $Label + ". Se volverá a intentar.")
                Start-Sleep -Seconds (2 * $attempt)
            }
        }
    }
    throw ("No se pudo descargar " + $Label + " después de 3 intentos. " + $lastError)
}

function Download-PublishedAsset([string]$Url, [string]$Destination, [string]$Label, [long]$MinimumBytes = 1024) {
    if (Test-Path -LiteralPath $Destination) {
        $existing = Get-Item -LiteralPath $Destination
        if ($existing.Length -ge $MinimumBytes) {
            Write-Host ($Label + " ya está descargado; se conserva.")
            return
        }
        Remove-Item -LiteralPath $Destination -Force
    }

    $staging = $Destination + '.download'
    try {
        Download-File $Url $staging $Label $MinimumBytes
        if ((Get-Item -LiteralPath $staging).Length -lt $MinimumBytes) {
            throw ("La descarga de " + $Label + " no alcanzó el tamaño mínimo esperado.")
        }
        Move-Item -LiteralPath $staging -Destination $Destination -Force
    }
    finally {
        if (Test-Path -LiteralPath $staging) {
            Remove-Item -LiteralPath $staging -Force -ErrorAction SilentlyContinue
        }
    }
}

function Update-PublishedAsset([string]$Url, [string]$Destination, [string]$Label, [long]$MinimumBytes = 1024) {
    $staging = $Destination + '.update'
    try {
        Download-File $Url $staging $Label $MinimumBytes
        if ((Get-Item -LiteralPath $staging).Length -lt $MinimumBytes) {
            throw ("La actualización de " + $Label + " no alcanzó el tamaño mínimo esperado.")
        }
        Move-Item -LiteralPath $staging -Destination $Destination -Force
    }
    finally {
        if (Test-Path -LiteralPath $staging) {
            Remove-Item -LiteralPath $staging -Force -ErrorAction SilentlyContinue
        }
    }
}

function Invoke-MultiLikeNativeProcess([string]$FilePath, [string]$Arguments) {
    $startInfo = New-Object System.Diagnostics.ProcessStartInfo
    $startInfo.FileName = $FilePath
    $startInfo.Arguments = $Arguments
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true

    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $startInfo
    try {
        if (-not $process.Start()) {
            throw ("No se pudo iniciar el proceso: " + $FilePath)
        }

        # Read both redirected streams so native stderr notices (such as ADB's first-start
        # daemon banner) cannot become PowerShell ErrorRecords under ErrorActionPreference=Stop.
        $stdoutTask = $process.StandardOutput.ReadToEndAsync()
        $stderrTask = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        $stdout = $stdoutTask.Result
        $stderr = $stderrTask.Result

        return [pscustomobject]@{
            ExitCode = $process.ExitCode
            StandardOutput = $stdout
            StandardError = $stderr
        }
    }
    finally {
        $process.Dispose()
    }
}

try {
    # FFmpeg estable 9.1, descarga directa del publicador.
    $ffmpeg = Join-Path $toolsPath 'ffmpeg.exe'
    if (-not (Test-Path -LiteralPath $ffmpeg)) {
        $ffmpegZip = Join-Path $tempRoot 'ffmpeg.zip'
        $ffmpegExtract = Join-Path $tempRoot 'ffmpeg'
        Download-File 'https://github.com/FFmpeg-Builds/FFmpeg-Builds/releases/download/latest/ffmpeg-n9.1-latest-win64-gpl-9.1.zip' $ffmpegZip 'FFmpeg para Windows x64'
        Expand-Archive -LiteralPath $ffmpegZip -DestinationPath $ffmpegExtract -Force
        $ffmpegFound = Get-ChildItem -LiteralPath $ffmpegExtract -Filter 'ffmpeg.exe' -File -Recurse |
            Select-Object -First 1
        if (-not $ffmpegFound) { throw 'El paquete de FFmpeg no contiene ffmpeg.exe.' }
        Copy-Item -LiteralPath $ffmpegFound.FullName -Destination ($ffmpeg + '.new') -Force
        Move-Item -LiteralPath ($ffmpeg + '.new') -Destination $ffmpeg -Force
    } else {
        Write-Host 'FFmpeg ya está instalado; se conserva.'
    }

    # MediaMTX queda en loopback en la laptop: no es un servidor en la nube.
    $mediamtx = Join-Path $toolsPath 'mediamtx.exe'
    if (-not (Test-Path -LiteralPath $mediamtx)) {
        $mtxZip = Join-Path $tempRoot 'mediamtx.zip'
        $mtxExtract = Join-Path $tempRoot 'mediamtx'
        Download-File 'https://github.com/bluenviron/mediamtx/releases/download/v1.22.1/mediamtx_v1.22.1_windows_amd64.zip' $mtxZip 'MediaMTX local'
        Expand-Archive -LiteralPath $mtxZip -DestinationPath $mtxExtract -Force
        $mtxFound = Get-ChildItem -LiteralPath $mtxExtract -Filter 'mediamtx.exe' -File -Recurse |
            Select-Object -First 1
        if (-not $mtxFound) { throw 'El paquete de MediaMTX no contiene mediamtx.exe.' }
        Copy-Item -LiteralPath $mtxFound.FullName -Destination ($mediamtx + '.new') -Force
        Move-Item -LiteralPath ($mediamtx + '.new') -Destination $mediamtx -Force
    } else {
        Write-Host 'MediaMTX ya está instalado; se conserva.'
    }

    # Android Platform Tools: adb.exe y sus DLL quedan juntos.
    $adb = Join-Path $toolsPath 'adb.exe'
    if (-not (Test-Path -LiteralPath $adb)) {
        $adbZip = Join-Path $tempRoot 'platform-tools.zip'
        $adbExtract = Join-Path $tempRoot 'platform-tools'
        Download-File 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' $adbZip 'Android Platform Tools (ADB)'
        Expand-Archive -LiteralPath $adbZip -DestinationPath $adbExtract -Force
        $adbFolder = Get-ChildItem -LiteralPath $adbExtract -Directory -Recurse |
            Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'adb.exe') } |
            Select-Object -First 1
        if (-not $adbFolder) { throw 'El paquete Android Platform Tools no contiene adb.exe.' }
        Copy-Item -Path (Join-Path $adbFolder.FullName '*') -Destination $toolsPath -Recurse -Force
    } else {
        Write-Host 'ADB ya está instalado; se conserva.'
    }

    # Helper nativo WASAPI compilado por el workflow Core Windows.
    $audioHelper = Join-Path $toolsPath 'multilike-audio.exe'
    Download-PublishedAsset "$releaseBase/studio-core-windows-latest/multilike-audio.exe" $audioHelper 'Capturador de audio del sistema' 1024
    # WGC is the preferred capture path for DirectX/game windows.
    $wgcHelper = Join-Path $toolsPath 'multilike-capture-wgc.exe'
    Download-PublishedAsset "$releaseBase/studio-core-windows-latest/multilike-capture-wgc.exe" $wgcHelper 'Capturador de ventanas y juegos (WGC)' 1024
    # Refresh the local control scripts so this setup also updates an existing installation.
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/server-only.ps1" (Join-Path $PSScriptRoot 'server-only.ps1') 'Controlador del servidor local' 1024
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/mediamtx.yml" (Join-Path $PSScriptRoot 'mediamtx.yml') 'Configuración del servidor MediaMTX' 100
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/AGENTE-LOCAL.ps1" (Join-Path $PSScriptRoot 'AGENTE-LOCAL.ps1') 'Agente de captura local' 1024
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/INICIAR-SERVIDOR-LOCAL.cmd" (Join-Path $PSScriptRoot 'INICIAR-SERVIDOR-LOCAL.cmd') 'Iniciador del servidor local' 100
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/CAPTURA-FUENTE.ps1" (Join-Path $PSScriptRoot 'CAPTURA-FUENTE.ps1') 'Capturador de fuentes' 3000
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/CaptureCommandBuilder.psm1" (Join-Path $PSScriptRoot 'CaptureCommandBuilder.psm1') 'Módulo CaptureCommandBuilder.psm1' 500
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/CaptureProgress.psm1" (Join-Path $PSScriptRoot 'CaptureProgress.psm1') 'Módulo CaptureProgress.psm1' 500
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/CaptureWgcPipeline.psm1" (Join-Path $PSScriptRoot 'CaptureWgcPipeline.psm1') 'Módulo CaptureWgcPipeline.psm1' 500
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/SourceCatalog.psm1" (Join-Path $PSScriptRoot 'SourceCatalog.psm1') 'Módulo SourceCatalog.psm1' 500
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/VideoEncoderCapability.psm1" (Join-Path $PSScriptRoot 'VideoEncoderCapability.psm1') 'Módulo VideoEncoderCapability.psm1' 500
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/FUENTES.ps1" (Join-Path $PSScriptRoot 'FUENTES.ps1') 'Catálogo de fuentes Windows' 1000
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/PREPARAR-WGC.ps1" (Join-Path $PSScriptRoot 'PREPARAR-WGC.ps1') 'Preparador de captura WGC' 1000
    Update-PublishedAsset "$releaseBase/studio-core-windows-latest/PREPARAR-WGC.cmd" (Join-Path $PSScriptRoot 'PREPARAR-WGC.cmd') 'Lanzador del preparador WGC' 100
    $wgcVersion = & $wgcHelper --version 2>&1 | Select-Object -First 1
    if ($LASTEXITCODE -ne 0) { throw 'El capturador WGC no superó la comprobación de ejecución.' }

    # El APK se actualiza siempre: no conservar una versión de una ejecución anterior.
    # El checksum publicado por CI evita instalar una descarga incompleta o alterada.
    $apkPath = Join-Path $downloadsPath 'MultiLike-Studio.apk'
    $apkChecksumPath = Join-Path $downloadsPath 'SHA256SUMS.txt'
    Update-PublishedAsset "$releaseBase/studio-core-android-latest/app-debug.apk" $apkPath 'APK actualizado de MultiLike Studio' 1000000
    Update-PublishedAsset "$releaseBase/studio-core-android-latest/SHA256SUMS.txt" $apkChecksumPath 'Checksum del APK Android' 64
    $checksumLine = Get-Content -LiteralPath $apkChecksumPath |
        Where-Object { $_ -match '^([0-9a-fA-F]{64})\s+\*?app-debug\.apk
    # Verifica procesos nativos sin Select-Object en la salida: cortar stdout/stderr
    # antes de que FFmpeg termine puede provocar un código de salida falso.
    $ffmpegVersionResult = Invoke-MultiLikeNativeProcess -FilePath $ffmpeg -Arguments '-hide_banner -version'
    if ($ffmpegVersionResult.ExitCode -ne 0) {
        throw ("FFmpeg está presente, pero Windows no pudo ejecutarlo correctamente. " + $ffmpegVersionResult.StandardError + $ffmpegVersionResult.StandardOutput)
    }
    $ffmpegVersion = ($ffmpegVersionResult.StandardOutput -split '[\r\n]+' | Where-Object { $_.Trim() } | Select-Object -First 1)
    $encoderResult = Invoke-MultiLikeNativeProcess -FilePath $ffmpeg -Arguments '-hide_banner -encoders'
    if ($encoderResult.ExitCode -ne 0) { throw ("No se pudo consultar los encoders de FFmpeg. " + $encoderResult.StandardError) }
    $encoderList = $encoderResult.StandardOutput + $encoderResult.StandardError
    $deviceResult = Invoke-MultiLikeNativeProcess -FilePath $ffmpeg -Arguments '-hide_banner -devices'
    if ($deviceResult.ExitCode -ne 0) { throw ("No se pudo consultar los dispositivos de FFmpeg. " + $deviceResult.StandardError) }
    $deviceList = $deviceResult.StandardOutput + $deviceResult.StandardError
    if ($encoderList -notmatch 'h264_qsv') { throw 'El FFmpeg instalado no incluye el encoder h264_qsv.' }
    if ($deviceList -notmatch 'gdigrab') { throw 'El FFmpeg instalado no incluye el dispositivo de captura GDI (gdigrab).' }
    $mtxResult = Invoke-MultiLikeNativeProcess -FilePath $mediamtx -Arguments '--version'
    if ($mtxResult.ExitCode -ne 0) { throw ("MediaMTX no superó la comprobación de ejecución. " + $mtxResult.StandardError) }
    $mtxVersion = $mtxResult.StandardOutput + $mtxResult.StandardError
    $adbVersionResult = Invoke-MultiLikeNativeProcess -FilePath $adb -Arguments 'version'
    if ($adbVersionResult.ExitCode -ne 0) { throw ("ADB no superó la comprobación de ejecución. " + $adbVersionResult.StandardError) }
    $adbVersion = ($adbVersionResult.StandardOutput -split '[\r\n]+' | Where-Object { $_.Trim() } | Select-Object -First 1)

    Write-Host ''
    Write-Host 'Probando Intel Quick Sync con 30 fotogramas...'
    $qsvOutput = & $ffmpeg -hide_banner -loglevel error -f lavfi -i 'testsrc2=size=1280x720:rate=30' -frames:v 30 -vf format=nv12 -c:v h264_qsv -f null NUL 2>&1 | Out-String
    $qsvOk = ($LASTEXITCODE -eq 0)
    if ($qsvOk) {
        Write-Host 'Quick Sync respondió correctamente.' -ForegroundColor Green
    } else {
        Write-Warning 'Quick Sync no pasó la prueba. La instalación terminó, pero no inicies capturas de vídeo hasta revisar el controlador Intel.'
        $qsvOutput | Set-Content -LiteralPath (Join-Path $downloadsPath 'qsv-error.txt') -Encoding UTF8
    }

    # ADB can print a normal daemon-start banner to stderr on first use.
    # Launch it through ProcessStartInfo so PowerShell 5.1 does not promote that banner to an error.
    $adbDevicesResult = Invoke-MultiLikeNativeProcess -FilePath $adb -Arguments 'devices'
    if ($adbDevicesResult.ExitCode -ne 0) {
        throw ("ADB no pudo consultar los dispositivos. " + $adbDevicesResult.StandardError)
    }

    $deviceOutput = @($adbDevicesResult.StandardOutput -split '[\r\n]+')
    # Only entries whose state is exactly "device" are authorized and ready.
    $deviceLines = @($deviceOutput | Where-Object { $_ -match '^\S+\s+device$' })
    if ($deviceLines.Count -eq 1) {
        Write-Host ''
        Write-Host 'Instalando MultiLike Studio en el teléfono conectado...'
        $quotedApkPath = '"' + $apkPath.Replace('"','\"') + '"'
        $adbInstallResult = Invoke-MultiLikeNativeProcess -FilePath $adb -Arguments ("install -r " + $quotedApkPath)
        if ($adbInstallResult.ExitCode -ne 0) {
            throw ("ADB encontró el teléfono, pero no pudo instalar el APK. " + $adbInstallResult.StandardError + $adbInstallResult.StandardOutput)
        }
        Write-Host $adbInstallResult.StandardOutput
        Write-Host 'APK instalado correctamente en el teléfono.' -ForegroundColor Green
    } elseif ($deviceLines.Count -gt 1) {
        Write-Warning 'Hay más de un teléfono autorizado. El APK quedó descargado; no se eligió ningún dispositivo.'
    } else {
        Write-Host 'No hay un teléfono Android autorizado por USB. El APK quedó en windows\downloads\MultiLike-Studio.apk.'
        Write-Host 'Conecta el Motorola, acepta la autorización de depuración USB y vuelve a ejecutar SETUP.cmd para instalarlo.'
    }

    Write-Host ''
    Write-Host 'PREPARACIÓN COMPLETADA' -ForegroundColor Green
    Write-Host '1. Conecta el Motorola por USB y autoriza la depuración.'
    Write-Host '2. Ejecuta INICIAR-SERVIDOR-LOCAL.cmd y mantén esa ventana abierta.'
    Write-Host '3. En el teléfono abre MultiLike Studio > Fuentes de mi laptop > Actualizar fuentes y estados.'
    Write-Host 'El enlace PC-móvil es USB local. No se configura nube, hosting ni puertos del router.'
    Write-Host ("FFmpeg: " + $ffmpegVersion)
    Write-Host ("ADB: " + $adbVersion)
    Write-Host ("MediaMTX: " + (($mtxVersion -split [Environment]::NewLine | Select-Object -First 1)))
    Write-Host ("Captura de juegos: " + $wgcVersion)
    Write-Host ("APK: " + $apkPath)
    if (-not $qsvOk) { Write-Warning 'Pendiente: corregir Quick Sync antes de validar vídeo en tiempo real.' }
}
catch {
    Write-Host ''
    Write-Host ('PREPARACIÓN INCOMPLETA: ' + $_.Exception.Message) -ForegroundColor Red
    Write-Host 'La instalación no modifica main ni elimina el código del proyecto.'
    exit 1
}
finally {
    if (Test-Path -LiteralPath $tempRoot) {
        Remove-Item -LiteralPath $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
 } |
        Select-Object -First 1
    if (-not $checksumLine) {
        throw 'El release Android no incluye un SHA-256 válido para app-debug.apk.'
    }
    $expectedApkHash = ([regex]::Match($checksumLine, '^([0-9a-fA-F]{64})')).Groups[1].Value.ToLowerInvariant()
    $actualApkHash = (Get-FileHash -LiteralPath $apkPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualApkHash -ne $expectedApkHash) {
        throw 'El SHA-256 del APK no coincide con el publicado. No se instalará el archivo.'
    }
    Write-Host ("APK verificado · SHA-256 " + $actualApkHash)

    # Verifica procesos nativos sin Select-Object en la salida: cortar stdout/stderr
    # antes de que FFmpeg termine puede provocar un código de salida falso.
    $ffmpegVersionResult = Invoke-MultiLikeNativeProcess -FilePath $ffmpeg -Arguments '-hide_banner -version'
    if ($ffmpegVersionResult.ExitCode -ne 0) {
        throw ("FFmpeg está presente, pero Windows no pudo ejecutarlo correctamente. " + $ffmpegVersionResult.StandardError + $ffmpegVersionResult.StandardOutput)
    }
    $ffmpegVersion = ($ffmpegVersionResult.StandardOutput -split '[\r\n]+' | Where-Object { $_.Trim() } | Select-Object -First 1)
    $encoderResult = Invoke-MultiLikeNativeProcess -FilePath $ffmpeg -Arguments '-hide_banner -encoders'
    if ($encoderResult.ExitCode -ne 0) { throw ("No se pudo consultar los encoders de FFmpeg. " + $encoderResult.StandardError) }
    $encoderList = $encoderResult.StandardOutput + $encoderResult.StandardError
    $deviceResult = Invoke-MultiLikeNativeProcess -FilePath $ffmpeg -Arguments '-hide_banner -devices'
    if ($deviceResult.ExitCode -ne 0) { throw ("No se pudo consultar los dispositivos de FFmpeg. " + $deviceResult.StandardError) }
    $deviceList = $deviceResult.StandardOutput + $deviceResult.StandardError
    if ($encoderList -notmatch 'h264_qsv') { throw 'El FFmpeg instalado no incluye el encoder h264_qsv.' }
    if ($deviceList -notmatch 'gdigrab') { throw 'El FFmpeg instalado no incluye el dispositivo de captura GDI (gdigrab).' }
    $mtxResult = Invoke-MultiLikeNativeProcess -FilePath $mediamtx -Arguments '--version'
    if ($mtxResult.ExitCode -ne 0) { throw ("MediaMTX no superó la comprobación de ejecución. " + $mtxResult.StandardError) }
    $mtxVersion = $mtxResult.StandardOutput + $mtxResult.StandardError
    $adbVersionResult = Invoke-MultiLikeNativeProcess -FilePath $adb -Arguments 'version'
    if ($adbVersionResult.ExitCode -ne 0) { throw ("ADB no superó la comprobación de ejecución. " + $adbVersionResult.StandardError) }
    $adbVersion = ($adbVersionResult.StandardOutput -split '[\r\n]+' | Where-Object { $_.Trim() } | Select-Object -First 1)

    Write-Host ''
    Write-Host 'Probando Intel Quick Sync con 30 fotogramas...'
    $qsvOutput = & $ffmpeg -hide_banner -loglevel error -f lavfi -i 'testsrc2=size=1280x720:rate=30' -frames:v 30 -vf format=nv12 -c:v h264_qsv -f null NUL 2>&1 | Out-String
    $qsvOk = ($LASTEXITCODE -eq 0)
    if ($qsvOk) {
        Write-Host 'Quick Sync respondió correctamente.' -ForegroundColor Green
    } else {
        Write-Warning 'Quick Sync no pasó la prueba. La instalación terminó, pero no inicies capturas de vídeo hasta revisar el controlador Intel.'
        $qsvOutput | Set-Content -LiteralPath (Join-Path $downloadsPath 'qsv-error.txt') -Encoding UTF8
    }

    # ADB can print a normal daemon-start banner to stderr on first use.
    # Launch it through ProcessStartInfo so PowerShell 5.1 does not promote that banner to an error.
    $adbDevicesResult = Invoke-MultiLikeNativeProcess -FilePath $adb -Arguments 'devices'
    if ($adbDevicesResult.ExitCode -ne 0) {
        throw ("ADB no pudo consultar los dispositivos. " + $adbDevicesResult.StandardError)
    }

    $deviceOutput = @($adbDevicesResult.StandardOutput -split '[\r\n]+')
    # Only entries whose state is exactly "device" are authorized and ready.
    $deviceLines = @($deviceOutput | Where-Object { $_ -match '^\S+\s+device$' })
    if ($deviceLines.Count -eq 1) {
        Write-Host ''
        Write-Host 'Instalando MultiLike Studio en el teléfono conectado...'
        $quotedApkPath = '"' + $apkPath.Replace('"','\"') + '"'
        $adbInstallResult = Invoke-MultiLikeNativeProcess -FilePath $adb -Arguments ("install -r " + $quotedApkPath)
        if ($adbInstallResult.ExitCode -ne 0) {
            throw ("ADB encontró el teléfono, pero no pudo instalar el APK. " + $adbInstallResult.StandardError + $adbInstallResult.StandardOutput)
        }
        Write-Host $adbInstallResult.StandardOutput
        Write-Host 'APK instalado correctamente en el teléfono.' -ForegroundColor Green
    } elseif ($deviceLines.Count -gt 1) {
        Write-Warning 'Hay más de un teléfono autorizado. El APK quedó descargado; no se eligió ningún dispositivo.'
    } else {
        Write-Host 'No hay un teléfono Android autorizado por USB. El APK quedó en windows\downloads\MultiLike-Studio.apk.'
        Write-Host 'Conecta el Motorola, acepta la autorización de depuración USB y vuelve a ejecutar SETUP.cmd para instalarlo.'
    }

    Write-Host ''
    Write-Host 'PREPARACIÓN COMPLETADA' -ForegroundColor Green
    Write-Host '1. Conecta el Motorola por USB y autoriza la depuración.'
    Write-Host '2. Ejecuta INICIAR-SERVIDOR-LOCAL.cmd y mantén esa ventana abierta.'
    Write-Host '3. En el teléfono abre MultiLike Studio > Fuentes de mi laptop > Actualizar fuentes y estados.'
    Write-Host 'El enlace PC-móvil es USB local. No se configura nube, hosting ni puertos del router.'
    Write-Host ("FFmpeg: " + $ffmpegVersion)
    Write-Host ("ADB: " + $adbVersion)
    Write-Host ("MediaMTX: " + (($mtxVersion -split [Environment]::NewLine | Select-Object -First 1)))
    Write-Host ("Captura de juegos: " + $wgcVersion)
    Write-Host ("APK: " + $apkPath)
    if (-not $qsvOk) { Write-Warning 'Pendiente: corregir Quick Sync antes de validar vídeo en tiempo real.' }
}
catch {
    Write-Host ''
    Write-Host ('PREPARACIÓN INCOMPLETA: ' + $_.Exception.Message) -ForegroundColor Red
    Write-Host 'La instalación no modifica main ni elimina el código del proyecto.'
    exit 1
}
finally {
    if (Test-Path -LiteralPath $tempRoot) {
        Remove-Item -LiteralPath $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
