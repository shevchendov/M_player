package com.mplayer.local.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

private val playGlyph = "▶\uFE0E"
private val pauseGlyph = "⏸\uFE0E"

/** 迷你播放条(设计草图①底部);整条点击进入播放页,右侧按钮播放/暂停。 */
@Composable
fun MiniPlayerBar(
    title: String,
    artist: String?,
    isPlaying: Boolean,
    onTogglePlayPause: () -> Unit,
    onOpen: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val c = MplayerTheme.colors
    Column(modifier.fillMaxWidth().background(c.paper)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clickable(onClick = onOpen)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MplayerType.trackTitle, color = c.ink, maxLines = 1)
                Text(artist ?: "—", style = MplayerType.trackMeta, color = c.inkDim, maxLines = 1)
            }
            Text(
                if (isPlaying) pauseGlyph else playGlyph,
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier
                    .padding(start = 12.dp)
                    // 扩大触达热区(评审 minor 8)
                    .padding(horizontal = 12.dp, vertical = 14.dp)
                    .clickable(onClick = onTogglePlayPause),
            )
        }
        HorizontalRule()
    }
}
