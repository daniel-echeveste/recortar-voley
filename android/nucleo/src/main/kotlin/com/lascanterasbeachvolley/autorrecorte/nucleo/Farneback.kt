package com.lascanterasbeachvolley.autorrecorte.nucleo

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Flujo óptico denso de Farneback, réplica de cv2.calcOpticalFlowFarneback
 * (OpenCV, modules/video/src/optflowgf.cpp, ruta CPU y flags = 0) con los
 * parámetros del detector: pyr_scale 0.5, levels 2, winsize 9, iterations 2,
 * poly_n 5, poly_sigma 1.1.
 *
 * Las imágenes son pequeñas (128x72), así que basta con Kotlin puro.
 */
class Farneback(
    private val pyrScale: Double = 0.5,
    private val numLevels: Int = 2,
    private val winSize: Int = 9,
    private val numIters: Int = 2,
    private val polyN: Int = 5,
    private val polySigma: Double = 1.1,
) {
    // Coeficientes de la expansión polinómica (FarnebackPrepareGaussian)
    private val g = FloatArray(2 * polyN + 1)
    private val xg = FloatArray(2 * polyN + 1)
    private val xxg = FloatArray(2 * polyN + 1)
    private val ig11: Double
    private val ig03: Double
    private val ig33: Double
    private val ig55: Double

    init {
        val n = polyN
        val sigma = polySigma
        var s = 0.0
        for (x in -n..n) {
            g[x + n] = exp(-x * x / (2 * sigma * sigma)).toFloat()
            s += g[x + n]
        }
        s = 1.0 / s
        for (x in -n..n) {
            g[x + n] = (g[x + n] * s).toFloat()
            xg[x + n] = (x * g[x + n])
            xxg[x + n] = (x * x * g[x + n]).toFloat()
        }
        val gm = Array(6) { DoubleArray(6) }
        for (y in -n..n) for (x in -n..n) {
            val gg = g[y + n].toDouble() * g[x + n]
            gm[0][0] += gg
            gm[1][1] += gg * x * x
            gm[3][3] += gg * x * x * x * x
            gm[5][5] += gg * x * x * y * y
        }
        gm[2][2] = gm[1][1]; gm[0][3] = gm[1][1]; gm[0][4] = gm[1][1]; gm[3][0] = gm[1][1]; gm[4][0] = gm[1][1]
        gm[4][4] = gm[3][3]
        gm[3][4] = gm[5][5]; gm[4][3] = gm[5][5]
        val inv = invertir(gm)
        ig11 = inv[1][1]; ig03 = inv[0][3]; ig33 = inv[3][3]; ig55 = inv[5][5]
    }

    /** Imagen en coma flotante (alto x ancho, por filas). */
    class Imagen(val ancho: Int, val alto: Int, val px: FloatArray = FloatArray(ancho * alto))

    /**
     * Calcula el flujo de 'prev' a 'next' (gris uint8, ancho x alto) y devuelve
     * un array intercalado (dx, dy) por píxel.
     */
    fun calcular(prev: ByteArray, next: ByteArray, ancho: Int, alto: Int): FloatArray {
        val minSize = 32
        var levels = 0
        run {
            var scale = 1.0
            while (levels < numLevels) {
                scale *= pyrScale
                if (ancho * scale < minSize || alto * scale < minSize) break
                levels++
            }
        }
        val img = arrayOf(aFloat(prev, ancho, alto), aFloat(next, ancho, alto))
        var prevFlow: FloatArray? = null
        var prevW = 0
        var prevH = 0
        var flow = FloatArray(0)
        for (k in levels downTo 0) {
            var scale = 1.0
            for (i in 0 until k) scale *= pyrScale
            val sigma = (1.0 / scale - 1) * 0.5
            var smoothSz = cvRound(sigma * 5) or 1
            smoothSz = max(smoothSz, 3)
            val width = cvRound(ancho * scale)
            val height = cvRound(alto * scale)
            flow = if (prevFlow == null) {
                FloatArray(width * height * 2)
            } else {
                val f = redimLineal(prevFlow, prevW, prevH, width, height, 2)
                val m = (1.0 / pyrScale).toFloat()
                for (i in f.indices) f[i] *= m
                f
            }
            val r = arrayOfNulls<FloatArray>(2)
            for (i in 0..1) {
                val suav = desenfoqueGauss(img[i], smoothSz, sigma)
                val iRed = if (width == ancho && height == alto) suav.px
                else redimLineal(suav.px, ancho, alto, width, height, 1)
                r[i] = expansionPolinomica(iRed, width, height)
            }
            val m = FloatArray(width * height * 5)
            actualizarMatrices(r[0]!!, r[1]!!, flow, m, width, height, 0, height)
            for (i in 0 until numIters) {
                actualizarFlujoCaja(r[0]!!, r[1]!!, flow, m, width, height, i < numIters - 1)
            }
            prevFlow = flow
            prevW = width
            prevH = height
        }
        return flow
    }

    private fun aFloat(b: ByteArray, w: Int, h: Int) =
        Imagen(w, h, FloatArray(w * h) { (b[it].toInt() and 0xFF).toFloat() })

    // ------------------------------------------------------------------------
    // Utilidades de imagen en float
    // ------------------------------------------------------------------------

    /** cv2.GaussianBlur en float, bordes BORDER_REFLECT_101. */
    private fun desenfoqueGauss(src: Imagen, ksize: Int, sigma: Double): Imagen {
        val k = nucleoGauss(ksize, sigma)
        val w = src.ancho
        val h = src.alto
        val r = ksize / 2
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val base = y * w
            for (x in 0 until w) {
                var s = 0f
                for (j in -r..r) s += k[j + r] * src.px[base + reflect101(x + j, w)]
                tmp[base + x] = s
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (j in -r..r) s += k[j + r] * tmp[reflect101(y + j, h) * w + x]
            out[y * w + x] = s
        }
        return Imagen(w, h, out)
    }

    /** cv2.getGaussianKernel (con la tabla fija para sigma <= 0 y tamaño <= 7). */
    private fun nucleoGauss(n: Int, sigma: Double): FloatArray {
        if (sigma <= 0 && n == 3) return floatArrayOf(0.25f, 0.5f, 0.25f)
        if (sigma <= 0 && n == 5) return floatArrayOf(0.0625f, 0.25f, 0.375f, 0.25f, 0.0625f)
        val sig = if (sigma > 0) sigma else ((n - 1) * 0.5 - 1) * 0.3 + 0.8
        val scale2X = -0.5 / (sig * sig)
        val c = DoubleArray(n)
        var suma = 0.0
        for (i in 0 until n) {
            val x = i - (n - 1) * 0.5
            c[i] = exp(scale2X * x * x)
            suma += c[i]
        }
        return FloatArray(n) { (c[it] / suma).toFloat() }
    }

    /** cv2.resize INTER_LINEAR (centros de píxel alineados, bordes replicados). */
    private fun redimLineal(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int, cn: Int): FloatArray {
        val out = FloatArray(dw * dh * cn)
        val fxs = sw.toDouble() / dw
        val fys = sh.toDouble() / dh
        val x0 = IntArray(dw)
        val ax = FloatArray(dw)
        for (dx in 0 until dw) {
            var fx = ((dx + 0.5) * fxs - 0.5).toFloat()
            var sx = floor(fx).toInt()
            fx -= sx
            if (sx < 0) { fx = 0f; sx = 0 }
            if (sx >= sw - 1) { fx = 0f; sx = sw - 1 }
            x0[dx] = sx; ax[dx] = fx
        }
        for (dy in 0 until dh) {
            var fy = ((dy + 0.5) * fys - 0.5).toFloat()
            var sy = floor(fy).toInt()
            fy -= sy
            if (sy < 0) { fy = 0f; sy = 0 }
            if (sy >= sh - 1) { fy = 0f; sy = sh - 1 }
            val sy1 = min(sy + 1, sh - 1)
            for (dx in 0 until dw) {
                val sx = x0[dx]
                val sx1 = min(sx + 1, sw - 1)
                val fx = ax[dx]
                for (c in 0 until cn) {
                    val a = src[(sy * sw + sx) * cn + c] * (1 - fx) + src[(sy * sw + sx1) * cn + c] * fx
                    val b = src[(sy1 * sw + sx) * cn + c] * (1 - fx) + src[(sy1 * sw + sx1) * cn + c] * fx
                    out[(dy * dw + dx) * cn + c] = a * (1 - fy) + b * fy
                }
            }
        }
        return out
    }

    // ------------------------------------------------------------------------
    // Núcleo del algoritmo
    // ------------------------------------------------------------------------

    /** FarnebackPolyExp: 5 coeficientes por píxel. */
    private fun expansionPolinomica(src: FloatArray, width: Int, height: Int): FloatArray {
        val n = polyN
        val dst = FloatArray(width * height * 5)
        // Fila intermedia con n píxeles replicados a cada lado
        val row = FloatArray((width + 2 * n) * 3)
        val o = n * 3
        for (y in 0 until height) {
            var g0 = g[n]
            val s0 = y * width
            for (x in 0 until width) {
                row[o + x * 3] = src[s0 + x] * g0
                row[o + x * 3 + 1] = 0f
                row[o + x * 3 + 2] = 0f
            }
            for (k in 1..n) {
                g0 = g[n + k]
                val g1 = xg[n + k]
                val g2 = xxg[n + k]
                val r0 = max(y - k, 0) * width
                val r1 = min(y + k, height - 1) * width
                for (x in 0 until width) {
                    val p = src[r0 + x] + src[r1 + x]
                    val t0 = row[o + x * 3] + g0 * p
                    val t1 = row[o + x * 3 + 1] + g1 * (src[r1 + x] - src[r0 + x])
                    val t2 = row[o + x * 3 + 2] + g2 * p
                    row[o + x * 3] = t0
                    row[o + x * 3 + 1] = t1
                    row[o + x * 3 + 2] = t2
                }
            }
            for (x in 0 until n * 3) {
                row[o - 1 - x] = row[o + 2 - x]
                row[o + width * 3 + x] = row[o + width * 3 + x - 3]
            }
            for (x in 0 until width) {
                g0 = g[n]
                var b1 = (row[o + x * 3] * g0).toDouble()
                var b2 = 0.0
                var b3 = (row[o + x * 3 + 1] * g0).toDouble()
                var b4 = 0.0
                var b5 = (row[o + x * 3 + 2] * g0).toDouble()
                var b6 = 0.0
                for (k in 1..n) {
                    val a = o + (x + k) * 3
                    val c = o + (x - k) * 3
                    val tg = (row[a] + row[c]).toDouble()
                    g0 = g[n + k]
                    b1 += tg * g0
                    b4 += tg * xxg[n + k]
                    b2 += (row[a] - row[c]).toDouble() * xg[n + k]
                    b3 += (row[a + 1] + row[c + 1]).toDouble() * g0
                    b6 += (row[a + 1] - row[c + 1]).toDouble() * xg[n + k]
                    b5 += (row[a + 2] + row[c + 2]).toDouble() * g0
                }
                val d = (y * width + x) * 5
                dst[d + 1] = (b2 * ig11).toFloat()
                dst[d] = (b3 * ig11).toFloat()
                dst[d + 3] = (b1 * ig03 + b4 * ig33).toFloat()
                dst[d + 2] = (b1 * ig03 + b5 * ig33).toFloat()
                dst[d + 4] = (b6 * ig55).toFloat()
            }
        }
        return dst
    }

    /** FarnebackUpdateMatrices para las filas [y0, y1). */
    private fun actualizarMatrices(
        r0: FloatArray, r1: FloatArray, flow: FloatArray, m: FloatArray,
        width: Int, height: Int, y0: Int, y1: Int,
    ) {
        val border = floatArrayOf(0.14f, 0.14f, 0.4472f, 0.4472f, 0.4472f)
        val b = 5
        val step1 = width * 5
        for (y in y0 until y1) {
            for (x in 0 until width) {
                val fi = (y * width + x) * 2
                val dx = flow[fi]
                val dy = flow[fi + 1]
                var fx = x + dx
                var fy = y + dy
                val x1 = floor(fx).toInt()
                val yy1 = floor(fy).toInt()
                val r0i = (y * width + x) * 5
                var r2: Float
                var r3: Float
                val r4: Float
                val r5: Float
                val r6: Float
                fx -= x1
                fy -= yy1
                if (x1 >= 0 && x1 < width - 1 && yy1 >= 0 && yy1 < height - 1) {
                    val p = yy1 * step1 + x1 * 5
                    val a00 = (1f - fx) * (1f - fy)
                    val a01 = fx * (1f - fy)
                    val a10 = (1f - fx) * fy
                    val a11 = fx * fy
                    r2 = a00 * r1[p] + a01 * r1[p + 5] + a10 * r1[p + step1] + a11 * r1[p + step1 + 5]
                    r3 = a00 * r1[p + 1] + a01 * r1[p + 6] + a10 * r1[p + step1 + 1] + a11 * r1[p + step1 + 6]
                    val t4 = a00 * r1[p + 2] + a01 * r1[p + 7] + a10 * r1[p + step1 + 2] + a11 * r1[p + step1 + 7]
                    val t5 = a00 * r1[p + 3] + a01 * r1[p + 8] + a10 * r1[p + step1 + 3] + a11 * r1[p + step1 + 8]
                    val t6 = a00 * r1[p + 4] + a01 * r1[p + 9] + a10 * r1[p + step1 + 4] + a11 * r1[p + step1 + 9]
                    r4 = (r0[r0i + 2] + t4) * 0.5f
                    r5 = (r0[r0i + 3] + t5) * 0.5f
                    r6 = (r0[r0i + 4] + t6) * 0.25f
                } else {
                    r2 = 0f; r3 = 0f
                    r4 = r0[r0i + 2]
                    r5 = r0[r0i + 3]
                    r6 = r0[r0i + 4] * 0.5f
                }
                r2 = (r0[r0i] - r2) * 0.5f
                r3 = (r0[r0i + 1] - r3) * 0.5f
                r2 += r4 * dy + r6 * dx
                r3 += r6 * dy + r5 * dx
                var s4 = r4
                var s5 = r5
                var s6 = r6
                if (x < b || x >= width - b || y < b || y >= height - b) {
                    val scale = (if (x < b) border[x] else 1f) *
                        (if (x >= width - b) border[width - x - 1] else 1f) *
                        (if (y < b) border[y] else 1f) *
                        (if (y >= height - b) border[height - y - 1] else 1f)
                    r2 *= scale; r3 *= scale; s4 *= scale; s5 *= scale; s6 *= scale
                }
                val mi = (y * width + x) * 5
                m[mi] = s4 * s4 + s6 * s6
                m[mi + 1] = (s4 + s5) * s6
                m[mi + 2] = s5 * s5 + s6 * s6
                m[mi + 3] = s4 * r2 + s6 * r3
                m[mi + 4] = s6 * r2 + s5 * r3
            }
        }
    }

    /** FarnebackUpdateFlow_Blur: filtro de caja winSize x winSize y resolución 2x2. */
    private fun actualizarFlujoCaja(
        r0: FloatArray, r1: FloatArray, flow: FloatArray, matM: FloatArray,
        width: Int, height: Int, actualizar: Boolean,
    ) {
        val m = winSize / 2
        var y0 = 0
        val minStripe = max((1 shl 10) / width, winSize)
        val scale = 1.0 / (winSize * winSize)
        val off = (m + 1) * 5
        val vsum = DoubleArray((width + m * 2 + 2) * 5)
        for (x in 0 until width * 5) vsum[off + x] = matM[x].toDouble() * (m + 2)
        for (y in 1 until m) {
            val s = min(y, height - 1) * width * 5
            for (x in 0 until width * 5) vsum[off + x] += matM[s + x]
        }
        for (y in 0 until height) {
            val s0 = max(y - m - 1, 0) * width * 5
            val s1 = min(y + m, height - 1) * width * 5
            for (x in 0 until width * 5) vsum[off + x] += (matM[s1 + x] - matM[s0 + x]).toDouble()
            for (x in 0 until (m + 1) * 5) {
                vsum[off - 1 - x] = vsum[off + 4 - x]
                vsum[off + width * 5 + x] = vsum[off + width * 5 + x - 5]
            }
            var g11 = vsum[off] * (m + 2)
            var g12 = vsum[off + 1] * (m + 2)
            var g22 = vsum[off + 2] * (m + 2)
            var h1 = vsum[off + 3] * (m + 2)
            var h2 = vsum[off + 4] * (m + 2)
            for (x in 1 until m) {
                g11 += vsum[off + x * 5]; g12 += vsum[off + x * 5 + 1]; g22 += vsum[off + x * 5 + 2]
                h1 += vsum[off + x * 5 + 3]; h2 += vsum[off + x * 5 + 4]
            }
            for (x in 0 until width) {
                val a = off + (x + m) * 5
                val c = off + (x - m) * 5
                g11 += vsum[a] - vsum[c - 5]
                g12 += vsum[a + 1] - vsum[c - 4]
                g22 += vsum[a + 2] - vsum[c - 3]
                h1 += vsum[a + 3] - vsum[c - 2]
                h2 += vsum[a + 4] - vsum[c - 1]
                val g11s = g11 * scale
                val g12s = g12 * scale
                val g22s = g22 * scale
                val h1s = h1 * scale
                val h2s = h2 * scale
                val idet = 1.0 / (g11s * g22s - g12s * g12s + 1e-3)
                flow[(y * width + x) * 2] = ((g11s * h2s - g12s * h1s) * idet).toFloat()
                flow[(y * width + x) * 2 + 1] = ((g22s * h1s - g12s * h2s) * idet).toFloat()
            }
            val y1 = if (y == height - 1) height else y - winSize
            if (actualizar && (y1 == height || y1 >= y0 + minStripe)) {
                actualizarMatrices(r0, r1, flow, matM, width, height, y0, y1)
                y0 = y1
            }
        }
    }

    companion object {
        /** cvRound: redondeo al par más cercano (como lrint). */
        fun cvRound(v: Double): Int = Math.rint(v).toInt()

        fun reflect101(i: Int, n: Int): Int {
            if (n == 1) return 0
            var k = i
            while (k < 0 || k >= n) k = if (k < 0) -k else 2 * n - k - 2
            return k
        }

        /** Inversa de una matriz 6x6 (Gauss-Jordan con pivote). */
        fun invertir(a0: Array<DoubleArray>): Array<DoubleArray> {
            val n = a0.size
            val a = Array(n) { i -> DoubleArray(2 * n) { j -> if (j < n) a0[i][j] else if (j - n == i) 1.0 else 0.0 } }
            for (c in 0 until n) {
                var p = c
                for (r in c + 1 until n) if (kotlin.math.abs(a[r][c]) > kotlin.math.abs(a[p][c])) p = r
                val t = a[p]; a[p] = a[c]; a[c] = t
                val d = a[c][c]
                for (j in 0 until 2 * n) a[c][j] /= d
                for (r in 0 until n) if (r != c) {
                    val f = a[r][c]
                    if (f != 0.0) for (j in 0 until 2 * n) a[r][j] -= f * a[c][j]
                }
            }
            return Array(n) { i -> DoubleArray(n) { j -> a[i][j + n] } }
        }

        @Suppress("unused")
        private fun redondear(v: Float) = v.roundToInt()
    }
}
