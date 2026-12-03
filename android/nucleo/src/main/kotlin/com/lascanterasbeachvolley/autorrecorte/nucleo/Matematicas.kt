package com.lascanterasbeachvolley.autorrecorte.nucleo

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Equivalentes en Kotlin de las funciones de numpy/scipy que usa el detector
 * de Python (detector.py, caracteristicas.py). Se replican sus convenciones
 * exactas (tamaño de ventana par, bordes, interpolación de percentiles) para
 * que la app dé los mismos resultados que la herramienta de PC.
 */
object Mat {

    /** np.percentile(x, q) con interpolación lineal (la de numpy por defecto). */
    fun percentil(x: FloatArray, q: Double): Double = percentilOrdenado(x.sortedArray(), q)

    fun percentil(x: DoubleArray, q: Double): Double = percentilOrdenado(x.sortedArray(), q)

    fun percentilOrdenado(o: FloatArray, q: Double): Double {
        if (o.isEmpty()) return Double.NaN
        val pos = q / 100.0 * (o.size - 1)
        val i = floor(pos).toInt()
        val j = min(i + 1, o.size - 1)
        val f = pos - i
        return o[i] + (o[j] - o[i]) * f
    }

    fun percentilOrdenado(o: DoubleArray, q: Double): Double {
        if (o.isEmpty()) return Double.NaN
        val pos = q / 100.0 * (o.size - 1)
        val i = floor(pos).toInt()
        val j = min(i + 1, o.size - 1)
        val f = pos - i
        return o[i] + (o[j] - o[i]) * f
    }

    fun mediana(x: FloatArray): Double = percentil(x, 50.0)

    /**
     * scipy.ndimage.uniform_filter1d(x, size, mode="nearest").
     * La ventana de la muestra i abarca [i - size/2, i + size - size/2 - 1].
     */
    fun mediaMovil(x: FloatArray, size: Int): FloatArray {
        val n = x.size
        val out = FloatArray(n)
        if (n == 0) return out
        val s1 = size / 2
        val s2 = size - s1 - 1
        fun v(i: Int) = x[i.coerceIn(0, n - 1)].toDouble()
        var suma = 0.0
        for (j in -s1..s2) suma += v(j)
        for (i in 0 until n) {
            out[i] = (suma / size).toFloat()
            suma += v(i + s2 + 1) - v(i - s1)
        }
        return out
    }

    /** scipy.ndimage.maximum_filter1d(x, size, mode="nearest"). */
    fun maximoMovil(x: FloatArray, size: Int): FloatArray {
        val n = x.size
        val out = FloatArray(n)
        if (n == 0) return out
        val s1 = size / 2
        // Señal extendida con los extremos repetidos; ventana i = ext[i, i + size)
        val ext = FloatArray(n + size - 1) { x[(it - s1).coerceIn(0, n - 1)] }
        val cola = IntArray(ext.size)
        var cab = 0
        var fin = 0
        for (t in ext.indices) {
            while (fin > cab && ext[cola[fin - 1]] <= ext[t]) fin--
            cola[fin++] = t
            val i = t - size + 1
            if (i >= 0) {
                while (cola[cab] < i) cab++
                out[i] = ext[cola[cab]]
            }
        }
        return out
    }

    /** np.roll(x, k): out[i] = x[(i - k) mod n]. */
    fun rodar(x: FloatArray, k: Int): FloatArray {
        val n = x.size
        val out = FloatArray(n)
        for (i in 0 until n) out[i] = x[Math.floorMod(i - k, n)]
        return out
    }

    /**
     * scipy.ndimage.median_filter(x, size, mode="reflect") en 1D: elemento de
     * rango size/2 de la ventana [i - size/2, i + size - size/2 - 1], con
     * bordes reflejados (d c b a | a b c d).
     */
    fun filtroMediana(x: DoubleArray, size: Int): DoubleArray {
        val n = x.size
        val out = DoubleArray(n)
        if (n == 0) return out
        val s1 = size / 2
        val s2 = size - s1 - 1
        fun refl(j: Int): Int {
            var k = j
            while (k < 0 || k >= n) {
                k = if (k < 0) -k - 1 else 2 * n - k - 1
            }
            return k
        }
        val ventana = DoubleArray(size)
        for (j in 0 until size) ventana[j] = x[refl(j - s1)]
        ventana.sort()
        val rango = size / 2
        for (i in 0 until n) {
            out[i] = ventana[rango]
            if (i == n - 1) break
            // Sale x[i - s1], entra x[i + s2 + 1] (ventana ordenada)
            val sale = x[refl(i - s1)]
            val entra = x[refl(i + s2 + 1)]
            var p = busqueda(ventana, sale)
            // Quitar 'sale' en p y colocar 'entra' manteniendo el orden
            if (entra >= sale) {
                while (p + 1 < size && ventana[p + 1] < entra) { ventana[p] = ventana[p + 1]; p++ }
            } else {
                while (p > 0 && ventana[p - 1] > entra) { ventana[p] = ventana[p - 1]; p-- }
            }
            ventana[p] = entra
        }
        return out
    }

    private fun busqueda(o: DoubleArray, v: Double): Int {
        var lo = 0
        var hi = o.size - 1
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (o[m] < v) lo = m + 1 else hi = m
        }
        return lo
    }

    /** scipy.signal.find_peaks(x, height=altura, distance=distancia) → índices. */
    fun picos(x: DoubleArray, altura: Double, distancia: Int): IntArray {
        val n = x.size
        val cand = ArrayList<Int>()
        var i = 1
        val iMax = n - 1
        while (i < iMax) {
            if (x[i - 1] < x[i]) {
                var ad = i + 1
                while (ad < iMax && x[ad] == x[i]) ad++
                if (x[ad] < x[i]) {
                    val izq = i
                    val der = ad - 1
                    cand.add((izq + der) / 2)
                    i = ad
                }
            }
            i++
        }
        val p = cand.filter { x[it] >= altura }.toIntArray()
        if (p.isEmpty() || distancia <= 1) return p
        // Selección por distancia: se recorren de mayor a menor altura
        val guardar = BooleanArray(p.size) { true }
        val orden = p.indices.sortedWith(compareBy({ x[p[it]] }, { it }))
        for (oi in orden.indices.reversed()) {
            val j = orden[oi]
            if (!guardar[j]) continue
            var k = j - 1
            while (k >= 0 && p[j] - p[k] < distancia) { guardar[k] = false; k-- }
            k = j + 1
            while (k < p.size && p[k] - p[j] < distancia) { guardar[k] = false; k++ }
        }
        return p.filterIndexed { idx, _ -> guardar[idx] }.toIntArray()
    }

    /** Redondeo a float16 de numpy (round-half-even) y vuelta a float. */
    fun aFloat16(v: Float): Float {
        if (v == 0f || v.isNaN() || v.isInfinite()) return v
        val a = abs(v.toDouble())
        if (a >= 65520.0) return if (v > 0) Float.POSITIVE_INFINITY else Float.NEGATIVE_INFINITY
        val e = max(Math.getExponent(a), -14)        // subnormales: paso fijo 2^-24
        val paso = Math.scalb(1.0, e - 10)
        val r = Math.rint(a / paso) * paso
        return (if (v < 0) -r else r).toFloat()
    }

    fun sigmoide(x: Double): Double = 1.0 / (1.0 + exp(-x))

    fun media(x: FloatArray, desde: Int = 0, hasta: Int = x.size): Double {
        if (hasta <= desde) return Double.NaN
        var s = 0.0
        for (i in desde until hasta) s += x[i]
        return s / (hasta - desde)
    }

    fun maximo(x: FloatArray, desde: Int = 0, hasta: Int = x.size): Double {
        var m = Double.NEGATIVE_INFINITY
        for (i in desde until hasta) if (x[i] > m) m = x[i].toDouble()
        return m
    }

    /** Escala robusta dentro del vídeo: 0 = mediana, 1 = rango p10-p90 (detector._normalizar). */
    fun normalizar(x: FloatArray): FloatArray {
        val o = x.sortedArray()
        val p10 = percentilOrdenado(o, 10.0).toFloat()
        val p50 = percentilOrdenado(o, 50.0).toFloat()
        val p90 = percentilOrdenado(o, 90.0).toFloat()
        val d = (p90 - p10 + 1e-6f)
        return FloatArray(x.size) { (x[it] - p50) / d }
    }

    @Suppress("unused")
    fun techo(x: Double) = ceil(x).toInt()
}
