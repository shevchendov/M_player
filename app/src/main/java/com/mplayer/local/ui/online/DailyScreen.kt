package com.mplayer.local.ui.online

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.RevealAction
import com.mplayer.local.ui.components.RevealableRow
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 每日推荐 Tab 内容区(2026-12-31 设计定稿,app 哑终端):
 * - 数据 = 服务器歌单「每日推荐」(笔记本流水线每日 05:00 覆盖写),app 按名拉零推荐逻辑;
 * - 头部日期(复审 P1 歧义消除):changed = 今天 → 「今天 · M月d日」;不是今天 →
 *   「M月d日清单 · 今日生成中」(清晨流水线未完成的诚实降级);无歌单 → 空态;
 * - 行 = OnlineTrackRow 原样复用(点播/长按 +歌单/下载/取消/删除,交互契约与乐库完全一致);
 * - 播放 = 当天推荐整表入队(队列 = 显示列表,随机模式覆盖全部 30 首);
 * - 空态三分类:未配置([去设置])/加载失败([重试])/今日还没生成([重试])。
 */
@Composable
fun DailyPane(
    model: DailyViewModel,
    onOpenSettings: () -> Unit = {},
    onAddToPlaylist: ((SourceTrack) -> Unit)? = null,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val c = MplayerTheme.colors

    val toastContext = LocalContext.current
    LaunchedEffect(state.toast) {
        state.toast?.let {
            Toast.makeText(toastContext, it, Toast.LENGTH_SHORT).show()
            model.consumeToast()
        }
    }

    var revealedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.tracks) {
        revealedKey = null
    }
    val listState = rememberLazyListState()
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) revealedKey = null
    }

    Column(
        Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { revealedKey = null },
    ) {
        if (!model.configured) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(text = "服务器未配置", style = MplayerType.sectionTab, color = c.inkDim)
                TapText(
                    text = "[去设置]",
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    onClick = onOpenSettings,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        } else {
            // 头部单行(2026-12-31 用户定稿):Tab 已标明「每日推荐」,头部只留日期行
            // (复审 P1:changed=今天 → 「今天 · M月d日」;不是今天 → 「M月d日清单 · 今日生成中」)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    text = dailyHeaderLabel(state.changedIso),
                    style = MplayerType.screenTitle,
                    color = c.ink,
                )
            }
            HorizontalRule()

            state.errorMessage?.let { error ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(text = error, style = MplayerType.sectionTab, color = c.ink)
                    TapText(
                        text = "[重试]",
                        style = MplayerType.sectionTab,
                        color = c.ink,
                        enabled = !state.loading,
                        onClick = model::refresh,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            if (state.tracks.isEmpty()) {
                when {
                    state.loading -> PaneMessage("[加载中…]")
                    state.errorMessage != null -> Unit
                    // 无歌单或空歌单 = 流水线未跑过/清晨窗口(诚实降级,可重试)
                    else -> PaneMessage(
                        "今日推荐还没准备好,稍后再来看看",
                        sub = "每天早上自动更新 30 首",
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = BottomListPadding),
                ) {
                    itemsIndexed(state.tracks, key = { i, track -> "d$i:${track.trackId}" }) { i, track ->
                        val rowKey = "d$i:${track.trackId}"
                        val addToPlaylist = onAddToPlaylist
                        OnlineTrackRow(
                            index = i,
                            track = track,
                            revealed = revealedKey == rowKey,
                            downloadUi = state.downloadItems[track.trackId],
                            downloaded = track.trackId in state.downloadedKeys,
                            onClick = {
                                if (revealedKey == rowKey) revealedKey = null else model.playAt(i)
                            },
                            onLongClick = if (addToPlaylist != null) {
                                { revealedKey = rowKey }
                            } else {
                                null
                            },
                            onAddToPlaylist = {
                                revealedKey = null
                                addToPlaylist?.invoke(track)
                            },
                            onDownload = { model.downloadAt(i) },
                            onCancelDownload = { model.cancelDownloadAt(i) },
                            onDeleteDownloaded = {
                                revealedKey = null
                                model.deleteDownloadedRow(i)
                            },
                        )
                        HorizontalRule()
                    }
                }
            }
        }
    }
}

/**
 * 头部日期文案(复审 P1 歧义消除):
 * - changed 日期 = 今天 → 「今天 · M月d日」(流水线已更新);
 * - changed 是更早 → 「M月d日清单 · 今日生成中」(清晨窗口,当日流水线未完成);
 * - changed 缺席/null → 「暂无清单」。
 * changed 解析失败(格式异常)容错为「暂无清单」——不因服务器时间格式差异崩溃。
 */
internal fun dailyHeaderLabel(changedIso: String?, today: LocalDate = LocalDate.now()): String {
    val datePart = changedIso?.take(10) ?: return "暂无清单"
    val changed = runCatching { LocalDate.parse(datePart) }.getOrNull() ?: return "暂无清单"
    val zh = changed.format(DateTimeFormatter.ofPattern("M月d日"))
    return if (changed == today) "今天 · $zh" else "$zh 清单 · 今日生成中"
}
