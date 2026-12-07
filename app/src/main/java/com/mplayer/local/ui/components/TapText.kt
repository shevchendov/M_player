package com.mplayer.local.ui.components

import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 移动端最小触达热区(Material/无障碍业界标准:48dp)。 */
val MinTouchSize: Dp = 48.dp

/**
 * 48dp 标准触达热区的文字/字形按钮(黑白极简风格):
 * 字形视觉大小不变,仅把命中区扩到 ≥48dp 并让内容居中(真机反馈:小图标难点/不响应)。
 * enabled=false 时透明度降为 38%(单色体系下不引入额外灰阶)。
 * indication 默认跟随主题;播放页等无反馈风格显式传 null。
 */
@Composable
fun TapText(
    text: String,
    style: TextStyle,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    indication: Indication? = LocalIndication.current,
    // R12(歌单筛选 2026-12-07):长名单行省略用;null = 既有单行无截断语义不变
    maxLines: Int? = null,
    overflow: TextOverflow? = null,
) {
    Box(
        modifier = modifier
            .sizeIn(minWidth = MinTouchSize, minHeight = MinTouchSize)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = indication,
                enabled = enabled,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = style,
            color = if (enabled) color else color.copy(alpha = 0.38f),
            maxLines = maxLines ?: Int.MAX_VALUE,
            overflow = overflow ?: TextOverflow.Clip,
        )
    }
}
