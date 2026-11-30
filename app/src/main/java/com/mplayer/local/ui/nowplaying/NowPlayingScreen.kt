package com.mplayer.local.ui.nowplaying

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/** 播放页空壳(Task 1):返回 + 标题占位;元数据/进度/歌词由 Task 6/8 填充。 */
@Composable
fun NowPlayingScreen(onBack: () -> Unit) {
    val c = MplayerTheme.colors
    Box(Modifier.fillMaxSize()) {
        Text(
            text = "←",
            style = MplayerType.screenTitle,
            color = c.ink,
            modifier = Modifier
                .padding(16.dp)
                .clickable(onClick = onBack),
        )
        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            Text(
                text = "NOW PLAYING",
                style = MplayerType.sectionTab,
                color = c.inkDim,
            )
        }
    }
}
