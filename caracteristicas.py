# -*- coding: utf-8 -*-
"""
caracteristicas.py - Extrae señales "en bruto" de un vídeo a 10 muestras/s:

  VÍDEO (movimiento, a 256x144 en escala de grises):
    mov_frac   fracción de píxeles que cambian respecto al fotograma anterior
    mov_media  diferencia media de intensidad
    flujo_med  velocidad media (flujo óptico) de los píxeles en movimiento
    flujo_p95  velocidad del 5 % más rápido (jugadores corriendo, balón)
    blobs_alto nº de objetos pequeños en movimiento en la mitad superior (balón en el aire)
    celdas     mapa 8x6 de fracción de movimiento (para estimar la zona de pista)

  AUDIO (16 kHz):
    rms_db     volumen
    golpes     transitorios (golpes al balón) en la décima de segundo
    silbato    "tonalidad" de un posible silbato en 1.8-4.5 kHz (0..1)
    silbato_hz frecuencia de ese pico

Los resultados se guardan en caché (trabajo/<nombre>_car.npz) porque
decodificar 4K es lo más lento de todo el proceso.
"""
import subprocess
import sys
from pathlib import Path

import cv2
import numpy as np
from scipy import signal
from scipy.ndimage import median_filter

from utilidades import DIR_TRABAJO, SIN_VENTANA, cargar_audio, ruta_ffmpeg

FPS = 10            # muestras por segundo de todas las señales
ANCHO, ALTO = 384, 216
REJILLA = (6, 8)    # filas, columnas del mapa de movimiento
UMBRAL_DIF = 12     # diferencia de gris (0-255) para considerar "movimiento"
SR = 16000
TRABAJO = DIR_TRABAJO


# ----------------------------------------------------------------------------
# VÍDEO
# ----------------------------------------------------------------------------
def _decodificar(ruta, usar_gpu=True):
    """Generador de fotogramas en gris (ALTO x ANCHO) a FPS fps usando FFmpeg.
    Intenta decodificar con la GPU (NVIDIA) y si falla usa la CPU."""
    base = [ruta_ffmpeg(), "-v", "error"]
    salida = ["-i", str(ruta), "-an", "-vf", f"fps={FPS},scale={ANCHO}:{ALTO}:flags=area",
              "-pix_fmt", "gray", "-f", "rawvideo", "-"]
    intentos = ([base + ["-hwaccel", "cuda"] + salida] if usar_gpu else []) + [base + salida]
    tam = ANCHO * ALTO
    for cmd in intentos:
        proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                bufsize=tam * 20, creationflags=SIN_VENTANA)
        n = 0
        try:
            while True:
                buf = proc.stdout.read(tam)
                if len(buf) < tam:
                    break
                n += 1
                yield np.frombuffer(buf, np.uint8).reshape(ALTO, ANCHO)
        finally:
            # Si se deja de leer a medias (p. ej. cancelación), cerrar FFmpeg
            if proc.poll() is None:
                proc.kill()
            proc.wait()
        if n > 0:
            return
        # La GPU no ha producido nada: se prueba con la CPU


def leer_fotogramas(ruta, usar_gpu=True, guardar_cache=False):
    """Fotogramas reducidos. Si existe una caché de fotogramas (trabajo/*.u8) se
    lee de ella (segundos en vez de minutos); con guardar_cache=True se crea.
    La caché solo se usa en desarrollo para iterar rápido con las señales."""
    ruta = Path(ruta)
    fich = TRABAJO / f"{ruta.stem}_{ANCHO}x{ALTO}.u8"
    if fich.exists():
        mm = np.memmap(fich, dtype=np.uint8, mode="r").reshape(-1, ALTO, ANCHO)
        yield from mm
        return
    if not guardar_cache:
        yield from _decodificar(ruta, usar_gpu)
        return
    TRABAJO.mkdir(exist_ok=True)
    tmp = fich.with_suffix(".tmp")
    with open(tmp, "wb") as out:
        for f in _decodificar(ruta, usar_gpu):
            out.write(f.tobytes())
            yield f
    tmp.replace(fich)


def senales_video(ruta, usar_gpu=True, progreso=True, guardar_cache=False):
    filas, celdas = [], []
    prev = prev_peq = None
    r, c = REJILLA
    kernel = np.ones((5, 5), np.uint8)
    for i, f in enumerate(leer_fotogramas(ruta, usar_gpu, guardar_cache)):
        g = cv2.GaussianBlur(f, (3, 3), 0)
        peq = cv2.resize(g, (ANCHO // 3, ALTO // 3), interpolation=cv2.INTER_AREA)
        if prev is None:
            prev, prev_peq = g, peq
        dif = cv2.absdiff(g, prev)
        # Se resta la mediana para compensar cambios globales de luz (nubes)
        dif = cv2.subtract(dif, int(np.median(dif[::4, ::4])))
        mov = dif > UMBRAL_DIF
        mov8 = mov.astype(np.uint8)
        # Mapa de movimiento por celdas
        cel = mov.reshape(r, ALTO // r, c, ANCHO // c).mean(axis=(1, 3))
        # Flujo óptico denso a baja resolución
        flujo = cv2.calcOpticalFlowFarneback(prev_peq, peq, None, 0.5, 2, 9, 2, 5, 1.1, 0)
        mag = np.hypot(flujo[..., 0], flujo[..., 1])
        mov_peq = mov[1::3, 1::3]
        mag_mov = mag[mov_peq]
        flujo_med = float(mag_mov.mean()) if mag_mov.size > 10 else 0.0
        flujo_p95 = float(np.percentile(mag, 95))
        # Objetos pequeños y compactos en movimiento (candidatos a balón).
        # Se cuentan en la mitad superior (balón en el aire) y en toda la imagen.
        n, _, st, cen = cv2.connectedComponentsWithStats(mov8, connectivity=8)
        st, cen = st[1:], cen[1:]
        a, w, h = st[:, cv2.CC_STAT_AREA], st[:, cv2.CC_STAT_WIDTH], st[:, cv2.CC_STAT_HEIGHT]
        peque = (a >= 3) & (a <= 60) & (w <= 12) & (h <= 12)
        blobs_alto = int((peque & (cen[:, 1] < ALTO / 2)).sum())
        blobs_todos = int(peque.sum())
        # Personas moviéndose: manchas grandes tras dilatar (une las partes del cuerpo)
        dil = cv2.dilate(mov8, kernel)
        n2, _, st2, cen2 = cv2.connectedComponentsWithStats(dil, connectivity=8)
        grandes = st2[1:, cv2.CC_STAT_AREA] >= 150
        personas = int(grandes.sum())
        # Dispersión horizontal del movimiento (en un rally se mueve toda la pista)
        xs = cen2[1:][grandes, 0] if personas else np.array([0.0])
        disp_x = float(xs.std() / ANCHO) if personas > 1 else 0.0
        filas.append((float(mov.mean()), float(dif.mean()), flujo_med, flujo_p95, blobs_alto,
                      blobs_todos, personas, disp_x))
        celdas.append(cel.astype(np.float16))
        prev, prev_peq = g, peq
        if callable(progreso):
            if i % 50 == 0:
                progreso(i / FPS)          # segundos de vídeo analizados
        elif progreso and i % 3000 == 0:
            print(f"  vídeo: {i / FPS / 60:.1f} min procesados", flush=True)
    filas = np.array(filas, dtype=np.float32)
    nombres = ["mov_frac", "mov_media", "flujo_med", "flujo_p95", "blobs_alto",
               "blobs_todos", "personas_mov", "disp_x"]
    out = {k: filas[:, j] for j, k in enumerate(nombres)}
    out["celdas"] = np.array(celdas)
    return out


# ----------------------------------------------------------------------------
# AUDIO
# ----------------------------------------------------------------------------
def senales_audio(ruta, n):
    """Señales de audio alineadas con las n muestras de vídeo (10 por segundo)."""
    audio = cargar_audio(ruta, SR)
    hop = 160  # 10 ms
    f, t, S = signal.stft(audio, fs=SR, nperseg=1024, noverlap=1024 - hop,
                          boundary=None, padded=False)
    P = np.abs(S) ** 2
    # Volumen
    rms_db = 10 * np.log10(P.sum(axis=0) + 1e-10)
    # Silbato: energía concentrada en un pico estrecho entre 1.8 y 4.5 kHz
    m = (f >= 1800) & (f < 4500)
    B = P[m]
    idx = B.argmax(axis=0)
    cols = np.arange(B.shape[1])
    cerca = B[idx, cols] + B[np.clip(idx - 1, 0, None), cols] + B[np.clip(idx + 1, None, len(B) - 1), cols]
    total = P[(f >= 300) & (f < 7000)].sum(axis=0) + 1e-12
    tonal = cerca / total
    hz = f[m][idx]
    # Golpes: flujo espectral positivo en 500-6000 Hz, normalizado por la mediana local
    mb = (f >= 500) & (f < 6000)
    L = np.log1p(np.sqrt(P[mb]) * 100)
    flujo = np.maximum(np.diff(L, axis=1, prepend=L[:, :1]), 0).sum(axis=0)
    z = flujo / (median_filter(flujo, size=300) + 1e-6)  # 3 s de ventana
    picos, _ = signal.find_peaks(z, height=6.0, distance=15)
    golpe = np.zeros_like(z)
    golpe[picos] = 1
    # Pasar de 100 muestras/s a 10 muestras/s
    k = 10
    m10 = (len(rms_db) // k) * k

    def red(x, fn):
        return fn(x[:m10].reshape(-1, k), axis=1)

    out = {
        "rms_db": red(rms_db, np.mean), "golpes": red(golpe, np.sum),
        "silbato": red(tonal, np.max), "silbato_hz": red(hz, np.median),
    }
    # Ajustar longitud a la del vídeo
    for key, v in out.items():
        v = v[:n]
        if len(v) < n:
            v = np.concatenate([v, np.full(n - len(v), v[-1] if len(v) else 0)])
        out[key] = v.astype(np.float32)
    return out


def extraer(ruta, usar_gpu=True, cache=True, guardar_fotogramas=False, progreso=True):
    """Devuelve un dict con todas las señales (y las guarda en caché).
    La caché se invalida si caracteristicas.py es más nuevo que ella.
    'progreso' puede ser una función que recibe los segundos analizados."""
    ruta = Path(ruta)
    fich = TRABAJO / f"{ruta.stem}_car.npz"
    # Dentro del .exe no existe el .py: solo cuenta la fecha del vídeo
    codigo = Path(__file__)
    t_codigo = codigo.stat().st_mtime if codigo.exists() else 0
    if cache and fich.exists() and fich.stat().st_mtime > max(ruta.stat().st_mtime, t_codigo):
        return dict(np.load(fich))
    v = senales_video(ruta, usar_gpu, progreso=progreso, guardar_cache=guardar_fotogramas)
    n = len(v["mov_frac"])
    a = senales_audio(ruta, n)
    datos = {**v, **a, "t": (np.arange(n) / FPS).astype(np.float32)}
    if cache:
        fich.parent.mkdir(exist_ok=True)
        np.savez_compressed(fich, **datos)
    return datos


if __name__ == "__main__":
    for r in sys.argv[1:]:
        print(r)
        d = extraer(r, guardar_fotogramas=True)
        print(f"  {len(d['t'])} muestras ({len(d['t']) / FPS / 60:.1f} min)")
