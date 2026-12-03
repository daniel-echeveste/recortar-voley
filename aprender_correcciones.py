# -*- coding: utf-8 -*-
"""
aprender_correcciones.py - Mejora el detector con las correcciones que envían
los usuarios desde la app Android y la web (panel de admin → Correcciones →
«Descargar para entrenar»).

Cada corrección trae las SEÑALES del partido (no el vídeo) y lo que marcó el
usuario: clips correctos, clips que no son un punto, inicios/finales
corregidos y puntos que faltaban. Con eso se reconstruye la "verdad" de ese
partido y se usa como un vídeo de entrenamiento más.

Uso:
    python aprender_correcciones.py correcciones.zip            → solo informe
    python aprender_correcciones.py correcciones.zip --aplicar  → si mejora, instala
                                                                  los modelos nuevos

Validación (para no empeorar nunca sin darnos cuenta):
  1. Cada partido corregido se evalúa con modelos entrenados SIN él y se compara
     con lo que dan los modelos actuales.
  2. Los 3 vídeos originales se evalúan dejando cada uno fuera, con y sin las
     correcciones, para comprobar que no empeoran.
Solo con --aplicar, y si (1) mejora y (2) no baja más de 0.01 de F1, se
sustituyen los modelos de modelos/ (copia de seguridad en modelos/anteriores/)
y se exportan para la app Android.
"""
import argparse
import json
import os
import shutil
import sys
import time
import tomllib
import zipfile
from pathlib import Path

import joblib
import numpy as np
import pandas as pd

import detector as D
import entrenar as E
from caracteristicas import extraer
from evaluar import comparar

RAIZ = Path(__file__).resolve().parent
CFG = tomllib.loads((RAIZ / "config.toml").read_text(encoding="utf-8"))
CLAVES_SENALES = ["mov_frac", "mov_media", "flujo_med", "flujo_p95", "blobs_alto", "blobs_todos",
                  "personas_mov", "disp_x", "rms_db", "golpes", "silbato", "silbato_hz", "celdas"]


# ----------------------------------------------------------------------------
# Lectura de las correcciones
# ----------------------------------------------------------------------------
def verdad_de_correccion(c):
    """Rallies "reales" según el usuario, en el mismo criterio que las ediciones
    a mano (sin el margen extra del final, que se añade después al recortar)."""
    margen = float((c.get("margenes") or {}).get("despues", 0.0))
    antes = float((c.get("margenes") or {}).get("antes", 0.0))
    verdad = []
    for r in c["rallies"]:
        estado = r.get("estado", "ok")
        if estado == "falso":
            continue
        ini = float(r.get("inicio_corregido", r["inicio"]))
        fin = float(r.get("fin_corregido", r["fin"]))
        verdad.append((ini + antes, max(ini + antes + 0.5, fin - margen)))
    for f in c.get("faltan", []):
        verdad.append((float(f["inicio"]), max(float(f["inicio"]) + 0.5, float(f["fin"]) - margen)))
    return sorted(verdad)


def cargar_correcciones(origen):
    """Lee el ZIP (o carpeta) del panel de admin → lista de partidos."""
    partidos = []
    if Path(origen).is_dir():
        archivos = {p.name: p.read_bytes() for p in Path(origen).iterdir() if p.is_file()}
    else:
        with zipfile.ZipFile(origen) as z:
            archivos = {Path(n).name: z.read(n) for n in z.namelist() if not n.endswith("/")}
    tmp = RAIZ / "trabajo" / "correcciones_tmp"
    tmp.mkdir(parents=True, exist_ok=True)
    for nombre, contenido in sorted(archivos.items()):
        if not nombre.endswith(".json"):
            continue
        ident = nombre[:-5]
        npz = archivos.get(ident + ".npz")
        if npz is None:
            print(f"  {ident}: sin señales, se omite")
            continue
        c = json.loads(contenido.decode("utf-8"))
        ruta = tmp / f"{ident}.npz"
        ruta.write_bytes(npz)
        try:
            d = dict(np.load(ruta))
        except Exception as e:
            print(f"  {ident}: señales ilegibles ({e}), se omite")
            continue
        faltan = [k for k in CLAVES_SENALES if k not in d]
        if faltan:
            print(f"  {ident}: faltan señales {faltan}, se omite")
            continue
        n = len(d["mov_frac"])
        d["celdas"] = np.asarray(d["celdas"], dtype=np.float32).reshape(n, 6, 8)
        d["t"] = (np.arange(n) / D.FPS).astype(np.float32)
        verdad = verdad_de_correccion(c)
        if not verdad:
            print(f"  {ident}: sin ningún rally correcto, se omite")
            continue
        i0 = int(float(c.get("empieza_en") or 0) * D.FPS)
        partidos.append({"id": ident, "d": d, "verdad": verdad, "i0": i0, "origen": c.get("origen", "?"),
                         "marcas": c})
    return partidos


def cargar_originales():
    carpeta = Path(os.environ.get("VOLEY_VIDEOS", RAIZ / "videos"))
    out = []
    for k in ("video1", "video2", "video3"):
        v, csv = carpeta / f"{k}_sin_editar.mp4", RAIZ / f"verdad_{k}.csv"
        if not csv.exists():
            continue
        try:
            d = extraer(v, progreso=False)      # usa la caché de trabajo/ si existe
        except Exception as e:
            print(f"  {k}: no disponible ({e})")
            continue
        ver = pd.read_csv(csv)
        out.append({"id": k, "d": d, "verdad": list(zip(ver.inicio, ver.fin)), "i0": 0, "origen": "original"})
    return out


# ----------------------------------------------------------------------------
# Entrenamiento y detección
# ----------------------------------------------------------------------------
def matriz_y(p, senales):
    X, _ = D.construir_matriz(p["d"], senales)
    y = D.etiquetas(len(p["d"]["t"]), p["verdad"])
    return X[p["i0"]:], y[p["i0"]:]


def entrenar_modo(partidos, modo):
    senales = D.senales_de_modo(modo)
    Xs, ys = zip(*(matriz_y(p, senales) for p in partidos))
    return {"modelo": E.nuevo_modelo().fit(np.vstack(Xs), np.concatenate(ys)), "senales": senales}


def modo_de(p):
    return "con-silbato" if D.hay_silbato(p["d"], CFG["silbato"])[0] else "solo-movimiento"


def detectar(p, paquete, revisor):
    """Tramos detectados (sin márgenes) con la misma lógica que recortar.py."""
    X, _ = D.construir_matriz(p["d"], paquete["senales"])
    prob = paquete["modelo"].predict_proba(X)[:, 1]
    prob[:p["i0"]] = 0
    prob = D.adaptar(prob, X, CFG["deteccion"]["adaptacion"])
    prob[:p["i0"]] = 0
    tramos = D.tramos_candidatos(prob, CFG["deteccion"])
    rev = CFG.get("revision", {})
    if revisor is not None and rev.get("activar", True):
        tramos, _ = D.revisar(p["d"], prob, tramos, revisor, rev.get("corte", 0.5), rev.get("confianza_maxima", 0.6))
    return tramos


def f1(p, tramos):
    return comparar(tramos, p["verdad"])[0]


# ----------------------------------------------------------------------------
def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("correcciones", help="ZIP descargado del panel de admin (o carpeta)")
    ap.add_argument("--aplicar", action="store_true", help="instalar los modelos nuevos si mejoran")
    args = ap.parse_args()
    for flujo in (sys.stdout, sys.stderr):     # consolas de Windows en cp1252
        if hasattr(flujo, "reconfigure"):
            flujo.reconfigure(encoding="utf-8", errors="replace")

    print("Leyendo correcciones...")
    nuevos = cargar_correcciones(args.correcciones)
    if not nuevos:
        print("No hay correcciones utilizables.")
        return 1
    for p in nuevos:
        c = p["marcas"]
        falsos = sum(r.get("estado") == "falso" for r in c["rallies"])
        print(f"  {p['id']} ({p['origen']}): {len(c['rallies'])} clips, {falsos} falsos, "
              f"{len(c.get('faltan', []))} faltaban → {len(p['verdad'])} rallies")
    print("Cargando los vídeos originales (caché)...")
    originales = cargar_originales()
    todos = originales + nuevos

    actuales = {m: joblib.load(RAIZ / "modelos" / f"modelo_{m}.joblib") for m in ("solo-movimiento", "con-silbato")}
    rev_actual = joblib.load(RAIZ / "modelos" / "revisor.joblib")["modelo"] if (RAIZ / "modelos" / "revisor.joblib").exists() else None

    # 1) Partidos corregidos: modelos actuales frente a modelos entrenados sin ese partido
    print("\n1) Partidos corregidos (cada uno con modelos que no lo han visto)")
    mejora = []
    for p in nuevos:
        modo = modo_de(p)
        r0 = f1(p, detectar(p, actuales[modo], rev_actual))
        resto = [q for q in todos if q is not p]
        cand = entrenar_modo(resto, modo)
        r1 = f1(p, detectar(p, cand, rev_actual))
        mejora.append(r1["f1"] - r0["f1"])
        print(f"  {p['id']}: F1 {r0['f1']:.3f} → {r1['f1']:.3f}  (falsos {r0['falsos']} → {r1['falsos']}, "
              f"perdidos {r0['perdidos']} → {r1['perdidos']})")

    # 2) Originales: dejando cada uno fuera, sin y con las correcciones
    print("\n2) Vídeos originales (cada uno fuera), sin → con correcciones")
    caida = []
    for p in originales:
        modo = modo_de(p)
        otros = [q for q in originales if q is not p]
        base = entrenar_modo(otros, modo)
        cand = entrenar_modo(otros + nuevos, modo)
        a, b = f1(p, detectar(p, base, rev_actual)), f1(p, detectar(p, cand, rev_actual))
        caida.append(b["f1"] - a["f1"])
        print(f"  {p['id']}: F1 {a['f1']:.3f} → {b['f1']:.3f}")

    m1 = float(np.mean(mejora))
    m2 = float(np.min(caida)) if caida else 0.0
    acepta = m1 > 0 and m2 >= -0.01
    print(f"\nMejora media en partidos corregidos: {m1:+.3f} | peor cambio en originales: {m2:+.3f}")
    print("→ Los modelos nuevos " + ("MEJORAN" if acepta else "NO mejoran lo suficiente"))

    if not args.aplicar:
        print("\n(Solo informe. Usa --aplicar para instalarlos si mejoran.)")
        return 0
    if not acepta:
        print("No se instala nada.")
        return 0

    print("\nEntrenando los modelos finales con todo...")
    copia = RAIZ / "modelos" / "anteriores" / time.strftime("%Y%m%d_%H%M%S")
    copia.mkdir(parents=True, exist_ok=True)
    for f in (RAIZ / "modelos").glob("*.joblib"):
        shutil.copy2(f, copia / f.name)
    for modo in ("solo-movimiento", "con-silbato"):
        joblib.dump(entrenar_modo(todos, modo), RAIZ / "modelos" / f"modelo_{modo}.joblib")
    revisor, n = E.entrenar_revisor([(p["d"], p["verdad"]) for p in todos], CFG)
    joblib.dump({"modelo": revisor, "senales": D.SENALES_REVISION}, RAIZ / "modelos" / "revisor.joblib")
    print(f"Modelos instalados (copia de los anteriores en {copia}). Revisor con {n} tramos.")
    import subprocess
    subprocess.run([sys.executable, str(RAIZ / "exportar_android.py")], check=True)
    print("\nSiguientes pasos: construir_exe.ps1 (PC) y subir versionCode + gradlew :app:bundleRelease (Android).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
