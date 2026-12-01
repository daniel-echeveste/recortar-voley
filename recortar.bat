@echo off
rem ============================================================
rem  Lanzador de recortar.py
rem  - Arrastra un video encima de este archivo, o
rem  - desde una terminal:  recortar.bat video.mp4 --empieza-en 7:30
rem ============================================================
setlocal
set "AQUI=%~dp0"
if "%~1"=="" (
    echo Uso: recortar.bat video.mp4 [--empieza-en mm:ss] [--modo auto^|solo-movimiento^|con-silbato] [--solo-tiempos]
    pause
    exit /b 1
)
"%AQUI%.venv\Scripts\python.exe" "%AQUI%recortar.py" %*
set "CODIGO=%ERRORLEVEL%"
rem Si solo se ha pasado el video (arrastrar y soltar), dejar la ventana abierta
if "%~2"=="" pause
exit /b %CODIGO%