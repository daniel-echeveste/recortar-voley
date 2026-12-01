# -*- coding: utf-8 -*-
"""
experimentos.py - Iteraciones de ajuste del detector con validación cruzada
"dejando un vídeo fuera": se entrena/ajusta con los demás y se mide en el que
queda fuera. Así ningún resultado está medido sobre datos usados para ajustar.

Uso: python experimentos.py [iteracion ...]
"""
import itertools
import os
import sys
import tomllib
from pathlib import Path

import numpy as np
import pandas as pd
from scipy.ndimage import uniform_filter1d
from sklearn.ensemble import HistGradientBoostingClassifier

import detector as D
from caracteristicas import extraer
from evaluar import comparar, formatear

# Carpeta con los vídeos de entrenamiento (variable de entorno VOLEY_VIDEOS,
# o la carpeta "videos" junto a este script)
CARPETA = Path(os.environ.get("VOLEY_VIDEOS", Path(__file__).resolve().parent / "videos"))
VIDEOS = {
    "video1": (CARPETA / "video1_sin_editar.mp4", "verdad_video1.csv"),
    "video2": (CARPETA / "video2_sin_editar.mp4", "verdad_video2.csv"),
    "video3": (CARPETA / "video3_sin_editar.mp4", "verdad_video3.csv"),
}
CFG = tomllib.loads(Path("config.toml").read_text(encoding="utf-8"))


def cargar():
    datos = {}
    for k, (v, csv) in VIDEOS.items():
        d = extraer(v)
        ver = pd.read_csv(csv)
        datos[k] = {"d": d, "verdad": list(zip(ver.inicio, ver.fin)),
                    "dur": len(d["t"]) / D.FPS}
    return datos


def modelo():
    return HistGradientBoostingClassifier(max_iter=300, learning_rate=0.05, max_leaf_nodes=15,
                                          min_samples_leaf=80, l2_regularization=1.0,
                                          random_state=0)


ADAPTAR = "ninguno"   # lo cambian las iteraciones 4 y 5


def prob_fuera(datos, senales, entrenar_con, probar_en):
    X = np.vstack([D.construir_matriz(datos[k]["d"], senales)[0] for k in entrenar_con])
    y = np.concatenate([D.etiquetas(len(datos[k]["d"]["t"]), datos[k]["verdad"]) for k in entrenar_con])
    m = modelo().fit(X, y)
    xt = D.construir_matriz(datos[probar_en]["d"], senales)[0]
    return D.adaptar(m.predict_proba(xt)[:, 1], xt, ADAPTAR)


# Rejilla de parámetros de postproceso a explorar
REJILLA = {
    "umbral": [0.4, 0.5, 0.6],
    "umbral_continuar": [0.25, 0.35, 0.45],
    "suavizado": [0.5, 1.0, 2.0],
    "unir_huecos": [1.0, 2.0, 3.0],
    "duracion_minima": [2.0, 3.0],
}


def puntuacion(r):
    """Objetivo de ajuste: F1 de rallies, penalizando el error de límites."""
    if r["acertados"] == 0:
        return 0.0
    return r["f1"] - 0.03 * (r["err_ini_medio"] + r["err_fin_medio"])


def ajustar_post(probs, datos, claves):
    """Busca los parámetros de postproceso que maximizan la puntuación media
    en los vídeos 'claves' (con probabilidades fuera de muestra)."""
    mejor, mejor_p = -1e9, None
    nombres = list(REJILLA)
    for valores in itertools.product(*REJILLA.values()):
        p = dict(zip(nombres, valores))
        if p["umbral_continuar"] > p["umbral"]:
            continue
        cd = {**CFG["deteccion"], **p}
        cm = {"antes": 0.0, "despues": 0.0}
        rs = [comparar(D.postprocesar(probs[k], cd, cm, datos[k]["dur"]), datos[k]["verdad"])[0]
              for k in claves]
        s = np.mean([puntuacion(r) for r in rs])
        if s > mejor:
            mejor, mejor_p = s, p
    # Márgenes: corrigen el sesgo medio de inicio/fin
    cd = {**CFG["deteccion"], **mejor_p}
    rs = [comparar(D.postprocesar(probs[k], cd, {"antes": 0, "despues": 0}, datos[k]["dur"]),
                   datos[k]["verdad"])[0] for k in claves]
    antes = float(np.clip(np.nanmean([r["sesgo_ini"] for r in rs]), -1.5, 3))
    despues = float(np.clip(-np.nanmean([r["sesgo_fin"] for r in rs]), -1.5, 3))
    return mejor_p, {"antes": round(antes, 2), "despues": round(despues, 2)}


def validar(datos, senales, titulo, claves_test=None):
    """Validación dejando un vídeo fuera, con ajuste anidado del postproceso."""
    print(f"\n=== {titulo} ===")
    claves = list(datos)
    res = {}
    for test in (claves_test or claves):
        train = [k for k in claves if k != test]
        # Probabilidades fuera de muestra para los de entrenamiento (para ajustar
        # el postproceso sin trampas): cada uno predicho por un modelo entrenado
        # con el otro.
        probs_tr = {k: prob_fuera(datos, senales, [o for o in train if o != k], k) for k in train}
        post, marg = ajustar_post(probs_tr, datos, train)
        prob_t = prob_fuera(datos, senales, train, test)
        cd = {**CFG["deteccion"], **post}
        pred = D.postprocesar(prob_t, cd, marg, datos[test]["dur"])
        r, _ = comparar(pred, datos[test]["verdad"])
        res[test] = (r, post, marg, prob_t, pred)
        print(f"  {test} (ajustado con {'+'.join(train)}): {formatear(r)}")
        # Misma métrica ignorando lo anterior al partido (calentamiento)
        t_ini = datos[test]["verdad"][0][0] - 20
        r2, _ = comparar([p for p in pred if p[0] >= t_ini], datos[test]["verdad"])
        print(f"      solo partido (desde {t_ini:.0f}s): {formatear(r2)}")
        print(f"      postproceso: {post} márgenes: {marg}")
    return res


def iteracion_0(datos):
    """Línea base sin aprendizaje: umbral sobre el movimiento en la zona de pista
    suavizado. Se ajusta el umbral en un vídeo y se prueba en los otros."""
    print("\n=== Iteración 0: regla simple (umbral sobre movimiento suavizado) ===")
    def score(d):
        der = D.senales_derivadas(d)
        x = D._normalizar(der["mov_zona"]) + D._normalizar(d["flujo_p95"])
        x = uniform_filter1d(x, 3 * D.FPS)
        # A "probabilidad" con una logística centrada en 0
        return x
    for ajuste in datos:
        s_aj = score(datos[ajuste]["d"])
        mejor = (-1e9, None)
        for u in np.linspace(-0.5, 2.5, 31):
            p = 1 / (1 + np.exp(-(s_aj - u) * 4))
            pred = D.postprocesar(p, CFG["deteccion"], {"antes": 0, "despues": 0}, datos[ajuste]["dur"])
            r, _ = comparar(pred, datos[ajuste]["verdad"])
            if puntuacion(r) > mejor[0]:
                mejor = (puntuacion(r), u)
        u = mejor[1]
        for k in datos:
            p = 1 / (1 + np.exp(-(score(datos[k]["d"]) - u) * 4))
            pred = D.postprocesar(p, CFG["deteccion"], {"antes": 0, "despues": 0}, datos[k]["dur"])
            r, _ = comparar(pred, datos[k]["verdad"])
            marca = "(ajuste)" if k == ajuste else "(prueba)"
            print(f"  umbral de {ajuste} → {k} {marca}: {formatear(r)}")


def main():
    its = sys.argv[1:] or ["0", "1", "2", "3"]
    datos = cargar()
    for k, v in datos.items():
        tiene, n = D.hay_silbato(v["d"], CFG["silbato"])
        print(f"{k}: {v['dur'] / 60:.1f} min, {len(v['verdad'])} rallies, pitidos {n} "
              f"→ {'CON' if tiene else 'SIN'} silbato (auto)")
    if "0" in its:
        iteracion_0(datos)
    if "1" in its:
        validar(datos, D.senales_de_modo("solo-movimiento", audio_general=False),
                "Iteración 1: clasificador, SOLO movimiento (vídeo)")
    if "2" in its:
        validar(datos, D.senales_de_modo("solo-movimiento", audio_general=True),
                "Iteración 2: movimiento + audio general (golpes, volumen)")
    if "3" in its:
        validar(datos, D.senales_de_modo("con-silbato", audio_general=True),
                "Iteración 3: movimiento + audio general + silbato")
    global ADAPTAR
    if "4" in its:
        ADAPTAR = "reescalar"
        validar(datos, D.senales_de_modo("solo-movimiento"), "Iteración 4: iter. 2 + reescalado por vídeo")
    if "5" in its:
        ADAPTAR = "auto-entrenamiento"
        validar(datos, D.senales_de_modo("solo-movimiento"), "Iteración 5: iter. 2 + auto-entrenamiento por vídeo")
    if "6" in its:
        ADAPTAR = "auto-entrenamiento"
        validar(datos, D.senales_de_modo("con-silbato"),
                "Iteración 6: con silbato + auto-entrenamiento (solo vídeos con árbitro)",
                claves_test=["video1", "video2"])


if __name__ == "__main__":
    main()
