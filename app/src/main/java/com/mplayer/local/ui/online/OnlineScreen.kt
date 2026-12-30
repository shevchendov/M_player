package com.mplayer.local.ui.online

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import android.widget.Toast
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.MplayerTextField
import com.mplayer.local.ui.components.RevealAction
import com.mplayer.local.ui.components.RevealableRow
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 在线 Tab 内容区(v0.5.0 Subsonic,零设置 §八):
 * - 单一内置音源,无源选择条;未配置 → 空态「服务器未配置 [去设置]」;
 * - **内容先行**(修订 2026-12-30,三轮评审通过):进 Tab 自动加载全库(20 首/页,加载更多按需),
 *   列表直出点播;搜索框保留——输入+点[搜索]出搜索结果,清空自动回全库;
 * - 长按滑出 [+歌单](修订 3:在线曲唯一长按产物;T5 混排原语承接,
 *   写入由 MainActivity 托管分流);已下载行同面板追加「删除」;收起契约对齐乐库
 *   (展开行点按收起/滚动收起/背景点按收起);
 * - 行尾下载(2026-12-30,参考旧版):多态按钮 ⬇ 发起 → 在途百分比(点按=取消,S1)
 *   → 已下载 ✓ 弱化;完成/失败/删除结果走系统 toast;
 * - 错误一行可行动(修订 1):服务器不可达/账号过期分类文案;浏览模式失败附 [重试];
 * - 空库态明示流量参考值(修订 2):128k 转码 ≈ 58MB/小时。
 */
@Composable
fun OnlinePane(
    model: OnlineViewModel,
    onOpenSettings: () -> Unit = {},
    // null(默认)= 长按不启用(滑出层零出现),对齐 LibraryScreen.onAddToPlaylist 范式
    onAddToPlaylist: ((SourceTrack) -> Unit)? = null,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val c = MplayerTheme.colors

    // 单次提示(下载完成/失败/删除结果):消费即清,防旋转重放(MainActivity 同款范式)
    val toastContext = LocalContext.current
    LaunchedEffect(state.toast) {
        state.toast?.let {
            Toast.makeText(toastContext, it, Toast.LENGTH_SHORT).show()
            model.consumeToast()
        }
    }

    // 长按滑出 pane 级单行展开(乐库/歌单详情同范式):键与 LazyColumn item key 同源,
    // 对重复曲目免疫;收起契约 = 点展开行收起(不播放)/滚动收起/背景点按收起
    var revealedKey by remember { mutableStateOf<String?>(null) }
    // 结果集替换(新搜索/loadMore)即清展开态,防跨搜索同下标同 trackId 键撞上自动展开(终审 P2-1)
    LaunchedEffect(state.results) {
        revealedKey = null
    }
    val listState = rememberLazyListState()
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) revealedKey = null
    }

    Column(
        Modifier
            .fillMaxSize()
            // 背景点按收起(R4④ 同款):行内点按被子行先行消费,只有空白点按落到这里
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { revealedKey = null },
    ) {
        if (!model.configured) {
            // 空态:服务器未配置 [去设置]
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
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MplayerTextField(
                    value = state.query,
                    onValueChange = model::setQuery,
                    placeholder = {
                        Text(text = "搜索在线音乐", style = MplayerType.sectionTab, color = c.inkDim)
                    },
                    modifier = Modifier.weight(1f),
                )
                TapText(
                    text = "[搜索]",
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    enabled = !state.searching, // 搜索中置灰(VM 并发守卫的双保险)
                    onClick = model::search,
                )
            }
            HorizontalRule()

            // 错误一行(加载失败/搜索失败,null 不占位);浏览模式失败附 [重试](评审修订 A:
            // 自动加载场景失败必须可自救);搜索失败重试 = 重新点 [搜索],语义更准
            state.errorMessage?.let { error ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(text = error, style = MplayerType.sectionTab, color = c.ink)
                    if (state.browsing) {
                        TapText(
                            text = "[重试]",
                            style = MplayerType.sectionTab,
                            color = c.ink,
                            enabled = !state.searching,
                            onClick = model::browse,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }

            if (state.results.isEmpty()) {
                when {
                    state.searching -> PaneMessage(if (state.browsing) "[加载中…]" else "[搜索中…]")
                    state.browsing ->
                        // 空库态(修订 B):可行动文案 + 流量参考值知情(修订 C,列表态不常驻)
                        PaneMessage("曲库还是空的,请联系库主", sub = "流量播放约 58MB/小时(128k 转码)")
                    else -> PaneMessage("暂无结果")
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = BottomListPadding),
                ) {
                    // key = 行下标 + trackId:稳定且对重复曲目免疫(同键重复曲下行不撞 key)
                    itemsIndexed(state.results, key = { i, track -> "s$i:${track.trackId}" }) { i, track ->
                        val rowKey = "s$i:${track.trackId}"
                        // 具名局部值收口可空回调(Kotlin 智能转换限制):null = 长按不启用(纯点按行)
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
                    if (state.canLoadMore) {
                        item(key = "load_more") {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                TapText(
                                    text = "[加载更多]",
                                    style = MplayerType.sectionTab,
                                    color = c.ink,
                                    enabled = !state.searching,
                                    onClick = model::loadMore,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 在线曲目行(TrackRow 风格纯文字):序号 + 标题/艺术家 + 行尾下载多态按钮;
 * 点按 = 整页入队起播;[onLongClick] 非 null → 长按滑出 [+歌单](已下载行追加「删除」);
 * null(默认)→ 原纯点按行,零行为变化。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OnlineTrackRow(
    index: Int,
    track: SourceTrack,
    revealed: Boolean,
    downloadUi: DownloadUi?,
    downloaded: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onAddToPlaylist: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteDownloaded: () -> Unit,
) {
    val revealActions = buildList {
        add(RevealAction("+歌单", onAddToPlaylist))
        if (downloaded) add(RevealAction("删除", onDeleteDownloaded))
    }
    if (onLongClick == null) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OnlineTrackRowContent(index, track)
            DownloadAction(downloadUi, downloaded, onDownload, onCancelDownload)
        }
    } else {
        RevealableRow(revealed = revealed, actions = revealActions) {
            Row(
                Modifier
                    .weight(1f)
                    .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OnlineTrackRowContent(index, track)
                DownloadAction(downloadUi, downloaded, onDownload, onCancelDownload)
            }
        }
    }
}

/**
 * 行尾下载多态按钮(旧版范式,TapText 自带 48dp 热区保行高稳定):
 * 在途 → 百分比(总量未知占位 [··]),点按 = 取消(S1);已下载 → ✓ 弱化静态;
 * 默认 → [↓] 发起(S2 原音质)。
 */
@Composable
private fun DownloadAction(
    downloadUi: DownloadUi?,
    downloaded: Boolean,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
) {
    val c = MplayerTheme.colors
    when {
        downloadUi != null -> TapText(
            text = if (downloadUi.percent < 0) "[··]" else "[${downloadUi.percent}%]",
            style = MplayerType.trackMeta,
            color = c.ink,
            onClick = onCancelDownload,
        )
        downloaded -> Text(
            text = "✓",
            style = MplayerType.trackMeta,
            color = c.inkDim,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        else -> TapText(
            text = "[↓]",
            style = MplayerType.trackMeta,
            color = c.ink,
            onClick = onDownload,
        )
    }
}

/** 行内容主体(序号 + 标题/艺术家),普通/长按两形态复用;RowScope 内调用。 */
@Composable
private fun RowScope.OnlineTrackRowContent(index: Int, track: SourceTrack) {
    val c = MplayerTheme.colors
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
}

@Composable
private fun PaneMessage(message: String, sub: String? = null) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = message, style = MplayerType.sectionTab, color = MplayerTheme.colors.inkDim)
            if (sub != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = sub,
                    style = MplayerType.trackMeta,
                    color = MplayerTheme.colors.inkDim,
                )
            }
        }
    }
}
