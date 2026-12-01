# -*- coding: utf-8 -*-
"""Funciones comunes: rutas de la aplicación, FFmpeg, audio y propiedades de vídeo."""
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

import numpy as np

# ¿Se está ejecutando como .exe empaquetado (PyInstaller)?
EMPAQUETADO = getattr(sys, "frozen", False)

# Carpeta de la aplicación: donde están config.toml, modelos/ y ffmpeg.exe.
#  - desarrollo: la carpeta de los .py
#  - .exe: la carpeta del ejecutable
RAIZ_APP = Path(sys.executable).parent if EMPAQUETADO else Path(__file__).resolve().parent

# Carpeta de trabajo (cachés). En el .exe va al perfil del usuario porque la
# carpeta del programa puede no tener permisos de escritura.
if EMPAQUETADO:
    DIR_TRABAJO = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "RecortarVoley" / "trabajo"
else:
    DIR_TRABAJO = RAIZ_APP / "trabajo"

# En Windows, evita que cada llamada a FFmpeg abra una ventana de consola
# cuando se ejecuta desde el agente (sin consola propia).
SIN_VENTANA = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0


def ruta_ffmpeg(nombre="ffmpeg"):
    """Devuelve la ruta a ffmpeg/ffprobe. Orden de búsqueda:
    1) junto a la aplicación (lo que incluye el ZIP del .exe),
    2) el PATH del sistema,
    3) la carpeta de enlaces de winget (por si el PATH no se ha recargado)."""
    junto = RAIZ_APP / f"{nombre}.exe"
    if junto.exists():
        return str(junto)
    r = shutil.which(nombre)
    if r:
        return r
    winget = Path(os.environ.get("LOCALAPPDATA", "")) / "Microsoft" / "WinGet" / "Links" / f"{nombre}.exe"
    if winget.exists():
        return str(winget)
    raise FileNotFoundError(f"No se encuentra {nombre}. Instálalo con: winget install Gyan.FFmpeg")


def cargar_audio(ruta, sr=8000):
    """Audio mono float32 a 'sr' Hz. Usa una caché .pcm en la carpeta de trabajo."""
    ruta = Path(ruta)
    cache = DIR_TRABAJO / f"{ruta.stem}_{sr}.pcm"
    if not cache.exists():
        cache.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run([ruta_ffmpeg(), "-v", "error", "-y", "-i", str(ruta), "-vn",
                        "-ac", "1", "-ar", str(sr), "-f", "s16le", str(cache)],
                       check=True, creationflags=SIN_VENTANA)
    return np.fromfile(cache, dtype=np.int16).astype(np.float32) / 32768.0


def info_video(ruta):
    """Duración, fps, ancho y alto del vídeo."""
    out = subprocess.run([ruta_ffmpeg("ffprobe"), "-v", "error", "-select_streams", "v:0",
                          "-show_entries", "stream=width,height,r_frame_rate:format=duration",
                          "-of", "json", str(ruta)], capture_output=True, text=True, check=True,
                         creationflags=SIN_VENTANA)
    j = json.loads(out.stdout)
    s = j["streams"][0]
    num, den = s["r_frame_rate"].split("/")
    return {"duracion": float(j["format"]["duration"]), "fps": float(num) / float(den),
            "ancho": int(s["width"]), "alto": int(s["height"])}
