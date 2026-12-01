# -*- coding: utf-8 -*-
"""
agente.py - Agente local para usar recortar.py desde la web
(lascanterasbeachvolley.com → Mi cuenta → Recortar vídeos).

El navegador no puede ejecutar programas ni ver las carpetas del PC. Este
agente hace de puente: escucha SOLO en 127.0.0.1 (no es accesible desde fuera
del ordenador), recibe órdenes de la página web y ejecuta recortar.py usando
la CPU/GPU y los discos de ESTE ordenador.

Seguridad:
  * Solo acepta peticiones cuyo origen sea la web del club (o localhost en
    desarrollo). Otra página web no puede usarlo.
  * Comprueba la cabecera Host (protege contra "DNS rebinding").
  * Emparejamiento: la primera vez la web pide un código que muestra esta
    ventana. Sin ese código solo se puede consultar si el agente está vivo.
  * No ejecuta comandos arbitrarios: solo recortar.py con parámetros validados.

Uso:
  python agente.py              (o RecortarVoley.exe)
  Para pararlo, cerrar la ventana.
"""
import json
import os
import re
import secrets
import subprocess
import sys
import threading
import time
import tomllib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from utilidades import EMPAQUETADO, RAIZ_APP, SIN_VENTANA

VERSION = "1.0.0"
PUERTO = 8765
HOSTS_VALIDOS = {f"127.0.0.1:{PUERTO}", f"localhost:{PUERTO}"}
ORIGENES = {
    "https://lascanterasbeachvolley.com",
    "https://www.lascanterasbeachvolley.com",
    # Desarrollo local (php artisan serve / vite)
    "http://localhost:8000", "http://127.0.0.1:8000",
}
EXTENSIONES_VIDEO = {".mp4", ".mov", ".mkv", ".avi", ".m4v", ".mts"}
RE_TIEMPO = re.compile(r"^\d{1,5}(:\d{1,2}){0,2}(\.\d+)?$")
MODOS = {"auto", "solo-movimiento", "con-silbato"}

DIR_DATOS = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "RecortarVoley"


def cargar_origenes_extra():
    """Orígenes adicionales permitidos en config.toml → [agente] origenes_extra."""
    try:
        cfg = tomllib.loads((RAIZ_APP / "config.toml").read_text(encoding="utf-8"))
        return set(cfg.get("agente", {}).get("origenes_extra", []))
    except Exception:
        return set()


def codigo_emparejamiento():
    """Código de 6 caracteres, se genera la primera vez y se guarda."""
    DIR_DATOS.mkdir(parents=True, exist_ok=True)
    f = DIR_DATOS / "codigo.txt"
    if not f.exists():
        alfabeto = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"  # sin 0/O ni 1/I
        f.write_text("".join(secrets.choice(alfabeto) for _ in range(6)), encoding="utf-8")
    return f.read_text(encoding="utf-8").strip()


# ----------------------------------------------------------------------------
# Selectores de archivo/carpeta de Windows (tkinter)
# ----------------------------------------------------------------------------
_dialogo = threading.Lock()


def elegir(tipo, inicial=None):
    """Abre el selector nativo encima de todas las ventanas. Devuelve ruta o None."""
    import tkinter as tk
    from tkinter import filedialog
    with _dialogo:
        root = tk.Tk()
        root.withdraw()
        root.attributes("-topmost", True)
        root.update()
        try:
            if tipo == "video":
                r = filedialog.askopenfilename(
                    parent=root, title="Elige el vídeo del partido", initialdir=inicial,
                    filetypes=[("Vídeos", " ".join(f"*{e}" for e in sorted(EXTENSIONES_VIDEO))),
                               ("Todos los archivos", "*.*")])
            else:
                r = filedialog.askdirectory(parent=root, title="Elige la carpeta de destino",
                                            initialdir=inicial, mustexist=False)
        finally:
            root.destroy()
    return str(Path(r)) if r else None


# ----------------------------------------------------------------------------
# Trabajo de recorte (uno cada vez)
# ----------------------------------------------------------------------------
class Trabajo:
    def __init__(self):
        self.lock = threading.Lock()
        self.proc = None
        self.reiniciar()

    def reiniciar(self):
        self.estado = "inactivo"      # inactivo | ejecutando | terminado | error | cancelado
        self.progreso = 0.0
        self.mensaje = ""
        self.log = []
        self.resultado = None
        self.parametros = None
        self.inicio = None
        self.fin = None

    def ocupado(self):
        return self.estado == "ejecutando"

    def a_dict(self):
        return {
            "estado": self.estado, "progreso": round(self.progreso, 1), "mensaje": self.mensaje,
            "log": self.log[-80:], "resultado": self.resultado, "parametros": self.parametros,
            "segundos": round((self.fin or time.time()) - self.inicio, 1) if self.inicio else 0,
        }

    def lanzar(self, p):
        """p: dict ya validado con video, salida, empieza_en, modo, solo_tiempos, sin_clips."""
        args = [p["video"], "--salida", p["salida"], "--json", "--progreso"]
        if p.get("empieza_en"):
            args += ["--empieza-en", p["empieza_en"]]
        if p.get("modo"):
            args += ["--modo", p["modo"]]
        if p.get("solo_tiempos"):
            args.append("--solo-tiempos")
        if p.get("sin_clips"):
            args.append("--sin-clips")
        if EMPAQUETADO:
            cmd = [sys.executable, "recortar", *args]
        else:
            cmd = [sys.executable, str(RAIZ_APP / "recortar.py"), *args]
        with self.lock:
            self.reiniciar()
            self.estado = "ejecutando"
            self.parametros = p
            self.inicio = time.time()
            self.mensaje = "Iniciando..."
            env = dict(os.environ, PYTHONIOENCODING="utf-8", PYTHONUTF8="1")
            self.proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                         encoding="utf-8", errors="replace", env=env,
                                         creationflags=SIN_VENTANA)
        threading.Thread(target=self._leer_stderr, daemon=True).start()
        threading.Thread(target=self._esperar, daemon=True).start()

    def _leer_stderr(self):
        for linea in self.proc.stderr:
            linea = linea.rstrip()
            if not linea:
                continue
            if linea.startswith("PROGRESO "):
                partes = linea.split(" ", 2)
                try:
                    self.progreso = float(partes[1])
                    self.mensaje = partes[2] if len(partes) > 2 else ""
                except ValueError:
                    pass
            else:
                self.log.append(linea)
                print("  " + linea, flush=True)

    def _esperar(self):
        salida = self.proc.stdout.read()
        codigo = self.proc.wait()
        self.fin = time.time()
        if self.estado == "cancelado":
            return
        if codigo == 0:
            try:
                self.resultado = json.loads(salida.strip().splitlines()[-1])
            except Exception:
                self.resultado = None
            self.estado, self.progreso, self.mensaje = "terminado", 100.0, "Terminado"
        elif codigo == 2:
            self.estado, self.mensaje = "error", "No se ha detectado ningún rally."
        else:
            self.estado = "error"
            self.mensaje = self.log[-1] if self.log else f"Error (código {codigo})"
        print(f"Trabajo {self.estado}: {self.mensaje}", flush=True)

    def cancelar(self):
        if self.proc and self.proc.poll() is None:
            self.estado, self.mensaje = "cancelado", "Cancelado por el usuario"
            # Termina recortar y sus FFmpeg hijos
            subprocess.run(["taskkill", "/PID", str(self.proc.pid), "/T", "/F"],
                           capture_output=True, creationflags=SIN_VENTANA)
            self.fin = time.time()
            return True
        return False


TRABAJO = Trabajo()


def validar_trabajo(d):
    """Comprueba y normaliza los parámetros que llegan de la web."""
    video = Path(str(d.get("video", ""))).expanduser()
    if not video.is_file():
        return None, "El vídeo no existe."
    if video.suffix.lower() not in EXTENSIONES_VIDEO:
        return None, "El archivo no parece un vídeo."
    salida = d.get("salida") or str(video.parent / f"{video.stem}_recortado")
    salida = Path(str(salida)).expanduser()
    if not salida.is_absolute():
        return None, "La carpeta de destino debe ser una ruta completa."
    if not salida.exists() and not salida.parent.exists():
        return None, "La carpeta de destino no existe."
    empieza = str(d.get("empieza_en") or "").strip()
    if empieza and not RE_TIEMPO.match(empieza):
        return None, "Formato de 'empieza en' no válido (ejemplos: 7:30, 1:02:15, 450)."
    modo = d.get("modo") or "auto"
    if modo not in MODOS:
        return None, "Modo no válido."
    return {"video": str(video), "salida": str(salida), "empieza_en": empieza or None,
            "modo": modo, "solo_tiempos": bool(d.get("solo_tiempos")),
            "sin_clips": bool(d.get("sin_clips"))}, None


# ----------------------------------------------------------------------------
# Servidor HTTP
# ----------------------------------------------------------------------------
class Manejador(BaseHTTPRequestHandler):
    server_version = "RecortarVoley/" + VERSION

    def log_message(self, *a):  # silenciar el log por petición
        pass

    # --- utilidades ---
    def _origen(self):
        o = self.headers.get("Origin")
        return o if o in self.server.origenes else None

    def _host_ok(self):
        return self.headers.get("Host", "") in HOSTS_VALIDOS

    def _cabeceras_cors(self):
        o = self._origen()
        if o:
            self.send_header("Access-Control-Allow-Origin", o)
            self.send_header("Vary", "Origin")
            self.send_header("Access-Control-Allow-Headers", "Content-Type, X-Codigo")
            self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
            # Chrome/Edge: acceso de una web pública a la red local
            self.send_header("Access-Control-Allow-Private-Network", "true")

    def _json(self, codigo, datos):
        cuerpo = json.dumps(datos, ensure_ascii=False).encode("utf-8")
        self.send_response(codigo)
        self._cabeceras_cors()
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(cuerpo)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(cuerpo)

    def _cuerpo(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n > 100_000:
            return {}
        try:
            return json.loads(self.rfile.read(n) or b"{}")
        except json.JSONDecodeError:
            return {}

    def _emparejado(self):
        return secrets.compare_digest((self.headers.get("X-Codigo") or "").upper(), self.server.codigo)

    def _comprobar(self, requiere_codigo=True):
        """Devuelve True si la petición puede seguir; si no, ya ha respondido."""
        if not self._host_ok():
            self._json(403, {"error": "Host no permitido"})
            return False
        if not self._origen():
            self._json(403, {"error": "Origen no permitido"})
            return False
        if requiere_codigo and not self._emparejado():
            self._json(401, {"error": "Código de emparejamiento incorrecto"})
            return False
        return True

    # --- métodos HTTP ---
    def do_OPTIONS(self):
        if not self._host_ok() or not self._origen():
            self.send_response(403)
            self.end_headers()
            return
        self.send_response(204)
        self._cabeceras_cors()
        self.send_header("Access-Control-Max-Age", "600")
        self.end_headers()

    def do_GET(self):
        if self.path == "/estado":
            if not self._comprobar(requiere_codigo=False):
                return
            self._json(200, {"app": "recortar-voley", "version": VERSION,
                             "emparejado": self._emparejado(), "ocupado": TRABAJO.ocupado()})
        elif self.path == "/trabajo":
            if self._comprobar():
                self._json(200, TRABAJO.a_dict())
        else:
            self._json(404, {"error": "No encontrado"})

    def do_POST(self):
        if not self._comprobar():
            return
        d = self._cuerpo()
        if self.path == "/elegir-video":
            self._json(200, {"ruta": elegir("video", d.get("inicial"))})
        elif self.path == "/elegir-carpeta":
            self._json(200, {"ruta": elegir("carpeta", d.get("inicial"))})
        elif self.path == "/trabajo":
            if TRABAJO.ocupado():
                self._json(409, {"error": "Ya hay un vídeo procesándose en este PC."})
                return
            p, err = validar_trabajo(d)
            if err:
                self._json(400, {"error": err})
                return
            print(f"\nNuevo trabajo: {p['video']}\n  → {p['salida']}", flush=True)
            TRABAJO.lanzar(p)
            self._json(202, TRABAJO.a_dict())
        elif self.path == "/trabajo/cancelar":
            self._json(200, {"cancelado": TRABAJO.cancelar()})
        elif self.path == "/abrir-carpeta":
            # Solo abre la carpeta de salida del último trabajo (no rutas arbitrarias)
            if TRABAJO.parametros and Path(TRABAJO.parametros["salida"]).is_dir():
                os.startfile(TRABAJO.parametros["salida"])
                self._json(200, {"ok": True})
            else:
                self._json(404, {"error": "No hay carpeta de resultados."})
        else:
            self._json(404, {"error": "No encontrado"})


def main():
    codigo = codigo_emparejamiento()
    try:
        srv = ThreadingHTTPServer(("127.0.0.1", PUERTO), Manejador)
    except OSError:
        print(f"El agente ya está en marcha (el puerto {PUERTO} está ocupado).")
        time.sleep(5)
        return 1
    srv.codigo = codigo
    srv.origenes = ORIGENES | cargar_origenes_extra()
    os.system("title Recortar Voley - agente local")
    print("=" * 60)
    print(f"  Recortar Voley - agente local v{VERSION}")
    print("=" * 60)
    print(f"  Escuchando en http://127.0.0.1:{PUERTO} (solo este PC)")
    print(f"\n  CÓDIGO DE EMPAREJAMIENTO:  {codigo}\n")
    print("  Abre lascanterasbeachvolley.com → Mi cuenta → Recortar vídeos.")
    print("  Deja esta ventana abierta mientras lo uses; ciérrala para parar.")
    print("=" * 60, flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        TRABAJO.cancelar()
    return 0


if __name__ == "__main__":
    sys.exit(main())
