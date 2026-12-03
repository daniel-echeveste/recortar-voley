package com.lascanterasbeachvolley.autorrecorte.nucleo

import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Señales de movimiento a partir de fotogramas en gris de 384x216 a 10 fps
 * (equivalente a caracteristicas.senales_video). Se le pasan los fotogramas
 * de uno en uno con [procesar] y al final [resultado] da las señales.
 */
class CaracteristicasVideo {
    companion object {
        const val ANCHO = 384
        const val ALTO = 216
        const val FILAS = 6
        const val COLUMNAS = 8
        const val UMBRAL_DIF = 12
        const val NOMBRES = 8
        private const val AP = ANCHO / 3   // 128
        private const val HP = ALTO / 3    // 72
    }

    private val n = ANCHO * ALTO
    private var prev: ByteArray? = null
    private var prevPeq: ByteArray? = null
    private val farneback = Farneback()

    // Resultados (crecen con cada fotograma)
    private val filas = ArrayList<FloatArray>()
    private val celdas = ArrayList<FloatArray>()

    // Buffers reutilizados
    private val tmp = IntArray(n)
    private val dif = IntArray(n)
    private val mov = ByteArray(n)
    private val dil = ByteArray(n)
    private val tmpDil = ByteArray(n)
    private val etiquetas = IntArray(n)
    private val pila = IntArray(n)
    private val histo = IntArray(256)

    val fotogramas: Int get() = filas.size

    /** Fotograma gris ANCHO x ALTO (uint8, por filas). */
    fun procesar(f: ByteArray) {
        require(f.size == n)
        val g = desenfoque3(f)
        val peq = reducir3(g)
        val p = prev ?: g
        val pp = prevPeq ?: peq

        // Diferencia absoluta y resta de la mediana (cambios globales de luz)
        for (i in 0 until n) {
            val d = (g[i].toInt() and 0xFF) - (p[i].toInt() and 0xFF)
            dif[i] = if (d < 0) -d else d
        }
        java.util.Arrays.fill(histo, 0)
        var cuenta = 0
        for (y in 0 until ALTO step 4) for (x in 0 until ANCHO step 4) {
            histo[dif[y * ANCHO + x]]++; cuenta++
        }
        val med = medianaHistograma(histo, cuenta)
        var sumaDif = 0L
        var nMov = 0
        for (i in 0 until n) {
            val d = dif[i] - med
            val v = if (d < 0) 0 else d
            dif[i] = v
            sumaDif += v
            if (v > UMBRAL_DIF) { mov[i] = 1; nMov++ } else mov[i] = 0
        }
        // Mapa de movimiento por celdas (6 x 8), guardado como float16
        val ch = ALTO / FILAS
        val cw = ANCHO / COLUMNAS
        val cel = FloatArray(FILAS * COLUMNAS)
        for (y in 0 until ALTO) {
            val fy = y / ch
            for (x in 0 until ANCHO) if (mov[y * ANCHO + x].toInt() != 0) cel[fy * COLUMNAS + x / cw] += 1f
        }
        for (j in cel.indices) cel[j] = Mat.aFloat16((cel[j].toDouble() / (ch * cw)).toFloat())

        // Flujo óptico a baja resolución
        val flujo = farneback.calcular(pp, peq, AP, HP)
        val mag = FloatArray(AP * HP)
        var sumaMov = 0.0
        var nMovPeq = 0
        for (yy in 0 until HP) for (xx in 0 until AP) {
            val k = yy * AP + xx
            val m = hypot(flujo[2 * k].toDouble(), flujo[2 * k + 1].toDouble()).toFloat()
            mag[k] = m
            if (mov[(1 + 3 * yy) * ANCHO + 1 + 3 * xx].toInt() != 0) { sumaMov += m; nMovPeq++ }
        }
        val flujoMed = if (nMovPeq > 10) sumaMov / nMovPeq else 0.0
        val flujoP95 = Mat.percentil(mag, 95.0)

        // Objetos pequeños en movimiento (candidatos a balón)
        var blobsAlto = 0
        var blobsTodos = 0
        componentes(mov) { area, w, h, _, cy ->
            if (area in 3..60 && w <= 12 && h <= 12) {
                blobsTodos++
                if (cy < ALTO / 2.0) blobsAlto++
            }
        }
        // Personas: manchas grandes tras dilatar 5x5
        dilatar5(mov, dil)
        val xs = ArrayList<Double>()
        componentes(dil) { area, _, _, cx, _ -> if (area >= 150) xs.add(cx) }
        val personas = xs.size
        val dispX = if (personas > 1) {
            val m = xs.average()
            sqrt(xs.sumOf { (it - m) * (it - m) } / xs.size) / ANCHO
        } else 0.0

        filas.add(floatArrayOf(
            (nMov.toDouble() / n).toFloat(), (sumaDif.toDouble() / n).toFloat(), flujoMed.toFloat(),
            flujoP95.toFloat(), blobsAlto.toFloat(), blobsTodos.toFloat(), personas.toFloat(), dispX.toFloat(),
        ))
        celdas.add(cel)
        prev = g
        prevPeq = peq
    }

    /** Devuelve las señales calculadas hasta ahora. */
    fun resultado(): Map<String, FloatArray> {
        val nombres = listOf("mov_frac", "mov_media", "flujo_med", "flujo_p95", "blobs_alto",
            "blobs_todos", "personas_mov", "disp_x")
        val out = LinkedHashMap<String, FloatArray>()
        for ((j, k) in nombres.withIndex()) out[k] = FloatArray(filas.size) { filas[it][j] }
        return out
    }

    /** Mapa de celdas: (n, 48) aplanado por filas. */
    fun celdas(): Array<FloatArray> = celdas.toTypedArray()

    // ------------------------------------------------------------------------

    /** cv2.GaussianBlur(f, (3,3), 0) en uint8: núcleo [1 2 1]/4, bordes reflect101. */
    private fun desenfoque3(f: ByteArray): ByteArray {
        val w = ANCHO
        val h = ALTO
        for (y in 0 until h) {
            val b = y * w
            for (x in 0 until w) {
                val l = f[b + (if (x == 0) 1 else x - 1)].toInt() and 0xFF
                val c = f[b + x].toInt() and 0xFF
                val r = f[b + (if (x == w - 1) w - 2 else x + 1)].toInt() and 0xFF
                tmp[b + x] = l + 2 * c + r
            }
        }
        val out = ByteArray(n)
        for (y in 0 until h) {
            val u = (if (y == 0) 1 else y - 1) * w
            val c = y * w
            val d = (if (y == h - 1) h - 2 else y + 1) * w
            for (x in 0 until w) {
                val s = tmp[u + x] + 2 * tmp[c + x] + tmp[d + x]
                out[c + x] = ((s + 8) shr 4).toByte()
            }
        }
        return out
    }

    /** cv2.resize(g, (128, 72), INTER_AREA): media de bloques 3x3 redondeada. */
    private fun reducir3(g: ByteArray): ByteArray {
        val out = ByteArray(AP * HP)
        for (yy in 0 until HP) for (xx in 0 until AP) {
            var s = 0
            for (dy in 0..2) {
                val b = (yy * 3 + dy) * ANCHO + xx * 3
                s += (g[b].toInt() and 0xFF) + (g[b + 1].toInt() and 0xFF) + (g[b + 2].toInt() and 0xFF)
            }
            out[yy * AP + xx] = Math.round(s / 9.0).toInt().toByte()
        }
        return out
    }

    /** int(np.median(...)) a partir del histograma (media de los dos centrales si es par). */
    private fun medianaHistograma(h: IntArray, total: Int): Int {
        fun kesimo(k: Int): Int {
            var acc = 0
            for (v in 0 until 256) { acc += h[v]; if (acc > k) return v }
            return 255
        }
        return if (total % 2 == 1) kesimo(total / 2)
        else ((kesimo(total / 2 - 1) + kesimo(total / 2)) / 2.0).toInt()
    }

    /** cv2.dilate con núcleo 5x5 de unos (fuera de la imagen no cuenta). */
    private fun dilatar5(src: ByteArray, dst: ByteArray) {
        val w = ANCHO
        val h = ALTO
        for (y in 0 until h) {
            val b = y * w
            for (x in 0 until w) {
                var m: Byte = 0
                for (dx in -2..2) {
                    val xx = x + dx
                    if (xx in 0 until w && src[b + xx].toInt() != 0) { m = 1; break }
                }
                tmpDil[b + x] = m
            }
        }
        for (y in 0 until h) for (x in 0 until w) {
            var m: Byte = 0
            for (dy in -2..2) {
                val yy = y + dy
                if (yy in 0 until h && tmpDil[yy * w + x].toInt() != 0) { m = 1; break }
            }
            dst[y * w + x] = m
        }
    }

    /**
     * Componentes conexas (vecindad 8) de una máscara binaria. Llama a 'cada'
     * con (área, ancho, alto, centroide x, centroide y) de cada componente.
     */
    private inline fun componentes(m: ByteArray, cada: (Int, Int, Int, Double, Double) -> Unit) {
        java.util.Arrays.fill(etiquetas, 0)
        var etiqueta = 0
        for (inicio in 0 until n) {
            if (m[inicio].toInt() == 0 || etiquetas[inicio] != 0) continue
            etiqueta++
            var cab = 0
            pila[cab++] = inicio
            etiquetas[inicio] = etiqueta
            var area = 0
            var sx = 0L
            var sy = 0L
            var x0 = ANCHO; var x1 = -1; var y0 = ALTO; var y1 = -1
            while (cab > 0) {
                val p = pila[--cab]
                val y = p / ANCHO
                val x = p - y * ANCHO
                area++; sx += x; sy += y
                if (x < x0) x0 = x
                if (x > x1) x1 = x
                if (y < y0) y0 = y
                if (y > y1) y1 = y
                for (dy in -1..1) {
                    val yy = y + dy
                    if (yy < 0 || yy >= ALTO) continue
                    for (dx in -1..1) {
                        val xx = x + dx
                        if (xx < 0 || xx >= ANCHO) continue
                        val q = yy * ANCHO + xx
                        if (m[q].toInt() != 0 && etiquetas[q] == 0) {
                            etiquetas[q] = etiqueta
                            pila[cab++] = q
                        }
                    }
                }
            }
            cada(area, x1 - x0 + 1, y1 - y0 + 1, sx.toDouble() / area, sy.toDouble() / area)
        }
    }
}
