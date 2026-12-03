# Ficha de Google Play: LCBV-Autorrecorte

## Datos básicos
- **Nombre de la app** (máx. 30): `LCBV-Autorrecorte de vídeos`
- **Paquete**: `com.lascanterasbeachvolley.autorrecorte` (no se puede cambiar después)
- **Categoría**: Deportes
- **Etiquetas**: Vóley playa, Edición de vídeo
- **Correo de contacto**: el del club
- **Icono**: `play/icono_512.png`
- **Gráfico de funciones** (1024x500): `play/grafico_1024x500.png`
- **Capturas**: `play/capturas/` (mínimo 2)

## Descripción breve (máx. 80)
Recorta tus partidos de vóley playa: deja solo los puntos, sin tiempos muertos.

## Descripción completa (máx. 4000)
LCBV-Autorrecorte, de Las Canteras Beach Volley, convierte la grabación completa de un partido de vóley playa en un vídeo con solo los puntos jugados. Quita los tiempos muertos, los cambios de campo y las pausas.

Cómo funciona:
• Graba el partido con el móvil o una cámara fija (trípode) que vea toda la pista.
• Elige el vídeo en la app, o compártelo desde la galería.
• La app analiza el movimiento de los jugadores y del balón, los golpes y el silbato del árbitro, y detecta dónde empieza y acaba cada punto.
• Obtienes un vídeo con todos los rallies seguidos y, si quieres, un clip por cada rally, listo para montar en CapCut u otro editor.

Pensado para jugadores y clubes:
• Cada rally va desde el saque hasta un segundo después del final del punto.
• Los momentos dudosos se revisan dos veces antes de incluirlos.
• Si hay calentamiento al principio, indica cuándo empieza el partido.
• Funciona con y sin árbitro.
• También genera los tiempos en CSV y EDL para editar a mano (Premiere, DaVinci Resolve…).

Privacidad: todo se procesa en tu móvil y tus vídeos nunca salen del teléfono. Si quieres, puedes enviarnos correcciones de los clips (solo datos numéricos, nunca el vídeo) para que el recorte mejore para todos.

Consejo: un partido largo en 4K puede tardar un buen rato. Conecta el cargador; puedes apagar la pantalla o usar otras apps mientras trabaja.

## Contenido de la app (formularios de Play Console)
- **Política de privacidad**: URL pública con el texto de `politica_privacidad.md`. Por ejemplo, https://lascanterasbeachvolley.com/privacidad-autorrecorte
- **Seguridad de los datos**:
  - ¿Recoge datos? Sí, de forma opcional.
  - Tipo: «Actividad en apps → Otro contenido generado por el usuario» (marcas de los clips y comentario) e «Información y rendimiento de la app → Otros datos de rendimiento» (señales numéricas, modelo de móvil y versión).
  - No se comparten con terceros. Se cifran en tránsito (HTTPS).
  - Es opcional: el usuario decide si envía.
  - Finalidad: desarrollo de la app (mejorar el detector).
  - Eliminación: a petición por correo.
- **Anuncios**: No.
- **Acceso a la app**: sin restricciones (no hay inicio de sesión).
- **Clasificación de contenido**: cuestionario IARC. Utilidad / sin contenido sensible.
- **Público objetivo**: 13 años o más (no está dirigida a niños).
- **Servicio en primer plano**: tipo `mediaProcessing` (Android 15+) y `dataSync` (Android 10-14). Justificación: «Recortar un vídeo largo (analizarlo y codificar los clips) tarda varios minutos y el usuario debe poder salir de la app o apagar la pantalla. El progreso se muestra en una notificación que permite cancelar». Google pide un vídeo corto que lo muestre: grábalo con la notificación de progreso visible.

## Publicación
1. Play Console → Crear app → nombre, idioma español (España), App, Gratis.
2. Configura la ficha con los textos de arriba.
3. Pruebas → Prueba interna → Crear versión → sube `app-release.aab`.
4. Las cuentas personales nuevas deben hacer antes una prueba cerrada con al menos 12 testers durante 14 días. Si tu cuenta es de organización, no hace falta.
