package com.lascanterasbeachvolley.autorrecorte.nucleo

import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val FPS = 10

/** Mismos valores por defecto que config.toml de la herramienta de PC. */
data class Configuracion(
    val modo: String = "auto",                 // auto | solo-movimiento | con-silbato
    val empiezaEn: Double = 0.0,               // segundos
    val adaptacion: String = "auto-entrenamiento",
    val umbral: Double = 0.6,
    val umbralContinuar: Double = 0.25,
    val suavizado: Double = 1.0,
    val unirHuecos: Double = 3.0,
    val duracionMinima: Double = 2.0,
    val duracionMaxima: Double = 60.0,
    val margenAntes: Double = 0.0,
    val margenDespues: Double = 1.0,
    val revisionActiva: Boolean = true,
    val revisionCorte: Double = 0.5,
    val revisionConfianzaMaxima: Double = 0.6,   // solo se revisan los tramos dudosos
    val silbatoTonalidad: Double = 0.35,
    val silbatoDuracionMinima: Double = 0.2,
    val pitidosPorMinuto: Double = 4.0,
    val buscarFinAntes: Double = 1.5,
    val buscarFinDespues: Double = 2.5,
    val desfaseFin: Double = 0.0,
    val buscarInicioAntes: Double = 5.0,
    val buscarInicioDespues: Double = 0.5,
    val desfaseInicio: Double = 1.5,
    val afinarInicio: Boolean = false,
    val afinarFin: Boolean = false,
)

data class Tramo(val inicio: Double, val fin: Double) {
    val duracion get() = fin - inicio
}

/** Todas las señales de un vídeo a 10 muestras/s (lo que en Python es el dict 'datos'). */
class Senales(val escalares: Map<String, FloatArray>, val celdas: Array<FloatArray>) {
    val n: Int get() = celdas.size
    operator fun get(k: String): FloatArray = escalares[k] ?: error("Falta la señal $k")
}

data class Resultado(
    val rallies: List<Tramo>,
    val confianza: List<Double>,
    val modo: String,
    val pitidos: Int,
    val candidatos: Int,
    val descartadosRevision: Int,
    val duracion: Double,
)

/** Los tres modelos que usa la detección. */
class Modelos(val soloMovimiento: ModeloArboles, val conSilbato: ModeloArboles, val revisor: ModeloArboles?)

object Detector {
    val SENALES_REVISION = listOf("zona_central", "mov_zona", "flujo_p95", "blobs_alto", "personas_mov",
        "disp_x", "celdas_activas", "rms_db", "mov_frac", "flujo_med")

    // ------------------------------------------------------------------------
    // Silbato
    // ------------------------------------------------------------------------
    fun detectarPitidos(s: Senales, cfg: Configuracion): List<Tramo> {
        val ton = s["silbato"]
        val minM = max(1, (cfg.silbatoDuracionMinima * FPS).roundToInt())
        val out = ArrayList<Tramo>()
        var i = 0
        while (i < ton.size) {
            if (ton[i] > cfg.silbatoTonalidad) {
                var j = i
                while (j < ton.size && ton[j] > cfg.silbatoTonalidad) j++
                if (j - i >= minM) out.add(Tramo(i.toDouble() / FPS, j.toDouble() / FPS))
                i = j
            } else i++
        }
        return out
    }

    fun haySilbato(s: Senales, cfg: Configuracion): Pair<Boolean, Int> {
        val p = detectarPitidos(s, cfg)
        val minutos = s.n.toDouble() / FPS / 60
        return Pair(p.size / max(minutos, 1e-6) >= cfg.pitidosPorMinuto, p.size)
    }

    // ------------------------------------------------------------------------
    // Matriz de características
    // ------------------------------------------------------------------------
    /** detector.senales_derivadas: señales a partir del mapa de celdas 6x8. */
    fun senalesDerivadas(s: Senales): Map<String, FloatArray> {
        val n = s.n
        val nc = 48
        val plano = s.celdas
        val act = FloatArray(nc) { c -> (0 until n).sumOf { plano[it][c].toDouble() }.div(n).toFloat() }
        val medAct = Mat.mediana(act)
        val zona = BooleanArray(nc) { act[it] >= medAct }
        val (med, p90) = medianaYP90(plano, nc)
        val central = FloatArray(n)
        val movZona = FloatArray(n)
        val activas = FloatArray(n)
        val celdaMax = FloatArray(n)
        val nZona = zona.count { it }
        for (t in 0 until n) {
            val f = plano[t]
            var sc = 0.0
            for (r in 0..3) for (c in 2..5) {
                val j = r * 8 + c
                sc += ((f[j] - med[j]) / (p90[j] + 1e-4f)).toDouble()
            }
            central[t] = (sc / 16).toFloat()
            var sz = 0.0
            var na = 0
            var mx = Float.NEGATIVE_INFINITY
            for (j in 0 until nc) {
                if (zona[j]) sz += f[j]
                if (f[j] > 0.02f) na++
                if (f[j] > mx) mx = f[j]
            }
            movZona[t] = (sz / max(nZona, 1)).toFloat()
            activas[t] = na.toFloat()
            celdaMax[t] = mx
        }
        return mapOf("zona_central" to central, "mov_zona" to movZona,
            "celdas_activas" to activas, "celda_max" to celdaMax)
    }

    private fun medianaYP90(plano: Array<FloatArray>, nc: Int): Pair<FloatArray, FloatArray> {
        val med = FloatArray(nc)
        val p90 = FloatArray(nc)
        for (c in 0 until nc) {
            val col = FloatArray(plano.size) { plano[it][c] }.also { it.sort() }
            med[c] = Mat.percentilOrdenado(col, 50.0).toFloat()
            p90[c] = Mat.percentilOrdenado(col, 90.0).toFloat()
        }
        return Pair(med, p90)
    }

    /** detector.construir_matriz → (filas, nombres de columnas). */
    fun construirMatriz(s: Senales, senales: List<String>): Pair<Array<FloatArray>, List<String>> {
        val n = s.n
        val base = HashMap<String, FloatArray>(s.escalares)
        base.putAll(senalesDerivadas(s))
        if ("pitido" in senales) {
            val sil = s["silbato"]
            base["pitido"] = FloatArray(n) { if (sil[it] > 0.35f) 1f else 0f }
        }
        val cols = ArrayList<FloatArray>()
        val nombres = ArrayList<String>()
        var lista = senales
        if ("celdas" in senales) {
            val (med, p90) = medianaYP90(s.celdas, 48)
            val norm = Array(48) { j -> FloatArray(n) { (s.celdas[it][j] - med[j]) / (p90[j] + 1e-4f) } }
            for (w in intArrayOf(1, 4)) {
                for (j in 0 until 48) {
                    cols.add(Mat.mediaMovil(norm[j], w * FPS)); nombres.add("celda${j}_m$w")
                }
            }
            lista = senales.filter { it != "celdas" }
        }
        for (nombre in lista) {
            var x = base[nombre] ?: error("Falta la señal $nombre")
            if (nombre != "pitido") x = Mat.normalizar(x)
            for (w in intArrayOf(1, 3, 8)) {
                val k = w * FPS
                cols.add(Mat.mediaMovil(x, k)); nombres.add("${nombre}_m$w")
                cols.add(Mat.maximoMovil(x, k)); nombres.add("${nombre}_x$w")
            }
            val k = 4 * FPS
            val m = Mat.mediaMovil(x, k)
            cols.add(Mat.rodar(m, k / 2)); nombres.add("${nombre}_antes4")
            cols.add(Mat.rodar(m, -k / 2)); nombres.add("${nombre}_despues4")
            cols.add(Mat.mediaMovil(x, 60 * FPS)); nombres.add("${nombre}_m60")
        }
        val filas = Array(n) { t -> FloatArray(cols.size) { cols[it][t] } }
        return Pair(filas, nombres)
    }

    // ------------------------------------------------------------------------
    // Adaptación al vídeo
    // ------------------------------------------------------------------------
    fun adaptar(prob: DoubleArray, x: Array<FloatArray>, metodo: String): DoubleArray {
        if (metodo == "ninguno") return prob
        val p97 = Mat.percentil(prob, 97.0)
        val p = DoubleArray(prob.size) { (prob[it] / (p97 + 1e-6)).coerceIn(0.0, 1.0) }
        if (metodo == "reescalar") return p
        val ps = Mat.mediaMovil(FloatArray(p.size) { p[it].toFloat() }, 2 * FPS)
        val p85 = Mat.percentil(ps, 85.0)
        val p50 = Mat.percentil(ps, 50.0)
        val idx = ps.indices.filter { ps[it] >= p85 || ps[it] <= p50 }
        val xs = Array(idx.size) { x[idx[it]] }
        val y = IntArray(idx.size) { if (ps[idx[it]] >= p85) 1 else 0 }
        if (y.all { it == y[0] }) return p
        val m = EntrenadorArboles().entrenar(xs, y)
        return DoubleArray(p.size) { 0.5 * (p[it] + m.probabilidad(x[it])) }
    }

    // ------------------------------------------------------------------------
    // Postproceso
    // ------------------------------------------------------------------------
    fun tramosCandidatos(prob: DoubleArray, cfg: Configuracion): List<Tramo> {
        val k = max(1, (cfg.suavizado * FPS).roundToInt())
        val p = Mat.mediaMovil(FloatArray(prob.size) { prob[it].toFloat() }, k)
        val tramos = ArrayList<DoubleArray>()
        var i = 0
        while (i < p.size) {
            if (p[i] >= cfg.umbralContinuar) {
                var j = i
                var semilla = false
                while (j < p.size && p[j] >= cfg.umbralContinuar) {
                    if (p[j] >= cfg.umbral) semilla = true
                    j++
                }
                if (semilla) tramos.add(doubleArrayOf(i.toDouble() / FPS, j.toDouble() / FPS))
                i = j
            } else i++
        }
        val unidos = ArrayList<DoubleArray>()
        for (t in tramos) {
            if (unidos.isNotEmpty() && t[0] - unidos.last()[1] < cfg.unirHuecos) unidos.last()[1] = t[1]
            else unidos.add(t)
        }
        return unidos.filter { it[1] - it[0] in cfg.duracionMinima..cfg.duracionMaxima }
            .map { Tramo(it[0], it[1]) }
    }

    fun aplicarMargenes(tramos: List<Tramo>, cfg: Configuracion, duracion: Double): List<Tramo> {
        val res = tramos.map { doubleArrayOf(max(0.0, it.inicio - cfg.margenAntes), min(duracion, it.fin + cfg.margenDespues)) }
        val fin = ArrayList<DoubleArray>()
        for (t in res) {
            if (fin.isNotEmpty() && t[0] <= fin.last()[1]) fin.last()[1] = max(fin.last()[1], t[1])
            else fin.add(t)
        }
        return fin.map { Tramo(it[0], it[1]) }
    }

    fun afinarConSilbato(rallies: List<Tramo>, pitidos: List<Tramo>, cfg: Configuracion): List<Tramo> {
        if (pitidos.isEmpty()) return rallies
        return rallies.map { r ->
            var na = r.inicio
            var nb = r.fin
            if (cfg.afinarInicio) {
                pitidos.lastOrNull { it.fin >= r.inicio - cfg.buscarInicioAntes && it.fin <= r.inicio + cfg.buscarInicioDespues }
                    ?.let { na = it.fin + cfg.desfaseInicio }
            }
            if (cfg.afinarFin) {
                pitidos.firstOrNull { it.inicio >= r.fin - cfg.buscarFinAntes && it.inicio <= r.fin + cfg.buscarFinDespues }
                    ?.let { nb = it.inicio + cfg.desfaseFin }
            }
            if (nb - na >= 1.0) Tramo(na, nb) else r
        }
    }

    // ------------------------------------------------------------------------
    // Segunda revisión
    // ------------------------------------------------------------------------
    fun caracteristicasTramos(s: Senales, prob: DoubleArray, tramos: List<Tramo>): Array<FloatArray> {
        val base = HashMap<String, FloatArray>(s.escalares)
        base.putAll(senalesDerivadas(s))
        val nz = SENALES_REVISION.associateWith { Mat.normalizar(base[it]!!) }
        val golpes = s["golpes"]
        return Array(tramos.size) { j ->
            val (a, b) = tramos[j]
            val i0 = (a * FPS).toInt()
            val i1 = max((b * FPS).toInt(), i0 + 1)
            var suma = 0.0
            var mx = Double.NEGATIVE_INFINITY
            var altos = 0
            for (i in i0 until i1) {
                suma += prob[i]; if (prob[i] > mx) mx = prob[i]; if (prob[i] > 0.8) altos++
            }
            val g = Mat.media(golpes, i0, i1) * (i1 - i0)
            val huecoAntes = if (j > 0) a - tramos[j - 1].fin else 60.0
            val huecoDespues = if (j + 1 < tramos.size) tramos[j + 1].inicio - b else 60.0
            val f = ArrayList<Double>()
            f += listOf(b - a, ln(b - a), suma / (i1 - i0), mx, altos.toDouble() / (i1 - i0), g, g / (b - a),
                min(huecoAntes, 60.0), min(huecoDespues, 60.0))
            for (k in SENALES_REVISION) {
                val v = nz[k]!!
                f += Mat.media(v, i0, i1); f += Mat.maximo(v, i0, i1)
            }
            FloatArray(f.size) { f[it].toFloat() }
        }
    }

    // ------------------------------------------------------------------------
    // Todo junto (equivalente a recortar.detectar)
    // ------------------------------------------------------------------------
    fun detectar(s: Senales, modelos: Modelos, cfg: Configuracion, log: (String) -> Unit = {}): Resultado {
        val duracion = s.n.toDouble() / FPS
        val (tiene, nPitidos) = haySilbato(s, cfg)
        val modo = if (cfg.modo == "auto") (if (tiene) "con-silbato" else "solo-movimiento") else cfg.modo
        log("Modo $modo ($nPitidos pitidos detectados)")
        val modelo = if (modo == "con-silbato") modelos.conSilbato else modelos.soloMovimiento
        val (x, nombres) = construirMatriz(s, modelo.senales)
        if (modelo.columnas.isNotEmpty()) check(nombres == modelo.columnas) { "Columnas distintas a las del modelo" }
        var prob = modelo.probabilidades(x)
        val i0 = min((cfg.empiezaEn * FPS).toInt(), prob.size)
        for (i in 0 until i0) prob[i] = 0.0
        prob = adaptar(prob, x, cfg.adaptacion)
        for (i in 0 until i0) prob[i] = 0.0
        var rallies = tramosCandidatos(prob, cfg)
        if (modo == "con-silbato") rallies = afinarConSilbato(rallies, detectarPitidos(s, cfg), cfg)
        val candidatos = rallies.size
        val rev = modelos.revisor
        if (cfg.revisionActiva && rev != null && rallies.isNotEmpty()) {
            // Segunda revisión solo para los tramos dudosos (confianza media baja)
            val xt = caracteristicasTramos(s, prob, rallies)
            rallies = rallies.filterIndexed { j, _ ->
                xt[j][2] >= cfg.revisionConfianzaMaxima || rev.probabilidad(xt[j]) >= cfg.revisionCorte
            }
            log("Revisión de dudosos: ${candidatos - rallies.size} de $candidatos tramos descartados")
        }
        val descartados = candidatos - rallies.size
        rallies = aplicarMargenes(rallies, cfg, duracion)
        val conf = rallies.map { r ->
            val a = (r.inicio * FPS).toInt()
            val b = max(a + 1, (r.fin * FPS).toInt())
            (a until min(b, prob.size)).map { prob[it] }.average()
        }
        return Resultado(rallies, conf, modo, nPitidos, candidatos, descartados, duracion)
    }

    @Suppress("unused")
    private fun techo(v: Double) = ceil(v)
}

/** Convierte "7:30", "00:07:30" o "450" en segundos. */
fun aSegundos(texto: String): Double {
    var s = 0.0
    for (parte in texto.trim().split(":")) s = s * 60 + parte.trim().replace(',', '.').toDouble()
    return s
}
