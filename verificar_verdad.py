# -*- coding: utf-8 -*-
"""Comprueba la verdad obtenida por alinear.py comparando fotogramas del editado
y del original justo después del inicio y justo antes del fin de cada tramo.
También comprueba que los tramos suman la duración del editado."""
import sys

import cv2
import numpy as np
import pandas as pd

from utilidades import info_video


def fotograma(cap, t):
    cap.set(cv2.CAP_PROP_POS_MSEC, t * 1000)
    ok, f = cap.read()
    if not ok:
        return None
    return cv2.resize(cv2.cvtColor(f, cv2.COLOR_BGR2GRAY), (160, 90)).astype(np.float32)


def similitud(a, b):
    a, b = a - a.mean(), b - b.mean()
    return float((a * b).sum() / (np.linalg.norm(a) * np.linalg.norm(b) + 1e-9))


def main(orig, edit, csv):
    df = pd.read_csv(csv)
    dur = info_video(edit)["duracion"]
    print(f"Suma de tramos: {df.duracion.sum():.2f} s  |  duración editado: {dur:.2f} s")
    co, ce = cv2.VideoCapture(orig), cv2.VideoCapture(edit)
    peores = []
    for _, r in df.iterrows():
        sims = []
        for dt in (0.3, r.duracion - 0.3):
            fe = fotograma(ce, r.inicio_editado + dt)
            fo = fotograma(co, r.inicio + dt)
            sims.append(similitud(fe, fo) if fe is not None and fo is not None else np.nan)
        peores.append(min(sims))
    df["sim_fotograma"] = np.round(peores, 3)
    print(df[["rally", "inicio", "fin", "duracion", "calidad", "sim_fotograma"]].to_string(index=False))
    print(f"Similitud mínima de fotograma: {np.nanmin(peores):.3f}")


if __name__ == "__main__":
    main(*sys.argv[1:4])
