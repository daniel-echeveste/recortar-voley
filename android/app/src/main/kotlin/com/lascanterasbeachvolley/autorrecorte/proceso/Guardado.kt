package com.lascanterasbeachvolley.autorrecorte.proceso

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * Guarda los resultados donde el usuario los encuentra:
 *  - vídeos en la galería: Películas/LCBV-Recorte/<partido>/
 *  - CSV y EDL en Descargas/LCBV-Recorte/<partido>/
 * (Android 10+: MediaStore, sin pedir permisos de almacenamiento.)
 */
object Guardado {
    const val CARPETA = "LCBV-Recorte"

    fun carpetaVideos(partido: String) = "${Environment.DIRECTORY_MOVIES}/$CARPETA/$partido"
    fun carpetaTextos(partido: String) = "${Environment.DIRECTORY_DOWNLOADS}/$CARPETA/$partido"

    /** Mueve un vídeo temporal a la galería y borra el temporal. */
    fun guardarVideo(ctx: Context, origen: File, nombre: String, partido: String): Uri {
        val cr = ctx.contentResolver
        val valores = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, nombre)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, carpetaVideos(partido))
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val coleccion = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = cr.insert(coleccion, valores) ?: error("No se pudo crear $nombre en la galería")
        try {
            cr.openOutputStream(uri)!!.use { sal -> origen.inputStream().use { it.copyTo(sal, 1 shl 20) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            cr.delete(uri, null, null)
            throw e
        }
        origen.delete()
        return uri
    }

    fun guardarTexto(ctx: Context, texto: String, nombre: String, mime: String, partido: String): Uri {
        val cr = ctx.contentResolver
        val valores = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, nombre)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, carpetaTextos(partido))
        }
        val uri = cr.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), valores)
            ?: error("No se pudo crear $nombre en Descargas")
        cr.openOutputStream(uri)!!.use { it.write(texto.toByteArray(Charsets.UTF_8)) }
        return uri
    }
}
