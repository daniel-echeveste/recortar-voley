package com.lascanterasbeachvolley.autorrecorte

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.lascanterasbeachvolley.autorrecorte.proceso.Opciones
import com.lascanterasbeachvolley.autorrecorte.proceso.ServicioRecorte
import com.lascanterasbeachvolley.autorrecorte.ui.App
import com.lascanterasbeachvolley.autorrecorte.ui.TemaLcbv
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    /** Vídeo recibido con "Compartir" desde la galería. */
    private val compartido = mutableStateOf<Uri?>(null)
    private var pendiente: Opciones? = null

    private val permisoNotificaciones =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Con o sin permiso se empieza; sin él solo falta la notificación
            pendiente?.let { ServicioRecorte.iniciar(this, it) }
            pendiente = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        leerCompartido(intent)
        setContent {
            TemaLcbv {
                App(
                    compartido = compartido.value,
                    alUsarCompartido = { compartido.value = null },
                    nombreDe = ::nombreVideo,
                    empezar = ::empezar,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        leerCompartido(intent)
    }

    private fun leerCompartido(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)?.let { compartido.value = it }
        }
    }

    private fun empezar(op: Opciones) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendiente = op
            permisoNotificaciones.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ServicioRecorte.iniciar(this, op)
        }
    }

    /** Nombre del archivo sin extensión (para nombrar los resultados). */
    private fun nombreVideo(uri: Uri): String {
        val nombre = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "partido"
        val base = nombre.substringBeforeLast('.').replace(Regex("[\\\\/:*?\"<>|]"), "_")
        // El selector de fotos de Android a veces da solo un número: se usa la fecha
        return if (base.isBlank() || base.all { it.isDigit() })
            "partido_" + SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.ROOT).format(Date())
        else base
    }
}
