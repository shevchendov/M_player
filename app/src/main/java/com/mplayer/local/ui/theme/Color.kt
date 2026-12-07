package com.mplayer.local.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 终端/极客风配色:仅黑白两色 + 灰阶,禁用一切彩色(设计 §6)。
 * 深浅色自动反转:paper=背景,ink=主文字/线条,inkDim=次级文字。
 */
data class MplayerColors(
    val paper: Color,
    val ink: Color,
    val inkDim: Color,
)

val LightMplayerColors = MplayerColors(
    paper = Color(0xFFFFFFFF),
    ink = Color(0xFF000000),
    inkDim = Color(0xFF8A8A8A),
)

val DarkMplayerColors = MplayerColors(
    // 预留:未来主题设置项(评审 M5);当前 app 固定白天模式(见 Theme.kt),勿当死代码误删。
    paper = Color(0xFF000000),
    ink = Color(0xFFEDEDED),
    inkDim = Color(0xFF7A7A7A),
)
