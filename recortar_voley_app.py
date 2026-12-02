# -*- coding: utf-8 -*-
"""
Punto de entrada de los ejecutables.

  LCBV-Recorte.exe                        → programa con ventana (agente para la web)
  LCBV-Recorte.exe --minimizado           → igual, empezando junto al reloj
  LCBV-Recorte-CLI.exe video.mp4 [...]    → recorte por línea de comandos
                                            (igual que "python recortar.py ...")
"""
import multiprocessing
import sys
from pathlib import Path

if __name__ == "__main__":
    multiprocessing.freeze_support()
    # En el ejecutable con ventana no hay consola (sys.stdout es None). En la de
    # consola, Windows puede usar una codificación antigua: se fuerza UTF-8.
    for flujo in (sys.stdout, sys.stderr):
        try:
            flujo.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError):
            pass

    args = sys.argv[1:]
    es_cli = Path(sys.executable).stem.lower().endswith("cli")
    if es_cli or (args and args[0] == "recortar"):
        if args and args[0] == "recortar":
            args = args[1:]
        import recortar
        sys.exit(recortar.main(args))

    import agente
    sys.exit(agente.main(args))
