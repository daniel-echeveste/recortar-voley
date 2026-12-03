package com.lascanterasbeachvolley.autorrecorte.nucleo

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Validación del núcleo Kotlin contra la herramienta de Python, con los datos
 * de la carpeta trabajo/ (cachés de caracteristicas.py y referencias de
 * exportar_android.py --referencias). Se ejecuta desde recortar_voley/:
 *
 *   gradlew :nucleo:validar --args="detector"      matriz, modelo, tramos y F1
 *   gradlew :nucleo:validar --args="audio"         señales de audio
 *   gradlew :nucleo:validar --args="video [N]"     señales de vídeo (N fotogramas)
 *   gradlew :nucleo:validar --args="completo"      todo desde fotogramas y audio
 */
fun main(args: Array<String>) {
    val que = args.firstOrNull() ?: "detector"
    val videos = listOf("video1", "video2", "video3")
    val modelos = cargarModelos()
    when (que) {
        "detector" -> videos.forEach { validarDetector(it, modelos) }
        "audio" -> videos.forEach { validarAudio(it) }
        "video" -> validarVideo(args.getOrNull(2) ?: "video3", args.getOrNull(1)?.toInt() ?: 3000)
        "completo" -> videos.forEach { validarCompleto(it, modelos) }
        else -> println("Opción desconocida: $que")
    }
}

private val TRABAJO = File("trabajo")
private val MODELOS = File("android/app/src/main/assets/modelos")

fun cargarModelos() = Modelos(
    File(MODELOS, "modelo_solo-movimiento.arb").inputStream().use { ModeloArboles.leer(it) },
    File(MODELOS, "modelo_con-silbato.arb").inputStream().use { ModeloArboles.leer(it) },
    File(MODELOS, "revisor.arb").inputStream().use { ModeloArboles.leer(it) },
)

// ----------------------------------------------------------------------------
// Lector de .npy / .npz
// ----------------------------------------------------------------------------
class Npy(val forma: IntArray, val datos: DoubleArray) {
    val filas get() = forma.getOrElse(0) { 1 }
    fun float(): FloatArray = FloatArray(datos.size) { datos[it].toFloat() }
}

fun leerNpy(bytes: ByteArray): Npy? {
    val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    b.position(6)
    val mayor = b.get().toInt()
    b.get()
    val lh = if (mayor == 1) (b.short.toInt() and 0xFFFF) else b.int
    val cab = String(bytes, b.position(), lh, Charsets.ISO_8859_1)
    b.position(b.position() + lh)
    val descr = Regex("'descr': *'([^']+)'").find(cab)!!.groupValues[1]
    val forma = Regex("'shape': *\\(([^)]*)\\)").find(cab)!!.groupValues[1]
        .split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { it.toInt() }.toIntArray()
    val n = forma.fold(1) { a, c -> a * c }
    val d = DoubleArray(n)
    when (descr) {
        "<f8" -> for (i in 0 until n) d[i] = b.double
        "<f4" -> for (i in 0 until n) d[i] = b.float.toDouble()
        "<f2" -> for (i in 0 until n) d[i] = mediaPrecision(b.short.toInt() and 0xFFFF).toDouble()
        "<i8" -> for (i in 0 until n) d[i] = b.long.toDouble()
        "<i4" -> for (i in 0 until n) d[i] = b.int.toDouble()
        "|i1", "|b1", "|u1" -> for (i in 0 until n) d[i] = b.get().toDouble()
        else -> return null      // cadenas, etc.
    }
    // Orden Fortran (columnas): pasar a orden por filas (solo 2D)
    if (cab.contains("'fortran_order': True") && forma.size == 2) {
        val (r, c) = forma[0] to forma[1]
        return Npy(forma, DoubleArray(n) { val i = it / c; val j = it % c; d[j * r + i] })
    }
    return Npy(forma, d)
}

fun mediaPrecision(h: Int): Float {
    val s = if (h and 0x8000 != 0) -1f else 1f
    val e = (h shr 10) and 0x1F
    val m = h and 0x3FF
    return s * when (e) {
        0 -> m / 1024f * Math.scalb(1f, -14)
        31 -> if (m == 0) Float.POSITIVE_INFINITY else Float.NaN
        else -> (1 + m / 1024f) * Math.scalb(1f, e - 15)
    }
}

fun leerNpz(f: File): Map<String, Npy> {
    val out = HashMap<String, Npy>()
    ZipFile(f).use { z ->
        for (e in z.entries()) {
            val v = leerNpy(z.getInputStream(e).readBytes()) ?: continue
            out[e.name.removeSuffix(".npy")] = v
        }
    }
    return out
}

fun senalesDeNpz(d: Map<String, Npy>): Senales {
    val cel = d["celdas"]!!
    val n = cel.forma[0]
    val celdas = Array(n) { t -> FloatArray(48) { cel.datos[t * 48 + it].toFloat() } }
    val esc = d.filterKeys { it != "celdas" && it != "t" }.mapValues { it.value.float() }
    return Senales(esc, celdas)
}

// ----------------------------------------------------------------------------
// Métrica (evaluar.comparar)
// ----------------------------------------------------------------------------
data class Metrica(val reales: Int, val detectados: Int, val acertados: Int) {
    val precision get() = acertados.toDouble() / max(detectados, 1)
    val recall get() = acertados.toDouble() / max(reales, 1)
    val f1 get() = 2 * precision * recall / max(precision + recall, 1e-9)
    override fun toString() = String.format("acertados %2d/%2d, falsos %2d, perdidos %2d, F1 %.3f",
        acertados, reales, detectados - acertados, reales - acertados, f1)
}

fun comparar(pred: List<Tramo>, verdad: List<Tramo>): Metrica {
    fun iou(a: Tramo, b: Tramo): Double {
        val inter = max(0.0, min(a.fin, b.fin) - max(a.inicio, b.inicio))
        val union = max(a.fin, b.fin) - min(a.inicio, b.inicio)
        return if (union > 0) inter / union else 0.0
    }
    val pares = ArrayList<Triple<Double, Int, Int>>()
    for ((i, v) in verdad.withIndex()) for ((j, p) in pred.withIndex()) {
        val s = iou(v, p); if (s >= 0.3) pares.add(Triple(s, i, j))
    }
    pares.sortWith(compareByDescending<Triple<Double, Int, Int>> { it.first }.thenByDescending { it.second }.thenByDescending { it.third })
    val uv = HashSet<Int>(); val up = HashSet<Int>()
    for ((_, i, j) in pares) if (i !in uv && j !in up) { uv.add(i); up.add(j) }
    return Metrica(verdad.size, pred.size, uv.size)
}

private fun tramos(n: Npy) = (0 until n.filas).map { Tramo(n.datos[2 * it], n.datos[2 * it + 1]) }

private fun soloPartido(pred: List<Tramo>, verdad: List<Tramo>) =
    pred.filter { it.inicio >= verdad.first().inicio - 20 }

private fun corr(a: DoubleArray, b: DoubleArray): Double {
    val ma = a.average(); val mb = b.average()
    var sab = 0.0; var saa = 0.0; var sbb = 0.0
    for (i in a.indices) { val x = a[i] - ma; val y = b[i] - mb; sab += x * y; saa += x * x; sbb += y * y }
    return sab / sqrt(saa * sbb + 1e-30)
}

private fun resumen(nombre: String, k: DoubleArray, p: DoubleArray) {
    val n = min(k.size, p.size)
    var maxd = 0.0; var sumd = 0.0
    for (i in 0 until n) { val d = abs(k[i] - p[i]); maxd = max(maxd, d); sumd += d }
    val escala = p.map { abs(it) }.average() + 1e-12
    println(String.format("    %-14s corr %.5f  dif media %.2e (%.3f%% de la escala)  dif máx %.3e",
        nombre, corr(k.copyOf(n), p.copyOf(n)), sumd / n, 100 * sumd / n / escala, maxd))
}

// ----------------------------------------------------------------------------
// Validaciones
// ----------------------------------------------------------------------------
fun validarDetector(v: String, modelos: Modelos) {
    println("== $v (detector con las señales de Python) ==")
    val s = senalesDeNpz(leerNpz(File(TRABAJO, "${v}_sin_editar_car.npz")))
    val ref = leerNpz(File(TRABAJO, "android_ref_$v.npz"))
    val cfg = Configuracion()
    val (tiene, np) = Detector.haySilbato(s, cfg)
    val modo = if (tiene) "con-silbato" else "solo-movimiento"
    println("  modo $modo, pitidos $np (Python ${ref["pitidos"]!!.datos[0].toInt()})")
    val modelo = if (modo == "con-silbato") modelos.conSilbato else modelos.soloMovimiento
    val t0 = System.nanoTime()
    val (x, nombres) = Detector.construirMatriz(s, modelo.senales)
    println("  matriz ${x.size} x ${nombres.size} en ${(System.nanoTime() - t0) / 1e6} ms; nombres iguales: ${nombres == modelo.columnas}")
    val xr = ref["X"]!!
    val nc = nombres.size
    var peores = ArrayList<Pair<Double, String>>()
    for (c in 0 until nc) {
        var m = 0.0
        for (t in x.indices) m = max(m, abs(x[t][c] - xr.datos[t * nc + c]))
        peores.add(Pair(m, nombres[c]))
    }
    peores.sortByDescending { it.first }
    println("  dif. máx. por columna (peores): " + peores.take(4).joinToString { String.format("%s %.2e", it.second, it.first) })
    val prob = modelo.probabilidades(x)
    resumen("prob", prob, ref["prob"]!!.datos)
    val t1 = System.nanoTime()
    val adapt = Detector.adaptar(prob, x, cfg.adaptacion)
    println("  auto-entrenamiento en ${(System.nanoTime() - t1) / 1e6} ms")
    resumen("adaptada", adapt, ref["adapt"]!!.datos)
    val verdad = tramos(ref["verdad"]!!)
    val candK = Detector.tramosCandidatos(adapt, cfg)
    val candP = tramos(ref["tramos"]!!)
    println("  tramos candidatos: Kotlin ${candK.size}, Python ${candP.size}; coincidencia ${comparar(candK, candP)}")
    // Resultado final de Python (tramos → revisión → márgenes) frente al de Kotlin
    val q = ref["revision"]!!.datos
    val xt = Detector.caracteristicasTramos(s, ref["adapt"]!!.datos, candP)
    val finP = Detector.aplicarMargenes(candP.filterIndexed { j, _ ->
        xt[j][2] >= cfg.revisionConfianzaMaxima || q[j] >= cfg.revisionCorte }, cfg, s.n / 10.0)
    val res = Detector.detectar(s, modelos, cfg)
    println("  Python: ${comparar(soloPartido(finP, verdad), verdad)}")
    println("  Kotlin: ${comparar(soloPartido(res.rallies, verdad), verdad)}  (revisión descarta ${res.descartadosRevision})")
}

fun validarAudio(v: String) {
    println("== $v (audio) ==")
    val ref = leerNpz(File(TRABAJO, "${v}_sin_editar_car.npz"))
    val n = ref["t"]!!.datos.size
    val a = CaracteristicasAudio()
    val t0 = System.nanoTime()
    leerPcm(File(TRABAJO, "${v}_sin_editar_16000.pcm")) { buf, k -> a.agregar(buf, k) }
    val r = a.resultado(n)
    println("  ${(System.nanoTime() - t0) / 1e9} s")
    for (k in listOf("rms_db", "golpes", "silbato", "silbato_hz"))
        resumen(k, DoubleArray(n) { r[k]!![it].toDouble() }, ref[k]!!.datos)
}

fun leerPcm(f: File, cada: (FloatArray, Int) -> Unit) {
    val buf = ByteArray(1 shl 20)
    val fl = FloatArray(buf.size / 2)
    f.inputStream().buffered().use { ent ->
        while (true) {
            val k = ent.readNBytes(buf, 0, buf.size)
            if (k <= 0) break
            val bb = ByteBuffer.wrap(buf, 0, k).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until k / 2) fl[i] = bb.short / 32768f
            cada(fl, k / 2)
        }
    }
}

fun leerFotogramas(f: File, max: Int, cada: (ByteArray) -> Unit) {
    val tam = CaracteristicasVideo.ANCHO * CaracteristicasVideo.ALTO
    RandomAccessFile(f, "r").use { raf ->
        val total = (raf.length() / tam).toInt()
        for (i in 0 until min(total, max)) {
            val b = ByteArray(tam)
            raf.readFully(b)
            cada(b)
        }
    }
}

fun validarVideo(v: String, nMax: Int) {
    println("== $v (vídeo, $nMax fotogramas) ==")
    val ref = leerNpz(File(TRABAJO, "${v}_sin_editar_car.npz"))
    val cv = CaracteristicasVideo()
    val t0 = System.nanoTime()
    leerFotogramas(File(TRABAJO, "${v}_sin_editar_384x216.u8"), nMax) { cv.procesar(it) }
    val n = cv.fotogramas
    println("  $n fotogramas en ${(System.nanoTime() - t0) / 1e9} s")
    val r = cv.resultado()
    for ((k, x) in r) resumen(k, DoubleArray(n) { x[it].toDouble() }, ref[k]!!.datos.copyOf(n))
    val cel = cv.celdas()
    val cr = ref["celdas"]!!.datos
    resumen("celdas", DoubleArray(n * 48) { cel[it / 48][it % 48].toDouble() }, cr.copyOf(n * 48))
}

fun validarCompleto(v: String, modelos: Modelos) {
    println("== $v (completo: fotogramas + audio en Kotlin) ==")
    val ref = leerNpz(File(TRABAJO, "android_ref_$v.npz"))
    val cv = CaracteristicasVideo()
    val t0 = System.nanoTime()
    leerFotogramas(File(TRABAJO, "${v}_sin_editar_384x216.u8"), Int.MAX_VALUE) { cv.procesar(it) }
    val a = CaracteristicasAudio()
    leerPcm(File(TRABAJO, "${v}_sin_editar_16000.pcm")) { buf, k -> a.agregar(buf, k) }
    val n = cv.fotogramas
    val esc = LinkedHashMap(cv.resultado()); esc.putAll(a.resultado(n))
    val s = Senales(esc, cv.celdas())
    val t1 = System.nanoTime()
    val res = Detector.detectar(s, modelos, Configuracion()) { println("  $it") }
    println("  señales ${(t1 - t0) / 1e9} s, detección ${(System.nanoTime() - t1) / 1e9} s")
    val verdad = tramos(ref["verdad"]!!)
    println("  Kotlin: ${comparar(soloPartido(res.rallies, verdad), verdad)}")
}
