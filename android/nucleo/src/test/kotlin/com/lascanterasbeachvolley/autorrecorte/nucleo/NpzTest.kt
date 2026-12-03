package com.lascanterasbeachvolley.autorrecorte.nucleo

import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals

class NpzTest {
    @Test
    fun escribeUnNpzLegible() {
        val n = 25
        val s = Senales(
            mapOf("mov_frac" to FloatArray(n) { it / 10f }, "golpes" to FloatArray(n) { (it % 3).toFloat() }),
            Array(n) { t -> FloatArray(48) { t + it / 100f } },
        )
        val salida = ByteArrayOutputStream()
        Npz.escribir(s, salida)
        val leidos = HashMap<String, Npy>()
        ZipInputStream(salida.toByteArray().inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                leidos[e.name.removeSuffix(".npy")] = leerNpy(z.readBytes())!!
            }
        }
        assertEquals(setOf("mov_frac", "golpes", "celdas"), leidos.keys)
        assertEquals(2.4, leidos["mov_frac"]!!.datos[24], 1e-6)
        assertEquals(listOf(n, 6, 8), leidos["celdas"]!!.forma.toList())
        assertEquals(7.05, leidos["celdas"]!!.datos[7 * 48 + 5], 1e-5)
    }
}
