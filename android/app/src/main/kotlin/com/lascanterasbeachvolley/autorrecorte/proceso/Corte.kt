package com.lascanterasbeachvolley.autorrecorte.proceso

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import android.media.metrics.LogSessionId
import androidx.media3.common.Format
import androidx.media3.transformer.Codec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.lascanterasbeachvolley.autorrecorte.nucleo.Tramo
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Corte del vídeo con Media3 Transformer (codificador por hardware del móvil).
 * Cada rally se recodifica (corte exacto al fotograma, no al fotograma clave)
 * y después los clips se unen sin volver a codificar.
 */
@OptIn(UnstableApi::class)
class Cortador(private val ctx: Context, private val uri: Uri) {
    private val principal = Handler(Looper.getMainLooper())

    /** Exporta [tramo] del vídeo original a [salida]. 'progreso' recibe 0-1. */
    suspend fun exportarTramo(tramo: Tramo, salida: File, progreso: (Float) -> Unit) {
        val item = MediaItem.Builder()
            .setUri(uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs((tramo.inicio * 1000).toLong())
                    .setEndPositionMs((tramo.fin * 1000).toLong())
                    .build()
            )
            .build()
        val editado = EditedMediaItem.Builder(item).build()
        exportarConAlternativas(EditedMediaItemSequence.Builder(editado).build(), salida, progreso)
    }

    /** Modo HDR que funcionó la última vez (se reutiliza para el resto de clips). */
    private var modoHdr = Composition.HDR_MODE_KEEP_HDR

    /**
     * Intenta mantener el HDR del vídeo; si el móvil no puede (decodificador o
     * codificador sin HDR), lo pasa a SDR y, como último recurso, lo trata
     * directamente como SDR.
     */
    private suspend fun exportarConAlternativas(seq: EditedMediaItemSequence, salida: File, progreso: (Float) -> Unit) {
        val modos = listOf(Composition.HDR_MODE_KEEP_HDR, Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL,
            Composition.HDR_MODE_EXPERIMENTAL_FORCE_INTERPRET_HDR_AS_SDR)
        var ultimo: ExportException? = null
        for (modo in modos.dropWhile { it != modoHdr }) {
            try {
                exportar(Composition.Builder(seq).setHdrMode(modo).build(), salida, progreso)
                modoHdr = modo
                return
            } catch (e: ExportException) {
                ultimo = e
            }
        }
        throw ultimo!!
    }

    private suspend fun exportar(composicion: Composition, salida: File, progreso: (Float) -> Unit) {
        salida.delete()
        suspendCancellableCoroutine { cont ->
            principal.post {
                val transformer = Transformer.Builder(ctx)
                    .setEncoderFactory(SiempreCodificar(DefaultEncoderFactory.Builder(ctx).setEnableFallback(true).build()))
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (cont.isActive) cont.resume(Unit)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            if (cont.isActive) cont.resumeWithException(exportException)
                        }
                    })
                    .build()
                val holder = ProgressHolder()
                val sondeo = object : Runnable {
                    override fun run() {
                        if (!cont.isActive) return
                        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            progreso(holder.progress / 100f)
                        }
                        principal.postDelayed(this, 500)
                    }
                }
                cont.invokeOnCancellation { principal.post { transformer.cancel() } }
                transformer.start(composicion, salida.absolutePath)
                principal.postDelayed(sondeo, 500)
            }
        }
    }

    /**
     * Une los clips en un solo MP4 copiando las muestras (sin recodificar).
     * Todos salen del mismo codificador con los mismos parámetros.
     */
    fun unir(clips: List<File>, salida: File) {
        require(clips.isNotEmpty())
        salida.delete()
        val mux = MediaMuxer(salida.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var iniciado = false
        try {
            // Pistas tomadas del primer clip
            val pistas = HashMap<String, Int>()
            MediaExtractor().apply {
                setDataSource(clips[0].absolutePath)
                for (i in 0 until trackCount) {
                    val f = getTrackFormat(i)
                    val tipo = f.getString(MediaFormat.KEY_MIME)!!.substringBefore('/')
                    if (tipo in pistas) continue
                    if (tipo == "video" && f.containsKey(MediaFormat.KEY_ROTATION)) {
                        mux.setOrientationHint(f.getInteger(MediaFormat.KEY_ROTATION))
                    }
                    pistas[tipo] = mux.addTrack(f)
                }
                release()
            }
            mux.start()
            iniciado = true
            val buf = ByteBuffer.allocateDirect(8 shl 20)
            val info = MediaCodec.BufferInfo()
            var desfase = 0L
            for (clip in clips) {
                val ex = MediaExtractor()
                ex.setDataSource(clip.absolutePath)
                val destino = HashMap<Int, Int>()
                var duracionFotograma = 33_333L
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val tipo = f.getString(MediaFormat.KEY_MIME)!!.substringBefore('/')
                    val d = pistas[tipo] ?: continue
                    if (d in destino.values) continue
                    destino[i] = d
                    ex.selectTrack(i)
                    if (tipo == "video" && f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        val fps = runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() }
                            .getOrElse { f.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }
                        if (fps > 0) duracionFotograma = (1e6 / fps).toLong()
                    }
                }
                var finClip = 0L
                while (true) {
                    val tam = ex.readSampleData(buf, 0)
                    if (tam < 0) break
                    val d = destino[ex.sampleTrackIndex]
                    if (d != null) {
                        val pts = ex.sampleTime
                        info.set(0, tam, pts + desfase, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        mux.writeSampleData(d, buf, info)
                        if (pts > finClip) finClip = pts
                    }
                    ex.advance()
                }
                ex.release()
                desfase += finClip + duracionFotograma
            }
        } finally {
            if (iniciado) runCatching { mux.stop() }
            mux.release()
        }
    }

    /** Une los tramos recodificando todo de una vez (si la unión directa falla). */
    suspend fun exportarTodos(tramos: List<Tramo>, salida: File, progreso: (Float) -> Unit) {
        val items = tramos.map { t ->
            EditedMediaItem.Builder(
                MediaItem.Builder().setUri(uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs((t.inicio * 1000).toLong())
                        .setEndPositionMs((t.fin * 1000).toLong()).build()
                ).build()
            ).build()
        }
        exportarConAlternativas(EditedMediaItemSequence.Builder(items).build(), salida, progreso)
    }
}

/**
 * Obliga a recodificar siempre. Sin esto, si el vídeo ya está en un formato
 * compatible, Transformer copiaría las muestras y el corte empezaría en el
 * fotograma clave anterior (hasta 1-2 s antes del saque).
 */
@OptIn(UnstableApi::class)
private class SiempreCodificar(private val base: Codec.EncoderFactory) : Codec.EncoderFactory {
    override fun createForAudioEncoding(format: Format, logSessionId: LogSessionId?): Codec =
        base.createForAudioEncoding(format, logSessionId)

    override fun createForVideoEncoding(format: Format, logSessionId: LogSessionId?): Codec =
        base.createForVideoEncoding(format, logSessionId)

    override fun isVideoFormatSupported(format: Format) = base.isVideoFormatSupported(format)
    override fun audioNeedsEncoding() = true
    override fun videoNeedsEncoding() = true
}
