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
import androidx.compose.foundation.layout.size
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
import com.mplayer.local.data.subsonic.SubsonicIds
import com.mplayer.local.playback.PlaybackController
import com.mplayer.local.playback.PlaybackUiState
import com.mplayer.local.playback.PlayMode
import com.mplayer.local.ui.components.MinTouchSize
import com.mplayer.local.ui.components.NextIcon
import com.mplayer.local.ui.components.PauseIcon
import com.mplayer.local.ui.components.PlayIcon
import com.mplayer.local.ui.components.PrevIcon
import com.mplayer.local.ui.components.RepeatOneIcon
import com.mplayer.local.ui.components.SequenceIcon
import com.mplayer.local.ui.components.ShuffleIcon
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.components.formatTime
import com.mplayer.local.ui.components.progressFraction
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType
import kotlinx.coroutines.delay

/**
 * 播放页(设计 §6 草图②,无频谱):
 * ← 返回;大字标题 + 艺术家;歌词区;线条 seek;传输键(上一曲/播放暂停/下一曲)
 * 为纯矢量图形(GlyphIcons.kt)—— 原 ⏮ ⏸/▶ ⏭ 文字字形在真机上被系统 emoji 字体
 * 劫持成彩色图形(⏸ 加 \uFE0E 也无效),故改 Canvas 绘制保住黑白极简风格。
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
    // 「+ 歌单」入口(添加到歌单 2026-12-07):仅本地曲;null(在线曲/无播放)不显示键
    onAddToPlaylist: (() -> Unit)? = null,
    // 在线歌词链(v0.5.0 Subsonic,最后一级);null 或未接线 → 在线曲显示 暂无歌词
    onlineLyrics: (suspend (mediaId: String) -> Lyrics?)? = null,
) {
    val c = MplayerTheme.colors
    val embedded by controller.embeddedLyrics.collectAsStateWithLifecycle()

    // 歌词解析:曲目(mediaId)或内嵌歌词变化时重算;UI 线程只做状态写,文件 I/O 在 lambda 内切 IO
    // 在线曲(`sub:` mediaId)两路互斥:走 onlineLyrics 链,不做本地 .lrc 查找(不叠加)
    var lyrics by remember { mutableStateOf<Lyrics?>(null) }
    LaunchedEffect(state.currentMediaId, embedded) {
        val mediaId = state.currentMediaId
        lyrics = if (mediaId != null && SubsonicIds.fromMediaId(mediaId) != null) {
            onlineLyrics?.invoke(mediaId)
        } else {
            val found = state.currentUri?.let { lookupDataPath(it) }
            resolver.resolve(
                dataPath = found?.first,
                embedded = embedded,
                titleHint = found?.second,
            )
        }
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
        // 顶栏:返回(左) / [+ 歌单](中,仅本地曲) / 队列编辑(右);Box 三层对齐(评审 M1):
        // 左右贴边、中键绝对居中,不依赖 SpaceBetween 三键的左右等宽假设;48dp 热区,无水波纹风格
        Box(Modifier.fillMaxWidth()) {
            TapText(
                text = "←",
                style = MplayerType.screenTitle,
                color = c.ink,
                onClick = onBack,
                indication = null,
                modifier = Modifier.align(Alignment.CenterStart),
            )
            if (onAddToPlaylist != null) {
                TapText(
                    text = "[+ 歌单]",
                    style = MplayerType.screenTitle,
                    color = c.ink,
                    onClick = onAddToPlaylist,
                    indication = null,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            TapText(
                text = "≡",
                style = MplayerType.screenTitle,
                color = c.ink,
                onClick = onOpenQueue,
                indication = null,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        // 标题区
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(
                text = state.title ?: "暂无播放",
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

        // 错误条(M3 Task 8):播放失败时显示在标题与歌词之间;[重试] 从头重播当前曲,
        // 成功(STATE_READY)/切曲由 controller 清态,错误条自然消失 —— UI 无额外状态
        val playbackError = state.playbackError
        if (playbackError != null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = playbackError, style = MplayerType.sectionTab, color = c.ink)
                TapText(
                    text = "[重试]",
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    onClick = { controller.retryCurrent() },
                )
            }
        }

        // 歌词区(中间弹性高度;无歌词时黑胶唱盘补位,播放状态驱动盘转动)
        LyricsPane(
            lyrics = lyrics,
            positionMs = state.positionMs,
            isPlaying = state.isPlaying,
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

            // 控制:纯矢量图形按钮(⏮ ⏸ ▶ ⏭ 字形会被系统 emoji 字体劫持成彩色,
            // 见 GlyphIcons.kt;48dp 热区 + 16dp 间距,图标 28dp 居中,视觉间隙 ≥ 8dp 规范)。
            // 模式键最左走 Box 叠层:传输三键保持屏幕绝对居中(评审 I3,直接加第 4 键会右偏 32dp)
            Box(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                TransportButton(
                    onClick = { controller.cyclePlayMode() },
                    modifier = Modifier.align(Alignment.CenterStart),
                ) {
                    when (state.playMode) {
                        PlayMode.SEQUENCE -> SequenceIcon(color = c.inkDim, size = 24.dp)
                        PlayMode.SHUFFLE -> ShuffleIcon(color = c.ink, size = 24.dp)
                        PlayMode.REPEAT_ONE -> RepeatOneIcon(color = c.ink, size = 24.dp)
                    }
                }
                Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TransportButton(
                        onClick = { controller.previous() },
                        modifier = Modifier.padding(end = 16.dp),
                    ) {
                        PrevIcon(color = c.ink, size = 28.dp)
                    }
                    TransportButton(
                        onClick = { controller.togglePlayPause() },
                        modifier = Modifier.padding(end = 16.dp),
                    ) {
                        if (state.isPlaying) PauseIcon(color = c.ink, size = 28.dp)
                        else PlayIcon(color = c.ink, size = 28.dp)
                    }
                    TransportButton(onClick = { controller.next() }) {
                        NextIcon(color = c.ink, size = 28.dp)
                    }
                }
            }
        }
    }
}

/** 播放页传输键:48dp 方形热区的矢量图标按钮(无水波纹,风格沿用原 TapText indication=null)。 */
@Composable
private fun TransportButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(MinTouchSize)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        icon()
    }
}
