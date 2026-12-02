# -*- coding: utf-8 -*-
"""
agente_gui.py - Ventana del agente local (en lugar de la consola negra).

  * Muestra el estado (listo / conectado con la web / recortando) y el progreso.
  * Botón «Abrir Recortar vídeos en la web»: abre la página ya emparejada
    (el código va en el enlace, el usuario no tiene que escribir nada).
  * Al cerrar la ventana, el programa sigue junto al reloj (bandeja del
    sistema) y avisa con una notificación cuando termina un recorte.
  * Opción «Abrir al iniciar Windows».
"""
import ctypes
import os
import sys
import threading
import time
import tkinter as tk
import webbrowser
from pathlib import Path
from tkinter import messagebox, ttk

import agente as A
from utilidades import EMPAQUETADO, RAIZ_APP

# Colores de la web
AZUL = "#0A2E37"
TURQUESA = "#1CA9C9"
AMARILLO = "#FFD369"
GRIS = "#6B7280"
FONDO = "#F8FAFC"
FUENTE = "Segoe UI"

# Nombre visible del programa (ventana, bandeja, avisos, inicio de Windows)
NOMBRE_APP = "LCBV-Herramienta de Recorte"

RECURSOS = RAIZ_APP / "recursos"
CLAVE_INICIO = r"Software\Microsoft\Windows\CurrentVersion\Run"
NOMBRE_INICIO = NOMBRE_APP


# ----------------------------------------------------------------------------
# Inicio con Windows (registro del usuario, sin permisos de administrador)
# ----------------------------------------------------------------------------
def inicio_activado():
    import winreg
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, CLAVE_INICIO) as k:
            winreg.QueryValueEx(k, NOMBRE_INICIO)
            return True
    except OSError:
        return False


def cambiar_inicio(activar):
    import winreg
    with winreg.OpenKey(winreg.HKEY_CURRENT_USER, CLAVE_INICIO, 0, winreg.KEY_SET_VALUE) as k:
        if activar:
            winreg.SetValueEx(k, NOMBRE_INICIO, 0, winreg.REG_SZ, f'"{sys.executable}" --minimizado')
        else:
            try:
                winreg.DeleteValue(k, NOMBRE_INICIO)
            except OSError:
                pass


def formato_tiempo(seg):
    s = max(0, int(round(seg)))
    return f"{s // 60}:{s % 60:02d}"


# ----------------------------------------------------------------------------
# Ventana
# ----------------------------------------------------------------------------
class Aplicacion:
    def __init__(self, srv, minimizado=False):
        self.srv = srv
        self.saliendo = False
        self.aviso_bandeja_mostrado = False
        self.icono_bandeja = None

        self.root = tk.Tk()
        self.root.title(NOMBRE_APP)
        self.root.configure(bg=FONDO)
        self.root.resizable(False, False)
        try:
            self.root.iconbitmap(str(RECURSOS / "icono.ico"))
        except tk.TclError:
            pass
        self.root.protocol("WM_DELETE_WINDOW", self.ocultar)

        self._construir()
        self._centrar(440, 420)

        # Diálogos de archivo pedidos por la web → se abren en este hilo
        A.ejecutar_en_interfaz = self.ejecutar_en_interfaz
        srv.al_mostrar = lambda: self.root.after(0, self.mostrar)
        A.TRABAJO.al_terminar = lambda t: self.root.after(0, lambda: self.trabajo_terminado(t))

        self._crear_bandeja()
        if minimizado:
            self.root.withdraw()
        self.refrescar()

    # --- construcción -------------------------------------------------------
    def _construir(self):
        r = self.root
        cab = tk.Frame(r, bg=AZUL, padx=20, pady=16)
        cab.pack(fill="x")
        try:
            self.logo = tk.PhotoImage(file=str(RECURSOS / "logo.png")).subsample(2, 2)
            tk.Label(cab, image=self.logo, bg=AZUL).pack(side="left")
        except tk.TclError:
            pass
        titulos = tk.Frame(cab, bg=AZUL, padx=12)
        titulos.pack(side="left")
        tk.Label(titulos, text="Herramienta de Recorte", fg="white", bg=AZUL,
                 font=(FUENTE, 16, "bold")).pack(anchor="w")
        tk.Label(titulos, text="LCBV · Las Canteras Beach Volley", fg=TURQUESA, bg=AZUL,
                 font=(FUENTE, 9, "bold")).pack(anchor="w")

        cuerpo = tk.Frame(r, bg=FONDO, padx=24, pady=18)
        cuerpo.pack(fill="both", expand=True)

        fila = tk.Frame(cuerpo, bg=FONDO)
        fila.pack(fill="x")
        self.punto = tk.Canvas(fila, width=14, height=14, bg=FONDO, highlightthickness=0)
        self.punto.pack(side="left", padx=(0, 8))
        self.circulo = self.punto.create_oval(2, 2, 12, 12, fill=TURQUESA, outline="")
        self.lbl_estado = tk.Label(fila, text="", bg=FONDO, fg="#111827", font=(FUENTE, 11, "bold"))
        self.lbl_estado.pack(side="left")
        self.lbl_ayuda = tk.Label(cuerpo, text="", bg=FONDO, fg=GRIS, font=(FUENTE, 9),
                                  justify="left", wraplength=380)
        self.lbl_ayuda.pack(anchor="w", pady=(4, 14))

        self.btn_web = tk.Button(cuerpo, text="Abrir «Recortar vídeos» en la web", command=self.abrir_web,
                                 bg=AMARILLO, fg=AZUL, activebackground="#FFE08F", activeforeground=AZUL,
                                 font=(FUENTE, 11, "bold"), relief="flat", bd=0, cursor="hand2",
                                 padx=16, pady=10)
        self.btn_web.pack(fill="x")

        # Bloque del trabajo en curso / último resultado
        self.caja = tk.Frame(cuerpo, bg="white", padx=14, pady=12, highlightthickness=1,
                             highlightbackground="#E5E7EB")
        self.lbl_video = tk.Label(self.caja, text="", bg="white", fg="#111827", font=(FUENTE, 10, "bold"),
                                  anchor="w", justify="left", wraplength=360)
        self.lbl_video.pack(fill="x")
        estilo = ttk.Style()
        try:
            estilo.theme_use("clam")
        except tk.TclError:
            pass
        estilo.configure("Voley.Horizontal.TProgressbar", troughcolor="#E5E7EB", background=TURQUESA,
                         bordercolor="#E5E7EB", lightcolor=TURQUESA, darkcolor=TURQUESA, thickness=10)
        self.barra = ttk.Progressbar(self.caja, style="Voley.Horizontal.TProgressbar", maximum=100)
        self.barra.pack(fill="x", pady=(8, 4))
        self.lbl_progreso = tk.Label(self.caja, text="", bg="white", fg=GRIS, font=(FUENTE, 9), anchor="w")
        self.lbl_progreso.pack(fill="x")
        botones = tk.Frame(self.caja, bg="white")
        botones.pack(fill="x", pady=(8, 0))
        self.btn_cancelar = tk.Button(botones, text="Cancelar", command=self.cancelar, relief="flat",
                                      bg="#FEE2E2", fg="#991B1B", activebackground="#FECACA",
                                      font=(FUENTE, 9, "bold"), padx=10, pady=4, cursor="hand2")
        self.btn_carpeta = tk.Button(botones, text="Abrir carpeta", command=A.TRABAJO.abrir_carpeta,
                                     relief="flat", bg="#E0F2FE", fg=AZUL, activebackground="#BAE6FD",
                                     font=(FUENTE, 9, "bold"), padx=10, pady=4, cursor="hand2")

        # Pie: inicio con Windows y código manual
        pie = tk.Frame(r, bg=FONDO, padx=24, pady=12)
        pie.pack(fill="x", side="bottom")
        self.var_inicio = tk.BooleanVar(value=EMPAQUETADO and inicio_activado())
        chk = tk.Checkbutton(pie, text="Abrir al iniciar Windows", variable=self.var_inicio,
                             command=self.cambiar_inicio, bg=FONDO, activebackground=FONDO,
                             font=(FUENTE, 9), fg="#374151")
        if not EMPAQUETADO:
            chk.configure(state="disabled")
        chk.pack(anchor="w")
        tk.Label(pie, text=f"Código para conectar a mano: {self.srv.codigo}   ·   v{A.VERSION}",
                 bg=FONDO, fg="#9CA3AF", font=(FUENTE, 8)).pack(anchor="w", pady=(4, 0))

    def _centrar(self, ancho, alto):
        """Ancho mínimo (escalado según el zoom de pantalla de Windows); el alto
        se ajusta solo al contenido (crece al mostrar el progreso)."""
        escala = self.root.winfo_fpixels("1i") / 96
        ancho = int(ancho * escala)
        self.root.minsize(ancho, 0)
        for etiqueta in (self.lbl_ayuda, self.lbl_video):
            etiqueta.configure(wraplength=ancho - int(70 * escala))
        self.root.update_idletasks()
        alto = max(self.root.winfo_reqheight(), int(alto * escala * 0.5))
        x = (self.root.winfo_screenwidth() - ancho) // 2
        y = (self.root.winfo_screenheight() - alto) // 3
        self.root.geometry(f"+{x}+{y}")

    # --- bandeja del sistema ------------------------------------------------
    def _crear_bandeja(self):
        try:
            import pystray
            from PIL import Image
        except ImportError:
            return
        try:
            imagen = Image.open(RECURSOS / "logo_bandeja.png")
        except OSError:
            imagen = Image.new("RGBA", (64, 64), AZUL)
        menu = pystray.Menu(
            pystray.MenuItem(f"Abrir {NOMBRE_APP}", lambda: self.root.after(0, self.mostrar), default=True),
            pystray.MenuItem("Abrir «Recortar vídeos» en la web", lambda: self.root.after(0, self.abrir_web)),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Salir", lambda: self.root.after(0, self.salir)),
        )
        self.icono_bandeja = pystray.Icon("LCBV-Recorte", imagen, NOMBRE_APP, menu)
        self.icono_bandeja.run_detached()

    def notificar(self, titulo, texto):
        if self.icono_bandeja:
            try:
                self.icono_bandeja.notify(texto, titulo)
            except Exception:
                pass

    # --- acciones -----------------------------------------------------------
    def abrir_web(self):
        webbrowser.open(A.enlace_herramienta(self.srv.codigo))

    def mostrar(self):
        self.root.deiconify()
        self.root.lift()
        self.root.attributes("-topmost", True)
        self.root.after(300, lambda: self.root.attributes("-topmost", False))
        self.root.focus_force()

    def ocultar(self):
        if not self.icono_bandeja:
            # Sin bandeja disponible: cerrar es salir
            self.salir()
            return
        self.root.withdraw()
        if not self.aviso_bandeja_mostrado:
            self.aviso_bandeja_mostrado = True
            self.notificar("La herramienta sigue abierta",
                           "Lo tienes junto al reloj. Para cerrarlo del todo: clic derecho → Salir.")

    def cancelar(self):
        if messagebox.askyesno("Cancelar recorte", "¿Cancelar el recorte en curso?", parent=self.root):
            A.TRABAJO.cancelar()

    def cambiar_inicio(self):
        try:
            cambiar_inicio(self.var_inicio.get())
        except OSError as e:
            messagebox.showerror(NOMBRE_APP, f"No se pudo cambiar la opción: {e}", parent=self.root)
            self.var_inicio.set(inicio_activado())

    def salir(self):
        if A.TRABAJO.ocupado():
            self.mostrar()
            if not messagebox.askyesno("Salir", "Hay un recorte en curso. Si sales, se cancelará.\n¿Salir igualmente?",
                                       parent=self.root):
                return
        self.saliendo = True
        A.TRABAJO.cancelar()
        if self.icono_bandeja:
            self.icono_bandeja.stop()
        threading.Thread(target=self.srv.shutdown, daemon=True).start()
        self.root.after(200, self.root.destroy)

    def trabajo_terminado(self, t):
        if t.estado == "terminado" and t.resultado:
            r = t.resultado
            self.notificar("Recorte terminado",
                           f"{r['rallies']} rallies · {formato_tiempo(r['duracion_final_s'])} min de vídeo")
        elif t.estado == "error":
            self.notificar("No se ha podido recortar", t.mensaje[:200])

    def ejecutar_en_interfaz(self, funcion):
        """Ejecuta funcion(ventana) en el hilo de la interfaz y espera su resultado."""
        listo = threading.Event()
        caja = {}

        def envoltura():
            try:
                caja["r"] = funcion(self.root)
            except Exception as e:  # noqa: BLE001
                caja["e"] = e
            finally:
                listo.set()

        self.root.after(0, envoltura)
        listo.wait()
        if "e" in caja:
            raise caja["e"]
        return caja.get("r")

    # --- refresco periódico -------------------------------------------------
    def refrescar(self):
        if self.saliendo:
            return
        t = A.TRABAJO
        conectado = time.time() - self.srv.ultimo_contacto < 45
        if t.ocupado():
            color, estado = TURQUESA, "Recortando…"
            ayuda = "Puedes seguir usando el ordenador. Te avisaremos al terminar."
        elif conectado:
            color, estado = "#22C55E", "Conectado con la web"
            ayuda = "Elige el vídeo en la página «Recortar vídeos» de la web."
        else:
            color, estado = "#22C55E", "Listo"
            ayuda = ("Pulsa el botón para abrir la herramienta en la web. "
                     "Deja este programa abierto mientras la uses.")
        self.punto.itemconfigure(self.circulo, fill=color)
        self.lbl_estado.configure(text=estado)
        self.lbl_ayuda.configure(text=ayuda)

        if t.estado == "inactivo":
            self.caja.pack_forget()
        else:
            self.caja.pack(fill="x", pady=(16, 0))
            nombre = Path(t.parametros["video"]).name if t.parametros else ""
            self.lbl_video.configure(text=nombre)
            self.barra["value"] = t.progreso
            self.btn_cancelar.pack_forget()
            self.btn_carpeta.pack_forget()
            if t.ocupado():
                seg = time.time() - t.inicio if t.inicio else 0
                resto = f" · quedan ~{formato_tiempo(seg * (100 - t.progreso) / t.progreso)}" if t.progreso > 3 else ""
                self.lbl_progreso.configure(text=f"{t.mensaje} — {t.progreso:.0f} %{resto}", fg=GRIS)
                self.btn_cancelar.pack(side="left")
            elif t.estado == "terminado":
                r = t.resultado or {}
                self.lbl_progreso.configure(
                    text=f"✔ Terminado: {r.get('rallies', '?')} rallies", fg="#15803D")
                self.btn_carpeta.pack(side="left")
            else:
                self.lbl_progreso.configure(text=t.mensaje[:120], fg="#B91C1C")
        self.root.after(500, self.refrescar)

    def ejecutar(self):
        self.root.mainloop()


def main(minimizado=False):
    # Texto nítido en pantallas con escalado (125 %, 150 %...)
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(1)
    except Exception:
        pass
    # Marca de "programa abierto" (el instalador la usa para pedir cerrarlo antes de actualizar)
    try:
        ctypes.windll.kernel32.CreateMutexW(None, False, "RecortarVoleyAgente")
    except Exception:
        pass

    try:
        srv = A.crear_servidor()
    except OSError:
        # Ya hay una copia abierta: que se muestre y terminar
        if not A.pedir_mostrar_instancia():
            raiz = tk.Tk()
            raiz.withdraw()
            messagebox.showerror(NOMBRE_APP,
                                 f"No se puede iniciar: el puerto {A.PUERTO} lo está usando otro programa.")
            raiz.destroy()
            return 1
        return 0

    A.log(f"Agente v{A.VERSION} iniciado (ventana)")
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    app = Aplicacion(srv, minimizado=minimizado)
    app.ejecutar()
    A.log("Agente cerrado")
    os._exit(0)  # cierra también los hilos de la bandeja y del servidor


if __name__ == "__main__":
    sys.exit(main("--minimizado" in sys.argv))
