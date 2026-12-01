# -*- coding: utf-8 -*-
"""Rejilla de fotogramas de un intervalo (revisión visual).
Uso: python rejilla.py video.mp4 inicio fin paso salida.jpg"""
import sys

import cv2
import numpy as np


def main(video, t0, t1, paso, salida, columnas=6):
    t0, t1, paso = float(t0), float(t1), float(paso)
    cap = cv2.VideoCapture(video)
    imgs = []
    for t in np.arange(t0, t1 + 1e-6, paso):
        cap.set(cv2.CAP_PROP_POS_MSEC, t * 1000)
        ok, f = cap.read()
        f = cv2.resize(f, (320, 180)) if ok else np.zeros((180, 320, 3), np.uint8)
        cv2.putText(f, f"{t:.0f}s", (6, 22), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (0, 255, 255), 2)
        imgs.append(f)
    while len(imgs) % columnas:
        imgs.append(np.zeros_like(imgs[0]))
    filas = [np.hstack(imgs[i:i + columnas]) for i in range(0, len(imgs), columnas)]
    cv2.imwrite(salida, np.vstack(filas), [cv2.IMWRITE_JPEG_QUALITY, 80])


if __name__ == "__main__":
    main(*sys.argv[1:])
