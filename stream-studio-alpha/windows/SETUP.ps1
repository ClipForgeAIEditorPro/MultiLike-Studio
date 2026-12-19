# MultiLike Studio — preparación de instalación para Windows PowerShell 5.1+
# Descarga únicamente los componentes que faltan y evita volver a bajarlos en cada ejecución.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$owner = 'ClipForgeAIEditorPro'
$repository = 'MultiLike-Studio'
$branch = 'studio/core-engine'
$apiBase = "https://api.github.com/repos/$owner/$repository"
$toolsPath = Join-Path $PSScriptRoot 'tools'
$downloadsPath = Join-Path $PSScriptRoot 'downloads'
$tempRoot = Join-Path $env:TEMP ("MultiLike-Setup-" + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $toolsPath,$downloadsPath,$tempRoot -Force | Out-Null

$headers = @{
    Accept = 'application/vnd.github+json'
    'User-Agent' = 'MultiLike-Studio-Setup'
    'X-GitHub-Api-Version' = '2022-11-28'
}

function Download-File([string]$Url, [string]$Destination, [string]$Label) {
    Write-Host ("Descargando " + $Label + "...")
    Invoke-WebRequest -Uri $Url -OutFile $Destination -UseBasicParsing -MaximumRedirection 10
    if (-not (Test-Path -LiteralPath $Destination) -or (Get-Item -LiteralPath $Destination).Length -lt 1024) {
        throw ("La descarga de " + $Label + " está incompleta.")
    }
}

function Get-LatestSuccessfulRun([string]$WorkflowName) {
    $uri = "$apiBase/actions/runs?branch=studio%2Fcore-engine&per_page=100"
    $response = Invoke-RestMethod -Uri $uri -Headers $headers -Method Get
    $run = @(
        $response.workflow_runs |
            Where-Object {
                $_.name -eq $WorkflowName -and
                $_.head_branch -eq $branch -and
                $_.status -eq 'completed' -and
                $_.conclusion -eq 'success'
            } |
            Sort-Object -Property created_at -Descending
    ) | Select-Object -First 1
    if (-not $run) {
        throw ("No se encontró una compilación aprobada de " + $WorkflowName + " en " + $branch + ".")
    }
    return $run
}

function Download-WorkflowArtifact([string]$WorkflowName, [string]$ArtifactName, [string]$TargetExe, [string]$TargetName) {
    if (Test-Path -LiteralPath $TargetExe) {
        Write-Host ($TargetName + " ya está instalado; se conserva.")
        return
    }

    $run = Get-LatestSuccessfulRun -WorkflowName $WorkflowName
    $artifactsUri = "$apiBase/actions/runs/$($run.id)/artifacts?per_page=100"
    $artifacts = Invoke-RestMethod -Uri $artifactsUri -Headers $headers -Method Get
    $artifact = @(
        $artifacts.artifacts |
            Where-Object { $_.name -eq $ArtifactName -and -not $_.expired } |
            Sort-Object -Property created_at -Descending
    ) | Select-Object -First 1

    if (-not $artifact) {
        throw ("La compilación #" + $run.run_number + " no contiene el artefacto " + $ArtifactName + " o ya expiró.")
    }

    $zipPath = Join-Path $tempRoot ($ArtifactName + '.zip')
    $extractPath = Join-Path $tempRoot $ArtifactName
    Download-File "$apiBase/actions/artifacts/$($artifact.id)/zip" $zipPath $TargetName
    Expand-Archive -LiteralPath $zipPath -DestinationPath $extractPath -Force
    $found = Get-ChildItem -LiteralPath $extractPath -Filter ([IO.Path]::GetFileName($TargetExe)) -File -Recurse |
        Select-Object -First 1
    if (-not $found -or $found.Length -lt 1024) {
        throw ("El artefacto " + $ArtifactName + " no contiene el archivo esperado.")
    }

    $staging = $TargetExe + '.new'
    Copy-Item -LiteralPath $found.FullName -Destination $staging -Force
    Move-Item -LiteralPath $staging -Destination $TargetExe -Force
    Write-Host ($TargetName + " instalado desde la compilación #" + $run.run_number) -ForegroundColor Green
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
    Download-WorkflowArtifact -WorkflowName 'Core Windows' -ArtifactName 'multilike-audio-windows-x64' -TargetExe $audioHelper -TargetName 'Capturador de audio del sistema'

    # APK de la última compilación Android aprobada de la misma rama.
    $apkPath = Join-Path $downloadsPath 'MultiLike-Studio.apk'
    if (-not (Test-Path -LiteralPath $apkPath)) {
        $run = Get-LatestSuccessfulRun -WorkflowName 'Android lab APK'
        $artifactsUri = "$apiBase/actions/runs/$($run.id)/artifacts?per_page=100"
        $artifacts = Invoke-RestMethod -Uri $artifactsUri -Headers $headers -Method Get
        $artifact = @(
            $artifacts.artifacts |
                Where-Object { $_.name -eq 'studio-lab-apk' -and -not $_.expired } |
                Sort-Object -Property created_at -Descending
        ) | Select-Object -First 1
        if (-not $artifact) { throw 'La compilación Android aprobada no contiene un APK descargable.' }
        $apkZip = Join-Path $tempRoot 'studio-lab-apk.zip'
        $apkExtract = Join-Path $tempRoot 'studio-lab-apk'
        Download-File "$apiBase/actions/artifacts/$($artifact.id)/zip" $apkZip 'APK de MultiLike Studio'
        Expand-Archive -LiteralPath $apkZip -DestinationPath $apkExtract -Force
        $apkFound = Get-ChildItem -LiteralPath $apkExtract -Filter 'app-debug.apk' -File -Recurse |
            Select-Object -First 1
        if (-not $apkFound -or $apkFound.Length -lt 1000000) {
            throw 'El artefacto Android no contiene un APK válido.'
        }
        Copy-Item -LiteralPath $apkFound.FullName -Destination ($apkPath + '.new') -Force
        Move-Item -LiteralPath ($apkPath + '.new') -Destination $apkPath -Force
    } else {
        Write-Host 'El APK ya está descargado; se conserva.'
    }

    # Verifica que los programas realmente arrancan y que FFmpeg incluye la ruta requerida.
    $ffmpegVersion = & $ffmpeg -hide_banner -version 2>&1 | Select-Object -First 1
    if ($LASTEXITCODE -ne 0) { throw 'FFmpeg no superó la comprobación de ejecución.' }
    $encoderList = (& $ffmpeg -hide_banner -encoders 2>&1 | Out-String)
    $filterList = (& $ffmpeg -hide_banner -filters 2>&1 | Out-String)
    if ($encoderList -notmatch 'h264_qsv') { throw 'El FFmpeg descargado no incluye el encoder h264_qsv.' }
    if ($filterList -notmatch 'gdigrab') { throw 'El FFmpeg descargado no incluye captura GDI.' }
    $mtxVersion = & $mediamtx --version 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { throw 'MediaMTX no superó la comprobación de ejecución.' }
    $adbVersion = & $adb version 2>&1 | Select-Object -First 1
    if ($LASTEXITCODE -ne 0) { throw 'ADB no superó la comprobación de ejecución.' }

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

    # Instala el APK solo si hay exactamente un teléfono autorizado.
    $deviceLines = @(& $adb devices 2>&1)
    $deviceLines = @($deviceLines | Where-Object { $_ -match '^\S+\s+device$' })
    if ($deviceLines.Count -eq 1) {
        Write-Host ''
        Write-Host 'Instalando MultiLike Studio en el teléfono conectado...'
        & $adb install -r $apkPath
        if ($LASTEXITCODE -ne 0) {
            throw 'ADB detectó el teléfono, pero no pudo instalar el APK. Revisa la autorización USB y el espacio libre.'
        }
        Write-Host 'APK instalado correctamente en el teléfono.' -ForegroundColor Green
    } elseif ($deviceLines.Count -gt 1) {
        Write-Warning 'Hay más de un teléfono autorizado. El APK quedó descargado; no se eligió ningún dispositivo.'
    } else {
        Write-Host 'No hay un teléfono Android autorizado por USB. El APK quedó en windows\downloads\MultiLike-Studio.apk.'
        Write-Host 'Conecta el Motorola, autoriza la depuración USB y vuelve a ejecutar SETUP.cmd para instalarlo.'
    }

    Write-Host ''
    Write-Host 'PREPARACIÓN COMPLETADA' -ForegroundColor Green
    Write-Host '1. Conecta el Motorola por USB y autoriza la depuración.'
    Write-Host '2. Ejecuta INICIAR-SERVIDOR-LOCAL.cmd y mantén esa ventana abierta.'
    Write-Host '3. En el teléfono abre MultiLike Studio > Fuentes de mi laptop > Actualizar fuentes y estados.'
    Write-Host '4. Inicia la ventana del juego y, por separado, micrófono/cámara. Después abre la escena.'
    Write-Host 'El enlace PC-móvil es USB local. No se configura nube, hosting ni puertos del router.'
    Write-Host ("FFmpeg: " + $ffmpegVersion)
    Write-Host ("ADB: " + $adbVersion)
    Write-Host ("MediaMTX: " + (($mtxVersion -split [Environment]::NewLine | Select-Object -First 1)))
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
