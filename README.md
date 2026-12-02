# LCBV-Herramienta de Recorte

Recorta automáticamente vídeos de vóley playa grabados con cámara fija, dejando
solo los rallies (desde el saque hasta el final del punto). Genera el vídeo
recortado, un clip por rally (útil para CapCut), un CSV con los tiempos y un EDL.

Se usa desde la web de [Las Canteras Beach Volley](https://lascanterasbeachvolley.com)
(**Mi cuenta → Recortar vídeos**) o desde la línea de comandos. Todo el proceso
se hace en el ordenador del usuario: el vídeo no se sube a internet.

## Descarga (usuarios)

Descarga `LCBV-Recorte-Instalador.exe` de la [última versión](../../releases/latest)
y ábrelo (no necesita permisos de administrador). Después abre
**LCBV-Herramienta de Recorte** desde el menú Inicio y pulsa «Abrir Recortar vídeos
en la web». Windows 10/11 de 64 bits; con tarjeta NVIDIA es mucho más rápido.
También hay una versión portátil sin instalar (`LCBV-Recorte.zip`).

## Cómo funciona

1. **Señales** (`caracteristicas.py`): movimiento a 10 muestras/s y baja resolución
   (diferencia de fotogramas, flujo óptico, mapa de movimiento por zonas, objetos
   pequeños en el aire) y audio (volumen, golpes al balón, tonalidad de silbato).
2. **Clasificador** (`detector.py`): árboles de gradiente entrenados con ediciones
   hechas a mano; en cada vídeo nuevo se adapta a la cámara con
   auto-entrenamiento sobre sus instantes más claros.
3. **Postproceso**: suavizado, umbral con histéresis, unión de huecos cortos,
   descarte de tramos cortos y márgenes (`config.toml`).
4. **Silbato** opcional: el modo `auto` detecta si hay árbitro y elige el modelo.
5. **Corte** con FFmpeg recodificando (NVENC si hay GPU NVIDIA, si no x264).

## Uso desde la línea de comandos

```
recortar.bat video.mp4 [--empieza-en 7:30] [--modo auto|solo-movimiento|con-silbato]
                       [--salida CARPETA] [--solo-tiempos] [--sin-clips] [--json]
```

`--empieza-en` ignora lo anterior (calentamiento). `--json` imprime un resumen en
JSON (para automatizaciones). Códigos de salida: 0 correcto, 1 error, 2 sin rallies.

## Desarrollo

Requisitos: Python 3.12 y FFmpeg (`winget install Gyan.FFmpeg`).

```
python -m venv .venv
.venv\Scripts\python -m pip install numpy scipy opencv-python pandas scikit-learn joblib pyinstaller pillow pystray
```

| Archivo | Para qué |
|---|---|
| `recortar.py` | Script principal |
| `agente.py` | Agente local que usa la web (127.0.0.1:8765) |
| `agente_gui.py` | Ventana del agente, icono junto al reloj y notificaciones |
| `instalador.iss` | Instalador (Inno Setup) |
| `config.toml` | Umbrales, márgenes, codificación, orígenes permitidos |
| `alinear.py` | Obtiene la "verdad" alineando un vídeo editado a mano con su original |
| `entrenar.py` | Entrena los modelos (`modelos/`) con los pares disponibles |
| `experimentos.py` | Validación cruzada dejando un vídeo fuera |
| `construir_exe.ps1` | Genera el instalador y el ZIP en `build_exe/` |

### Añadir un partido para mejorar el detector

Pon los vídeos en la carpeta `videos/` (o indica otra con la variable de entorno
`VOLEY_VIDEOS`) y:

```
.venv\Scripts\python alinear.py videos\partido_sin_editar.mp4 videos\partido_editado.mp4 --salida verdad_partido.csv
.venv\Scripts\python entrenar.py --par videos\video1_sin_editar.mp4 verdad_video1.csv --par ... --par videos\partido_sin_editar.mp4 verdad_partido.csv
powershell -ExecutionPolicy Bypass -File construir_exe.ps1
```

### Publicar una versión nueva

Sube `VERSION` en `agente.py`, ejecuta `construir_exe.ps1` y publica una Release nueva
con `build_exe/LCBV-Recorte-Instalador.exe` y `build_exe/LCBV-Recorte.zip` (mismos nombres).
La web descarga siempre el último instalador:
`https://github.com/daniel-echeveste/recortar-voley/releases/latest/download/LCBV-Recorte-Instalador.exe`

Requisitos para construir: Inno Setup 6 (`winget install JRSoftware.InnoSetup`) y
`pip install pillow pystray` además de las dependencias de arriba.

## Licencia de terceros

El instalador incluye [FFmpeg](https://ffmpeg.org) (GPL); ver `FFMPEG_LICENSE.txt` en la carpeta de instalación.
