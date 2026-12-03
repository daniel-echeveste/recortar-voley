package com.lascanterasbeachvolley.autorrecorte.proceso

import android.os.Build
import com.lascanterasbeachvolley.autorrecorte.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Envía las correcciones del usuario a la web de Las Canteras Beach Volley para
 * mejorar el detector. Solo se envían las señales del partido (movimiento y
 * sonido resumidos, ~1-2 MB), los tiempos de los clips y las marcas: nunca el
 * vídeo ni ninguna imagen. Solo ocurre cuando el usuario pulsa «Enviar».
 */
object Envio {

    fun datosJson(r: Resumen): JSONObject = JSONObject().apply {
        put("version_app", BuildConfig.VERSION_NAME)
        put("modo", r.modo)
        put("duracion", r.duracionOriginal)
        put("empieza_en", r.empiezaEn)
        put("margenes", JSONObject().put("antes", r.margenAntes).put("despues", r.margenDespues))
        put("dispositivo", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})".take(120))
        put("comentario", r.comentario)
        put("rallies", JSONArray(r.rallies.map { x ->
            JSONObject().apply {
                put("inicio", x.inicio); put("fin", x.fin); put("confianza", x.confianza); put("estado", x.estado)
                if (x.estado == "ajustado") {
                    put("inicio_corregido", x.inicioCorregido ?: x.inicio)
                    put("fin_corregido", x.finCorregido ?: x.fin)
                }
            }
        }))
        put("faltan", JSONArray(r.faltan.map { JSONObject().put("inicio", it.inicio).put("fin", it.fin) }))
    }

    /** Devuelve el mensaje del servidor o lanza una excepción con un texto para el usuario. */
    suspend fun enviar(r: Resumen): String = withContext(Dispatchers.IO) {
        val senales = r.senales?.let { File(it) }?.takeIf { it.isFile }
            ?: throw IllegalStateException("Ya no están las señales de este partido.")
        val limite = "----lcbv" + UUID.randomUUID().toString().replace("-", "")
        val con = (URL(BuildConfig.URL_CORRECCIONES).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$limite")
            setChunkedStreamingMode(64 * 1024)
        }
        try {
            DataOutputStream(con.outputStream).use { o ->
                fun linea(t: String) = o.write((t + "\r\n").toByteArray(Charsets.UTF_8))
                linea("--$limite")
                linea("Content-Disposition: form-data; name=\"datos\"")
                linea("Content-Type: application/json; charset=utf-8")
                linea("")
                linea(datosJson(r).toString())
                linea("--$limite")
                linea("Content-Disposition: form-data; name=\"senales\"; filename=\"senales.npz\"")
                linea("Content-Type: application/octet-stream")
                linea("")
                senales.inputStream().use { it.copyTo(o) }
                linea("")
                linea("--$limite--")
            }
            val codigo = con.responseCode
            val cuerpo = runCatching {
                (if (codigo in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.readText()
            }.getOrNull().orEmpty()
            val json = runCatching { JSONObject(cuerpo) }.getOrNull()
            when {
                codigo in 200..299 -> json?.optString("mensaje")?.ifEmpty { null } ?: "¡Gracias!"
                codigo == 429 -> throw IllegalStateException("Has enviado muchas correcciones seguidas. Prueba dentro de un rato.")
                else -> throw IllegalStateException(json?.optString("message")?.ifEmpty { null } ?: "El servidor respondió $codigo")
            }
        } catch (e: java.io.IOException) {
            throw IllegalStateException("Sin conexión con la web. Revisa internet y vuelve a intentarlo.")
        } finally {
            con.disconnect()
        }
    }
}
