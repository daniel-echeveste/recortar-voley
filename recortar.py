# -*- coding: utf-8 -*-
"""
recortar.py - Recorta automáticamente un vídeo de voley playa dejando solo los rallies.

Uso básico:
    python recortar.py video.mp4

Opciones:
    --salida CARPETA      dónde dejar los resultados (por defecto: <video>_recortado
                          junto al vídeo)
    --config FICHERO      archivo de configuración (por defecto: config.toml)
    --modo MODO           auto | solo-movimiento | con-silbato
    --solo-tiempos        no genera vídeo, solo CSV/EDL (rápido, para revisar)
    --sin-clips           no genera un clip por rally
    --json                imprime al final un resumen en JSON (para n8n/web)

Salida (en la carpeta de salida):
    <nombre>_rallies.mp4  vídeo final con todos los rallies unidos
    <nombre>_rallies.csv  tabla con inicio/fin de cada rally (segundos y hh:mm:ss.ms)
    <nombre>_rallies.edl  EDL CMX3600 (Premiere, DaVinci, Final Cut vía conversión)
    clips/rally_XX.mp4    un clip por rally (para arrastrar a CapCut)

Códigos de salida: 0 = correcto, 1 = error de uso/archivo, 2 = no se detectó ningún rally.
El script no pide nada por pantalla: se puede llamar desde un flujo automático.
"""
import argparse
import csv
import json
import shutil
import subprocess
import sys
import time
import tomllib
from pathlib import Path

import joblib
import numpy as np

import detector as D
from caracteristicas import extraer
from utilidades import DIR_TRABAJO, RAIZ_APP, SIN_VENTANA, info_video, ruta_ffmpeg

RAIZ = RAIZ_APP


def hms(t):
    """Segundos → 'hh:mm:ss.mmm'."""
    h, r = divmod(t, 3600)
    m, s = divmod(r, 60)
    return f"{int(h):02d}:{int(m):02d}:{s:06.3f}"


def segundos(valor):
    """'7:30' / '00:07:30' / 450 → segundos (float)."""
    if isinstance(valor, (int, float)):
        return float(valor)
    s = 0.0
    for parte in str(valor).strip().split(":"):
        s = s * 60 + float(parte)
    return s


def timecode(t, fps):
    """Segundos → timecode 'hh:mm:ss:ff' (sin drop-frame)."""
    fps_i = int(round(fps))
    total = int(round(t * fps))
    f = total % fps_i
    s = total // fps_i
    return f"{s // 3600:02d}:{(s // 60) % 60:02d}:{s % 60:02d}:{f:02d}"


# ----------------------------------------------------------------------------
# Detección
# ----------------------------------------------------------------------------
def detectar(video, cfg, modo, log, progreso_analisis=True):
    log("Extrayendo movimiento y audio (lo más lento)...")
    datos = extraer(video, usar_gpu=cfg["salida"]["usar_gpu"], progreso=progreso_analisis)
    duracion = len(datos["t"]) / D.FPS

    tiene, n_pitidos = D.hay_silbato(datos, cfg["silbato"])
    if modo == "auto":
        modo = "con-silbato" if tiene else "solo-movimiento"
        log(f"Modo auto: {n_pitidos} pitidos detectados → {modo}")
    else:
        log(f"Modo forzado: {modo} ({n_pitidos} pitidos detectados)")

    fich = RAIZ / "modelos" / f"modelo_{modo}.joblib"
    if not fich.exists():
        raise FileNotFoundError(f"No existe {fich}. Ejecuta antes: python entrenar.py")
    paquete = joblib.load(fich)
    X, _ = D.construir_matriz(datos, paquete["senales"])
    prob = paquete["modelo"].predict_proba(X)[:, 1]
    # Lo anterior al inicio indicado (calentamiento) no cuenta
    i0 = int(segundos(cfg["deteccion"]["empieza_en"]) * D.FPS)
    if i0 > 0:
        log(f"Ignorando lo anterior a {hms(i0 / D.FPS)}")
        prob[:i0] = 0
    # Ajuste del modelo a esta cámara/playa concreta
    prob = D.adaptar(prob, X, cfg["deteccion"]["adaptacion"])
    prob[:i0] = 0

    rallies = D.tramos_candidatos(prob, cfg["deteccion"])
    if modo == "con-silbato":
        rallies = D.afinar_con_silbato(rallies, D.detectar_pitidos(datos, cfg["silbato"]), cfg["silbato"])
    # Segunda revisión de cada tramo completo (descarta, p. ej., pases de balón
    # al otro campo entre jugadas)
    cfg_rev = cfg.get("revision", {})
    fich_rev = RAIZ / "modelos" / "revisor.joblib"
    if cfg_rev.get("activar", True) and fich_rev.exists():
        antes = len(rallies)
        rallies, _ = D.revisar(datos, prob, rallies, joblib.load(fich_rev)["modelo"],
                               cfg_rev.get("corte", 0.5), cfg_rev.get("confianza_maxima", 0.6))
        log(f"Revisión de dudosos: {antes - len(rallies)} de {antes} tramos descartados")
    rallies = D.aplicar_margenes(rallies, cfg["margenes"], duracion)
    # Confianza media de cada rally (útil para revisar los dudosos)
    conf = [float(prob[int(a * D.FPS):max(int(a * D.FPS) + 1, int(b * D.FPS))].mean()) for a, b in rallies]
    return rallies, conf, modo, datos


# ----------------------------------------------------------------------------
# Escritura de CSV y EDL
# ----------------------------------------------------------------------------
def escribir_csv(ruta, rallies, conf):
    with open(ruta, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["rally", "inicio_s", "fin_s", "duracion_s", "inicio", "fin",
                    "inicio_en_video_final", "confianza"])
        acum = 0.0
        for i, ((a, b), c) in enumerate(zip(rallies, conf), 1):
            w.writerow([i, f"{a:.3f}", f"{b:.3f}", f"{b - a:.3f}", hms(a), hms(b), hms(acum), f"{c:.2f}"])
            acum += b - a


def escribir_edl(ruta, rallies, fps, nombre_clip):
    """EDL CMX3600: una línea de evento por rally, colocados uno tras otro."""
    lineas = [f"TITLE: {Path(nombre_clip).stem} rallies", "FCM: NON-DROP FRAME", ""]
    grab = 0.0
    for i, (a, b) in enumerate(rallies, 1):
        d = b - a
        lineas.append(f"{i:03d}  AX       AA/V  C        {timecode(a, fps)} {timecode(b, fps)} "
                      f"{timecode(grab, fps)} {timecode(grab + d, fps)}")
        lineas.append(f"* FROM CLIP NAME: {nombre_clip}")
        lineas.append("")
        grab += d
    Path(ruta).write_text("\n".join(lineas), encoding="utf-8")


# ----------------------------------------------------------------------------
# Corte con FFmpeg (recodificando → cortes exactos al fotograma)
# ----------------------------------------------------------------------------
def nvenc_disponible():
    try:
        r = subprocess.run([ruta_ffmpeg(), "-v", "error", "-f", "lavfi", "-i", "color=s=256x256:d=0.1",
                            "-c:v", "h264_nvenc", "-f", "null", "-"], capture_output=True, timeout=30,
                           creationflags=SIN_VENTANA)
        return r.returncode == 0
    except Exception:
        return False


def opciones_codificador(cfg_s):
    cod = cfg_s["codificador"]
    if cod == "auto":
        cod = "nvenc" if nvenc_disponible() else "x264"
    if cod == "nvenc":
        return cod, ["-c:v", "h264_nvenc", "-preset", cfg_s["preset_nvenc"], "-rc", "vbr",
                     "-cq", str(cfg_s["calidad"]), "-b:v", "0", "-profile:v", "high"]
    return cod, ["-c:v", "libx264", "-preset", cfg_s["preset_x264"], "-crf", str(cfg_s["calidad"])]


def cortar(video, rallies, carpeta, nombre, cfg_s, log, progreso=None):
    """Codifica cada rally como un clip y después los une sin recodificar
    (todos los clips comparten códec y parámetros, así que la unión es exacta)."""
    cod, opts_v = opciones_codificador(cfg_s)
    log(f"Codificando {len(rallies)} rallies con {cod}...")
    clips_dir = carpeta / "clips"
    clips_dir.mkdir(parents=True, exist_ok=True)
    clips = []
    for i, (a, b) in enumerate(rallies, 1):
        out = clips_dir / f"rally_{i:02d}.mp4"
        cmd = [ruta_ffmpeg(), "-v", "error", "-y"]
        if cfg_s["usar_gpu"] and cod == "nvenc":
            cmd += ["-hwaccel", "cuda"]
        # -ss antes de -i con recodificación = corte exacto y búsqueda rápida
        cmd += ["-ss", f"{a:.3f}", "-i", str(video), "-t", f"{b - a:.3f}",
                "-map", "0:v:0", "-map", "0:a:0?", *opts_v, "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", f"{cfg_s['audio_kbps']}k", "-ar", "48000",
                "-movflags", "+faststart", str(out)]
        subprocess.run(cmd, check=True, creationflags=SIN_VENTANA)
        clips.append(out)
        log(f"  rally {i}/{len(rallies)} ({b - a:.1f} s)")
        if progreso:
            progreso(i / len(rallies), f"Codificando rally {i} de {len(rallies)}")
    # Unión
    lista = carpeta / "_lista.txt"
    # Rutas absolutas (el demuxer concat las resuelve respecto a la lista) y
    # comillas simples escapadas por si la ruta contiene un apóstrofo
    lineas = []
    for c in clips:
        ruta = c.resolve().as_posix().replace("'", r"'\''")
        lineas.append(f"file '{ruta}'\n")
    lista.write_text("".join(lineas), encoding="utf-8")
    final = carpeta / f"{nombre}_rallies.mp4"
    subprocess.run([ruta_ffmpeg(), "-v", "error", "-y", "-f", "concat", "-safe", "0", "-i", str(lista),
                    "-c", "copy", "-movflags", "+faststart", str(final)], check=True,
                   creationflags=SIN_VENTANA)
    lista.unlink()
    if not cfg_s["clips_por_rally"]:
        shutil.rmtree(clips_dir)
    return final


def guardar_senales(datos, nombre, conservar=20):
    """Copia comprimida de las señales (1-2 MB) en la carpeta de trabajo. Se
    conservan solo las últimas 'conservar'."""
    try:
        carpeta = DIR_TRABAJO / "correcciones"
        carpeta.mkdir(parents=True, exist_ok=True)
        ruta = carpeta / f"{time.strftime('%Y%m%d_%H%M%S')}_{nombre[:40]}.npz"
        np.savez_compressed(ruta, **{k: v for k, v in datos.items() if k != "t"})
        for viejo in sorted(carpeta.glob("*.npz"))[:-conservar]:
            viejo.unlink(missing_ok=True)
        return ruta
    except Exception:
        return None


# ----------------------------------------------------------------------------
def main(argv=None):
    ap = argparse.ArgumentParser(description="Recorta un vídeo de voley dejando solo los rallies.")
    ap.add_argument("video")
    ap.add_argument("--salida", help="carpeta de salida")
    ap.add_argument("--config", default=str(RAIZ / "config.toml"))
    ap.add_argument("--modo", choices=["auto", "solo-movimiento", "con-silbato"])
    ap.add_argument("--empieza-en", help="ignorar lo anterior (calentamiento), p. ej. 7:30")
    ap.add_argument("--solo-tiempos", action="store_true", help="solo CSV/EDL, sin vídeo")
    ap.add_argument("--sin-clips", action="store_true", help="no guardar un clip por rally")
    ap.add_argument("--json", action="store_true", help="resumen final en JSON por stdout")
    ap.add_argument("--progreso", action="store_true",
                    help="emite líneas 'PROGRESO <0-100> <mensaje>' (para el agente web)")
    args = ap.parse_args(argv)
    # Consolas de Windows en cp1252: evitar errores con «→», tildes, etc.
    for flujo in (sys.stdout, sys.stderr):
        if flujo is not None and hasattr(flujo, "reconfigure"):
            flujo.reconfigure(encoding="utf-8", errors="replace")

    # Con --json, los mensajes de progreso van a stderr para no mezclar la salida
    def log(msg):
        print(msg, file=sys.stderr if args.json else sys.stdout, flush=True)

    # Reparto del porcentaje: análisis 0-60 %, codificación 60-100 %
    # (con --solo-tiempos el análisis ocupa casi todo)
    fin_analisis = 95.0 if args.solo_tiempos else 60.0

    def progreso(pct, msg):
        if args.progreso:
            print(f"PROGRESO {pct:.1f} {msg}", file=sys.stderr if args.json else sys.stdout, flush=True)

    video = Path(args.video).resolve()
    if not video.exists():
        log(f"ERROR: no existe {video}")
        return 1
    try:
        cfg = tomllib.loads(Path(args.config).read_text(encoding="utf-8"))
    except Exception as e:
        log(f"ERROR leyendo la configuración: {e}")
        return 1
    if args.sin_clips:
        cfg["salida"]["clips_por_rally"] = False
    if args.empieza_en:
        cfg["deteccion"]["empieza_en"] = args.empieza_en
    try:
        segundos(cfg["deteccion"]["empieza_en"])
    except ValueError:
        log(f"ERROR: valor de inicio no válido: {cfg['deteccion']['empieza_en']}")
        return 1
    modo = args.modo or cfg["deteccion"]["modo"]
    carpeta = (Path(args.salida) if args.salida else video.parent / f"{video.stem}_recortado").resolve()
    carpeta.mkdir(parents=True, exist_ok=True)
    nombre = video.stem

    t0 = time.time()
    info = info_video(video)
    progreso(0, "Analizando el vídeo")

    def prog_analisis(seg):
        progreso(fin_analisis * min(seg / max(info["duracion"], 1), 1.0), "Analizando el vídeo")

    rallies, conf, modo, datos = detectar(video, cfg, modo, log, prog_analisis if args.progreso else True)
    # Señales del vídeo (no el vídeo): se pueden enviar con las correcciones del
    # usuario para mejorar el detector (ver aprender_correcciones.py)
    ruta_senales = guardar_senales(datos, nombre)
    progreso(fin_analisis, "Rallies detectados")
    if not rallies:
        log("No se ha detectado ningún rally.")
        return 2
    ruta_csv = carpeta / f"{nombre}_rallies.csv"
    escribir_csv(ruta_csv, rallies, conf)
    ruta_edl = None
    if cfg["salida"]["edl"]:
        ruta_edl = carpeta / f"{nombre}_rallies.edl"
        escribir_edl(ruta_edl, rallies, info["fps"], video.name)
    total = sum(b - a for a, b in rallies)
    log(f"{len(rallies)} rallies, {total / 60:.1f} min de {info['duracion'] / 60:.1f} min "
        f"({total / info['duracion']:.0%}). CSV: {ruta_csv}")

    ruta_video = None
    if not args.solo_tiempos:
        ruta_video = cortar(video, rallies, carpeta, nombre, cfg["salida"], log,
                            lambda f, m: progreso(fin_analisis + (99 - fin_analisis) * f, m))
        log(f"Vídeo final: {ruta_video}")
    progreso(100, "Terminado")
    log(f"Terminado en {(time.time() - t0) / 60:.1f} min.")

    if args.json:
        print(json.dumps({
            "senales": str(ruta_senales) if ruta_senales else None,
            "empieza_en": segundos(cfg["deteccion"]["empieza_en"]),
            "margenes": cfg["margenes"],
            "video": str(video), "modo": modo, "rallies": len(rallies),
            "duracion_original_s": round(info["duracion"], 2), "duracion_final_s": round(total, 2),
            "csv": str(ruta_csv), "edl": str(ruta_edl) if ruta_edl else None,
            "video_final": str(ruta_video) if ruta_video else None,
            "tramos": [{"inicio": round(a, 3), "fin": round(b, 3), "confianza": round(c, 2)}
                       for (a, b), c in zip(rallies, conf)],
        }, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
