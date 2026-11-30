package com.mplayer.local.ui.nowplaying

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mplayer.local.playback.PlaybackController
import com.mplayer.local.playback.PlaybackUiState
import com.mplayer.local.ui.components.formatTime
import com.mplayer.local.ui.components.progressFraction
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType
import kotlinx.coroutines.delay

/**
 * 播放页(设计 §6 草图②,无频谱):
 * ← 返回;大字标题 + 艺术家;线条 seek;⏮ ⏸/▶ ⏭ 纯文字字形;时间 mm:ss(/h:mm:ss)。
 * 播放中每 500ms 轮询刷新进度。
 */
@Composable
fun NowPlayingScreen(
    state: PlaybackUiState,
    controller: PlaybackController,
    onBack: () -> Unit,
) {
    val c = MplayerTheme.colors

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
            Text(text = "≡", style = MplayerType.screenTitle, color = c.ink)
        }

        // 标题区
        Column {
            Text(
                text = state.title ?: "NO TRACK",
                style = MplayerType.screenTitle,
                color = c.ink,
            )
            Text(
                text = state.artist ?: "—",
                style = MplayerType.sectionTab,
                color = c.inkDim,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        // 底部:进度 + 时间 + 控制
        Column {
            // 线条 seek(方角 thumb,黑白)
            Slider(
                value = progressFraction(state.positionMs, state.durationMs),
                onValueChange = { fraction ->
                    controller.seekTo((fraction * state.durationMs).toLong())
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
