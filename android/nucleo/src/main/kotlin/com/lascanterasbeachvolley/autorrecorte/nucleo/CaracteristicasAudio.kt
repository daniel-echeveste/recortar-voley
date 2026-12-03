package com.lascanterasbeachvolley.autorrecorte.nucleo

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Señales de audio (equivalente a caracteristicas.senales_audio). Recibe el
 * audio mono a 16 kHz por trozos con [agregar] (así no hace falta tener todo
 * el partido en memoria) y al final [resultado] da 10 muestras por segundo.
 */
class CaracteristicasAudio {
    companion object {
        const val SR = 16000
        private const val NPERSEG = 1024
        private const val HOP = 160
        private const val BINS = NPERSEG / 2 + 1
        private val DF = SR.toDouble() / NPERSEG      // 15.625 Hz por banda

        /** Primera banda con frecuencia >= f. */
        private fun banda(f: Double) = kotlin.math.ceil(f / DF).toInt()
    }

    private val ventana = DoubleArray(NPERSEG) { 0.5 - 0.5 * cos(2 * PI * it / NPERSEG) } // hann periódica
    private val escala = 1.0 / ventana.sum()
    private val fft = Fft(NPERSEG)
    private val re = DoubleArray(NPERSEG)
    private val im = DoubleArray(NPERSEG)
    private val p = DoubleArray(BINS)

    // Bandas (iguales que las máscaras de frecuencia de Python)
    private val silbIni = banda(1800.0)
    private val silbFin = banda(4500.0)
    private val totIni = banda(300.0)
    private val totFin = banda(7000.0)
    private val golIni = banda(500.0)
    private val golFin = banda(6000.0)
    private var lPrev: DoubleArray? = null
    private val lAct = DoubleArray(golFin - golIni)

    // Muestras pendientes (las últimas < NPERSEG + HOP)
    private var buf = FloatArray(NPERSEG * 8)
    private var nBuf = 0

    // Señales a 100 muestras/s
    private val rmsDb = Crecible()
    private val tonal = Crecible()
    private val hz = Crecible()
    private val flujo = Crecible()

    fun agregar(muestras: FloatArray, n: Int = muestras.size) {
        if (nBuf + n > buf.size) buf = buf.copyOf(max(buf.size * 2, nBuf + n))
        System.arraycopy(muestras, 0, buf, nBuf, n)
        nBuf += n
        var ini = 0
        while (nBuf - ini >= NPERSEG) {
            trama(buf, ini)
            ini += HOP
        }
        if (ini > 0) {
            System.arraycopy(buf, ini, buf, 0, nBuf - ini)
            nBuf -= ini
        }
    }

    private fun trama(x: FloatArray, ini: Int) {
        for (i in 0 until NPERSEG) { re[i] = x[ini + i] * ventana[i]; im[i] = 0.0 }
        fft.transformar(re, im)
        var total = 0.0
        for (k in 0 until BINS) {
            val a = re[k] * escala
            val b = im[k] * escala
            p[k] = a * a + b * b
            total += p[k]
        }
        rmsDb.add(10 * log10(total + 1e-10))
        // Silbato: energía en un pico estrecho entre 1.8 y 4.5 kHz
        var idx = 0
        var mejor = -1.0
        for (k in silbIni until silbFin) if (p[k] > mejor) { mejor = p[k]; idx = k - silbIni }
        val nb = silbFin - silbIni
        val cerca = p[silbIni + idx] + p[silbIni + max(idx - 1, 0)] + p[silbIni + min(idx + 1, nb - 1)]
        var tot = 0.0
        for (k in totIni until totFin) tot += p[k]
        tonal.add(cerca / (tot + 1e-12))
        hz.add((silbIni + idx) * DF)
        // Golpes: flujo espectral positivo en 500-6000 Hz
        for (k in golIni until golFin) lAct[k - golIni] = ln1p(sqrt(p[k]) * 100)
        val lp = lPrev
        var f = 0.0
        if (lp != null) for (k in lAct.indices) { val d = lAct[k] - lp[k]; if (d > 0) f += d }
        flujo.add(f)
        lPrev = lAct.copyOf()
    }

    /** Señales a 10 muestras/s ajustadas a 'n' muestras de vídeo. */
    fun resultado(n: Int): Map<String, FloatArray> {
        val fl = flujo.toArray()
        val med = Mat.filtroMediana(fl, 300)                 // 3 s de ventana
        val z = DoubleArray(fl.size) { fl[it] / (med[it] + 1e-6) }
        val golpe = DoubleArray(z.size)
        for (i in Mat.picos(z, 6.0, 15)) golpe[i] = 1.0
        val k = 10
        val m10 = (rmsDb.size / k)
        val rms = rmsDb.toArray()
        val ton = tonal.toArray()
        val h = hz.toArray()
        val out = LinkedHashMap<String, FloatArray>()
        out["rms_db"] = ajustar(FloatArray(m10) { j -> (0 until k).sumOf { rms[j * k + it] }.div(k).toFloat() }, n)
        out["golpes"] = ajustar(FloatArray(m10) { j -> (0 until k).sumOf { golpe[j * k + it] }.toFloat() }, n)
        out["silbato"] = ajustar(FloatArray(m10) { j -> (0 until k).maxOf { ton[j * k + it] }.toFloat() }, n)
        out["silbato_hz"] = ajustar(FloatArray(m10) { j ->
            val v = DoubleArray(k) { h[j * k + it] }.sortedArray()
            ((v[k / 2 - 1] + v[k / 2]) / 2).toFloat()
        }, n)
        return out
    }

    private fun ajustar(v: FloatArray, n: Int): FloatArray {
        if (v.size >= n) return v.copyOf(n)
        val ult = if (v.isNotEmpty()) v.last() else 0f
        return FloatArray(n) { if (it < v.size) v[it] else ult }
    }

    private fun ln1p(x: Double) = kotlin.math.ln1p(x)

    @Suppress("unused")
    private fun lnSeguro(x: Double) = ln(x)
}

/** Lista de doubles que crece sin "boxing". */
class Crecible(capacidad: Int = 1 shl 16) {
    private var a = DoubleArray(capacidad)
    var size = 0
        private set

    fun add(v: Double) {
        if (size == a.size) a = a.copyOf(a.size * 2)
        a[size++] = v
    }

    fun toArray(): DoubleArray = a.copyOf(size)
}

/** FFT compleja radix-2 iterativa (in situ). */
class Fft(private val n: Int) {
    private val cosT = DoubleArray(n / 2) { cos(2 * PI * it / n) }
    private val sinT = DoubleArray(n / 2) { -sin(2 * PI * it / n) }
    private val rev = IntArray(n)

    init {
        require(n and (n - 1) == 0)
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) rev[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transformar(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val mitad = len / 2
            val paso = n / len
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + mitad) {
                    val wr = cosT[k]
                    val wi = sinT[k]
                    val xr = re[j + mitad] * wr - im[j + mitad] * wi
                    val xi = re[j + mitad] * wi + im[j + mitad] * wr
                    re[j + mitad] = re[j] - xr
                    im[j + mitad] = im[j] - xi
                    re[j] += xr
                    im[j] += xi
                    k += paso
                }
                i += len
            }
            len *= 2
        }
    }
}

/**
 * Remuestreo de audio mono a [salida] Hz con un filtro sinc enventanado
 * (Blackman, 16 cruces por cero a cada lado; corte al 97 % de Nyquist, como
 * el remuestreador por defecto de FFmpeg). Funciona por trozos.
 */
class Remuestreador(private val entrada: Int, private val salida: Int = CaracteristicasAudio.SR) {
    private val r = salida.toDouble() / entrada
    private val fc = 0.97 * min(1.0, r) / 2          // ciclos por muestra de entrada
    private val ancho = 16 / (2 * fc)                 // semiancho en muestras de entrada
    private val sub = 256
    private val tabla: DoubleArray
    private var hist = FloatArray(0)                  // muestras de entrada pendientes
    private var desplaz = 0L                          // índice absoluto de hist[0]
    private var siguiente = 0L                        // índice de la próxima muestra de salida
    private val directo = entrada == salida

    init {
        val nT = (ancho * sub).toInt() + 2
        tabla = DoubleArray(nT) { i ->
            val d = i.toDouble() / sub
            if (d > ancho) 0.0 else {
                val x = 2 * fc * d
                val sinc = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
                val w = 0.42 + 0.5 * cos(PI * d / ancho) + 0.08 * cos(2 * PI * d / ancho)
                2 * fc * sinc * w
            }
        }
    }

    private fun h(d: Double): Double {
        val a = kotlin.math.abs(d) * sub
        val i = a.toInt()
        if (i + 1 >= tabla.size) return 0.0
        val f = a - i
        return tabla[i] * (1 - f) + tabla[i + 1] * f
    }

    /** Añade muestras de entrada y devuelve las de salida que ya se pueden calcular. */
    fun procesar(x: FloatArray, n: Int = x.size, fin: Boolean = false): FloatArray {
        if (directo) return x.copyOf(n)
        val nuevo = FloatArray(hist.size + n)
        System.arraycopy(hist, 0, nuevo, 0, hist.size)
        System.arraycopy(x, 0, nuevo, hist.size, n)
        hist = nuevo
        val total = desplaz + hist.size
        val out = Crecible(1024)
        val factor = if (r < 1) 1.0 else 1.0                // ganancia unidad
        while (true) {
            val t = siguiente / r                          // instante en muestras de entrada
            val hasta = kotlin.math.floor(t + ancho).toLong()
            if (!fin && hasta >= total) break
            if (fin && t >= total) break
            val desde = kotlin.math.ceil(t - ancho).toLong()
            var s = 0.0
            var i = max(desde, desplaz)
            val lim = min(hasta, total - 1)
            while (i <= lim) {
                s += hist[(i - desplaz).toInt()] * h(t - i)
                i++
            }
            out.add(s * factor)
            siguiente++
        }
        // Descartar la entrada que ya no hace falta
        val necesario = kotlin.math.ceil(siguiente / r - ancho).toLong() - 1
        if (necesario > desplaz) {
            val quitar = min((necesario - desplaz).toInt(), hist.size)
            hist = hist.copyOfRange(quitar, hist.size)
            desplaz += quitar
        }
        val d = out.toArray()
        return FloatArray(d.size) { d[it].toFloat() }
    }
}
