# PowerShell 5.1; downloads the latest successful public WGC helper artifact.
$ErrorActionPreference = 'Stop'

$owner = 'ClipForgeAIEditorPro'
$repository = 'MultiLike-Studio'
$branch = 'studio/core-engine'
$artifactName = 'multilike-capture-wgc-windows-x64'
$apiBase = "https://api.github.com/repos/$owner/$repository"
$workflowPage = "https://github.com/$owner/$repository/actions/workflows/core-windows.yml"
$runUrl = $workflowPage
$tempRoot = Join-Path $env:TEMP ("MultiLike-WGC-Setup-" + [Guid]::NewGuid().ToString('N'))
$zipPath = Join-Path $tempRoot 'wgc-capture.zip'
$extractPath = Join-Path $tempRoot 'extracted'
$stagingPath = Join-Path $PSScriptRoot 'tools\multilike-capture-wgc.exe.new'
$destinationPath = Join-Path $PSScriptRoot 'tools\multilike-capture-wgc.exe'

try {
    New-Item -ItemType Directory -Path $tempRoot -Force | Out-Null
    $headers = @{
        Accept = 'application/vnd.github+json'
        'User-Agent' = 'MultiLike-Studio-WGC-Setup'
        'X-GitHub-Api-Version' = '2022-11-28'
    }

    Write-Host 'Buscando la última compilación aprobada de MultiLike Studio...'
    $runsUri = "$apiBase/actions/runs?branch=studio%2Fcore-engine&per_page=30"
    $runsResponse = Invoke-RestMethod -Uri $runsUri -Headers $headers -Method Get
    $latestRun = @(
        $runsResponse.workflow_runs |
            Where-Object {
                $_.name -eq 'Core Windows' -and
                $_.conclusion -eq 'success' -and
                $_.head_branch -eq $branch
            } |
            Sort-Object -Property run_number -Descending
    ) | Select-Object -First 1

    if (-not $latestRun) {
        throw 'No hay una compilación Windows aprobada para la rama de desarrollo.'
    }

    $runUrl = [string]$latestRun.html_url
    Write-Host ("Compilación aprobada encontrada: #" + $latestRun.run_number)

    $artifactsUri = "$apiBase/actions/runs/$($latestRun.id)/artifacts?per_page=100"
    $artifactsResponse = Invoke-RestMethod -Uri $artifactsUri -Headers $headers -Method Get
    $artifact = @(
        $artifactsResponse.artifacts |
            Where-Object { $_.name -eq $artifactName -and -not $_.expired }
    ) | Select-Object -First 1

    if (-not $artifact) {
        throw 'La compilación aprobada no contiene el instalador WGC o el archivo ya expiró.'
    }

    Write-Host 'Descargando el capturador de ventanas...'
    $downloadUri = "$apiBase/actions/artifacts/$($artifact.id)/zip"
    Invoke-WebRequest -Uri $downloadUri -Headers $headers -Method Get -OutFile $zipPath -UseBasicParsing -MaximumRedirection 10

    if (-not (Test-Path -LiteralPath $zipPath) -or (Get-Item -LiteralPath $zipPath).Length -lt 1024) {
        throw 'La descarga del instalador WGC está vacía o incompleta.'
    }

    Expand-Archive -LiteralPath $zipPath -DestinationPath $extractPath -Force
    $downloadedExe = Get-ChildItem -Path $extractPath -Filter 'multilike-capture-wgc.exe' -File -Recurse |
        Select-Object -First 1
    if (-not $downloadedExe) {
        throw 'El ZIP descargado no contiene el ejecutable esperado.'
    }

    $toolsPath = Join-Path $PSScriptRoot 'tools'
    New-Item -ItemType Directory -Path $toolsPath -Force | Out-Null
    Copy-Item -LiteralPath $downloadedExe.FullName -Destination $stagingPath -Force

    $versionOutput = & $stagingPath --version 2>&1 | Out-String
    $versionExitCode = $LASTEXITCODE
    if ($versionExitCode -ne 0 -or $versionOutput -notmatch 'MultiLike WGC capture helper') {
        throw 'El ejecutable descargado no superó su comprobación de versión.'
    }

    Move-Item -LiteralPath $stagingPath -Destination $destinationPath -Force
    Write-Host ''
    Write-Host 'WGC quedó instalado correctamente.' -ForegroundColor Green
    Write-Host 'Ahora ejecuta INICIAR-SERVIDOR-LOCAL.cmd para iniciar la captura WGC.'
    Write-Host 'WGC es el método predeterminado; no necesitas cambiar a GDI.'
    exit 0
}
catch {
    Write-Host ''
    Write-Warning ('No se pudo instalar WGC automáticamente: ' + $_.Exception.Message)
    Write-Host 'Se abrirá GitHub para que puedas descargar el ZIP manualmente.'
    Write-Host 'En la sección Artifacts, descarga multilike-capture-wgc-windows-x64.'
    Write-Host 'Extrae multilike-capture-wgc.exe dentro de windows\tools\.'
    try { Start-Process $runUrl } catch { }
    exit 1
}
finally {
    if (Test-Path -LiteralPath $stagingPath) {
        Remove-Item -LiteralPath $stagingPath -Force -ErrorAction SilentlyContinue
    }
    if (Test-Path -LiteralPath $tempRoot) {
        Remove-Item -LiteralPath $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
