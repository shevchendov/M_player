package com.mplayer.local.ui.nowplaying

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mplayer.local.lyrics.LrcLine
import com.mplayer.local.lyrics.Lyrics
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 高亮行下标:最后一条 timeMs <= positionMs 的行(Review Focus #4)。
 * 全部晚于当前(未开始)→ -1;空列表 → -1。seek 回退立即生效(纯函数无缓存)。
 */
fun activeLineIndex(lines: List<LrcLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    var lo = 0
    var hi = lines.size - 1
    var ans = -1
    while (lo <= hi) {
        val mid = (lo + hi) / 2
        if (lines[mid].timeMs <= positionMs) {
            ans = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return ans
}

/**
 * 歌词区(设计 §6 草图②):
 * Synced → LazyColumn 逐行,当前行 ink 加粗 + 自动滚动(上下大 padding 近似居中);
 * Plain → 整段展示;无歌词 → 居中 NO LYRICS。
 */
@Composable
fun LyricsPane(lyrics: Lyrics?, positionMs: Long, modifier: Modifier = Modifier) {
    val c = MplayerTheme.colors
    Box(modifier.fillMaxSize()) {
        when (lyrics) {
            null -> CenteredMessage("NO LYRICS")

            is Lyrics.Plain -> Text(
                text = lyrics.text,
                style = MplayerType.trackMeta,
                color = c.ink,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()) // 整段降级可滚动,长文本不被裁剪(终审 I5)
                    .padding(16.dp),
            )

            is Lyrics.Synced -> {
                val lines = lyrics.lines
                val listState = rememberLazyListState()
                val active = activeLineIndex(lines, positionMs)

                // 高亮行变化 → 平滑滚动到该行(上下 padding 让首尾行也能居中)
                LaunchedEffect(active) {
                    if (active >= 0) listState.animateScrollToItem(active)
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 200.dp),
                ) {
                    items(lines.size) { i ->
                        val isActive = i == active
                        Text(
                            text = lines[i].text.ifEmpty { "···" },
                            style = MplayerType.trackTitle,
                            color = if (isActive) c.ink else c.inkDim,
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CenteredMessage(message: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = message, style = MplayerType.sectionTab, color = MplayerTheme.colors.inkDim)
    }
}
