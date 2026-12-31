package com.mplayer.local.ui.playlist

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.RowScope
import com.mplayer.local.data.db.PlaylistOnlineEntryEntity
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.data.subsonic.SubsonicIds
import com.mplayer.local.playback.PlayEntry
import com.mplayer.local.playback.PlaybackUiState
import com.mplayer.local.playback.currentTrackIndexIn
import com.mplayer.local.playback.isCurrentTrack
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.RevealAction
import com.mplayer.local.ui.components.RevealableRow
import com.mplayer.local.ui.components.SelectionBar
import com.mplayer.local.ui.components.SelectionBarHeight
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.components.TrackRow
import com.mplayer.local.ui.components.formatTime
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 歌单详情(设计 §6「列表」二级页):
 * 播放全部(R1:替换队列从第一首播,跟随当前播放模式)、逐条试播、长按滑出 [移出](长按统一 2026-12-08,position 保留空洞);
 * 批量选区(歌单批量 2026-12-07):[选择] 进选区 → 批量移出 / 加入其他歌单(范围 B);
 * 返回定位(R6/R7):进组合首次定位到正播的歌,切歌不跟随;
 * 加歌入口(加歌 2026-12-08):播放全部行右置 [加歌] 弹选歌器(spec R1-R8 修订,空歌单走空态入口)。
 * v0.5.0 修订 3/5:本地/在线混排 —— 在线行展示加歌时快照元数据 + 「[在线] 」前缀,
 * 点播/播放全部走 onPlayEntries 混排通道;长按 [移出] 同款;批量选区仍限本地行(在线行不参与)。
 */
@Composable
fun PlaylistDetailScreen(
    playlistId: Long,
    model: PlaylistsViewModel,
    playlistName: String,
    onBack: () -> Unit,
    onPlayEntries: (List<PlayEntry>, Int) -> Unit,
    playback: PlaybackUiState = PlaybackUiState(),
    // ---- 批量选区(歌单批量 2026-12-07):MainActivity 单点下发/上抛 ----
    miniBarVisible: Boolean = false,
    batchWriting: Boolean = false,
    onBatchAddToPlaylist: ((trackIds: List<Long>, onFinished: (Int, Int) -> Unit) -> Unit)? = null,
) {
    val rows by model.detailRows(playlistId).collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current
    val c = MplayerTheme.colors
    // 选区/批量/加歌器所需的本地 TrackEntity 列表(修订 3:批量限本地);
    // 行本身按混排序渲染,本地 tracks 仅是「可批量操作子集」,顺序不承担展示职责
    val localTracks = rows.mapNotNull { it.local?.track }
    val playEntriesList = rows.mapNotNull { it.toPlayEntry() }

    // 返回定位(R6/R7):进组合首次定位到正在播放的歌,之后切歌不跟随;
    // key 必含 rows——从播放页返回时 playback 早已就绪而 rows Flow 首发稍晚,
    // 仅 key currentUri 会在空列表首跑(索引 -1 不定位)且不再重触发 → 定位静默失效(复审 P0);
    // 首个非空列表即终判 located——正播不属本歌单(R7)时不等后续变化;
    // 匹配:本地行按 sourceUri 精确相等(既有),在线行按 currentMediaId == sub:<songId>
    val listState = rememberLazyListState()
    var located by remember { mutableStateOf(false) }
    LaunchedEffect(playback.currentUri, playback.currentMediaId, rows) {
        if (located || rows.isEmpty()) return@LaunchedEffect
        located = true
        val i = rows.indexOfFirst { r ->
            when {
                r.local?.track != null -> playback.isCurrentTrack(r.local.track.sourceUri)
                r.online != null -> playback.currentMediaId == SubsonicIds.mediaId(r.online.songId)
                else -> false
            }
        }
        if (i >= 0) {
            listState.scrollToItem(i)
        }
    }

    // 选区状态(remember 非 saveable:离页组合销毁归零;旋转丢选区与乐库同款取舍 M5)
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
    // [移出] 写入态(本地);[加入其他歌单] 的写入态是 MainActivity 下发的 batchWriting
    var removing by remember { mutableStateOf(false) }
    fun exitSelection() {
        selectMode = false
        selectedIds = emptySet()
    }
    fun toggleSelect(id: Long) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    // 长按滑出(长按统一 2026-12-08,R2/R4):pane 级单行展开,键 = 行独立键
    // (本地 "L:<trackId>" / 在线 "O:<songId>",两表键空间不同源,防撞号);混排行 revealKey 帮手
    // 收起契约对齐乐库:点展开行收起 / 滚动收起 / 背景点按收起 / 进选区收起
    var revealedKey by remember { mutableStateOf<String?>(null) }
    fun revealKeyOf(row: PlaylistDetailRow): String = when {
        row.local != null -> "L:${row.local.entry.trackId}"
        else -> "O:${row.online?.songId}"
    }

    // D4:返回键=退选区(详情页无既有 BackHandler,本处晚于 MainActivity:74 注册 → 选区优先,退完才弹路由栈)
    BackHandler(enabled = selectMode) { exitSelection() }

    // 滚动收起:进入滚动状态即收起展开行(状态在 pane 级,滚动不丢、只收;乐库同款)
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) revealedKey = null
    }

    // D5 幽灵修剪:条目被移出/曲目被删后选区自动收缩,n/m 恒真实(技术评审 I3);
    // 在线行不参与选区(修订 3 边界),修剪只看本地行 id
    LaunchedEffect(rows) {
        if (selectMode) selectedIds = selectedIds intersect rows.mapNotNull { it.local?.track?.id }.toSet()
    }

    // 加歌弹层(R7 本地托管,A2 豁免理由见 spec §4):pickerTracks=null 不渲染弹层;
    // 每次点入口重拉全库(会话内曲库变动自愈);关闭后 pickerOpen=false,勾选随弹层组合销毁清零(R3)
    var pickerOpen by remember { mutableStateOf(false) }
    var pickerTracks by remember { mutableStateOf<List<TrackEntity>?>(null) }
    val existingIdSet = remember(localTracks) { localTracks.map { it.id }.toSet() } // R4:已在集合,本地行现成派生零查询
    val openPicker: () -> Unit = {
        pickerOpen = true
        model.libraryTracksAsync { pickerTracks = it }
    }

    Box(
        Modifier
            .fillMaxSize()
            // 背景点按收起(R4④):行内点按被子行先行消费,只有空白点按落到这里(乐库同款)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { revealedKey = null },
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TapText(
                    text = "←",
                    style = MplayerType.screenTitle,
                    color = c.ink,
                    onClick = onBack,
                )
                Text(
                    text = playlistName,
                    style = MplayerType.screenTitle,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                    // M4:两元素头部防窄屏溢出(播放全部改版 2026-12-08,[选择] 迁至播放全部行)
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HorizontalRule()

            // 播放全部行(R1/R3/R9/R10):整行左段可点=替换队列从第一首播,零播放层新代码;
            // 选区态隐藏播放段仅留 [全选](R2,S1 同款:选区的心智是整理,不是播放);空歌单整行不渲染(R3)
            if (rows.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!selectMode) {
                        // R9:整行左段大热区([▶]+文字+N 首同热区);indication=null 对齐全页静默风格;
                        // defaultMinSize 补垂直热区,与 TapText 48dp 等高消行内上下死区(终审 m-1)
                        Row(
                            Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onPlayEntries(playEntriesList, 0) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(text = "▶", style = MplayerType.screenTitle, color = c.ink)
                            Text(
                                text = " 播放全部",
                                style = MplayerType.trackTitle,
                                color = c.ink,
                                maxLines = 1,
                            )
                            Text(
                                text = " · ${playEntriesList.size} 首", // R10:可播曲目数(混排),与播放行为一致
                                style = MplayerType.sectionTab,
                                color = c.inkDim,
                            )
                        }
                    } else {
                        // R2:选区态左侧留白,仅右键 [全选]
                        Spacer(Modifier.weight(1f))
                    }
                    // R1(2026-12-08 真机反馈修订):[加歌] 常驻播放全部行右置——原尾行方案在长歌单埋底,
                    // 顶部零滚动;选区态隐藏(R1),与 [全选] 不同屏。宽度余量 3 倍(左段 539px/右缘 998px)
                    if (!selectMode) {
                        TapText(
                            text = "[加歌]",
                            style = MplayerType.sectionTab,
                            color = c.ink,
                            onClick = openPicker,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                    }
                    // M4:此处必有行(整行以 rows.isNotEmpty() 为门),[选择] 逻辑原样迁移自标题行;
                    // 全选锚点 = 本地行(修订 3:在线行不参与批量选区)
                    TapText(
                        text = if (selectMode) "[全选]" else "[选择]",
                        style = MplayerType.sectionTab,
                        color = c.ink,
                        onClick = {
                            if (!selectMode) {
                                selectMode = true
                                revealedKey = null // R4⑤:进选区收起展开行(乐库 enterSelection 同款)
                            } else if (selectedIds.size == localTracks.size) {
                                selectedIds = emptySet() // D6:全选再点=清空
                            } else {
                                selectedIds = localTracks.map { it.id }.toSet()
                            }
                        },
                    )
                }
                HorizontalRule()
            }

            if (rows.isEmpty()) {
                // 空歌单(R1):文案 + 加歌入口(空态唯一动作);无选区态,无需 if
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(text = "歌单为空", style = MplayerType.sectionTab, color = c.inkDim)
                    AddSongsEntry(onClick = openPicker)
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f),
                    state = listState, // R6:返回定位滚动目标(头行在 LazyColumn 外,I4:索引=行索引无偏移)
                    // 详情页有迷你条悬浮:底部留白统一引用共享常量;选区态增高防末行被操作栏遮挡(I2)
                    contentPadding = PaddingValues(
                        bottom = if (selectMode) BottomListPadding + SelectionBarHeight + 16.dp else BottomListPadding,
                    ),
                ) {
                    itemsIndexed(rows) { i, row ->
                        val rowKey = revealKeyOf(row)
                        val local = row.local
                        val online = row.online
                        if (local?.track != null) {
                            // 本地行:原样 TrackRow(选区/长按滑出全保留)
                            val track = local.track
                            TrackRow(
                                i,
                                track,
                                onClick = {
                                    if (revealedKey == rowKey) revealedKey = null else onPlayEntries(playEntriesList, i)
                                },
                                onLongClick = { revealedKey = rowKey },
                                revealed = revealedKey == rowKey,
                                onDelete = {
                                    revealedKey = null
                                    model.removeEntryAsync(playlistId, local.entry.trackId) {
                                        Toast.makeText(context, "已移出", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                deleteLabel = "移出",
                                isCurrent = playback.isCurrentTrack(track.sourceUri),
                                currentPaused = !playback.isPlaying,
                                selectMode = selectMode,
                                selected = track.id in selectedIds,
                                onToggleSelect = { toggleSelect(track.id) },
                            )
                        } else if (online != null) {
                            // 在线行(v0.5.0 修订 3):快照元数据 + [在线] 前缀;点播走混排通道;
                            // 长按滑出 [移出] 同款;批量选区不参与(点行在选区态 no-op)
                            OnlineEntryRow(
                                i,
                                online,
                                isCurrent = playback.currentMediaId == SubsonicIds.mediaId(online.songId),
                                currentPaused = !playback.isPlaying,
                                selectMode = selectMode,
                                revealed = revealedKey == rowKey,
                                onClick = {
                                    if (revealedKey == rowKey) revealedKey = null else onPlayEntries(playEntriesList, i)
                                },
                                onLongClick = { revealedKey = rowKey },
                                onRemove = {
                                    revealedKey = null
                                    model.removeOnlineEntryAsync(playlistId, online.songId) {
                                        Toast.makeText(context, "已移出", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            )
                        }
                        HorizontalRule()
                    }
                }
            }
        }

        if (selectMode) {
            SelectionBar(
                countText = "已选 ${selectedIds.size}/${localTracks.size}", // S6 n/m 锚点(批量限本地)
                miniBarVisible = miniBarVisible,
                onCancel = { exitSelection() },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                TapText(
                    text = if (batchWriting) "[写入中…]" else "[加入其他歌单]",
                    enabled = !batchWriting && selectedIds.isNotEmpty(),
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    onClick = {
                        // B 规则(用户拍板):加入其他歌单后清空勾选但**不退选区**——可无缝续接移出/再选;
                        // 该语义即本调用点的 onFinished 闭包,与乐库「退选区」的差异全在此(评审 C2)
                        onBatchAddToPlaylist?.invoke(selectedIds.toList()) { _, _ -> selectedIds = emptySet() }
                    },
                )
                Spacer(Modifier.width(12.dp))
                TapText(
                    text = if (removing) "[写入中…]" else "[移出]",
                    enabled = !removing && selectedIds.isNotEmpty(),
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    onClick = {
                        removing = true
                        val count = selectedIds.size // 先捕获:exitSelection 会清空
                        model.removeTracksAsync(playlistId, selectedIds.toList()) {
                            removing = false
                            Toast.makeText(context, "已移出 $count 首", Toast.LENGTH_SHORT).show()
                            exitSelection()
                        }
                    },
                )
            }
        }

        // 加歌弹层(R5 关层即写):pickerTracks 未就绪不渲染(R7);提具名局部值规避智能转换限制
        if (pickerOpen) {
            val pt = pickerTracks
            if (pt != null) {
                TrackPickerSheet(
                    tracks = pt,
                    existingIds = existingIdSet,
                    onConfirm = { ids ->
                        pickerOpen = false
                        model.addTracksAsync(playlistId, ids) { added, existed ->
                            val msg = if (existed > 0) "已加 $added 首，$existed 首已在歌单" else "已加 $added 首"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onDismiss = { pickerOpen = false },
                )
            }
        }
    }
}

/**
 * 加歌入口行(R1,2026-12-08 修订):仅空歌单空态使用(非空歌单入口在播放全部行右置 [加歌]);
 * 直角文本键,黑白灰铁律;indication=null 对齐全页静默风格,整行热区。
 */
@Composable
private fun AddSongsEntry(onClick: () -> Unit) {
    val c = MplayerTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            // vertical 14dp(2026-12-31 触控整改):热区 ≈49dp 达 48dp 移动端标准(原 12dp ≈45dp 临界)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = "[+ 添加歌曲]",
            style = MplayerType.sectionTab,
            color = c.ink,
        )
    }
}

/**
 * 歌单在线行(v0.5.0 修订 3/5):元数据取加歌时快照(零网络),标题带「[在线] 」前缀
 * (QueueScreen 同款装饰);点播走混排通道,长按滑出 [移出](手势/视觉对齐 TrackRow 长按分支);
 * 选区态死行(D2:两套范式不打架;修订 3 批量限本地)——点行 no-op、无长按、无勾选框。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OnlineEntryRow(
    index: Int,
    entry: PlaylistOnlineEntryEntity,
    isCurrent: Boolean,
    currentPaused: Boolean,
    selectMode: Boolean,
    revealed: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = MplayerTheme.colors
    val rowClick: () -> Unit = if (selectMode) ({}) else onClick
    val rowLongClick: (() -> Unit)? = if (selectMode) null else onLongClick

    // 行内容(局部扩展函数:weight 是 RowScope 扩展,非 receiver 函数解析不到)
    @Composable
    fun RowScope.Content() {
        // 序号/播放指示符列 + 标题/艺术家 + 时长(视觉对齐 TrackRow.TrackRowContent)
        Text(
            if (isCurrent) (if (currentPaused) "‖" else "▶\uFE0E") else "%02d".format(index + 1),
            style = MplayerType.trackMeta,
            color = if (isCurrent) c.ink else c.inkDim,
            maxLines = 1,
            modifier = Modifier.width(28.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = "[在线] ${entry.title}",
                style = if (isCurrent) MplayerType.trackTitle.copy(fontWeight = FontWeight.Bold) else MplayerType.trackTitle,
                color = c.ink,
                maxLines = 1,
            )
            Text(entry.artist ?: "—", style = MplayerType.trackMeta, color = c.inkDim, maxLines = 1)
        }
        Text(formatTime(entry.durationMs), style = MplayerType.time, color = c.inkDim)
    }

    if (selectMode) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = rowClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Content()
        }
    } else {
        RevealableRow(revealed = revealed, actions = listOf(RevealAction("移出", onRemove))) {
            Row(
                Modifier
                    .weight(1f)
                    .combinedClickable(onClick = rowClick, onLongClick = rowLongClick)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Content()
            }
        }
    }
}
