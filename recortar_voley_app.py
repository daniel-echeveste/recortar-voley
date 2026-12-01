# -*- coding: utf-8 -*-
"""
Punto de entrada del ejecutable RecortarVoley.exe.

  RecortarVoley.exe                  → arranca el agente local (para la web)
  RecortarVoley.exe recortar <args>  → igual que "python recortar.py <args>"
                                       (lo usa el agente internamente y también
                                       sirve para n8n o la línea de comandos)
"""
import multiprocessing
import sys

if __name__ == "__main__":
    multiprocessing.freeze_support()
    # La consola de Windows puede usar una codificación antigua (cp1252/cp850):
    # se fuerza UTF-8 y, si algún carácter no se puede mostrar, se sustituye
    # en vez de provocar un error.
    for flujo in (sys.stdout, sys.stderr):
        try:
            flujo.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError):
            pass
    if len(sys.argv) > 1 and sys.argv[1] == "recortar":
        import recortar
        sys.exit(recortar.main(sys.argv[2:]))
    import agente
    sys.exit(agente.main())
