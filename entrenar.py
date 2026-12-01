# -*- coding: utf-8 -*-
"""
entrenar.py - Entrena los modelos finales con TODOS los pares disponibles.

Cada par es un vídeo original y su CSV de verdad (generado con alinear.py).
Por defecto usa los tres vídeos de prueba; para añadir más partidos:

    python alinear.py original.mp4 editado.mp4 --salida verdad_videoN.csv
    python entrenar.py --par original.mp4 verdad_videoN.csv  (repetible)

Cuantos más partidos distintos (cámaras, playas, con/sin árbitro), mejor generaliza.
"""
import argparse
import os
from pathlib import Path

import joblib
import numpy as np
import pandas as pd
from sklearn.ensemble import HistGradientBoostingClassifier

import detector as D
from caracteristicas import extraer

RAIZ = Path(__file__).resolve().parent
# Carpeta con los vídeos de entrenamiento (variable de entorno VOLEY_VIDEOS,
# o la carpeta "videos" junto a este script)
CARPETA = Path(os.environ.get("VOLEY_VIDEOS", Path(__file__).resolve().parent / "videos"))
PARES_DEFECTO = [
    (CARPETA / "video1_sin_editar.mp4", RAIZ / "verdad_video1.csv"),
    (CARPETA / "video2_sin_editar.mp4", RAIZ / "verdad_video2.csv"),
    (CARPETA / "video3_sin_editar.mp4", RAIZ / "verdad_video3.csv"),
]


def nuevo_modelo():
    return HistGradientBoostingClassifier(max_iter=300, learning_rate=0.05, max_leaf_nodes=15,
                                          min_samples_leaf=80, l2_regularization=1.0, random_state=0)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--par", nargs=2, action="append", metavar=("VIDEO", "CSV"))
    args = ap.parse_args()
    pares = [(Path(v), Path(c)) for v, c in (args.par or [])] or PARES_DEFECTO

    datos = []
    for v, c in pares:
        print(f"Cargando {v.name}...")
        ver = pd.read_csv(c)
        datos.append((extraer(v), list(zip(ver.inicio, ver.fin))))

    (RAIZ / "modelos").mkdir(exist_ok=True)
    for modo in ("solo-movimiento", "con-silbato"):
        senales = D.senales_de_modo(modo)
        X = np.vstack([D.construir_matriz(d, senales)[0] for d, _ in datos])
        y = np.concatenate([D.etiquetas(len(d["t"]), r) for d, r in datos])
        m = nuevo_modelo().fit(X, y)
        joblib.dump({"modelo": m, "senales": senales}, RAIZ / "modelos" / f"modelo_{modo}.joblib")
        print(f"Modelo '{modo}' entrenado con {len(y)} muestras ({y.mean():.0%} rally).")


if __name__ == "__main__":
    main()
