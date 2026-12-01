# -*- coding: utf-8 -*-
"""Exploración: golpes al balón (sonidos impulsivos) y márgenes de la verdad."""
import sys

import numpy as np
import pandas as pd
from scipy import signal

from utilidades import cargar_audio

SR = 16000


def golpes(audio, umbral=6.0):
    """Detecta transitorios: flujo espectral (aumento brusco de energía) en
    500-6000 Hz, normalizado por la mediana local. Devuelve tiempos y fuerza."""
    f, t, S = signal.stft(audio, fs=SR, nperseg=512, noverlap=512 - 80,
                          boundary=None, padded=False)
    t = t + 256 / SR
    m = (f >= 500) & (f < 6000)
    L = np.log1p(np.abs(S[m]) * 100)
    flujo = np.maximum(np.diff(L, axis=1, prepend=L[:, :1]), 0).sum(axis=0)
    # Normalización por la mediana de los 3 s alrededor (robusto al ruido de fondo)
    win = int(3 * SR / 80)
    from scipy.ndimage import median_filter
    base = median_filter(flujo, size=win) + 1e-6
    z = flujo / base
    picos, _ = signal.find_peaks(z, height=umbral, distance=int(0.15 * SR / 80))
    return t[picos], z[picos]


def main(video, csv):
    audio = cargar_audio(video, SR)
    tg, zg = golpes(audio)
    ver = pd.read_csv(csv)
    print(f"Golpes detectados en todo el vídeo: {len(tg)}")
    filas = []
    for _, r in ver.iterrows():
        dentro = tg[(tg >= r.inicio - 0.5) & (tg <= r.fin + 0.5)]
        n_fuera = ((tg >= r.inicio - 10) & (tg < r.inicio - 0.5)).sum()
        primero = dentro[0] - r.inicio if len(dentro) else np.nan
        ultimo = r.fin - dentro[-1] if len(dentro) else np.nan
        filas.append((r.rally, round(r.fin - r.inicio, 2), len(dentro), round(primero, 2),
                      round(ultimo, 2), n_fuera))
    df = pd.DataFrame(filas, columns=["rally", "dur", "golpes", "1er_golpe-ini", "fin-ult_golpe",
                                      "golpes_10s_antes"])
    print(df.to_string(index=False))
    print(df.describe().round(2).to_string())


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
