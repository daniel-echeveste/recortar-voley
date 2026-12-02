# =============================================================================
#  construir_exe.ps1 - Genera el instalador y el ZIP de LCBV-Herramienta de Recorte
#
#  Uso (desde la carpeta recortar_voley):
#      powershell -ExecutionPolicy Bypass -File construir_exe.ps1
#
#  Resultado (en build_exe\):
#    LCBV-Recorte-Instalador.exe   instalador (lo que descargan los usuarios)
#    LCBV-Recorte.zip              versión portátil, sin instalar
#  Publícalos como recursos de una nueva Release en GitHub (mismos nombres).
#
#  Antes de construir:
#    - si has añadido partidos, reentrena:   .\.venv\Scripts\python.exe entrenar.py
#    - sube VERSION en agente.py (el instalador toma la versión de ahí)
#  Requisitos: FFmpeg (winget install Gyan.FFmpeg) e Inno Setup 6 (winget install JRSoftware.InnoSetup)
# =============================================================================
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$py   = ".\.venv\Scripts\python.exe"
$dist = "build_exe\dist\LCBV-Recorte"
$version = (Select-String -Path agente.py -Pattern '^VERSION = "(.+)"').Matches[0].Groups[1].Value
"Version: $version"

# 0) Datos de versión del .exe (nombre que muestran Windows y el Administrador de tareas)
$v = ($version.Split(".") + @("0","0","0","0"))[0..3] -join ", "
$texto = (Get-Content build_exe\version_info.plantilla.txt -Raw -Encoding UTF8).Replace("{VERSION}", $version).Replace("{VERSION_TUPLA}", $v)
[IO.File]::WriteAllText((Join-Path $PSScriptRoot "build_exe\version_info.txt"), $texto, (New-Object Text.UTF8Encoding $false))

# 1) Ejecutables (configuración en build_exe\RecortarVoley.spec)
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

# 3) Configuración, modelos, imágenes e instrucciones
Copy-Item config.toml, LEEME.txt $dist -Force
Copy-Item modelos, recursos $dist -Recurse -Force

# 4) ZIP portátil
$zip = "build_exe\LCBV-Recorte.zip"
if (Test-Path $zip) { Remove-Item $zip }
Compress-Archive -Path $dist -DestinationPath $zip -CompressionLevel Optimal
"ZIP creado: {0} ({1:N0} MB)" -f (Resolve-Path $zip), ((Get-Item $zip).Length / 1MB)

# 5) Instalador (Inno Setup)
$iscc = @("$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe",
          "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
          "$env:ProgramFiles\Inno Setup 6\ISCC.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $iscc) { throw "No se encuentra Inno Setup (winget install JRSoftware.InnoSetup)" }
& $iscc /Q "/DMyAppVersion=$version" instalador.iss
if ($LASTEXITCODE -ne 0) { throw "Falló Inno Setup" }
$inst = "build_exe\LCBV-Recorte-Instalador.exe"
"Instalador creado: {0} ({1:N0} MB)" -f (Resolve-Path $inst), ((Get-Item $inst).Length / 1MB)
