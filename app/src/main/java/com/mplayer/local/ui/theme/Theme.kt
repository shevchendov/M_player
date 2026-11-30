package com.mplayer.local.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

private val LocalMplayerColors = staticCompositionLocalOf { LightMplayerColors }

object MplayerTheme {
    val colors: MplayerColors
        @Composable get() = LocalMplayerColors.current
}

private fun monochromeScheme(colors: MplayerColors) =
    if (colors === DarkMplayerColors) {
        darkColorScheme(
            primary = colors.ink,
            onPrimary = colors.paper,
            background = colors.paper,
            onBackground = colors.ink,
            surface = colors.paper,
            onSurface = colors.ink,
            surfaceVariant = colors.paper,
            onSurfaceVariant = colors.inkDim,
            outline = colors.ink,
        )
    } else {
        lightColorScheme(
            primary = colors.ink,
            onPrimary = colors.paper,
            background = colors.paper,
            onBackground = colors.ink,
            surface = colors.paper,
            onSurface = colors.ink,
            surfaceVariant = colors.paper,
            onSurfaceVariant = colors.inkDim,
            outline = colors.ink,
        )
    }

@Composable
fun MplayerTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) DarkMplayerColors else LightMplayerColors
    CompositionLocalProvider(LocalMplayerColors provides colors) {
        MaterialTheme(
            colorScheme = monochromeScheme(colors),
            content = content,
        )
    }
}
