package com.lascanterasbeachvolley.autorrecorte.proceso

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Lo que el usuario elige antes de empezar. */
data class Opciones(
    val uri: Uri,
    val nombre: String,                 // nombre del vídeo sin extensión
    val empiezaEn: Double = 0.0,        // segundos (ignorar el calentamiento)
    val modo: String = "auto",          // auto | solo-movimiento | con-silbato
    val generarVideo: Boolean = true,   // false = solo tiempos (CSV/EDL)
    val clipsPorRally: Boolean = true,
)

/**
 * Un rally del resultado y la revisión del usuario:
 * estado "ok" (bien), "falso" (no es un punto) o "ajustado" (con inicio/fin corregidos).
 */
data class RallyResumen(
    val inicio: Double,
    val fin: Double,
    val confianza: Double,
    val estado: String = "ok",
    val inicioCorregido: Double? = null,
    val finCorregido: Double? = null,
)

data class Hueco(val inicio: Double, val fin: Double)

/** Resultado terminado (se guarda en el historial con la revisión del usuario). */
data class Resumen(
    val nombre: String,
    val fecha: Long,
    val rallies: List<RallyResumen>,
    val duracionOriginal: Double,
    val modo: String,
    val descartadosRevision: Int,
    val videoFinal: String?,            // content:// en la galería
    val clips: List<String>,
    val csv: String?,
    val minutosProceso: Double,
    val senales: String? = null,        // archivo .npz con las señales (para enviar correcciones)
    val empiezaEn: Double = 0.0,
    val margenAntes: Double = 0.0,
    val margenDespues: Double = 1.0,
    val faltan: List<Hueco> = emptyList(),
    val comentario: String = "",
    val enviado: Boolean = false,
) {
    val duracionFinal get() = rallies.sumOf { it.fin - it.inicio }
    val nFalsos get() = rallies.count { it.estado == "falso" }
    val nAjustes get() = rallies.count { it.estado == "ajustado" }

    fun aJson(): JSONObject = JSONObject().apply {
        put("nombre", nombre); put("fecha", fecha); put("duracionOriginal", duracionOriginal)
        put("modo", modo); put("descartados", descartadosRevision); put("video", videoFinal ?: "")
        put("csv", csv ?: ""); put("minutos", minutosProceso)
        put("clips", JSONArray(clips))
        put("rallies", JSONArray(rallies.map {
            JSONObject().apply {
                put("i", it.inicio); put("f", it.fin); put("c", it.confianza); put("e", it.estado)
                it.inicioCorregido?.let { v -> put("ic", v) }
                it.finCorregido?.let { v -> put("fc", v) }
            }
        }))
        put("senales", senales ?: ""); put("empiezaEn", empiezaEn)
        put("margenAntes", margenAntes); put("margenDespues", margenDespues)
        put("faltan", JSONArray(faltan.map { JSONArray(listOf(it.inicio, it.fin)) }))
        put("comentario", comentario); put("enviado", enviado)
    }

    companion object {
        fun deJson(o: JSONObject) = Resumen(
            nombre = o.getString("nombre"), fecha = o.getLong("fecha"),
            rallies = o.getJSONArray("rallies").let { a ->
                List(a.length()) {
                    val x = a.get(it)
                    if (x is JSONArray) RallyResumen(x.getDouble(0), x.getDouble(1), x.getDouble(2))   // formato antiguo
                    else (x as JSONObject).let { r ->
                        RallyResumen(r.getDouble("i"), r.getDouble("f"), r.getDouble("c"), r.optString("e", "ok"),
                            if (r.has("ic")) r.getDouble("ic") else null, if (r.has("fc")) r.getDouble("fc") else null)
                    }
                }
            },
            duracionOriginal = o.getDouble("duracionOriginal"), modo = o.getString("modo"),
            descartadosRevision = o.optInt("descartados"),
            videoFinal = o.optString("video").ifEmpty { null },
            clips = o.optJSONArray("clips")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
            csv = o.optString("csv").ifEmpty { null },
            minutosProceso = o.optDouble("minutos", 0.0),
            senales = o.optString("senales").ifEmpty { null },
            empiezaEn = o.optDouble("empiezaEn", 0.0),
            margenAntes = o.optDouble("margenAntes", 0.0),
            margenDespues = o.optDouble("margenDespues", 1.0),
            faltan = o.optJSONArray("faltan")?.let { a ->
                List(a.length()) { a.getJSONArray(it).let { h -> Hueco(h.getDouble(0), h.getDouble(1)) } }
            } ?: emptyList(),
            comentario = o.optString("comentario"),
            enviado = o.optBoolean("enviado"),
        )
    }
}

sealed interface Estado {
    data object Libre : Estado
    data class EnCurso(val nombre: String, val fase: String, val progreso: Float, val detalle: String = "") : Estado
    data class Terminado(val resumen: Resumen) : Estado
    data class Fallo(val mensaje: String) : Estado
}

/** Estado del trabajo en curso, compartido entre el servicio y la pantalla. */
object Trabajo {
    private val _estado = MutableStateFlow<Estado>(Estado.Libre)
    val estado: StateFlow<Estado> = _estado

    @Volatile
    var cancelar = false

    fun publicar(e: Estado) {
        _estado.value = e
    }

    fun reiniciar() {
        if (_estado.value !is Estado.EnCurso) _estado.value = Estado.Libre
    }
}

/** Últimos partidos recortados (en las preferencias de la app). */
object Historial {
    private const val CLAVE = "historial"
    private const val MAX = 15

    fun leer(ctx: Context): List<Resumen> {
        val txt = ctx.getSharedPreferences("lcbv", Context.MODE_PRIVATE).getString(CLAVE, null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(txt)
            List(a.length()) { Resumen.deJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    private fun guardar(ctx: Context, lista: List<Resumen>) {
        ctx.getSharedPreferences("lcbv", Context.MODE_PRIVATE).edit()
            .putString(CLAVE, JSONArray(lista.map { it.aJson() }).toString()).apply()
    }

    fun agregar(ctx: Context, r: Resumen) {
        val todos = listOf(r) + leer(ctx)
        // Los que salen de la lista ya no necesitan sus señales
        todos.drop(MAX).forEach { it.senales?.let { f -> java.io.File(f).delete() } }
        guardar(ctx, todos.take(MAX))
    }

    /** Guarda la revisión del usuario de un partido (identificado por la fecha). */
    fun actualizar(ctx: Context, r: Resumen) {
        guardar(ctx, leer(ctx).map { if (it.fecha == r.fecha) r else it })
    }

    fun borrar(ctx: Context, fecha: Long) {
        val (quitar, quedan) = leer(ctx).partition { it.fecha == fecha }
        quitar.forEach { it.senales?.let { f -> java.io.File(f).delete() } }
        guardar(ctx, quedan)
    }
}
