package com.mplayer.local.ui.playlist

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.playback.PlaybackUiState
import com.mplayer.local.playback.currentTrackIndexIn
import com.mplayer.local.playback.isCurrentTrack
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.SelectionBar
import com.mplayer.local.ui.components.SelectionBarHeight
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.components.TrackRow
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 歌单详情(设计 §6「列表」二级页):
 * 播放全部(R1:替换队列从第一首播,跟随当前播放模式)、逐条试播、长按滑出 [移出](长按统一 2026-12-08,position 保留空洞);
 * 批量选区(歌单批量 2026-12-07):[选择] 进选区 → 批量移出 / 加入其他歌单(范围 B);
 * 返回定位(R6/R7):进组合首次定位到正播的歌,切歌不跟随;
 * 加歌入口(加歌 2026-12-08):播放全部行右置 [加歌] 弹选歌器(spec R1-R8 修订,空歌单走空态入口)。
 */
@Composable
fun PlaylistDetailScreen(
    playlistId: Long,
    model: PlaylistsViewModel,
    playlistName: String,
    onBack: () -> Unit,
    onPlayTrack: (List<TrackEntity>, Int) -> Unit,
    playback: PlaybackUiState = PlaybackUiState(),
    // ---- 批量选区(歌单批量 2026-12-07):MainActivity 单点下发/上抛 ----
    miniBarVisible: Boolean = false,
    batchWriting: Boolean = false,
    onBatchAddToPlaylist: ((trackIds: List<Long>, onFinished: (Int, Int) -> Unit) -> Unit)? = null,
) {
    val entries by model.entriesWithTracks(playlistId).collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current
    val c = MplayerTheme.colors
    // track 与其 entry 配对后按下标遍历,点播索引与列表严格对齐(终审 M3)
    val rows = entries.mapNotNull { e -> e.track?.let { t -> e to t } }
    val tracks = rows.map { it.second }

    // 返回定位(R6/R7):进组合首次定位到正在播放的歌,之后切歌不跟随;
    // key 必含 tracks——从播放页返回时 currentUri 早已就绪而 entries Flow 首发稍晚,
    // 仅 key currentUri 会在空列表首跑(索引 -1 不定位)且不再重触发 → 定位静默失效(复审 P0);
    // 首个非空列表即终判 located——正播不属本歌单(R7)时不等后续 currentUri 变化,
    // 否则本页点播会触发定位把被点行强滚置顶(终审 M-1)
    val listState = rememberLazyListState()
    var located by remember { mutableStateOf(false) }
    LaunchedEffect(playback.currentUri, tracks) {
        if (located || tracks.isEmpty()) return@LaunchedEffect
        located = true
        val i = currentTrackIndexIn(tracks, playback)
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

    // 长按滑出(长按统一 2026-12-08,R2/R4):pane 级单行展开,键 = 条目 trackId;
    // 收起契约对齐乐库:点展开行收起 / 滚动收起 / 背景点按收起 / 进选区收起
    var revealedKey by remember { mutableStateOf<Long?>(null) }

    // D4:返回键=退选区(详情页无既有 BackHandler,本处晚于 MainActivity:74 注册 → 选区优先,退完才弹路由栈)
    BackHandler(enabled = selectMode) { exitSelection() }

    // 滚动收起:进入滚动状态即收起展开行(状态在 pane 级,滚动不丢、只收;乐库同款)
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) revealedKey = null
    }

    // D5 幽灵修剪:条目被移出/曲目被删后选区自动收缩,n/m 恒真实(技术评审 I3)
    LaunchedEffect(rows) {
        if (selectMode) selectedIds = selectedIds intersect rows.map { it.second.id }.toSet()
    }

    // 加歌弹层(R7 本地托管,A2 豁免理由见 spec §4):pickerTracks=null 不渲染弹层;
    // 每次点入口重拉全库(会话内曲库变动自愈);关闭后 pickerOpen=false,勾选随弹层组合销毁清零(R3)
    var pickerOpen by remember { mutableStateOf(false) }
    var pickerTracks by remember { mutableStateOf<List<TrackEntity>?>(null) }
    val existingIdSet = remember(tracks) { tracks.map { it.id }.toSet() } // R4:已在集合,entries 现成派生零查询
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
                                ) { onPlayTrack(tracks, 0) },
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
                                text = " · ${tracks.size} 首", // R10:可播曲目数,与播放行为一致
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
                    // M4:此处必有行(整行以 rows.isNotEmpty() 为门),[选择] 逻辑原样迁移自标题行
                    TapText(
                        text = if (selectMode) "[全选]" else "[选择]",
                        style = MplayerType.sectionTab,
                        color = c.ink,
                        onClick = {
                            if (!selectMode) {
                                selectMode = true
                                revealedKey = null // R4⑤:进选区收起展开行(乐库 enterSelection 同款)
                            } else if (selectedIds.size == tracks.size) {
                                selectedIds = emptySet() // D6:全选再点=清空
                            } else {
                                selectedIds = tracks.map { it.id }.toSet()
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
                    itemsIndexed(rows) { i, (entry, track) ->
                        // 长按滑出(长按统一 2026-12-08,R2/R6):滑出 [移出] 替代原行尾常驻按钮;
                        // 展开态点行仅收起不试播(R4②);选区态长按由 TrackRow 内置禁用(D2)
                        val revealRow: () -> Unit = { revealedKey = entry.entry.trackId }
                        TrackRow(
                            i,
                            track,
                            onClick = {
                                if (revealedKey == entry.entry.trackId) revealedKey = null else onPlayTrack(tracks, i)
                            },
                            onLongClick = revealRow,
                            revealed = revealedKey == entry.entry.trackId,
                            onDelete = {
                                revealedKey = null
                                model.removeEntryAsync(playlistId, entry.entry.trackId) {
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
                        HorizontalRule()
                    }
                }
            }
        }

        if (selectMode) {
            SelectionBar(
                countText = "已选 ${selectedIds.size}/${tracks.size}", // S6 n/m 锚点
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = "[+ 添加歌曲]",
            style = MplayerType.sectionTab,
            color = c.ink,
        )
    }
}
