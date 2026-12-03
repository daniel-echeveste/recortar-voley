package com.lascanterasbeachvolley.autorrecorte.proceso

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lascanterasbeachvolley.autorrecorte.MainActivity
import com.lascanterasbeachvolley.autorrecorte.R
import com.lascanterasbeachvolley.autorrecorte.nucleo.Configuracion
import com.lascanterasbeachvolley.autorrecorte.nucleo.Detector
import com.lascanterasbeachvolley.autorrecorte.nucleo.Informes
import com.lascanterasbeachvolley.autorrecorte.nucleo.ModeloArboles
import com.lascanterasbeachvolley.autorrecorte.nucleo.Modelos
import com.lascanterasbeachvolley.autorrecorte.nucleo.Npz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Servicio en primer plano que analiza y recorta el vídeo. Sigue trabajando
 * con la pantalla apagada o la app en segundo plano, con una notificación
 * de progreso.
 */
class ServicioRecorte : Service() {

    companion object {
        private const val CANAL_PROGRESO = "progreso"
        private const val CANAL_AVISOS = "avisos"
        private const val ID_PROGRESO = 1
        private const val ID_FIN = 2
        private const val ACCION_CANCELAR = "cancelar"

        fun iniciar(ctx: Context, op: Opciones) {
            val i = Intent(ctx, ServicioRecorte::class.java).apply {
                data = op.uri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra("nombre", op.nombre)
                putExtra("empiezaEn", op.empiezaEn)
                putExtra("modo", op.modo)
                putExtra("video", op.generarVideo)
                putExtra("clips", op.clipsPorRally)
            }
            ContextCompat.startForegroundService(ctx, i)
        }

        fun cancelar(ctx: Context) {
            Trabajo.cancelar = true
            ctx.startService(Intent(ctx, ServicioRecorte::class.java).setAction(ACCION_CANCELAR))
        }

        /** Modelos de la carpeta assets (se cargan una vez). */
        @Volatile
        private var modelos: Modelos? = null

        fun modelos(ctx: Context): Modelos = modelos ?: synchronized(this) {
            modelos ?: Modelos(
                ctx.assets.open("modelos/modelo_solo-movimiento.arb").use { ModeloArboles.leer(it) },
                ctx.assets.open("modelos/modelo_con-silbato.arb").use { ModeloArboles.leer(it) },
                ctx.assets.open("modelos/revisor.arb").use { ModeloArboles.leer(it) },
            ).also { modelos = it }
        }
    }

    private val ambito = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tarea: Job? = null
    private var bloqueo: PowerManager.WakeLock? = null
    private var ultimaNotif = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACCION_CANCELAR) {
            Trabajo.cancelar = true
            tarea?.cancel()
            if (tarea == null) stopSelf()
            return START_NOT_STICKY
        }
        val uri = intent?.data
        if (uri == null || tarea?.isActive == true) {
            if (tarea?.isActive != true) stopSelf()
            return START_NOT_STICKY
        }
        val op = Opciones(
            uri = uri,
            nombre = intent.getStringExtra("nombre") ?: "partido",
            empiezaEn = intent.getDoubleExtra("empiezaEn", 0.0),
            modo = intent.getStringExtra("modo") ?: "auto",
            generarVideo = intent.getBooleanExtra("video", true),
            clipsPorRally = intent.getBooleanExtra("clips", true),
        )
        crearCanales()
        val tipo = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        startForeground(ID_PROGRESO, notificacionProgreso(op.nombre, "Preparando...", 0f), tipo)
        bloqueo = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lcbv:recorte").apply { acquire(6 * 3600 * 1000L) }
        Trabajo.cancelar = false
        tarea = ambito.launch { ejecutar(op) }
        return START_NOT_STICKY
    }

    private suspend fun ejecutar(op: Opciones) {
        val t0 = System.currentTimeMillis()
        val tmp = File(cacheDir, "recorte_$t0").apply { mkdirs() }
        // Reparto del progreso: análisis hasta el 60 % (95 % si solo se sacan los tiempos)
        val finAnalisis = if (op.generarVideo) 0.6f else 0.95f
        fun avance(fase: String, p: Float, detalle: String = "") {
            Trabajo.publicar(Estado.EnCurso(op.nombre, fase, p, detalle))
            val ahora = System.currentTimeMillis()
            if (ahora - ultimaNotif > 1000) {
                ultimaNotif = ahora
                notificar(ID_PROGRESO, notificacionProgreso(op.nombre, fase, p))
            }
        }
        try {
            avance("Analizando el vídeo", 0f)
            val analizador = Analizador(this, op.uri)
            val info = analizador.info()
            val senales = analizador.analizar(
                progreso = { avance("Analizando el vídeo", finAnalisis * it.toFloat(), "Movimiento y sonido de cada momento") },
                cancelado = { Trabajo.cancelar },
            )
            avance("Buscando los rallies", finAnalisis, "Revisando dos veces los dudosos")
            val cfg = Configuracion(modo = op.modo, empiezaEn = op.empiezaEn)
            val res = Detector.detectar(senales, modelos(this), cfg) { android.util.Log.i("LCBV", it) }
            android.util.Log.i("LCBV", "Análisis en ${(System.currentTimeMillis() - t0) / 1000} s, ${senales.n} muestras: " +
                res.rallies.joinToString { String.format(Locale.ROOT, "%.1f-%.1f", it.inicio, it.fin) })
            if (res.rallies.isEmpty()) {
                fallo("No se ha detectado ningún rally. Comprueba que la cámara grabe la pista entera.")
                return
            }
            // Señales (no el vídeo): por si el usuario envía después sus correcciones
            val archivoSenales = runCatching {
                File(filesDir, "senales").apply { mkdirs() }.resolve("$t0.npz").also { f ->
                    f.outputStream().use { Npz.escribir(senales, it) }
                }
            }.getOrNull()
            // CSV y EDL en Descargas
            val csv = Informes.csv(res.rallies, res.confianza)
            val uriCsv = Guardado.guardarTexto(this, csv, "${op.nombre}_rallies.csv", "text/csv", op.nombre)
            Guardado.guardarTexto(this, Informes.edl(res.rallies, info.fps, "${op.nombre}.mp4"),
                "${op.nombre}_rallies.edl", "application/octet-stream", op.nombre)   // "text/plain" añadiría ".txt"

            var uriFinal: Uri? = null
            val uriClips = ArrayList<String>()
            if (op.generarVideo) {
                comprobarEspacio(op, info, res.rallies.sumOf { it.duracion }, tmp)
                val cortador = Cortador(this, op.uri)
                val n = res.rallies.size
                val clips = ArrayList<File>()
                for ((i, r) in res.rallies.withIndex()) {
                    if (Trabajo.cancelar) throw CanceladoException()
                    val f = File(tmp, String.format(Locale.ROOT, "rally_%02d.mp4", i + 1))
                    cortador.exportarTramo(r, f) { p ->
                        avance("Creando los clips", finAnalisis + (0.97f - finAnalisis) * (i + p) / n,
                            "Rally ${i + 1} de $n")
                    }
                    clips.add(f)
                }
                avance("Uniendo los rallies", 0.97f)
                val final = File(tmp, "${op.nombre}_rallies.mp4")
                try {
                    cortador.unir(clips, final)
                } catch (e: Exception) {
                    // Si la unión directa falla, se recodifica todo de una vez
                    cortador.exportarTodos(res.rallies, final) { avance("Uniendo los rallies", 0.97f, "${(it * 100).toInt()} %") }
                }
                avance("Guardando en la galería", 0.98f)
                uriFinal = Guardado.guardarVideo(this, final, final.name, op.nombre)
                for (c in clips) {
                    if (op.clipsPorRally) uriClips.add(Guardado.guardarVideo(this, c, c.name, op.nombre).toString())
                    else c.delete()
                }
            }
            val resumen = Resumen(
                nombre = op.nombre, fecha = System.currentTimeMillis(),
                rallies = res.rallies.mapIndexed { i, r -> RallyResumen(r.inicio, r.fin, res.confianza[i]) },
                duracionOriginal = res.duracion, modo = res.modo, descartadosRevision = res.descartadosRevision,
                videoFinal = uriFinal?.toString(), clips = uriClips, csv = uriCsv.toString(),
                minutosProceso = (System.currentTimeMillis() - t0) / 60000.0,
                senales = archivoSenales?.absolutePath, empiezaEn = op.empiezaEn,
                margenAntes = cfg.margenAntes, margenDespues = cfg.margenDespues,
            )
            Historial.agregar(this, resumen)
            Trabajo.publicar(Estado.Terminado(resumen))
            notificar(ID_FIN, notificacionFin("¡Listo! ${res.rallies.size} rallies",
                "${op.nombre}: ${Informes.corto(resumen.duracionFinal)} de ${Informes.corto(res.duracion)}"))
        } catch (e: CanceladoException) {
            Trabajo.publicar(Estado.Libre)
        } catch (e: CancellationException) {
            Trabajo.publicar(Estado.Libre)
        } catch (e: Throwable) {
            fallo("No se ha podido recortar el vídeo: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            tmp.deleteRecursively()
            bloqueo?.let { if (it.isHeld) it.release() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Estima el espacio que necesitan los clips (con el bitrate del original). */
    private fun comprobarEspacio(op: Opciones, info: InfoVideo, segundosRally: Double, tmp: File) {
        val tam = runCatching {
            contentResolver.openAssetFileDescriptor(op.uri, "r")?.use { it.length }
        }.getOrNull() ?: return
        if (tam <= 0 || info.duracion <= 0) return
        val necesario = (tam / info.duracion * segundosRally * 2.2).toLong()
        val libre = tmp.usableSpace
        if (libre < necesario) {
            throw IllegalStateException(String.format(Locale("es"),
                "no hay espacio suficiente en el móvil (hacen falta unos %.1f GB y quedan %.1f GB libres)",
                necesario / 1e9, libre / 1e9))
        }
    }

    private fun fallo(msg: String) {
        Trabajo.publicar(Estado.Fallo(msg))
        notificar(ID_FIN, notificacionFin("No se ha podido recortar", msg))
    }

    override fun onDestroy() {
        ambito.cancel()
        bloqueo?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    // ------------------------------------------------------------------------
    // Notificaciones
    // ------------------------------------------------------------------------
    private fun crearCanales() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CANAL_PROGRESO, "Progreso del recorte", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CANAL_AVISOS, "Recorte terminado", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun abrirApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notificacionProgreso(nombre: String, fase: String, p: Float) =
        NotificationCompat.Builder(this, CANAL_PROGRESO)
            .setSmallIcon(R.drawable.ic_notificacion)
            .setContentTitle("$fase · ${(p * 100).toInt()} %")
            .setContentText(nombre)
            .setProgress(1000, (p * 1000).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(abrirApp())
            .addAction(0, "Cancelar", PendingIntent.getService(this, 1,
                Intent(this, ServicioRecorte::class.java).setAction(ACCION_CANCELAR), PendingIntent.FLAG_IMMUTABLE))
            .build()

    private fun notificacionFin(titulo: String, texto: String) =
        NotificationCompat.Builder(this, CANAL_AVISOS)
            .setSmallIcon(R.drawable.ic_notificacion)
            .setContentTitle(titulo)
            .setContentText(texto)
            .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
            .setAutoCancel(true)
            .setContentIntent(abrirApp())
            .build()

    private fun notificar(id: Int, n: android.app.Notification) {
        runCatching { getSystemService(NotificationManager::class.java).notify(id, n) }
    }
}
