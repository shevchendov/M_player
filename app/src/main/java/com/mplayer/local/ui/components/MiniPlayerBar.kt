package com.mplayer.local.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.dp
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/** 迷你播放条高度(56→64dp:移动端拇指易点,业界迷你条 56~72dp 区间)。 */
val MiniPlayerBarHeight = 64.dp

/** 列表底部留白 = 迷你条悬浮(64dp)+ 余量;各列表页 contentPadding 统一引用。 */
val BottomListPadding = MiniPlayerBarHeight + 16.dp

/** 迷你播放条(设计草图①底部);整条点击进入播放页,右侧按钮播放/暂停/下一首。 */
@Composable
fun MiniPlayerBar(
    title: String,
    artist: String?,
    isPlaying: Boolean,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit = {},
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
            // 控制键:纯矢量图形(▶/⏸ 字形会被系统 emoji 劫持成彩色,见 GlyphIcons.kt)
            // + 48dp 热区(真机反馈:太小难点;整条 clickable 不受嵌套影响)
            Box(
                modifier = Modifier
                    .size(MinTouchSize)
                    .clickable(onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center,
            ) {
                if (isPlaying) PauseIcon(color = c.ink, size = 22.dp)
                else PlayIcon(color = c.ink, size = 22.dp)
            }
            // 下一首键:与播放/暂停同款热区与图标规格(Spotify/网易云迷你条惯例:播放左、下一首最右)
            Box(
                modifier = Modifier
                    .size(MinTouchSize)
                    .clickable(onClick = onSkipNext),
                contentAlignment = Alignment.Center,
            ) {
                NextIcon(color = c.ink, size = 22.dp)
            }
        }
        HorizontalRule()
    }
}
