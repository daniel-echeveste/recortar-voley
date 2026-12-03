package com.lascanterasbeachvolley.autorrecorte.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextDecoration
import com.lascanterasbeachvolley.autorrecorte.proceso.Envio
import com.lascanterasbeachvolley.autorrecorte.proceso.Hueco
import com.lascanterasbeachvolley.autorrecorte.proceso.RallyResumen
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lascanterasbeachvolley.autorrecorte.R
import com.lascanterasbeachvolley.autorrecorte.nucleo.Informes
import com.lascanterasbeachvolley.autorrecorte.nucleo.aSegundos
import com.lascanterasbeachvolley.autorrecorte.proceso.Analizador
import com.lascanterasbeachvolley.autorrecorte.proceso.Estado
import com.lascanterasbeachvolley.autorrecorte.proceso.Historial
import com.lascanterasbeachvolley.autorrecorte.proceso.InfoVideo
import com.lascanterasbeachvolley.autorrecorte.proceso.Opciones
import com.lascanterasbeachvolley.autorrecorte.proceso.Resumen
import com.lascanterasbeachvolley.autorrecorte.proceso.ServicioRecorte
import com.lascanterasbeachvolley.autorrecorte.proceso.Trabajo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Pantallas que no dependen del trabajo en curso. */
private sealed interface Pantalla {
    data object Inicio : Pantalla
    data class Elegido(val uri: Uri, val nombre: String) : Pantalla
    data class VerResultado(val resumen: Resumen) : Pantalla
}

@Composable
fun App(
    compartido: Uri?,
    alUsarCompartido: () -> Unit,
    nombreDe: (Uri) -> String,
    empezar: (Opciones) -> Unit,
) {
    val ctx = LocalContext.current
    val estado by Trabajo.estado.collectAsState()
    var pantalla by remember { mutableStateOf<Pantalla>(Pantalla.Inicio) }
    var historial by remember { mutableStateOf(Historial.leer(ctx)) }

    LaunchedEffect(compartido) {
        if (compartido != null && estado !is Estado.EnCurso) {
            pantalla = Pantalla.Elegido(compartido, nombreDe(compartido))
        }
        if (compartido != null) alUsarCompartido()
    }
    LaunchedEffect(estado) {
        if (estado is Estado.Terminado) historial = Historial.leer(ctx)
    }

    val elegir = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) pantalla = Pantalla.Elegido(uri, nombreDe(uri))
    }

    Surface(color = Colores.Fondo, contentColor = Colores.Texto, modifier = Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        when (val e = estado) {
            is Estado.EnCurso -> PantallaProgreso(e) { ServicioRecorte.cancelar(ctx) }
            is Estado.Terminado -> PantallaResultado(e.resumen, nuevo = true, alCambiar = { historial = Historial.leer(ctx) }) {
                Trabajo.reiniciar(); pantalla = Pantalla.Inicio
            }
            is Estado.Fallo -> PantallaFallo(e.mensaje) { Trabajo.reiniciar(); pantalla = Pantalla.Inicio }
            Estado.Libre -> when (val p = pantalla) {
                Pantalla.Inicio -> PantallaInicio(
                    historial = historial,
                    elegir = { elegir.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
                    abrir = { pantalla = Pantalla.VerResultado(it) },
                )
                is Pantalla.Elegido -> key(p.uri) {
                    PantallaOpciones(p.uri, p.nombre, historial,
                        volver = { pantalla = Pantalla.Inicio }, empezar = empezar)
                }
                is Pantalla.VerResultado -> PantallaResultado(p.resumen, nuevo = false,
                    alCambiar = { historial = Historial.leer(ctx) },
                    borrar = { Historial.borrar(ctx, p.resumen.fecha); historial = Historial.leer(ctx); pantalla = Pantalla.Inicio }) {
                    pantalla = Pantalla.Inicio
                }
            }
        }
    }
    }
}

// ----------------------------------------------------------------------------
// Componentes comunes
// ----------------------------------------------------------------------------
@Composable
private fun Cabecera() {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 20.dp)) {
        Image(painterResource(R.drawable.logo_lcbv), null, Modifier.size(52.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text("Autorrecorte de vídeos", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Colores.Texto)
            Text("LCBV · Las Canteras Beach Volley", fontSize = 13.sp, color = Colores.Turquesa)
        }
    }
}

@Composable
private fun Tarjeta(contenido: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Colores.Superficie),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) { Column(Modifier.padding(16.dp)) { contenido() } }
}

@Composable
private fun BotonPrincipal(texto: String, modifier: Modifier = Modifier, alPulsar: () -> Unit) {
    Button(
        onClick = alPulsar,
        modifier = modifier.fillMaxWidth().height(56.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Colores.Amarillo, contentColor = Colores.Fondo),
    ) { Text(texto, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
}

@Composable
private fun BotonSecundario(texto: String, modifier: Modifier = Modifier, alPulsar: () -> Unit) {
    OutlinedButton(
        onClick = alPulsar,
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(12.dp),
    ) { Text(texto, color = Colores.Texto) }
}

private fun fecha(ms: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

// ----------------------------------------------------------------------------
// Inicio
// ----------------------------------------------------------------------------
@Composable
private fun PantallaInicio(historial: List<Resumen>, elegir: () -> Unit, abrir: (Resumen) -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(16.dp)); Cabecera() }
        item {
            Tarjeta {
                Text("Deja solo los puntos", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Elige el vídeo de un partido grabado con la cámara fija y la app quita los tiempos " +
                        "muertos: deja cada rally desde el saque hasta un segundo después del final del punto.",
                    color = Colores.TextoSuave, fontSize = 14.sp,
                )
                Spacer(Modifier.height(16.dp))
                BotonPrincipal("Elegir vídeo del partido", alPulsar = elegir)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Todo se hace en tu móvil: el vídeo no se sube a internet.",
                    color = Colores.TextoSuave, fontSize = 12.sp,
                )
            }
        }
        if (historial.isNotEmpty()) {
            item {
                Text("Partidos recortados", fontWeight = FontWeight.Bold, fontSize = 16.sp,
                    modifier = Modifier.padding(top = 8.dp))
            }
            itemsIndexed(historial) { _, r ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = Colores.Superficie),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().clickable { abrir(r) },
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(r.nombre, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text("${r.rallies.size} rallies · ${Informes.corto(r.duracionFinal)} de ${Informes.corto(r.duracionOriginal)}",
                            color = Colores.Amarillo, fontSize = 14.sp)
                        Text(fecha(r.fecha), color = Colores.TextoSuave, fontSize = 12.sp)
                    }
                }
            }
        }
        item {
            Tarjeta {
                Text("Para que salga bien", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                for (c in listOf(
                    "Cámara fija (trípode) que vea la pista entera.",
                    "Si hay calentamiento al principio, indica cuándo empieza el partido.",
                    "Conecta el cargador: un partido largo puede tardar un buen rato.",
                )) Text("• $c", color = Colores.TextoSuave, fontSize = 14.sp, modifier = Modifier.padding(vertical = 2.dp))
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ----------------------------------------------------------------------------
// Opciones antes de empezar
// ----------------------------------------------------------------------------
@Composable
private fun PantallaOpciones(
    uri: Uri, nombre: String, historial: List<Resumen>,
    volver: () -> Unit, empezar: (Opciones) -> Unit,
) {
    val ctx = LocalContext.current
    BackHandler(onBack = volver)
    var info by remember { mutableStateOf<InfoVideo?>(null) }
    var miniatura by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var calentamiento by remember { mutableStateOf(false) }
    var empiezaTexto by remember { mutableStateOf("") }
    var modo by remember { mutableStateOf("auto") }
    var clips by remember { mutableStateOf(true) }
    var video by remember { mutableStateOf(true) }

    LaunchedEffect(uri) {
        withContext(Dispatchers.IO) {
            runCatching { Analizador(ctx, uri).info() }
                .onSuccess { info = it }
                .onFailure { error = "No se puede leer este vídeo (${it.message})" }
            miniatura = runCatching { miniaturaDe(ctx, uri, info?.duracion ?: 0.0) }.getOrNull()
        }
    }

    val empiezaValido = !calentamiento || runCatching { aSegundos(empiezaTexto) }.isSuccess
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { Spacer(Modifier.height(16.dp)); Cabecera() }
        item {
            Tarjeta {
                miniatura?.let {
                    Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)))
                    Spacer(Modifier.height(10.dp))
                }
                Text(nombre, fontWeight = FontWeight.Bold, maxLines = 2)
                info?.let {
                    Text("${Informes.corto(it.duracion)} · ${resolucion(it)}", color = Colores.TextoSuave, fontSize = 14.sp)
                    estimacion(historial, it.duracion)?.let { est ->
                        Text(est, color = Colores.Turquesa, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                error?.let { Text(it, color = Colores.Error) }
            }
        }
        item {
            Tarjeta {
                FilaInterruptor("Hay calentamiento al principio", calentamiento) { calentamiento = it }
                if (calentamiento) {
                    OutlinedTextField(
                        value = empiezaTexto, onValueChange = { empiezaTexto = it },
                        label = { Text("El partido empieza en (min:seg)") },
                        placeholder = { Text("7:30") },
                        isError = !empiezaValido,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                    Text("Lo anterior no se tendrá en cuenta.", color = Colores.TextoSuave, fontSize = 12.sp)
                }
            }
        }
        item {
            Tarjeta {
                Text("¿Hay árbitro con silbato?", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                val opciones = listOf("auto" to "Detectar", "con-silbato" to "Sí", "solo-movimiento" to "No")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    opciones.forEachIndexed { i, (valor, texto) ->
                        SegmentedButton(
                            selected = modo == valor, onClick = { modo = valor },
                            shape = SegmentedButtonDefaults.itemShape(i, opciones.size),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = Colores.Amarillo, activeContentColor = Colores.Fondo,
                                inactiveContainerColor = Colores.Superficie, inactiveContentColor = Colores.Texto,
                                activeBorderColor = Colores.Amarillo, inactiveBorderColor = Colores.TextoSuave,
                            ),
                        ) { Text(texto, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
        item {
            Tarjeta {
                FilaInterruptor("Crear el vídeo con los rallies", video) { video = it }
                Text(if (video) "Se guarda en la galería (Películas › LCBV-Recorte)."
                else "Solo se calculan los tiempos (CSV para editar a mano): mucho más rápido.",
                    color = Colores.TextoSuave, fontSize = 12.sp)
                if (video) {
                    Spacer(Modifier.height(8.dp))
                    FilaInterruptor("Guardar también un clip por rally", clips) { clips = it }
                    Text("Útil para montar en CapCut.", color = Colores.TextoSuave, fontSize = 12.sp)
                }
            }
        }
        item {
            BotonPrincipal("Empezar a recortar", Modifier.padding(top = 4.dp)) {
                if (info == null) {
                    Toast.makeText(ctx, error ?: "Leyendo el vídeo...", Toast.LENGTH_SHORT).show()
                    return@BotonPrincipal
                }
                if (!empiezaValido) {
                    Toast.makeText(ctx, "Escribe el inicio como 7:30", Toast.LENGTH_SHORT).show()
                    return@BotonPrincipal
                }
                empezar(Opciones(
                    uri = uri, nombre = nombre,
                    empiezaEn = if (calentamiento && empiezaTexto.isNotBlank()) aSegundos(empiezaTexto) else 0.0,
                    modo = modo, generarVideo = video, clipsPorRally = clips,
                ))
            }
            TextButton(onClick = volver, modifier = Modifier.fillMaxWidth()) { Text("Elegir otro vídeo", color = Colores.TextoSuave) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun FilaInterruptor(texto: String, valor: Boolean, cambiar: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { cambiar(!valor) }) {
        Text(texto, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Switch(checked = valor, onCheckedChange = cambiar)
    }
}

private fun resolucion(i: InfoVideo): String {
    val alto = minOf(i.ancho, i.alto)
    val nombre = when {
        alto >= 2000 -> "4K"
        alto >= 1400 -> "1440p"
        alto >= 1000 -> "1080p"
        alto >= 700 -> "720p"
        else -> "${i.ancho}x${i.alto}"
    }
    return "$nombre · ${Math.round(i.fps)} fps"
}

/** Estimación del tiempo a partir de los partidos ya recortados en este móvil. */
private fun estimacion(historial: List<Resumen>, duracion: Double): String? {
    val validos = historial.filter { it.minutosProceso > 0 && it.duracionOriginal > 60 }
    if (validos.isEmpty()) return "La primera vez puede tardar bastante: conecta el cargador."
    val ratio = validos.map { it.minutosProceso * 60 / it.duracionOriginal }.average()
    val min = Math.round(ratio * duracion / 60).coerceAtLeast(1)
    return "En este móvil tardará unos $min min."
}

private fun miniaturaDe(ctx: Context, uri: Uri, duracion: Double): Bitmap? {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(ctx, uri)
        r.getScaledFrameAtTime((duracion * 0.3 * 1e6).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 360)
    } finally {
        r.release()
    }
}

// ----------------------------------------------------------------------------
// Progreso
// ----------------------------------------------------------------------------
@Composable
private fun PantallaProgreso(e: Estado.EnCurso, cancelar: () -> Unit) {
    var inicio by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var ahora by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(e.nombre) { inicio = System.currentTimeMillis() }
    LaunchedEffect(Unit) { while (true) { delay(1000); ahora = System.currentTimeMillis() } }
    var confirmar by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Spacer(Modifier.height(16.dp))
        Cabecera()
        Tarjeta {
            Text(e.nombre, color = Colores.TextoSuave, fontSize = 14.sp, maxLines = 1)
            Spacer(Modifier.height(10.dp))
            Text(e.fase, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (e.detalle.isNotEmpty()) Text(e.detalle, color = Colores.TextoSuave, fontSize = 14.sp)
            Spacer(Modifier.height(18.dp))
            LinearProgressIndicator(
                progress = { e.progreso },
                modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
                color = Colores.Amarillo, trackColor = Colores.SuperficieAlta,
            )
            Spacer(Modifier.height(8.dp))
            Row {
                Text("${(e.progreso * 100).toInt()} %", fontWeight = FontWeight.Bold, color = Colores.Amarillo)
                Spacer(Modifier.weight(1f))
                Text("Tiempo: ${Informes.corto((ahora - inicio) / 1000.0)}", color = Colores.TextoSuave, fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "Puedes salir de la app o apagar la pantalla: seguirá trabajando y te avisará con una notificación al terminar.",
            color = Colores.TextoSuave, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.weight(1f))
        if (confirmar) {
            Text("¿Seguro? Se perderá lo que lleva hecho.", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                BotonSecundario("Seguir", Modifier.weight(1f)) { confirmar = false }
                BotonSecundario("Sí, cancelar", Modifier.weight(1f), cancelar)
            }
        } else {
            BotonSecundario("Cancelar", Modifier.fillMaxWidth()) { confirmar = true }
        }
        Spacer(Modifier.height(12.dp))
    }
}

// ----------------------------------------------------------------------------
// Resultado
// ----------------------------------------------------------------------------
@Composable
private fun PantallaResultado(
    inicial: Resumen, nuevo: Boolean, alCambiar: () -> Unit,
    borrar: (() -> Unit)? = null, volver: () -> Unit,
) {
    val ctx = LocalContext.current
    BackHandler(onBack = volver)
    var r by remember(inicial.fecha) { mutableStateOf(inicial) }
    fun cambiar(nuevoR: Resumen) {
        r = nuevoR
        Historial.actualizar(ctx, nuevoR)
        alCambiar()
    }
    var ajustando by remember { mutableStateOf<Int?>(null) }
    var anadiendo by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(16.dp)); Cabecera() }
        item {
            Tarjeta {
                if (nuevo) Text("¡Listo!", color = Colores.Turquesa, fontWeight = FontWeight.Bold)
                Text("${r.rallies.size} rallies", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Colores.Amarillo)
                Text("${Informes.corto(r.duracionFinal)} de juego de ${Informes.corto(r.duracionOriginal)} de vídeo")
                Text(r.nombre, color = Colores.TextoSuave, fontSize = 13.sp, maxLines = 1)
                if (r.descartadosRevision > 0) {
                    Text("Revisión de dudosos: ${r.descartadosRevision} descartados", color = Colores.TextoSuave, fontSize = 12.sp)
                }
                Spacer(Modifier.height(14.dp))
                val video = r.videoFinal
                if (video != null) {
                    BotonPrincipal("Ver el vídeo") { abrirVideo(ctx, Uri.parse(video)) }
                    Spacer(Modifier.height(8.dp))
                    BotonSecundario("Compartir", Modifier.fillMaxWidth()) { compartir(ctx, Uri.parse(video), "video/mp4") }
                    Text("Guardado en la galería: Películas › LCBV-Recorte › ${r.nombre}",
                        color = Colores.TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                } else {
                    Text("Solo se han calculado los tiempos.", color = Colores.TextoSuave)
                }
                r.csv?.let { csv ->
                    TextButton(onClick = { compartir(ctx, Uri.parse(csv), "text/csv") }) {
                        Text("Compartir los tiempos (CSV)", color = Colores.Turquesa)
                    }
                }
            }
        }
        item {
            Text("Rallies", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(top = 4.dp))
            if (r.senales != null && !r.enviado) {
                Text("¿Alguno no es un punto o está mal cortado? Márcalo y envíanoslo para mejorar el recorte.",
                    color = Colores.TextoSuave, fontSize = 13.sp)
            }
        }
        itemsIndexed(r.rallies) { i, rally ->
            TarjetaRally(
                i = i, rally = rally, clip = r.clips.getOrNull(i),
                editable = r.senales != null && !r.enviado,
                alVer = { c -> abrirVideo(ctx, Uri.parse(c)) },
                alMarcarFalso = {
                    val est = if (rally.estado == "falso") "ok" else "falso"
                    cambiar(r.copy(rallies = r.rallies.mapIndexed { j, x -> if (j == i) x.copy(estado = est) else x }))
                },
                alAjustar = { ajustando = i },
                alDeshacer = {
                    cambiar(r.copy(rallies = r.rallies.mapIndexed { j, x ->
                        if (j == i) x.copy(estado = "ok", inicioCorregido = null, finCorregido = null) else x
                    }))
                },
            )
        }
        if (r.senales != null) {
            item { SeccionCorrecciones(r, alCambiar = { cambiar(it) }, alAnadirFalta = { anadiendo = true }) }
        }
        item {
            Spacer(Modifier.height(8.dp))
            BotonSecundario("Recortar otro vídeo", Modifier.fillMaxWidth(), volver)
            if (borrar != null) {
                TextButton(onClick = borrar, modifier = Modifier.fillMaxWidth()) {
                    Text("Quitar de la lista (los vídeos se quedan en la galería)", color = Colores.TextoSuave, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    ajustando?.let { i ->
        val x = r.rallies[i]
        DialogoTramo(
            titulo = "Ajustar el rally ${i + 1}",
            explicacion = "¿Dónde empieza y acaba realmente el punto? (tiempos del vídeo original)",
            inicio = x.inicioCorregido ?: x.inicio, fin = x.finCorregido ?: x.fin,
            cerrar = { ajustando = null },
            aceptar = { a, b ->
                cambiar(r.copy(rallies = r.rallies.mapIndexed { j, y ->
                    if (j == i) y.copy(estado = "ajustado", inicioCorregido = a, finCorregido = b) else y
                }))
                ajustando = null
            },
        )
    }
    if (anadiendo) {
        val ultimo = r.rallies.lastOrNull()?.fin ?: 0.0
        DialogoTramo(
            titulo = "Añadir un punto que falta",
            explicacion = "Indica dónde empieza y acaba en el vídeo original.",
            inicio = null, fin = null, sugerencia = ultimo,
            cerrar = { anadiendo = false },
            aceptar = { a, b ->
                cambiar(r.copy(faltan = (r.faltan + Hueco(a, b)).sortedBy { it.inicio }))
                anadiendo = false
            },
        )
    }
}

@Composable
private fun TarjetaRally(
    i: Int, rally: RallyResumen, clip: String?, editable: Boolean,
    alVer: (String) -> Unit, alMarcarFalso: () -> Unit, alAjustar: () -> Unit, alDeshacer: () -> Unit,
) {
    val fondo = when (rally.estado) {
        "falso" -> Color(0xFF4A2630)
        "ajustado" -> Color(0xFF4A4126)
        else -> Colores.Superficie
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = fondo),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", fontWeight = FontWeight.Bold, color = Colores.Amarillo, modifier = Modifier.width(32.dp))
                Column(Modifier.weight(1f)) {
                    val ini = rally.inicioCorregido ?: rally.inicio
                    val fin = rally.finCorregido ?: rally.fin
                    Text(
                        "${Informes.corto(ini)} – ${Informes.corto(fin)}",
                        textDecoration = if (rally.estado == "falso") TextDecoration.LineThrough else null,
                    )
                    Text(
                        when (rally.estado) {
                            "falso" -> "Marcado: no es un punto"
                            "ajustado" -> "Ajustado (antes ${Informes.corto(rally.inicio)} – ${Informes.corto(rally.fin)})"
                            else -> "${Math.round(rally.fin - rally.inicio)} s · confianza ${Math.round(rally.confianza * 100)} %"
                        },
                        color = Colores.TextoSuave, fontSize = 12.sp,
                    )
                }
                if (clip != null) {
                    TextButton(onClick = { alVer(clip) }) { Text("Ver", color = Colores.Turquesa) }
                }
            }
            if (editable) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    Chip("✗ No es un punto", activo = rally.estado == "falso", onClick = alMarcarFalso)
                    Chip("↔ Ajustar", activo = rally.estado == "ajustado", onClick = alAjustar)
                    if (rally.estado != "ok") Chip("Deshacer", activo = false, onClick = alDeshacer)
                }
            }
        }
    }
}

@Composable
private fun Chip(texto: String, activo: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (activo) Colores.Amarillo else Colores.SuperficieAlta)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(texto, fontSize = 13.sp, color = if (activo) Colores.Fondo else Colores.Texto, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SeccionCorrecciones(r: Resumen, alCambiar: (Resumen) -> Unit, alAnadirFalta: () -> Unit) {
    val ctx = LocalContext.current
    val ambito = rememberCoroutineScope()
    var enviando by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pedirPermiso by remember { mutableStateOf(false) }
    var comentario by remember(r.fecha) { mutableStateOf(r.comentario) }

    fun enviarAhora() {
        enviando = true
        error = null
        val conComentario = r.copy(comentario = comentario.trim())
        ambito.launch {
            try {
                val msg = Envio.enviar(conComentario)
                alCambiar(conComentario.copy(enviado = true))
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                error = e.message
            } finally {
                enviando = false
            }
        }
    }

    Tarjeta {
        if (r.enviado) {
            Text("Correcciones enviadas ✓", fontWeight = FontWeight.Bold, color = Colores.Turquesa)
            Text("¡Gracias! Nos ayudan a mejorar el recorte automático.", color = Colores.TextoSuave, fontSize = 14.sp)
            return@Tarjeta
        }
        Text("¿Falta algún punto?", fontWeight = FontWeight.Bold)
        r.faltan.forEachIndexed { i, h ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${Informes.corto(h.inicio)} – ${Informes.corto(h.fin)}", modifier = Modifier.weight(1f))
                TextButton(onClick = { alCambiar(r.copy(faltan = r.faltan.filterIndexed { j, _ -> j != i })) }) {
                    Text("Quitar", color = Colores.TextoSuave)
                }
            }
        }
        TextButton(onClick = alAnadirFalta) { Text("+ Añadir un punto que falta", color = Colores.Turquesa) }
        OutlinedTextField(
            value = comentario,
            onValueChange = { comentario = it.take(1000) },
            label = { Text("Comentario (opcional)") },
            placeholder = { Text("Ej. cámara detrás del fondo, mucho viento…") },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        val cambios = r.nFalsos + r.nAjustes + r.faltan.size
        BotonPrincipal(
            when {
                enviando -> "Enviando…"
                cambios > 0 -> "Enviar correcciones"
                else -> "Están todos bien: enviar"
            }
        ) {
            if (enviando) return@BotonPrincipal
            val prefs = ctx.getSharedPreferences("lcbv", Context.MODE_PRIVATE)
            if (prefs.getBoolean("permiso_envio", false)) enviarAhora() else pedirPermiso = true
        }
        if (cambios > 0) {
            Text("${r.nFalsos} no son punto · ${r.nAjustes} ajustados · ${r.faltan.size} faltan",
                color = Colores.TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        error?.let { Text(it, color = Colores.Error, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        Text("Se envían las señales de movimiento y sonido calculadas por la app (1-2 MB), los tiempos y tus marcas. " +
            "Nunca el vídeo ni ninguna imagen.", color = Colores.TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    }

    if (pedirPermiso) {
        AlertDialog(
            onDismissRequest = { pedirPermiso = false },
            title = { Text("Enviar correcciones") },
            text = {
                Text("Para mejorar el recorte automático se enviará a Las Canteras Beach Volley:\n\n" +
                    "• Las señales que calcula la app: cuánto movimiento hay en cada zona de la imagen y el volumen y los golpes del sonido, 10 veces por segundo.\n" +
                    "• Los tiempos de los clips y tus marcas.\n" +
                    "• El modelo de móvil y la versión de la app.\n\n" +
                    "No se envía el vídeo, ni imágenes, ni sonido, ni datos personales.")
            },
            confirmButton = {
                TextButton(onClick = {
                    ctx.getSharedPreferences("lcbv", Context.MODE_PRIVATE).edit().putBoolean("permiso_envio", true).apply()
                    pedirPermiso = false
                    enviarAhora()
                }) { Text("Enviar", color = Colores.Amarillo) }
            },
            dismissButton = { TextButton(onClick = { pedirPermiso = false }) { Text("Ahora no") } },
            containerColor = Colores.Superficie,
        )
    }
}

/** Diálogo para indicar un tramo (inicio y fin) con botones de ±0,5 s. */
@Composable
private fun DialogoTramo(
    titulo: String, explicacion: String, inicio: Double?, fin: Double?, sugerencia: Double = 0.0,
    cerrar: () -> Unit, aceptar: (Double, Double) -> Unit,
) {
    var a by remember { mutableStateOf(inicio?.let { Informes.hms(it).removePrefix("00:") } ?: "") }
    var b by remember { mutableStateOf(fin?.let { Informes.hms(it).removePrefix("00:") } ?: "") }
    val va = runCatching { aSegundos(a) }.getOrNull()
    val vb = runCatching { aSegundos(b) }.getOrNull()
    val valido = va != null && vb != null && vb > va
    AlertDialog(
        onDismissRequest = cerrar,
        title = { Text(titulo) },
        text = {
            Column {
                Text(explicacion, fontSize = 14.sp, color = Colores.TextoSuave)
                Spacer(Modifier.height(10.dp))
                CampoTiempo("Empieza en", a, if (inicio == null) Informes.corto(sugerencia) else null) { a = it }
                Spacer(Modifier.height(8.dp))
                CampoTiempo("Acaba en", b, null) { b = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (valido) aceptar(va!!, vb!!) }, enabled = valido) {
                Text("Aceptar", color = if (valido) Colores.Amarillo else Colores.TextoSuave)
            }
        },
        dismissButton = { TextButton(onClick = cerrar) { Text("Cancelar") } },
        containerColor = Colores.Superficie,
    )
}

@Composable
private fun CampoTiempo(etiqueta: String, valor: String, ejemplo: String?, cambiar: (String) -> Unit) {
    fun paso(d: Double) {
        val v = runCatching { aSegundos(valor) }.getOrNull() ?: return
        cambiar(Informes.hms(maxOf(0.0, v + d)).removePrefix("00:"))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { paso(-0.5) }) { Text("−0,5") }
        OutlinedTextField(
            value = valor, onValueChange = cambiar, singleLine = true,
            label = { Text(etiqueta) },
            placeholder = { ejemplo?.let { Text(it) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { paso(0.5) }) { Text("+0,5") }
    }
}

@Composable
private fun PantallaFallo(mensaje: String, volver: () -> Unit) {
    BackHandler(onBack = volver)
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Spacer(Modifier.height(16.dp))
        Cabecera()
        Tarjeta {
            Text("Algo ha fallado", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Colores.Error)
            Spacer(Modifier.height(8.dp))
            Text(mensaje)
        }
        Spacer(Modifier.height(16.dp))
        BotonPrincipal("Volver", alPulsar = volver)
    }
}

private fun abrirVideo(ctx: Context, uri: Uri) {
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { ctx.startActivity(i) }.onFailure {
        Toast.makeText(ctx, "No hay ninguna app para ver vídeos", Toast.LENGTH_SHORT).show()
    }
}

private fun compartir(ctx: Context, uri: Uri, tipo: String) {
    val i = Intent(Intent.ACTION_SEND).setType(tipo).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Compartir"))
}
