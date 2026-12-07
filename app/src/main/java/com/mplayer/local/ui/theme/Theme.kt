package com.mplayer.local.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

private val LocalMplayerColors = staticCompositionLocalOf { LightMplayerColors }

object MplayerTheme {
    val colors: MplayerColors
        @Composable get() = LocalMplayerColors.current
}

/**
 * 固定白天模式(用户决策 2026-12-07:夜晚模式观感不佳):
 * 恒用 [LightMplayerColors] 白底黑字,不再跟随系统深浅色。
 * 配套:values-night/ 资源目录已删除(防系统深色下启动闪黑)、
 * enableEdgeToEdge 显式 SystemBarStyle.light(防系统深色下状态栏白图标不可见)。
 */
@Composable
fun MplayerTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMplayerColors provides LightMplayerColors) {
        MaterialTheme(
            colorScheme = lightColorScheme(
                primary = LightMplayerColors.ink,
                onPrimary = LightMplayerColors.paper,
                background = LightMplayerColors.paper,
                onBackground = LightMplayerColors.ink,
                surface = LightMplayerColors.paper,
                onSurface = LightMplayerColors.ink,
                surfaceVariant = LightMplayerColors.paper,
                onSurfaceVariant = LightMplayerColors.inkDim,
                outline = LightMplayerColors.ink,
            ),
            content = content,
        )
    }
}
