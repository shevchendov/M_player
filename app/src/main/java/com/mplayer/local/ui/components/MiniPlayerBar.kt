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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

private val playGlyph = "▶\uFE0E"
private val pauseGlyph = "⏸\uFE0E"

/** 迷你播放条高度(56→64dp:移动端拇指易点,业界迷你条 56~72dp 区间)。 */
val MiniPlayerBarHeight = 64.dp

/** 列表底部留白 = 迷你条悬浮(64dp)+ 余量;各列表页 contentPadding 统一引用。 */
val BottomListPadding = MiniPlayerBarHeight + 16.dp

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
    Column(
        // 顶部横线 + 8dp 海拔阴影(业界底栏标准):与列表行形成结构分隔(真机反馈:与列表太相似)
        modifier.fillMaxWidth().shadow(8.dp).background(c.paper),
    ) {
        HorizontalRule()
        Row(
            Modifier
                .fillMaxWidth()
                .height(MiniPlayerBarHeight)
                .clickable(onClick = onOpen)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MplayerType.trackTitle, color = c.ink, maxLines = 1)
                Text(artist ?: "—", style = MplayerType.trackMeta, color = c.inkDim, maxLines = 1)
            }
            // 控制键:20sp 字形 + 48dp 热区(真机反馈:太小难点;整条 clickable 不受嵌套影响)
            TapText(
                text = if (isPlaying) pauseGlyph else playGlyph,
                style = MplayerType.screenTitle.copy(fontSize = 20.sp),
                color = c.ink,
                onClick = onTogglePlayPause,
            )
        }
        HorizontalRule()
    }
}
