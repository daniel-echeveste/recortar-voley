# -*- coding: utf-8 -*-
"""Diagnóstico: lista falsos positivos y rallies perdidos de un vídeo (validación
dejando ese vídeo fuera) y genera una rejilla de fotogramas de algunos de ellos."""
import sys

import numpy as np

import detector as D
import experimentos as E
from evaluar import comparar, iou


def main(test, salida_img=None):
    datos = E.cargar()
    senales = D.senales_de_modo("solo-movimiento")
    res = E.validar(datos, senales, f"diagnóstico {test}", claves_test=[test])
    r, post, marg, prob, pred = res[test]
    ver = datos[test]["verdad"]
    _, emp = comparar(pred, ver)
    usados_p = {j for _, j in emp}
    usados_v = {i for i, _ in emp}
    print("\nFALSOS POSITIVOS:")
    for j, (a, b) in enumerate(pred):
        if j not in usados_p:
            solape = max((iou((a, b), v) for v in ver), default=0)
            print(f"  {a:7.1f}-{b:7.1f} ({b - a:4.1f}s) prob media {prob[int(a*10):int(b*10)].mean():.2f}  IoU máx {solape:.2f}")
    print("PERDIDOS:")
    for i, (a, b) in enumerate(ver):
        if i not in usados_v:
            print(f"  {a:7.1f}-{b:7.1f} ({b - a:4.1f}s) prob media {prob[int(a*10):int(b*10)].mean():.2f}")


if __name__ == "__main__":
    main(*sys.argv[1:])
