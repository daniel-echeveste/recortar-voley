package com.lascanterasbeachvolley.autorrecorte.nucleo

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Guarda las señales en formato .npz de numpy (un zip de archivos .npy), el
 * mismo que usa la herramienta de PC. Es lo que se envía con las correcciones
 * para reentrenar el detector (nunca el vídeo).
 */
object Npz {
    fun escribir(s: Senales, salida: OutputStream) {
        ZipOutputStream(salida).use { zip ->
            zip.setLevel(9)
            for ((nombre, v) in s.escalares) {
                zip.putNextEntry(ZipEntry("$nombre.npy"))
                zip.write(npy(v, intArrayOf(v.size)))
                zip.closeEntry()
            }
            val n = s.n
            val plano = FloatArray(n * 48)
            for (t in 0 until n) System.arraycopy(s.celdas[t], 0, plano, t * 48, 48)
            zip.putNextEntry(ZipEntry("celdas.npy"))
            zip.write(npy(plano, intArrayOf(n, 6, 8)))
            zip.closeEntry()
        }
    }

    /** Array float32 en formato .npy versión 1.0. */
    fun npy(datos: FloatArray, forma: IntArray): ByteArray {
        val formaTxt = if (forma.size == 1) "(${forma[0]},)" else forma.joinToString(", ", "(", ")")
        var cab = "{'descr': '<f4', 'fortran_order': False, 'shape': $formaTxt, }"
        // Cabecera alineada a 64 bytes y terminada en salto de línea
        val total = 10 + cab.length + 1
        cab += " ".repeat((64 - total % 64) % 64) + "\n"
        val b = ByteBuffer.allocate(10 + cab.length + datos.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0x93.toByte()); b.put("NUMPY".toByteArray(Charsets.US_ASCII))
        b.put(1); b.put(0)
        b.putShort(cab.length.toShort())
        b.put(cab.toByteArray(Charsets.US_ASCII))
        for (v in datos) b.putFloat(v)
        return b.array()
    }
}
