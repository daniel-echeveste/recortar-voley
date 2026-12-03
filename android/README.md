# LCBV-Autorrecorte (Android)

App Android que recorta en el propio móvil los vídeos de vóley playa: deja solo los rallies. Usa el mismo detector que la herramienta de PC, reescrito en Kotlin y validado contra ella. No necesita internet.

## Estructura

| Carpeta | Qué contiene |
|---|---|
| `nucleo/` | Detector en Kotlin puro: señales de vídeo (incluido el flujo óptico de Farneback), señales de audio, árboles de gradiente, auto-entrenamiento, revisión de dudosos, CSV/EDL. Sin dependencias de Android. |
| `nucleo/src/test/.../Validar.kt` | Compara el núcleo con los resultados de Python (`trabajo/`). |
| `app/` | App: decodificación por hardware (MediaCodec), corte con Media3 Transformer, servicio en primer plano e interfaz Compose. |
| `app/src/main/assets/modelos/` | Modelos exportados con `exportar_android.py`. |
| `play/` | Icono, gráfico, capturas, ficha de Google Play y política de privacidad. |

## Compilar

Requisitos: Android SDK (lo instala Android Studio) y un JDK 17. Puede ser el que trae Android Studio (`jbr`).

```
cd android
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew :app:assembleDebug        → app/build/outputs/apk/debug/app-debug.apk
gradlew :app:bundleRelease        → app/build/outputs/bundle/release/app-release.aab (Google Play)
```

La versión de publicación se firma con `lcbv-subida.jks` usando los datos de `firma.properties`. Ninguno de los dos se sube a git: **guarda una copia de ambos**. Sin ellos no se pueden publicar actualizaciones, salvo pedir a Google un cambio de clave de subida.

Para abrir el proyecto en Android Studio hace falta una versión reciente, compatible con AGP 9.5.

## Actualizar los modelos

Después de entrenar en el PC (`python entrenar.py`):

```
python exportar_android.py --referencias
cd android && gradlew :nucleo:validar --args="detector"
```

La validación debe dar los mismos rallies en Kotlin y en Python. Después sube `versionCode` y `versionName` en `app/build.gradle.kts` y genera el `.aab`.

## Validación (2 de diciembre de 2026)

- **Señales de vídeo y audio:** Kotlin y Python coinciden; diferencia máxima de 4e-5 en el flujo óptico y de 0 en el resto.
- **Detector:** los mismos tramos y el mismo resultado final que Python en los 3 vídeos de prueba.
- **Emulador** (extracto de 4 min a 1080p): los mismos 10 rallies que la herramienta de PC, con los límites a ±0,3 s.
