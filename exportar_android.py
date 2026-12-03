# -*- coding: utf-8 -*-
"""
exportar_android.py - Prepara los modelos para la app Android (LCBV-Autorrecorte).

  1. Convierte los modelos .joblib (árboles de gradiente de scikit-learn) a un
     formato binario sencillo que lee la app en Kotlin:
         android/app/src/main/assets/modelos/<nombre>.arb
  2. (con --referencias) guarda, para cada vídeo de prueba, los resultados
     intermedios de Python (matriz, probabilidades, tramos...) en
     trabajo/android_ref_<video>.npz. Las pruebas del módulo "nucleo" comparan
     la versión Kotlin con ellos.

Ejecutar después de entrenar.py:
    python exportar_android.py [--referencias]

Formato .arb (little-endian):
    "LCBVARB1"  (8 bytes)
    int32 nº de señales,   por cada una: cadena (int32 longitud + UTF-8)
    int32 nº de columnas,  por cada una: cadena  (nombres de la matriz, para comprobar)
    float64 predicción base (log-odds)
    int32 nº de árboles; por cada árbol: int32 nº de nodos y por nodo:
        int32 columna, float64 umbral, int8 nan_a_izquierda, int32 izq, int32 der,
        int8 es_hoja, float64 valor
"""
import argparse
import os
import struct
import tomllib
from pathlib import Path

import joblib
import numpy as np
import pandas as pd

import detector as D
from caracteristicas import extraer

RAIZ = Path(__file__).resolve().parent
DESTINO = RAIZ / "android" / "app" / "src" / "main" / "assets" / "modelos"
CARPETA = Path(os.environ.get("VOLEY_VIDEOS", RAIZ / "videos"))


def cadena(s):
    b = s.encode("utf-8")
    return struct.pack("<i", len(b)) + b


def exportar_modelo(paquete, nombres, destino):
    m = paquete["modelo"]
    assert m.n_trees_per_iteration_ == 1, "solo clasificación binaria"
    out = bytearray(b"LCBVARB1")
    out += struct.pack("<i", len(paquete["senales"]))
    for s in paquete["senales"]:
        out += cadena(s)
    out += struct.pack("<i", len(nombres))
    for s in nombres:
        out += cadena(s)
    out += struct.pack("<d", float(np.ravel(m._baseline_prediction)[0]))
    out += struct.pack("<i", len(m._predictors))
    for (arbol,) in m._predictors:
        nodos = arbol.nodes
        assert not nodos["is_categorical"].any()
        out += struct.pack("<i", len(nodos))
        for nd in nodos:
            out += struct.pack("<idbiibd", int(nd["feature_idx"]), float(nd["num_threshold"]),
                               int(nd["missing_go_to_left"]), int(nd["left"]), int(nd["right"]),
                               int(nd["is_leaf"]), float(nd["value"]))
    destino.write_bytes(bytes(out))
    print(f"  {destino.name}: {len(m._predictors)} árboles, {len(nombres)} columnas, "
          f"{len(out) / 1024:.0f} KB")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--referencias", action="store_true")
    args = ap.parse_args()
    DESTINO.mkdir(parents=True, exist_ok=True)
    cfg = tomllib.loads((RAIZ / "config.toml").read_text(encoding="utf-8"))

    # Una matriz cualquiera sirve para obtener los nombres de columnas
    datos_ej = extraer(CARPETA / "video3_sin_editar.mp4", progreso=False)
    modelos = {}
    for modo in ("solo-movimiento", "con-silbato"):
        p = joblib.load(RAIZ / "modelos" / f"modelo_{modo}.joblib")
        _, nombres = D.construir_matriz(datos_ej, p["senales"])
        exportar_modelo(p, nombres, DESTINO / f"modelo_{modo}.arb")
        modelos[modo] = p
    rev = joblib.load(RAIZ / "modelos" / "revisor.joblib")
    n_rev = D.caracteristicas_tramos(datos_ej, np.zeros(len(datos_ej["t"])), [(1.0, 3.0)]).shape[1]
    exportar_modelo(rev, [f"r{j}" for j in range(n_rev)], DESTINO / "revisor.arb")

    if not args.referencias:
        return
    for k in ("video1", "video2", "video3"):
        d = extraer(CARPETA / f"{k}_sin_editar.mp4", progreso=False)
        tiene, n_pit = D.hay_silbato(d, cfg["silbato"])
        modo = "con-silbato" if tiene else "solo-movimiento"
        p = modelos[modo]
        X, _ = D.construir_matriz(d, p["senales"])
        prob = p["modelo"].predict_proba(X)[:, 1]
        adapt = D.adaptar(prob, X, cfg["deteccion"]["adaptacion"])
        tramos = D.tramos_candidatos(adapt, cfg["deteccion"])
        q = rev["modelo"].predict_proba(D.caracteristicas_tramos(d, adapt, tramos))[:, 1] \
            if tramos else np.zeros(0)
        der = D.senales_derivadas(d)
        verdad = pd.read_csv(RAIZ / f"verdad_{k}.csv")
        np.savez_compressed(RAIZ / "trabajo" / f"android_ref_{k}.npz",
                            modo=np.array(modo), pitidos=np.array(n_pit), X=X,
                            prob=prob, adapt=adapt, tramos=np.array(tramos).reshape(-1, 2),
                            revision=q, verdad=verdad[["inicio", "fin"]].to_numpy(),
                            **{f"der_{a}": b for a, b in der.items()})
        print(f"  referencia {k}: modo {modo}, X {X.shape}, {len(tramos)} tramos")


if __name__ == "__main__":
    main()
