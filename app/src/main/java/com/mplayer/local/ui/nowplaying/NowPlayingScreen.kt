package com.mplayer.local.ui.nowplaying

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mplayer.local.lyrics.Lyrics
import com.mplayer.local.lyrics.LyricsResolver
import com.mplayer.local.playback.PlaybackController
import com.mplayer.local.playback.PlaybackUiState
import com.mplayer.local.ui.components.formatTime
import com.mplayer.local.ui.components.progressFraction
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType
import kotlinx.coroutines.delay

/**
 * 播放页(设计 §6 草图②,无频谱):
 * ← 返回;大字标题 + 艺术家;歌词区;线条 seek;⏮ ⏸/▶ ⏭ 纯文字字形。
 * 播放中每 500ms 轮询刷新进度;换曲/内嵌歌词变化 → 重新解析歌词。
 */
@Composable
fun NowPlayingScreen(
    state: PlaybackUiState,
    controller: PlaybackController,
    resolver: LyricsResolver,
    lookupDataPath: suspend (uri: String) -> Pair<String, String?>?,
    onBack: () -> Unit,
    onOpenQueue: () -> Unit = {},
) {
    val c = MplayerTheme.colors
    val embedded by controller.embeddedLyrics.collectAsStateWithLifecycle()

    // 歌词解析:曲目(URI)或内嵌歌词变化时重算;UI 线程只做状态写,文件 I/O 在 lambda 内切 IO
    var lyrics by remember { mutableStateOf<Lyrics?>(null) }
    LaunchedEffect(state.currentUri, embedded) {
        val found = state.currentUri?.let { lookupDataPath(it) }
        lyrics = resolver.resolve(
            dataPath = found?.first,
            embedded = embedded,
            titleHint = found?.second,
        )
    }

    // 播放中轮询刷新进度;暂停/无播放时不轮询
    LaunchedEffect(state.isPlaying) {
        while (state.isPlaying) {
            delay(500)
            controller.refreshPosition()
        }
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // 顶栏:返回 + 队列编辑入口(Task 9 接线)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "←",
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onBack,
                ),
            )
            Text(
                text = "≡",
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onOpenQueue,
                ),
            )
        }

        // 标题区
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(
                text = state.title ?: "NO TRACK",
                style = MplayerType.screenTitle,
                color = c.ink,
            )
            Text(
                text = state.artist ?: "—",
                style = MplayerType.sectionTab,
                color = c.inkDim,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        // 歌词区(中间弹性高度;无歌词时 NO LYRICS 占位)
        LyricsPane(
            lyrics = lyrics,
            positionMs = state.positionMs,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )

        // 底部:进度 + 时间 + 控制
        Column {
            // 线条 seek(方角 thumb,黑白):拖动期间用本地 dragFraction 保持 thumb 跟手,
            // 松手(onValueChangeFinished)才真正 seek —— 避免每帧 seek 反复跳变(终审 I1)
            var dragFraction by remember { mutableStateOf<Float?>(null) }
            Slider(
                value = dragFraction ?: progressFraction(state.positionMs, state.durationMs),
                onValueChange = { fraction -> dragFraction = fraction },
                onValueChangeFinished = {
                    dragFraction?.let { controller.seekTo((it * state.durationMs).toLong()) }
                    dragFraction = null
                },
                colors = SliderDefaults.colors(
                    thumbColor = c.ink,
                    activeTrackColor = c.ink,
                    inactiveTrackColor = c.inkDim,
                ),
                modifier = Modifier.fillMaxWidth().height(24.dp),
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = formatTime(state.positionMs),
                    style = MplayerType.time,
                    color = c.inkDim,
                )
                Text(
                    text = formatTime(state.durationMs),
                    style = MplayerType.time,
                    color = c.inkDim,
                )
            }

            // 控制:⏮ ⏸/▶ ⏭(纯文字字形)
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "⏮",
                    style = MplayerType.screenTitle,
                    color = c.ink,
                    modifier = Modifier
                        .padding(end = 40.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { controller.previous() },
                )
                Text(
                    text = if (state.isPlaying) "⏸" else "▶",
                    style = MplayerType.screenTitle,
                    color = c.ink,
                    modifier = Modifier
                        .padding(end = 40.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { controller.togglePlayPause() },
                )
                Text(
                    text = "⏭",
                    style = MplayerType.screenTitle,
                    color = c.ink,
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { controller.next() },
                )
            }
        }
    }
}
