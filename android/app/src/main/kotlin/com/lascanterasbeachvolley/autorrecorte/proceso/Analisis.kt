package com.lascanterasbeachvolley.autorrecorte.proceso

import android.content.Context
import android.graphics.ImageFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.lascanterasbeachvolley.autorrecorte.nucleo.CaracteristicasAudio
import com.lascanterasbeachvolley.autorrecorte.nucleo.CaracteristicasVideo
import com.lascanterasbeachvolley.autorrecorte.nucleo.FPS
import com.lascanterasbeachvolley.autorrecorte.nucleo.Remuestreador
import com.lascanterasbeachvolley.autorrecorte.nucleo.Senales
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Datos básicos del vídeo. */
data class InfoVideo(val duracion: Double, val fps: Double, val ancho: Int, val alto: Int, val rotacion: Int)

class CanceladoException : Exception("Cancelado")

/**
 * Extrae las señales de un vídeo en el propio móvil:
 *  - vídeo: decodificador por hardware (MediaCodec) → fotogramas en gris de
 *    384x216 a 10 fps (como FFmpeg "fps=10,scale=384:216:flags=area,format=gray")
 *  - audio: decodificador → mono → 16 kHz
 * Ambos van en paralelo; el vídeo es lo más lento.
 */
class Analizador(private val ctx: Context, private val uri: Uri) {

    fun info(): InfoVideo {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            val i = pista(ex, "video/") ?: throw IllegalArgumentException("El archivo no tiene vídeo")
            val f = ex.getTrackFormat(i)
            val dur = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1e6 else 0.0
            val fps = if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) numero(f, MediaFormat.KEY_FRAME_RATE) else 30.0
            val rot = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0
            return InfoVideo(dur, fps, f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT), rot)
        } finally {
            ex.release()
        }
    }

    /**
     * Analiza el vídeo completo. 'progreso' recibe la fracción (0-1) analizada;
     * si 'cancelado' devuelve true se lanza [CanceladoException].
     */
    fun analizar(progreso: (Double) -> Unit, cancelado: () -> Boolean): Senales {
        val inf = info()
        val audio = CaracteristicasAudio()
        var errorAudio: Throwable? = null
        val hiloAudio = Thread({
            try {
                decodificarAudio(audio, cancelado)
            } catch (e: Throwable) {
                errorAudio = e
            }
        }, "audio").apply { start() }
        val video = CaracteristicasVideo()
        try {
            decodificarVideo(video, inf, progreso, cancelado)
        } finally {
            hiloAudio.join()
        }
        if (cancelado()) throw CanceladoException()
        errorAudio?.let { if (it is CanceladoException) throw it }
        val n = video.fotogramas
        if (n < FPS * 10) throw IllegalStateException("No se han podido leer los fotogramas del vídeo")
        val esc = LinkedHashMap(video.resultado())
        // Sin audio (o si falla) se usan señales constantes: el detector sigue funcionando con el movimiento
        esc.putAll(if (errorAudio == null) audio.resultado(n) else audioVacio(n))
        return Senales(esc, video.celdas())
    }

    private fun audioVacio(n: Int) = mapOf(
        "rms_db" to FloatArray(n), "golpes" to FloatArray(n),
        "silbato" to FloatArray(n), "silbato_hz" to FloatArray(n),
    )

    // ------------------------------------------------------------------------
    // Vídeo
    // ------------------------------------------------------------------------
    private fun decodificarVideo(
        destino: CaracteristicasVideo, inf: InfoVideo,
        progreso: (Double) -> Unit, cancelado: () -> Boolean,
    ) {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        val pistaV = pista(ex, "video/") ?: throw IllegalArgumentException("El archivo no tiene vídeo")
        ex.selectTrack(pistaV)
        val formato = ex.getTrackFormat(pistaV)
        val mime = formato.getString(MediaFormat.KEY_MIME)!!
        formato.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val dec = MediaCodec.createDecoderByType(mime)
        dec.configure(formato, null, null, 0)
        dec.start()
        val reductor = ReductorLuma(inf.rotacion)
        val info = MediaCodec.BufferInfo()
        var entradaFin = false
        var ptsInicial = Long.MIN_VALUE
        var siguiente = 0L
        var formatoSalida: MediaFormat = dec.outputFormat
        var ultimoProgreso = 0L
        try {
            while (true) {
                if (cancelado()) throw CanceladoException()
                if (!entradaFin) {
                    val i = dec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = dec.getInputBuffer(i)!!
                        val tam = ex.readSampleData(buf, 0)
                        if (tam < 0) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            entradaFin = true
                        } else {
                            dec.queueInputBuffer(i, 0, tam, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    formatoSalida = dec.outputFormat
                } else if (o >= 0) {
                    val fin = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.size > 0 || !fin) {
                        if (ptsInicial == Long.MIN_VALUE) ptsInicial = info.presentationTimeUs
                        val t = (info.presentationTimeUs - ptsInicial) / 1e6
                        // Muestreo a 10 fps: el primer fotograma que cae en cada "hueco"
                        val hueco = (t * FPS).roundToLong()
                        if (hueco >= siguiente) {
                            val gris = leerFotograma(dec, o, formatoSalida, reductor)
                            if (gris != null) {
                                while (siguiente <= hueco) { destino.procesar(gris); siguiente++ }
                            }
                        }
                        if (inf.duracion > 0 && System.currentTimeMillis() - ultimoProgreso > 500) {
                            ultimoProgreso = System.currentTimeMillis()
                            progreso((t / inf.duracion).coerceIn(0.0, 1.0))
                        }
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (fin) break
                }
            }
        } finally {
            runCatching { dec.stop() }
            dec.release()
            ex.release()
        }
    }

    /** Lee el plano de luminancia del fotograma y lo reduce a 384x216 en gris. */
    private fun leerFotograma(dec: MediaCodec, i: Int, fmt: MediaFormat, red: ReductorLuma): ByteArray? {
        val limitado = !fmt.containsKey(MediaFormat.KEY_COLOR_RANGE) ||
            fmt.getInteger(MediaFormat.KEY_COLOR_RANGE) != MediaFormat.COLOR_RANGE_FULL
        val img = runCatching { dec.getOutputImage(i) }.getOrNull()
        if (img != null) {
            img.use {
                val p = it.planes[0]
                val diezBits = it.format == ImageFormat.YCBCR_P010 || p.pixelStride == 2
                val c = it.cropRect
                return red.reducir(p.buffer, p.rowStride, p.pixelStride, diezBits, c.left, c.top,
                    c.width(), c.height(), limitado)
            }
        }
        // Alternativa: búfer en bruto con el formato de color de salida
        val buf = dec.getOutputBuffer(i) ?: return null
        val ancho = fmt.getInteger(MediaFormat.KEY_WIDTH)
        val alto = fmt.getInteger(MediaFormat.KEY_HEIGHT)
        val stride = if (fmt.containsKey(MediaFormat.KEY_STRIDE)) fmt.getInteger(MediaFormat.KEY_STRIDE) else ancho
        val color = if (fmt.containsKey(MediaFormat.KEY_COLOR_FORMAT)) fmt.getInteger(MediaFormat.KEY_COLOR_FORMAT) else 0
        val diez = color == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010
        val l = if (fmt.containsKey("crop-left")) fmt.getInteger("crop-left") else 0
        val t = if (fmt.containsKey("crop-top")) fmt.getInteger("crop-top") else 0
        val r = if (fmt.containsKey("crop-right")) fmt.getInteger("crop-right") else ancho - 1
        val b = if (fmt.containsKey("crop-bottom")) fmt.getInteger("crop-bottom") else alto - 1
        return red.reducir(buf, stride, if (diez) 2 else 1, diez, l, t, r - l + 1, b - t + 1, limitado)
    }

    // ------------------------------------------------------------------------
    // Audio
    // ------------------------------------------------------------------------
    private fun decodificarAudio(destino: CaracteristicasAudio, cancelado: () -> Boolean) {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        val pistaA = pista(ex, "audio/") ?: run { ex.release(); throw IllegalStateException("Sin audio") }
        ex.selectTrack(pistaA)
        val formato = ex.getTrackFormat(pistaA)
        val dec = MediaCodec.createDecoderByType(formato.getString(MediaFormat.KEY_MIME)!!)
        dec.configure(formato, null, null, 0)
        dec.start()
        val info = MediaCodec.BufferInfo()
        var entradaFin = false
        var fmt = dec.outputFormat
        var rem: Remuestreador? = null
        var mono = FloatArray(0)
        try {
            while (true) {
                if (cancelado()) throw CanceladoException()
                if (!entradaFin) {
                    val i = dec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = dec.getInputBuffer(i)!!
                        val tam = ex.readSampleData(buf, 0)
                        if (tam < 0) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            entradaFin = true
                        } else {
                            dec.queueInputBuffer(i, 0, tam, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    fmt = dec.outputFormat
                } else if (o >= 0) {
                    val fin = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.size > 0) {
                        val canales = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        val sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val flotante = fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                        val r = rem ?: Remuestreador(sr).also { rem = it }
                        val b = dec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                        b.position(info.offset)
                        b.limit(info.offset + info.size)
                        val muestras = info.size / (if (flotante) 4 else 2) / canales
                        if (mono.size < muestras) mono = FloatArray(muestras)
                        // Mezcla a mono (media de los canales)
                        for (k in 0 until muestras) {
                            var s = 0f
                            for (c in 0 until canales) s += if (flotante) b.float else b.short / 32768f
                            mono[k] = s / canales
                        }
                        val salida = r.procesar(mono, muestras)
                        destino.agregar(salida, salida.size)
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (fin) {
                        rem?.let { val s = it.procesar(FloatArray(0), 0, fin = true); destino.agregar(s, s.size) }
                        break
                    }
                }
            }
        } finally {
            runCatching { dec.stop() }
            dec.release()
            ex.release()
        }
    }

    companion object {
        fun pista(ex: MediaExtractor, prefijo: String): Int? =
            (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefijo) == true }

        private fun numero(f: MediaFormat, k: String): Double =
            runCatching { f.getInteger(k).toDouble() }.getOrElse { runCatching { f.getFloat(k).toDouble() }.getOrDefault(30.0) }
    }
}

/**
 * Reduce el plano Y de un fotograma (8 o 10 bits) a 384x216 en gris con media
 * por áreas, aplicando la rotación del vídeo y pasando de rango limitado
 * (16-235) a completo (0-255), igual que FFmpeg al convertir a "gray".
 */
class ReductorLuma(private val rotacion: Int) {
    private val anchoD = CaracteristicasVideo.ANCHO
    private val altoD = CaracteristicasVideo.ALTO
    private var fila = ByteArray(0)

    fun reducir(
        buf: ByteBuffer, rowStride: Int, pixelStride: Int, diezBits: Boolean,
        x0: Int, y0: Int, w: Int, h: Int, limitado: Boolean,
    ): ByteArray {
        // En vertical (90/270) se reduce a 216x384 y después se gira
        val girado = rotacion == 90 || rotacion == 270
        val tw = if (girado) altoD else anchoD
        val th = if (girado) anchoD else altoD
        // En vídeos grandes basta con 1 de cada 2 píxeles en cada eje para la media
        val paso = if (w >= 2560) 2 else 1
        val bytesPx = if (diezBits) 2 else 1
        val colIni = IntArray(tw + 1) { (it.toLong() * w / tw).toInt() }
        val filaIni = IntArray(th + 1) { (it.toLong() * h / th).toInt() }
        val suma = LongArray(tw)
        val cuenta = IntArray(tw)
        val salida = IntArray(tw * th)
        val lonFila = (w - 1) * pixelStride + bytesPx
        if (fila.size < lonFila) fila = ByteArray(lonFila)
        val base = buf.position()
        val dup = buf.duplicate()
        for (ty in 0 until th) {
            java.util.Arrays.fill(suma, 0); java.util.Arrays.fill(cuenta, 0)
            var y = filaIni[ty]
            while (y < filaIni[ty + 1]) {
                val pos = base + (y0 + y) * rowStride + x0 * pixelStride
                dup.limit(dup.capacity())
                dup.position(pos)
                dup.get(fila, 0, minOf(lonFila, dup.remaining()))
                for (tx in 0 until tw) {
                    var s = 0L
                    var n = 0
                    var x = colIni[tx]
                    val fin = colIni[tx + 1]
                    if (diezBits) {
                        while (x < fin) {
                            val k = x * pixelStride
                            s += ((fila[k].toInt() and 0xFF) or ((fila[k + 1].toInt() and 0xFF) shl 8)) ushr 6
                            n++; x += paso
                        }
                    } else {
                        while (x < fin) {
                            s += fila[x * pixelStride].toInt() and 0xFF
                            n++; x += paso
                        }
                    }
                    suma[tx] += s; cuenta[tx] += n
                }
                y += paso
            }
            for (tx in 0 until tw) {
                val media = if (cuenta[tx] > 0) suma[tx].toDouble() / cuenta[tx] else 0.0
                val v = if (diezBits) {
                    if (limitado) (media - 64) * 255.0 / 876.0 else media * 255.0 / 1023.0
                } else {
                    if (limitado) (media - 16) * 255.0 / 219.0 else media
                }
                salida[ty * tw + tx] = v.roundToInt().coerceIn(0, 255)
            }
        }
        val out = ByteArray(anchoD * altoD)
        for (ty in 0 until th) for (tx in 0 until tw) {
            // Coordenadas en la imagen ya girada
            val (gx, gy) = when (rotacion) {
                90 -> Pair(th - 1 - ty, tx)
                180 -> Pair(tw - 1 - tx, th - 1 - ty)
                270 -> Pair(ty, tw - 1 - tx)
                else -> Pair(tx, ty)
            }
            out[gy * anchoD + gx] = salida[ty * tw + tx].toByte()
        }
        return out
    }
}
