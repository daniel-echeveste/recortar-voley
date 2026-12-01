# -*- coding: utf-8 -*-
"""Comparación de una detección con la verdad (tus ediciones)."""
import numpy as np


def iou(a, b):
    inter = max(0.0, min(a[1], b[1]) - max(a[0], b[0]))
    union = max(a[1], b[1]) - min(a[0], b[0])
    return inter / union if union > 0 else 0.0


def comparar(pred, verdad, iou_min=0.3):
    """Empareja cada rally real con el detectado de mayor solapamiento (IoU).
    Devuelve un dict de métricas y la lista de emparejamientos."""
    pares = []
    for i, v in enumerate(verdad):
        for j, p in enumerate(pred):
            s = iou(v, p)
            if s >= iou_min:
                pares.append((s, i, j))
    pares.sort(reverse=True)
    usados_v, usados_p, emp = set(), set(), []
    for s, i, j in pares:
        if i not in usados_v and j not in usados_p:
            usados_v.add(i); usados_p.add(j); emp.append((i, j))
    err_ini = np.array([pred[j][0] - verdad[i][0] for i, j in emp])
    err_fin = np.array([pred[j][1] - verdad[i][1] for i, j in emp])
    # Métricas de tiempo: cuánto rally real queda cubierto y cuánto "sobra"
    def cubrir(segs, t):
        return sum(max(0.0, min(b, t[1]) - max(a, t[0])) for a, b in segs)
    t_verdad = sum(b - a for a, b in verdad)
    t_pred = sum(b - a for a, b in pred)
    t_comun = sum(cubrir(pred, v) for v in verdad)
    acertados = len(emp)
    r = {
        "reales": len(verdad), "detectados": len(pred), "acertados": acertados,
        "perdidos": len(verdad) - acertados, "falsos": len(pred) - acertados,
        "precision": acertados / max(len(pred), 1), "recall": acertados / max(len(verdad), 1),
        "err_ini_medio": float(np.mean(np.abs(err_ini))) if len(emp) else np.nan,
        "err_fin_medio": float(np.mean(np.abs(err_fin))) if len(emp) else np.nan,
        "sesgo_ini": float(np.median(err_ini)) if len(emp) else np.nan,
        "sesgo_fin": float(np.median(err_fin)) if len(emp) else np.nan,
        "tiempo_rally_cubierto": t_comun / max(t_verdad, 1e-9),
        "tiempo_sobrante": (t_pred - t_comun) / max(t_pred, 1e-9),
    }
    r["f1"] = 2 * r["precision"] * r["recall"] / max(r["precision"] + r["recall"], 1e-9)
    return r, emp


def formatear(r):
    return (f"acertados {r['acertados']:2d}/{r['reales']:2d} | perdidos {r['perdidos']:2d} | "
            f"falsos {r['falsos']:2d} | F1 {r['f1']:.2f} | err ini {r['err_ini_medio']:.2f}s "
            f"(sesgo {r['sesgo_ini']:+.2f}) | err fin {r['err_fin_medio']:.2f}s "
            f"(sesgo {r['sesgo_fin']:+.2f}) | rally cubierto {r['tiempo_rally_cubierto']:.0%} | "
            f"sobrante {r['tiempo_sobrante']:.0%}")
