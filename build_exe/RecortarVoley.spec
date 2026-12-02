# -*- mode: python ; coding: utf-8 -*-
# Configuración de PyInstaller. Genera dos ejecutables que comparten librerías:
#   LCBV-Recorte.exe      programa con ventana (sin consola): el agente para la web
#   LCBV-Recorte-CLI.exe  versión de consola: hace el recorte (la usa el agente)
#                         y sirve para la línea de comandos / automatizaciones
from PyInstaller.utils.hooks import collect_submodules

hiddenimports = ['agente', 'agente_gui', 'recortar', 'pystray._win32', 'PIL.Image']
hiddenimports += collect_submodules('sklearn.ensemble._hist_gradient_boosting')


a = Analysis(
    ['../recortar_voley_app.py'],
    pathex=['..'],
    binaries=[],
    datas=[],
    hiddenimports=hiddenimports,
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=['matplotlib', 'PyInstaller'],
    noarchive=False,
    optimize=0,
    # scipy como código fuente: evita un fallo al importar scipy.stats empaquetado
    module_collection_mode={'scipy': 'py'},
)
pyz = PYZ(a.pure)

exe_ventana = EXE(
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name='LCBV-Recorte',
    icon='../recursos/icono.ico',
    version='version_info.txt',
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=True,
    console=False,
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
)
exe_consola = EXE(
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name='LCBV-Recorte-CLI',
    icon='../recursos/icono.ico',
    version='version_info.txt',
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=True,
    console=True,
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
)
coll = COLLECT(
    exe_ventana,
    exe_consola,
    a.binaries,
    a.datas,
    strip=False,
    upx=True,
    upx_exclude=[],
    name='LCBV-Recorte',
)
