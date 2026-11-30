package com.mplayer.local.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * 等宽排版(设计 §6):JetBrains Mono 打包为 builder 裁量,系统等宽兜底。
 * 标题加宽字距。
 */
object MplayerType {
    val monospace: FontFamily = FontFamily.Monospace

    val screenTitle = TextStyle(
        fontFamily = monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        letterSpacing = 0.12.em,
    )

    val sectionTab = TextStyle(
        fontFamily = monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
    )

    val trackTitle = TextStyle(
        fontFamily = monospace,
        fontSize = 15.sp,
    )

    val trackMeta = TextStyle(
        fontFamily = monospace,
        fontSize = 12.sp,
    )

    val time = TextStyle(
        fontFamily = monospace,
        fontSize = 12.sp,
    )
}
