# -*- coding: utf-8 -*-
"""Genera una hoja de fotogramas alrededor del inicio y fin de rallies (revisión visual).
Uso: python hoja_contactos.py video.mp4 verdad.csv salida.jpg rally1 rally2 ..."""
import sys

import cv2
import numpy as np
import pandas as pd

DESPL = [-2, -1, 0, 1, 2]  # segundos respecto al límite


def main(video, csv, salida, *rallies):
    ver = pd.read_csv(csv).set_index("rally")
    cap = cv2.VideoCapture(video)
    filas = []
    for r in map(int, rallies):
        for nombre in ("inicio", "fin"):
            t0 = ver.loc[r, nombre]
            fila = []
            for d in DESPL:
                cap.set(cv2.CAP_PROP_POS_MSEC, (t0 + d) * 1000)
                ok, f = cap.read()
                f = cv2.resize(f, (384, 216)) if ok else np.zeros((216, 384, 3), np.uint8)
                cv2.putText(f, f"R{r} {nombre} {d:+d}s", (6, 22), cv2.FONT_HERSHEY_SIMPLEX,
                            0.6, (0, 255, 255), 2)
                fila.append(f)
            filas.append(np.hstack(fila))
    cv2.imwrite(salida, np.vstack(filas), [cv2.IMWRITE_JPEG_QUALITY, 80])


if __name__ == "__main__":
    main(*sys.argv[1:])
