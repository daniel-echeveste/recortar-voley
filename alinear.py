# -*- coding: utf-8 -*-
"""
alinear.py - Obtiene la "verdad" de rallies a partir de un par de vídeos:
el original sin editar y la versión editada a mano (solo rallies).

Idea:
  1. Se extrae el audio de ambos a 8 kHz mono.
  2. Se calcula una huella espectral (energía logarítmica en bandas, 100 fps).
  3. Cada trozo de 2 s del editado se busca en el original (correlación por FFT).
  4. Los trozos consecutivos con el mismo desfase (t_original - t_editado)
     pertenecen al mismo tramo = un rally.
  5. Se afina el desfase con la forma de onda y se localiza el punto exacto
     de cada corte dentro del editado.

Uso:
  python alinear.py original.mp4 editado.mp4 --salida verdad.csv
"""
import argparse
import subprocess
import sys
from pathlib import Path

import numpy as np
from scipy import signal

from utilidades import cargar_audio

SR = 8000          # frecuencia de muestreo de trabajo
FPS_HUELLA = 100   # fotogramas de huella por segundo
HOP = SR // FPS_HUELLA


def huella(audio):
    """Energía log en 24 bandas, normalizada por banda (media 0, desv. 1)."""
    f, t, S = signal.stft(audio, fs=SR, nperseg=256, noverlap=256 - HOP,
                          boundary=None, padded=False)
    P = np.abs(S) ** 2
    # Bandas logarítmicas entre 100 Hz y 3.8 kHz
    bordes = np.geomspace(100, 3800, 25)
    bandas = []
    for lo, hi in zip(bordes[:-1], bordes[1:]):
        m = (f >= lo) & (f < hi)
        bandas.append(np.log(P[m].sum(axis=0) + 1e-6))
    H = np.array(bandas)
    # Se usa la derivada temporal: resalta cambios y elimina el nivel absoluto
    H = np.diff(H, axis=1, prepend=H[:, :1])
    H = (H - H.mean(axis=1, keepdims=True)) / (H.std(axis=1, keepdims=True) + 1e-9)
    return H.astype(np.float32)


def buscar_trozo(H_orig_fft, n_fft, trozo):
    """Correlación cruzada (suma sobre bandas) del trozo contra todo el original.
    Devuelve (mejor_posición_en_fotogramas, puntuación normalizada)."""
    L = trozo.shape[1]
    T = np.fft.rfft(trozo[:, ::-1], n=n_fft, axis=1)
    corr = np.fft.irfft((H_orig_fft * T).sum(axis=0), n=n_fft)
    corr = corr[L - 1:]  # corr[k] = coincidencia empezando en k
    k = int(np.argmax(corr))
    return k, corr[k] / (trozo.size)


def afinar(orig, edit, t_edit, desfase, rango=0.05, dur=1.0):
    """Afina el desfase (s) usando la forma de onda en una ventana de 'dur' s."""
    a = int(t_edit * SR)
    seg = edit[a:a + int(dur * SR)]
    b0 = int((t_edit + desfase - rango) * SR)
    b1 = int((t_edit + desfase + rango + dur) * SR)
    if b0 < 0 or b1 > len(orig) or len(seg) < SR // 4:
        return desfase, 0.0
    ref = orig[b0:b1]
    c = signal.correlate(ref, seg, mode="valid")
    k = int(np.argmax(c))
    # Correlación normalizada (calidad del ajuste)
    trozo_ref = ref[k:k + len(seg)]
    nc = c[k] / (np.linalg.norm(seg) * np.linalg.norm(trozo_ref) + 1e-9)
    return (b0 + k) / SR - t_edit, float(nc)


def punto_de_corte(orig, edit, t0, t1, d_a, d_b):
    """Dentro del editado entre t0 y t1 hay un corte: antes vale el desfase d_a,
    después d_b. Se busca el instante que mejor separa ambos (error mínimo)."""
    a, b = int(t0 * SR), int(t1 * SR)
    e = edit[a:b]
    oa = orig[a + int(d_a * SR): b + int(d_a * SR)]
    ob = orig[a + int(d_b * SR): b + int(d_b * SR)]
    n = min(len(e), len(oa), len(ob))
    e, oa, ob = e[:n], oa[:n], ob[:n]
    # Ganancia: el editado puede tener otro volumen
    ga = np.dot(e, oa) / (np.dot(oa, oa) + 1e-9)
    gb = np.dot(e, ob) / (np.dot(ob, ob) + 1e-9)
    err_a = (e - ga * oa) ** 2
    err_b = (e - gb * ob) ** 2
    # coste(k) = error usando A antes de k + error usando B después de k
    coste = np.concatenate([[0], np.cumsum(err_a)]) + \
        np.concatenate([np.cumsum(err_b[::-1])[::-1], [0]])
    k = int(np.argmin(coste))
    return t0 + k / SR


def alinear(ruta_orig, ruta_edit, trozo_s=2.0, paso_s=0.5, verbose=True):
    orig = cargar_audio(ruta_orig, SR)
    edit = cargar_audio(ruta_edit, SR)
    Ho, He = huella(orig), huella(edit)
    L = int(trozo_s * FPS_HUELLA)
    n_fft = 1 << int(np.ceil(np.log2(Ho.shape[1] + L)))
    Ho_fft = np.fft.rfft(Ho, n=n_fft, axis=1)

    # 1) Búsqueda gruesa de cada trozo
    filas = []
    paso = int(paso_s * FPS_HUELLA)
    for i in range(0, He.shape[1] - L, paso):
        k, s = buscar_trozo(Ho_fft, n_fft, He[:, i:i + L])
        filas.append((i / FPS_HUELLA, (k - i) / FPS_HUELLA, s))
    filas = np.array(filas)  # columnas: t_edit, desfase, puntuación

    # 2) Agrupar trozos consecutivos con el mismo desfase (tolerancia 0.1 s)
    grupos = []
    for t, d, s in filas:
        if grupos and abs(d - grupos[-1]["d"]) < 0.1:
            grupos[-1]["t1"] = t
            grupos[-1]["ds"].append(d)
            grupos[-1]["s"].append(s)
        else:
            grupos.append({"t0": t, "t1": t, "d": d, "ds": [d], "s": [s]})
    # Los grupos de un solo trozo suelen ser trozos que cruzan un corte: fuera
    grupos = [g for g in grupos if len(g["ds"]) >= 2]
    # Unir grupos consecutivos con el mismo desfase (separados por un trozo malo)
    unidos = []
    for g in grupos:
        g["d"] = float(np.median(g["ds"]))
        if unidos and abs(g["d"] - unidos[-1]["d"]) < 0.1:
            unidos[-1]["t1"] = g["t1"]
            unidos[-1]["ds"] += g["ds"]
            unidos[-1]["s"] += g["s"]
        else:
            unidos.append(g)
    grupos = unidos

    # 3) Afinar desfase de cada grupo con la forma de onda
    for g in grupos:
        t_mid = (g["t0"] + g["t1"] + trozo_s) / 2 - 0.5
        g["d"], g["nc"] = afinar(orig, edit, t_mid, g["d"])

    # 4) Localizar cortes exactos entre grupos consecutivos
    dur_edit = len(edit) / SR
    cortes = [0.0]
    for ga, gb in zip(grupos[:-1], grupos[1:]):
        # El corte está entre el final del último trozo bueno de A y el
        # comienzo del primero de B (con un pequeño margen)
        t0 = max(ga["t1"] + trozo_s - 0.5, ga["t0"])
        t1 = gb["t0"] + 0.5
        if t1 <= t0:
            t0, t1 = gb["t0"] - 0.25, ga["t1"] + trozo_s + 0.25
        cortes.append(punto_de_corte(orig, edit, t0, t1, ga["d"], gb["d"]))
    cortes.append(dur_edit)

    rallies = []
    for i, g in enumerate(grupos):
        e0, e1 = cortes[i], cortes[i + 1]
        rallies.append({
            "rally": i + 1,
            "inicio": round(e0 + g["d"], 3),
            "fin": round(e1 + g["d"], 3),
            "duracion": round(e1 - e0, 3),
            "inicio_editado": round(e0, 3),
            "calidad": round(g["nc"], 3),
        })
    return rallies, filas


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("original")
    ap.add_argument("editado")
    ap.add_argument("--salida", required=True, help="CSV de salida")
    args = ap.parse_args()

    import pandas as pd
    rallies, _ = alinear(args.original, args.editado)
    df = pd.DataFrame(rallies)
    df.to_csv(args.salida, index=False)
    print(df.to_string(index=False))


if __name__ == "__main__":
    sys.exit(main())
