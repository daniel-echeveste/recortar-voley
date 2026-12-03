package com.lascanterasbeachvolley.autorrecorte.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Colores de la web de Las Canteras Beach Volley. */
object Colores {
    val Fondo = Color(0xFF0A2E37)
    val Superficie = Color(0xFF113F4B)
    val SuperficieAlta = Color(0xFF17505E)
    val Amarillo = Color(0xFFFFD369)
    val Turquesa = Color(0xFF1CA9C9)
    val Texto = Color(0xFFF2F7F8)
    val TextoSuave = Color(0xFFB4CBD1)
    val Error = Color(0xFFFF8A80)
}

@Composable
fun TemaLcbv(contenido: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Colores.Amarillo,
            onPrimary = Colores.Fondo,
            secondary = Colores.Turquesa,
            onSecondary = Colores.Fondo,
            background = Colores.Fondo,
            onBackground = Colores.Texto,
            surface = Colores.Superficie,
            onSurface = Colores.Texto,
            surfaceVariant = Colores.SuperficieAlta,
            onSurfaceVariant = Colores.TextoSuave,
            surfaceContainer = Colores.Superficie,
            surfaceContainerHigh = Colores.SuperficieAlta,
            error = Colores.Error,
        ),
        content = contenido,
    )
}
