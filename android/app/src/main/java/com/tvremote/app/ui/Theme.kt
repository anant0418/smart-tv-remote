package com.tvremote.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Colours from mockup N4. */
object N4 {
    val Background = Color(0xFF1B1C1F)
    val Well = Color(0xFF111214)
    val Raised = Color(0xFF2C2D31)
    val OkButton = Color(0xFF34363B)
    val Sheet = Color(0xFF24262B)
    val SheetButton = Color(0xFF33353A)
    val Outline = Color(0xFF44474E)
    val Text = Color(0xFFE2E2E9)
    val TextDim = Color(0xFFC4C6D0)
    val Primary = Color(0xFFA8C7FA)
    val OnPrimary = Color(0xFF062E6F)
    val Power = Color(0xFFFFB4AB)
    val Online = Color(0xFF6DD58C)
    val OnlineOnPrimary = Color(0xFF146C2E)

    fun slot(slot: String) = when (slot) {
        "Red" -> Color(0xFFFF8A80)
        "Green" -> Color(0xFF5BD884)
        "Yellow" -> Color(0xFFFFD60A)
        else -> Color(0xFF7CB8FF)
    }
}

@Composable
fun TvRemoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = N4.Primary,
            onPrimary = N4.OnPrimary,
            background = N4.Background,
            onBackground = N4.Text,
            surface = N4.Background,
            onSurface = N4.Text,
            onSurfaceVariant = N4.TextDim,
            surfaceContainerLow = N4.Sheet,
            surfaceContainer = N4.Sheet,
            surfaceContainerHigh = N4.Sheet,
            outline = N4.Outline,
        ),
        content = content,
    )
}
