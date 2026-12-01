# -*- coding: utf-8 -*-
"""Exploración: silbatos y golpes alrededor de los límites de la verdad."""
import sys

import numpy as np
import pandas as pd
from scipy import signal

from utilidades import cargar_audio

SR = 16000


def espectro(audio):
    f, t, S = signal.stft(audio, fs=SR, nperseg=1024, noverlap=1024 - 160,
                          boundary=None, padded=False)
    return f, t + 512 / SR, np.abs(S) ** 2


def tonalidad_silbato(f, P, lo=1800, hi=4500):
    """Pico espectral estrecho en lo-hi Hz frente a la energía de toda la banda.
    Un silbato concentra casi toda su energía en una sola frecuencia."""
    m = (f >= lo) & (f < hi)
    B = P[m]
    pico = B.max(axis=0)
    # Energía del pico (+-1 bin) frente al resto del espectro 300-7000 Hz
    total = P[(f >= 300) & (f < 7000)].sum(axis=0)
    idx = B.argmax(axis=0)
    cerca = np.array([B[max(i - 1, 0):i + 2, k].sum() for k, i in enumerate(idx)])
    return cerca / (total + 1e-12), f[m][idx]


def eventos(mask, t, min_dur):
    """Convierte una máscara booleana en lista de (inicio, fin) con duración mínima."""
    d = np.diff(np.concatenate([[0], mask.astype(int), [0]]))
    ini, fin = np.where(d == 1)[0], np.where(d == -1)[0]
    return [(t[a], t[b - 1]) for a, b in zip(ini, fin) if t[b - 1] - t[a] >= min_dur]


def main(video, csv):
    audio = cargar_audio(video, SR)
    f, t, P = espectro(audio)
    ton, fpk = tonalidad_silbato(f, P)
    ver = pd.read_csv(csv)
    sil = eventos(ton > 0.35, t, 0.15)
    print(f"Silbatos candidatos (tonalidad>0.35, >=0.15 s): {len(sil)}")
    for a, b in sil[:200]:
        k = np.searchsorted(t, (a + b) / 2)
        # Relación con la verdad
        dentro = ver[(ver.inicio - 5 <= a) & (a <= ver.fin + 5)]
        rel = ""
        if len(dentro):
            r = dentro.iloc[0]
            rel = f"rally {r.rally}: t-ini={a - r.inicio:+.2f}  t-fin={a - r.fin:+.2f}"
        print(f"  {a:8.2f}-{b:8.2f}  ({b - a:.2f}s, {fpk[k]:.0f} Hz)  {rel}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
