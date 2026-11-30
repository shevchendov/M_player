package com.mplayer.local.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

fun formatTime(ms: Long): String {
    val totalSec = ms / 1000
    return "%02d:%02d".format(totalSec / 60, totalSec % 60)
}

/** 曲目行:序号 标题 艺术家 时长(纯文字,设计 F1);trailing 供歌单详情等附加操作。 */
@Composable
fun TrackRow(
    index: Int,
    track: TrackEntity,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = MplayerTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "%02d".format(index + 1),
            style = MplayerType.trackMeta,
            color = c.inkDim,
            modifier = Modifier.width(28.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(track.title, style = MplayerType.trackTitle, color = c.ink, maxLines = 1)
            Text(track.artist ?: "—", style = MplayerType.trackMeta, color = c.inkDim, maxLines = 1)
        }
        Text(formatTime(track.durationMs), style = MplayerType.time, color = c.inkDim)
        trailing?.invoke()
    }
}
