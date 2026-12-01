# =============================================================================
#  construir_exe.ps1 - Genera RecortarVoley.zip (ejecutable + FFmpeg + modelos)
#
#  Uso (desde la carpeta recortar_voley):
#      powershell -ExecutionPolicy Bypass -File construir_exe.ps1
#
#  Resultado: build_exe\RecortarVoley.zip  -> súbelo donde se descargue desde
#  la web (ver AGENTE_DESCARGA_URL en el .env de la web).
#  Antes de construir, entrena los modelos si has añadido partidos:
#      .\.venv\Scripts\python.exe entrenar.py
# =============================================================================
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$py   = ".\.venv\Scripts\python.exe"
$dist = "build_exe\dist\RecortarVoley"

# 1) Ejecutable (la configuración de PyInstaller está en build_exe\RecortarVoley.spec;
#    scipy se empaqueta como código fuente para evitar un fallo al importarlo)
& $py -m PyInstaller --noconfirm --distpath build_exe\dist --workpath build_exe\work build_exe\RecortarVoley.spec
if ($LASTEXITCODE -ne 0) { throw "Falló PyInstaller" }

# 2) FFmpeg: se toma el instalado con winget (o el que esté en el PATH)
$ffmpeg = (Get-Command ffmpeg -ErrorAction SilentlyContinue).Source
$link = "$env:LOCALAPPDATA\Microsoft\WinGet\Links\ffmpeg.exe"
if (Test-Path $link) {
    $t = (Get-Item $link).Target
    if ($t) { $ffmpeg = $t }
}
if (-not $ffmpeg) { throw "No se encuentra ffmpeg.exe" }
$binDir = Split-Path $ffmpeg
Copy-Item "$binDir\ffmpeg.exe", "$binDir\ffprobe.exe" $dist -Force
$lic = Join-Path (Split-Path $binDir) "LICENSE"
if (Test-Path $lic) { Copy-Item $lic "$dist\FFMPEG_LICENSE.txt" -Force }

# 3) Configuración, modelos e instrucciones
Copy-Item config.toml, LEEME.txt $dist -Force
Copy-Item modelos $dist -Recurse -Force

# 4) ZIP
$zip = "build_exe\RecortarVoley.zip"
if (Test-Path $zip) { Remove-Item $zip }
Compress-Archive -Path $dist -DestinationPath $zip -CompressionLevel Optimal
"ZIP creado: {0} ({1:N0} MB)" -f (Resolve-Path $zip), ((Get-Item $zip).Length / 1MB)
