package com.lascanterasbeachvolley.autorrecorte.nucleo

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue
import kotlin.math.ln
import kotlin.math.max

/** Un árbol de decisión en arrays paralelos (formato de scikit-learn). */
class Arbol(
    val columna: IntArray, val umbral: DoubleArray, val nanIzq: BooleanArray,
    val izq: IntArray, val der: IntArray, val hoja: BooleanArray, val valor: DoubleArray,
) {
    fun evaluar(x: FloatArray): Double {
        var i = 0
        while (!hoja[i]) {
            val v = x[columna[i]]
            i = if (v.isNaN()) (if (nanIzq[i]) izq[i] else der[i])
            else if (v.toDouble() <= umbral[i]) izq[i] else der[i]
        }
        return valor[i]
    }
}

/**
 * Clasificador de árboles de gradiente (equivalente a la predicción de
 * HistGradientBoostingClassifier): probabilidad = sigmoide(base + Σ árboles).
 */
class ModeloArboles(
    val senales: List<String>,
    val columnas: List<String>,
    val base: Double,
    val arboles: List<Arbol>,
) {
    fun probabilidad(x: FloatArray): Double {
        var s = base
        for (a in arboles) s += a.evaluar(x)
        return Mat.sigmoide(s)
    }

    /** Probabilidad para cada fila de la matriz. */
    fun probabilidades(filas: Array<FloatArray>): DoubleArray =
        DoubleArray(filas.size) { probabilidad(filas[it]) }

    companion object {
        /** Lee el formato .arb que genera exportar_android.py. */
        fun leer(entrada: InputStream): ModeloArboles {
            val b = ByteBuffer.wrap(entrada.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val magia = ByteArray(8).also { b.get(it) }
            require(String(magia, Charsets.US_ASCII) == "LCBVARB1") { "Formato de modelo no válido" }
            fun cadena(): String {
                val n = b.int
                val a = ByteArray(n).also { b.get(it) }
                return String(a, Charsets.UTF_8)
            }
            val senales = List(b.int) { cadena() }
            val columnas = List(b.int) { cadena() }
            val base = b.double
            val arboles = List(b.int) {
                val n = b.int
                val col = IntArray(n); val umb = DoubleArray(n); val nan = BooleanArray(n)
                val iz = IntArray(n); val de = IntArray(n); val ho = BooleanArray(n); val va = DoubleArray(n)
                for (i in 0 until n) {
                    col[i] = b.int; umb[i] = b.double; nan[i] = b.get().toInt() != 0
                    iz[i] = b.int; de[i] = b.int; ho[i] = b.get().toInt() != 0; va[i] = b.double
                }
                Arbol(col, umb, nan, iz, de, ho, va)
            }
            return ModeloArboles(senales, columnas, base, arboles)
        }
    }
}

/**
 * Entrenador de árboles de gradiente por histogramas para clasificación
 * binaria, con el mismo algoritmo y parámetros que HistGradientBoostingClassifier
 * de scikit-learn (crecimiento "mejor primero", 255 intervalos por columna,
 * regularización L2, parada temprana con un 10 % de validación si hay más de
 * 10 000 muestras). Se usa para el auto-entrenamiento por vídeo.
 */
class EntrenadorArboles(
    private val maxIter: Int = 150,
    private val tasa: Double = 0.05,
    private val maxHojas: Int = 15,
    private val minMuestrasHoja: Int = 50,
    private val l2: Double = 1.0,
    private val maxBins: Int = 255,
    private val semilla: Long = 0,
) {
    private val minHessiana = 1e-3

    fun entrenar(xs: Array<FloatArray>, y: IntArray): ModeloArboles {
        val nCol = xs[0].size
        // Parada temprana (como early_stopping="auto"): validación estratificada del 10 %
        val parada = xs.size > 10_000
        val (ent, val_) = if (parada) dividir(y) else Pair(xs.indices.toList().toIntArray(), IntArray(0))
        val n = ent.size
        // Umbrales de cada columna e índices de intervalo
        val umbrales = Array(nCol) { c -> umbralesColumna(FloatArray(n) { xs[ent[it]][c] }) }
        val bins = Array(nCol) { c ->
            val u = umbrales[c]
            ByteArray(n) { intervalo(u, xs[ent[it]][c]).toByte() }
        }
        val yEnt = IntArray(n) { y[ent[it]] }
        val media = yEnt.average().coerceIn(1e-8, 1 - 1e-8)
        val base = ln(media / (1 - media))
        val raw = DoubleArray(n) { base }
        val rawVal = DoubleArray(val_.size) { base }
        val grad = DoubleArray(n)
        val hess = DoubleArray(n)
        val arboles = ArrayList<Arbol>()
        val puntuaciones = ArrayList<Double>()
        if (parada) puntuaciones.add(-perdida(rawVal, IntArray(val_.size) { y[val_[it]] }))
        for (iter in 0 until maxIter) {
            for (i in 0 until n) {
                val p = Mat.sigmoide(raw[i])
                grad[i] = p - yEnt[i]
                hess[i] = p * (1 - p)
            }
            val arbol = crecer(bins, umbrales, grad, hess, n)
            arboles.add(arbol)
            // Actualizar predicciones (los árboles usan valores reales con umbrales)
            for (i in 0 until n) raw[i] += arbol.evaluar(xs[ent[i]])
            if (parada) {
                for (i in val_.indices) rawVal[i] += arbol.evaluar(xs[val_[i]])
                puntuaciones.add(-perdida(rawVal, IntArray(val_.size) { y[val_[it]] }))
                if (debeParar(puntuaciones)) break
            }
        }
        return ModeloArboles(emptyList(), emptyList(), base, arboles)
    }

    private fun perdida(raw: DoubleArray, y: IntArray): Double {
        var s = 0.0
        for (i in raw.indices) {
            val r = raw[i]
            // log(1 + e^r) - y r, estable
            s += (if (r > 0) r + ln(1 + Math.exp(-r)) else ln(1 + Math.exp(r))) - y[i] * r
        }
        return s / max(raw.size, 1)
    }

    private fun debeParar(p: List<Double>): Boolean {
        val nSin = 10
        val refPos = nSin + 1
        if (p.size < refPos) return false
        val referencia = p[p.size - refPos] + 1e-7
        return p.subList(p.size - nSin, p.size).none { it > referencia }
    }

    /** División estratificada determinista (90 % entrenamiento, 10 % validación). */
    private fun dividir(y: IntArray): Pair<IntArray, IntArray> {
        val rnd = java.util.Random(semilla)
        val ent = ArrayList<Int>()
        val val_ = ArrayList<Int>()
        for (clase in 0..1) {
            val idx = y.indices.filter { y[it] == clase }.shuffled(rnd)
            val nVal = Math.round(idx.size * 0.1).toInt()
            val_.addAll(idx.take(nVal)); ent.addAll(idx.drop(nVal))
        }
        return Pair(ent.sorted().toIntArray(), val_.sorted().toIntArray())
    }

    /** _find_binning_thresholds de scikit-learn (percentiles "averaged_inverted_cdf"). */
    private fun umbralesColumna(col: FloatArray): DoubleArray {
        val o = DoubleArray(col.size) { col[it].toDouble() }.also { it.sort() }
        val distintos = ArrayList<Double>()
        for (v in o) if (distintos.isEmpty() || distintos.last() != v) distintos.add(v)
        if (distintos.size <= 1) return DoubleArray(0)
        val u: DoubleArray = if (distintos.size <= maxBins) {
            DoubleArray(distintos.size - 1) { (distintos[it] + distintos[it + 1]) / 2 }
        } else {
            val n = o.size
            DoubleArray(maxBins - 1) { j ->
                val q = (j + 1).toDouble() / maxBins          // percentil / 100
                // averaged_inverted_cdf
                val g = n * q
                val k = kotlin.math.floor(g).toInt()
                if (g - k > 1e-12) o[(k).coerceAtMost(n - 1)]
                else (o[(k - 1).coerceAtLeast(0)] + o[k.coerceAtMost(n - 1)]) / 2
            }
        }
        val unicos = u.distinct().sorted().toDoubleArray()
        return unicos
    }

    /** Intervalo de x: nº de umbrales estrictamente menores que x. */
    private fun intervalo(u: DoubleArray, x: Float): Int {
        val v = x.toDouble()
        var lo = 0
        var hi = u.size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (u[m] < v) lo = m + 1 else hi = m
        }
        return lo
    }

    private class Nodo(
        val muestras: IntArray, val g: Double, val h: Double, val profundidad: Int,
    ) {
        var mejorGanancia = -1.0
        var mejorCol = -1
        var mejorBin = -1
        var gIzq = 0.0; var hIzq = 0.0; var nIzq = 0
        var id = -1
        var hijoIzq: Nodo? = null
        var hijoDer: Nodo? = null
    }

    private fun crecer(
        bins: Array<ByteArray>, umbrales: Array<DoubleArray>,
        grad: DoubleArray, hess: DoubleArray, n: Int,
    ): Arbol {
        val raiz = Nodo(IntArray(n) { it }, grad.sum(), hess.sum(), 0)
        buscarDivision(raiz, bins, grad, hess)
        val cola = PriorityQueue<Nodo>(compareByDescending { it.mejorGanancia })
        if (raiz.mejorCol >= 0) cola.add(raiz)
        var hojas = 1
        while (cola.isNotEmpty() && hojas < maxHojas) {
            val nd = cola.poll()
            val col = bins[nd.mejorCol]
            val izq = nd.muestras.filter { (col[it].toInt() and 0xFF) <= nd.mejorBin }.toIntArray()
            val der = nd.muestras.filter { (col[it].toInt() and 0xFF) > nd.mejorBin }.toIntArray()
            val a = Nodo(izq, nd.gIzq, nd.hIzq, nd.profundidad + 1)
            val b = Nodo(der, nd.g - nd.gIzq, nd.h - nd.hIzq, nd.profundidad + 1)
            nd.hijoIzq = a; nd.hijoDer = b
            hojas++
            for (hijo in arrayOf(a, b)) {
                if (hijo.muestras.size >= 2 * minMuestrasHoja) {
                    buscarDivision(hijo, bins, grad, hess)
                    if (hijo.mejorCol >= 0) cola.add(hijo)
                }
            }
        }
        // Aplanar a arrays
        val lista = ArrayList<Nodo>()
        fun recorrer(nd: Nodo) {
            nd.id = lista.size; lista.add(nd)
            nd.hijoIzq?.let { recorrer(it) }
            nd.hijoDer?.let { recorrer(it) }
        }
        recorrer(raiz)
        val m = lista.size
        val colA = IntArray(m); val umb = DoubleArray(m); val nan = BooleanArray(m)
        val iz = IntArray(m); val de = IntArray(m); val ho = BooleanArray(m); val va = DoubleArray(m)
        for (nd in lista) {
            val i = nd.id
            if (nd.hijoIzq == null) {
                ho[i] = true
                va[i] = -tasa * nd.g / (nd.h + l2)
            } else {
                colA[i] = nd.mejorCol
                umb[i] = umbrales[nd.mejorCol][nd.mejorBin]
                iz[i] = nd.hijoIzq!!.id; de[i] = nd.hijoDer!!.id
                nan[i] = nd.nIzq >= nd.muestras.size - nd.nIzq
            }
        }
        return Arbol(colA, umb, nan, iz, de, ho, va)
    }

    private fun buscarDivision(nd: Nodo, bins: Array<ByteArray>, grad: DoubleArray, hess: DoubleArray) {
        val hg = DoubleArray(256)
        val hh = DoubleArray(256)
        val hc = IntArray(256)
        val ganPadre = nd.g * nd.g / (nd.h + l2)
        val total = nd.muestras.size
        for (c in bins.indices) {
            java.util.Arrays.fill(hg, 0.0); java.util.Arrays.fill(hh, 0.0); java.util.Arrays.fill(hc, 0)
            val col = bins[c]
            var maxB = 0
            for (i in nd.muestras) {
                val b = col[i].toInt() and 0xFF
                hg[b] += grad[i]; hh[b] += hess[i]; hc[b]++
                if (b > maxB) maxB = b
            }
            var gl = 0.0
            var hl = 0.0
            var nl = 0
            for (b in 0 until maxB) {
                gl += hg[b]; hl += hh[b]; nl += hc[b]
                val nr = total - nl
                if (nl < minMuestrasHoja) continue
                if (nr < minMuestrasHoja) break
                val hr = nd.h - hl
                if (hl < minHessiana || hr < minHessiana) continue
                val gr = nd.g - gl
                val ganancia = gl * gl / (hl + l2) + gr * gr / (hr + l2) - ganPadre
                if (ganancia > nd.mejorGanancia && ganancia > 0) {
                    nd.mejorGanancia = ganancia; nd.mejorCol = c; nd.mejorBin = b
                    nd.gIzq = gl; nd.hIzq = hl; nd.nIzq = nl
                }
            }
        }
    }
}
