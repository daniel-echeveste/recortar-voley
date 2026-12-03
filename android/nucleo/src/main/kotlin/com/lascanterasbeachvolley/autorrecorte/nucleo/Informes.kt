package com.lascanterasbeachvolley.autorrecorte.nucleo

import java.util.Locale
import kotlin.math.roundToLong

/** CSV y EDL con el mismo formato que la herramienta de PC (recortar.py). */
object Informes {
    /** Segundos → "hh:mm:ss.mmm". */
    fun hms(t: Double): String {
        val ms = (t * 1000).roundToLong()
        val h = ms / 3_600_000
        val m = (ms / 60_000) % 60
        val s = (ms % 60_000) / 1000.0
        return String.format(Locale.ROOT, "%02d:%02d:%06.3f", h, m, s)
    }

    /** Segundos → "m:ss" para mostrar en pantalla. */
    fun corto(t: Double): String {
        val s = t.roundToLong()
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    fun csv(rallies: List<Tramo>, confianza: List<Double>): String {
        val sb = StringBuilder("rally,inicio_s,fin_s,duracion_s,inicio,fin,inicio_en_video_final,confianza\r\n")
        var acum = 0.0
        for ((i, r) in rallies.withIndex()) {
            sb.append(String.format(Locale.ROOT, "%d,%.3f,%.3f,%.3f,%s,%s,%s,%.2f\r\n", i + 1, r.inicio, r.fin,
                r.duracion, hms(r.inicio), hms(r.fin), hms(acum), confianza.getOrElse(i) { 0.0 }))
            acum += r.duracion
        }
        return sb.toString()
    }

    private fun timecode(t: Double, fps: Double): String {
        val f = Math.round(fps).toInt().coerceAtLeast(1)
        val total = Math.round(t * fps)
        val fr = total % f
        val s = total / f
        return String.format(Locale.ROOT, "%02d:%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60, fr)
    }

    fun edl(rallies: List<Tramo>, fps: Double, nombreClip: String): String {
        val titulo = nombreClip.substringBeforeLast('.')
        val l = arrayListOf("TITLE: $titulo rallies", "FCM: NON-DROP FRAME", "")
        var grab = 0.0
        for ((i, r) in rallies.withIndex()) {
            val d = r.duracion
            l.add(String.format(Locale.ROOT, "%03d  AX       AA/V  C        %s %s %s %s", i + 1,
                timecode(r.inicio, fps), timecode(r.fin, fps), timecode(grab, fps), timecode(grab + d, fps)))
            l.add("* FROM CLIP NAME: $nombreClip")
            l.add("")
            grab += d
        }
        return l.joinToString("\n")
    }
}
