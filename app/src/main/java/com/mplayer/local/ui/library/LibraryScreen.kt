package com.mplayer.local.ui.library

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mplayer.local.ServiceLocator
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.data.db.PlaylistWithCount
import com.mplayer.local.data.scanner.LibraryRepository
import com.mplayer.local.data.scanner.SongDeleter
import com.mplayer.local.data.scanner.SongDeleteOutcome
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.data.subsonic.SubsonicRepository
import com.mplayer.local.playback.PlaybackUiState
import com.mplayer.local.playback.currentTrackIndexIn
import com.mplayer.local.playback.isCurrentTrack
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.SelectionBar
import com.mplayer.local.ui.components.SelectionBarHeight
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.components.MplayerTextField
import com.mplayer.local.ui.components.TrackRow
import com.mplayer.local.ui.online.OnlinePane
import com.mplayer.local.ui.online.DailyPane
import com.mplayer.local.ui.online.DailyViewModel
import com.mplayer.local.ui.online.OnlineViewModel
import com.mplayer.local.ui.playlist.PlaylistPickerSheet
import com.mplayer.local.ui.playlist.PlaylistsScreen
import com.mplayer.local.ui.playlist.PlaylistsViewModel
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun audioPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

private fun notificationPermission(): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null

private fun hasAudioPermissions(context: android.content.Context): Boolean =
    audioPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

private fun hasNotificationPermission(context: android.content.Context): Boolean =
    notificationPermission()?.let {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    } ?: true

/** 顶栏 Tab(M2 全部启用;M3 Task 8「在线」接线启用)。 */
private data class LibraryTab(val label: String, val mode: Mode?, val enabled: Boolean)

/** 「每日推荐」Tab 下标(2026-12-31 v0.8.0:第 1 位 + 默认落它,三轮评审定稿)。 */
private const val TAB_DAILY = 0

/** 「歌单」Tab 下标(TABS 中的固定位置;渲染 PlaylistsPane)。 */
private const val TAB_PLAYLISTS = 2

/** 「乐库」Tab 下标(2026-12-31 改版:原「在线」改名「乐库」,渲染 OnlinePane = 服务器全量列表)。 */
private const val TAB_ONLINE = 3

private val TABS = listOf(
    // 「每日推荐」(2026-12-31 v0.8.0):服务器歌单「每日推荐」= 当天 30 首,app 哑终端(算法全在服务器)。
    LibraryTab("每日推荐", null, true),
    // 「本地音乐」(2026-12-31 改版,原「乐库」改名):本地 MediaStore 音频 + 服务器已下载
    // (下载落盘 Music/M_PLAYER → MediaStore → 扫描自动入库,两类来源天然同列)。
    LibraryTab("本地音乐", Mode.Flat, true),
    LibraryTab("歌单", null, true), // 2026-12-07:「列表」改名「歌单」
    // 「乐库」(2026-12-31 改版,原「在线」改名):服务器曲库全量列表。
    LibraryTab("乐库", null, true),
    // 歌手/专辑/文件夹三 Tab 2026-12-31 应用户要求隐藏(移出 TABS ≠ 删除:
    // Mode.Grouped/GroupBy 与二级页代码全保留,恢复 = 此处加回一行 + 下标常量顺延)。
)

private fun modeForTab(index: Int): Mode = TABS[index].mode ?: Mode.Flat

/**
 * 已下载副本识别(2026-12-31 改版):服务器下载落盘 Music/M_PLAYER(TrackDownloader.RELATIVE_DIR),
 * 经 MediaStore 扫描入库后以绝对路径识别。UI 层判断不动数据层——
 * 架构评审:SourceTag.DOWNLOADED 语义化(扫描按路径打标+对账适配)留作演进,调用点届时零改动。
 * 带尾斜杠匹配,Music/M_PLAYER2 等相邻目录不误伤;dataPath 缺席(理论上不发生)容错为 false。
 */
private val TrackEntity.isDownloadedCopy: Boolean
    get() = dataPath?.contains("/Music/M_PLAYER/") == true

/** 曲库主页(设计草图①;M2 三视图 + 搜索,spec F1)。迷你条已上移 MainActivity(全局覆盖)。 */
@Composable
fun LibraryScreen(
    onPlayTrack: (List<TrackEntity>, Int) -> Unit = { _, _ -> },
    onOpenPlaylist: (Long) -> Unit = {},
    playlistsModel: PlaylistsViewModel? = null,
    onOpenSettings: () -> Unit = {},
    onPlaySource: (List<SourceTrack>, Int) -> Unit = { _, _ -> },
    // 在线曲长按 [+歌单](v0.5.0 修订 3,T6):null(默认)= 不启用,零变化
    onAddOnlineToPlaylist: ((SourceTrack) -> Unit)? = null,
    playback: PlaybackUiState = PlaybackUiState(),
    // 「+歌单」入口(添加到歌单 2026-12-07):null(默认)= 滑出区仅删除,零变化
    onAddToPlaylist: ((TrackEntity) -> Unit)? = null,
    // ---- 批量选区(歌单批量 2026-12-07):MainActivity 单点下发/上抛 ----
    miniBarVisible: Boolean = false,
    batchWriting: Boolean = false,
    onBatchAddToPlaylist: ((trackIds: List<Long>, onFinished: (Int, Int) -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current
    val model: LibraryViewModel = viewModel(initializer = {
        val appContext = context.applicationContext
        LibraryViewModel(
            queries = ServiceLocator.database(appContext).trackDao(),
            refresh = {
                LibraryRepository(ServiceLocator.database(appContext).trackDao())
                    .refreshLibrary(appContext)
            },
        )
    })
    // 每日推荐 Tab VM(2026-12-31 v0.8.0):单请求拉服务器歌单「每日推荐」,下载通道同款注入
    val dailyModel: DailyViewModel = viewModel(initializer = {
        val appContext = context.applicationContext
        val downloader = ServiceLocator.trackDownloader(appContext)
        DailyViewModel(
            fetchDaily = {
                ServiceLocator.subsonicRepository(appContext).dailyRecommend()
            },
            playSource = onPlaySource,
            downloadFn = { track ->
                val repo = ServiceLocator.subsonicRepository(appContext)
                downloader.download(track.trackId, track, repo.streamUrlOriginal(track.trackId))
            },
            snapshotFn = downloader::snapshot,
            downloadedKeysFn = downloader::downloadedKeys,
            cancelDownloadFn = downloader::cancel,
            deleteDownloadedFn = downloader::deleteDownloaded,
        )
    })
    // 在线 Tab VM(v0.5.0 Subsonic):搜索/浏览走 ServiceLocator 单例,播放入队经 onPlaySource
    // 下载注入(2026-12-30 F1):引擎串行队列,原音质直链 maxBitRate=0(S2 用户拍板)
    val onlineModel: OnlineViewModel = viewModel(initializer = {
        val appContext = context.applicationContext
        val downloader = ServiceLocator.trackDownloader(appContext)
        OnlineViewModel(
            // 全库浏览(2026-12-31 单批拉取:VM 内循环拉到空页;SubsonicRepository.BROWSE_PAGE_SIZE=500)
            browsePage = { page ->
                val size = SubsonicRepository.BROWSE_PAGE_SIZE
                ServiceLocator.subsonicRepository(appContext).browseAllSongs(size, page * size)
            },
            playSource = onPlaySource,
            downloadFn = { track ->
                val repo = ServiceLocator.subsonicRepository(appContext)
                downloader.download(track.trackId, track, repo.streamUrlOriginal(track.trackId))
            },
            snapshotFn = downloader::snapshot,
            downloadedKeysFn = downloader::downloadedKeys,
            cancelDownloadFn = downloader::cancel,
            deleteDownloadedFn = downloader::deleteDownloaded,
        )
    })
    val state by model.state.collectAsStateWithLifecycle()
    val mode by model.mode.collectAsStateWithLifecycle()
    val nav by model.nav.collectAsStateWithLifecycle()

    // ---- 乐库歌单筛选(2026-12-07) ----
    // playlistsModel 未接线(预览/测试)时以空流兜底;null=Room 尚未发射(哨兵,D5 防旋转首帧误清)
    val playlists2State by (playlistsModel?.playlistsWithCount ?: emptyFlow<List<PlaylistWithCount>>())
        .collectAsStateWithLifecycle(initialValue = null)
    val playlists2 = playlists2State ?: emptyList()
    // D5:筛选中的歌单被删 → 自动清除(R4;判定须在 playlists 流发射后——null(未发射)不清,
    // 否则旋转重建首帧 playlists 尚未回放即误判「歌单已删」清掉筛选,违反 R3)
    LaunchedEffect(playlists2State, nav.filterPlaylistId) {
        val fid = nav.filterPlaylistId
        val loaded = playlists2State
        if (fid != null && loaded != null && loaded.none { it.playlist.id == fid }) {
            model.clearPlaylistFilter()
        }
    }
    var showFilterSheet by remember { mutableStateOf(false) } // 弹层瞬态,旋转关层对齐单曲先例(M2 备注)
    // 搜索态筛选过滤集(R2/D3):与 Flat 分支同款 if/else 稳定结构(禁 ?.let 内条件 collectAsState);
    // null=未挂筛选或 Room 未发射 → 不过滤(未发射帧显全量,下一帧校正,防闪空)
    val searchFid = nav.filterPlaylistId
    val searchFilterIds = if (searchFid != null && playlistsModel != null) {
        playlistsModel.trackIdsIn(searchFid)
            .collectAsStateWithLifecycle(initialValue = null).value
    } else {
        null
    }

    val audio = remember { audioPermissions() }
    val audioLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result -> model.onPermissionResult(granted = result.values.all { it }) }

    // 通知权限独立申请、独立处理:拒绝只影响通知显示,不门控曲库(设计 Task 9 意图)
    val notifyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) {
        // 音频权限门控曲库;通知权限仅提示一次,结果忽略
        if (hasAudioPermissions(context)) {
            model.onPermissionResult(granted = true)
        } else {
            audioLauncher.launch(audio)
        }
        if (!hasNotificationPermission(context)) {
            notificationPermission()?.let { notifyLauncher.launch(it) }
        }
    }

    val c = MplayerTheme.colors
    // 库内子级页(搜索/分组二级)优先吃掉系统返回键,不退出应用(终审 I3)
    BackHandler(enabled = nav.subLevelActive) {
        when {
            nav.showSearch -> {
                model.closeSearch()
                model.setMode(modeForTab(nav.selectedTab))
            }

            else -> model.closeGroup()
        }
    }
    Box(Modifier.fillMaxSize().background(c.paper)) {
        Column(Modifier.fillMaxSize()) {
            // 顶栏:M_PLAYER(极客风,设计草图①)。搜索/设置图标 2026-12-31 应用户要求隐藏——
            // SearchPane 渲染分支与 onOpenSettings 链路全保留,恢复 = 此处加回 TapText;
            // 设置页现为纯展示(关于/说明,零可操作项),乐库 Tab 有独立搜索框不受影响。
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "M_PLAYER",
                    style = MplayerType.screenTitle,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
            }
            HorizontalRule()

            if (nav.showSearch) {
                SearchPane(
                    onQueryChange = { model.search(it) },
                    onClose = {
                        model.closeSearch()
                        model.setMode(modeForTab(nav.selectedTab))
                    },
                    state = state,
                    onPlayTrack = onPlayTrack,
                    onSongFileDeleted = model::onSongFileDeleted,
                    playback = playback,
                    onAddToPlaylist = onAddToPlaylist,
                    miniBarVisible = miniBarVisible,
                    batchWriting = batchWriting,
                    onBatchAddToPlaylist = onBatchAddToPlaylist,
                    // C1:搜索态筛选已挂 → 头行指示键,防隐形过滤陷阱(R8 修正)
                    filterHeader = nav.filterPlaylistId?.let { fid ->
                        {
                            val pm = playlistsModel
                            if (playlists2.isNotEmpty() && pm != null) {
                                FilterActiveKey(
                                    filterId = fid,
                                    playlists = playlists2,
                                    onOpenSheet = { showFilterSheet = true },
                                    onClear = { model.clearPlaylistFilter() },
                                )
                            }
                        }
                    },
                    // R2/D3:搜索 ∩ 歌单(null = 未挂筛选或未发射 → 不过滤)
                    filterTrackIds = searchFilterIds,
                )
            } else {
            // Tab 行(下划线式选中态,设计 §6);横向可滚动防窄屏/大字体溢出(终审 M9)
            // 2026-12-31 触控整改(三轮评审定版):裸 Text(热区仅 ~20dp)→ TapText(48dp 保底)+
            // 17sp 大字号+激活态加粗(激活/非激活双样式分支,局部 copy 不动全局 sectionTab)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    TABS.forEachIndexed { i, tab ->
                        val active = i == nav.selectedTab
                        val tabStyle = if (active) MplayerType.sectionTab.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        else MplayerType.sectionTab.copy(fontSize = 17.sp)
                        TapText(
                            text = if (active) "[${tab.label}]" else tab.label,
                            style = tabStyle,
                            color = if (active) c.ink else c.inkDim,
                            enabled = tab.enabled,
                            onClick = {
                                model.setTab(i)
                                model.setMode(modeForTab(i))
                            },
                            modifier = Modifier.padding(end = 16.dp),
                        )
                    }
                }
                HorizontalRule()

                if (nav.selectedTab == TAB_DAILY) {
                    // 「每日推荐」Tab(2026-12-31 v0.8.0):服务器歌单「每日推荐」= 当天 30 首
                    // 进 Tab 自动刷新(2027-01-02 修):VM 存活期不重拉导致跨天旧清单——
                    // refresh 内 loadingNow 防重入,失败保留旧清单仅加错误条
                    LaunchedEffect(Unit) { dailyModel.refresh() }
                    DailyPane(
                        model = dailyModel,
                        onOpenSettings = onOpenSettings,
                        onAddToPlaylist = { onAddOnlineToPlaylist?.invoke(it) },
                    )
                } else if (nav.selectedTab == TAB_PLAYLISTS) {
                    // 「列表」Tab:播放列表管理(spec F2)
                    if (playlistsModel != null) {
                        PlaylistsScreen(model = playlistsModel, onOpenPlaylist = onOpenPlaylist)
                    } else {
                        PaneMessage("暂无歌单")
                    }
                } else if (nav.selectedTab == TAB_ONLINE) {
                    // 「在线」Tab(v0.5.0 Subsonic):搜索/点播/长按加歌单(顶部 Tab 行保留)
                    OnlinePane(
                        model = onlineModel,
                        onOpenSettings = onOpenSettings,
                        onAddToPlaylist = { onAddOnlineToPlaylist?.invoke(it) },
                    )
                } else {
                    when (val s = state) {
                        // 权限/错误/加载态必须先于 Ready 渲染(终审 C1:拒绝后不能伪装成空库)
                        is LibraryUiState.PermissionDenied -> PermissionDeniedPane(
                            onGrant = { audioLauncher.launch(audio) },
                        )

                        LibraryUiState.Loading -> PaneMessage("[扫描中…]")

                        LibraryUiState.Error -> PaneMessage("[扫描失败]")

                        is LibraryUiState.Ready -> {
                            val tracks = s.tracks

                            when (val m = mode) {
                                is Mode.Grouped -> {
                                    // 二级页:组内曲目
                                    val group = nav.selectedGroup
                                    if (group != null) {
                                        GroupTrackListPane(
                                            groupName = group,
                                            tracks = tracks.filter {
                                                (LibraryGroups.groupKey(it, m.groupBy)) == group
                                            },
                                            onBack = { model.closeGroup() },
                                            onPlayTrack = onPlayTrack,
                                            onSongFileDeleted = model::onSongFileDeleted,
                                            playback = playback,
                                            onAddToPlaylist = onAddToPlaylist,
                                            miniBarVisible = miniBarVisible,
                                            batchWriting = batchWriting,
                                            onBatchAddToPlaylist = onBatchAddToPlaylist,
                                        )
                                    } else {
                                        // 一级页:分组列表
                                        if (tracks.isEmpty()) {
                                            PaneMessage("暂无曲目")
                                        } else {
                                            val groups = LibraryGroups.group(tracks, m.groupBy)
                                            LazyColumn(
                                                Modifier.fillMaxSize(),
                                                contentPadding = PaddingValues(bottom = BottomListPadding),
                                            ) {
                                                itemsIndexed(groups) { _, (name, items) ->
                                                    Text(
                                                        text = "$name  ${items.size}",
                                                        style = MplayerType.trackTitle,
                                                        color = c.ink,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clickable { model.openGroup(name) }
                                                            // vertical 16dp:整行热区 ≥48dp(移动端标准)
                                                            .padding(horizontal = 16.dp, vertical = 16.dp),
                                                    )
                                                    HorizontalRule()
                                                }
                                            }
                                        }
                                    }
                                }

                                else -> {
                                    // 平铺乐库(含歌单筛选,2026-12-07)
                                    val filterId = nav.filterPlaylistId
                                    val pm = playlistsModel
                                    // R2:筛选与乐库流在显示层取交集;R1:播放入队传过滤后 displayTracks(Review Focus 5)
                                    // if/else 两分支结构稳定(禁 filterId?.let{} 内条件调用 collectAsState——组合规则脆弱写法)
                                    // null=Room 未发射(哨兵):未发射帧不过滤,防首帧闪「歌单为空」(Review Focus 2 兜底)
                                    val filterIdsState = if (filterId != null && pm != null) {
                                        pm.trackIdsIn(filterId)
                                            .collectAsStateWithLifecycle(initialValue = null).value
                                    } else {
                                        null
                                    }
                                    val displayTracks = when {
                                        filterId == null || filterIdsState == null -> tracks
                                        else -> tracks.filter { it.id in filterIdsState }
                                    }
                                    // 头行内容提具名局部值:空态/非空态共用(修 bug 2026-12-08:筛选头曾被
                                    // 绑架在列表非空分支,0 首歌单筛选时筛选头消失→页内无清除入口)
                                    val filterHeaderRow: @Composable RowScope.() -> Unit = {
                                        // R8:无歌单隐藏(R5);playlistsModel 未接线时不显示
                                        if (playlists2.isNotEmpty() && pm != null) {
                                            if (filterId == null) {
                                                TapText(
                                                    text = "[按歌单筛选]",
                                                    style = MplayerType.sectionTab,
                                                    color = c.ink,
                                                    onClick = { showFilterSheet = true },
                                                )
                                            } else {
                                                FilterActiveKey(
                                                    filterId = filterId,
                                                    playlists = playlists2,
                                                    onOpenSheet = { showFilterSheet = true },
                                                    onClear = { model.clearPlaylistFilter() },
                                                )
                                            }
                                        }
                                    }
                                    if (displayTracks.isEmpty()) {
                                        // R6:空态按筛选态分流文案;筛选头是筛选态常驻 UI,空态照常渲染
                                        // (视觉规格照 LibrarySongList 头行:horizontal 16dp/vertical 4dp)
                                        Column(Modifier.fillMaxSize()) {
                                            Row(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                // 扩展函数类型 invoke 须显式传 RowScope receiver(头行先例同款)
                                                filterHeaderRow.invoke(this)
                                            }
                                            Box(Modifier.weight(1f)) {
                                                PaneMessage(if (filterId != null) "歌单为空" else "暂无曲目")
                                            }
                                        }
                                    } else {
                                        // 底部留白:迷你播放条悬浮时不遮挡最后曲目(I8),移入 LibrarySongList
                                        LibrarySongList(
                                            tracks = displayTracks,
                                            onPlayTrack = onPlayTrack,
                                            onSongFileDeleted = model::onSongFileDeleted,
                                            playback = playback,
                                            locatePlaying = true,
                                            onAddToPlaylist = onAddToPlaylist,
                                            miniBarVisible = miniBarVisible,
                                            batchWriting = batchWriting,
                                            onBatchAddToPlaylist = onBatchAddToPlaylist,
                                            // R9:筛选变更(清除/换歌单)连带退选区(Step 3 resetKey 语义)
                                            resetKey = filterId,
                                            headerLeft = filterHeaderRow,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 底部留白由各列表 contentPadding 提供(I8),迷你条在 MainActivity 根布局悬浮

    // 筛选选择弹层(2026-12-07):乐库 Tab 内部托管(无跨 Screen 消费者,不上抛 MainActivity)
    if (showFilterSheet) {
        PlaylistPickerSheet(
            playlists = playlists2,
            selectedId = nav.filterPlaylistId,
            onPick = { pl ->
                model.filterByPlaylist(pl.playlist.id)
                showFilterSheet = false
            },
            onDismiss = { showFilterSheet = false },
        )
    }
}

/** 筛选态头行键(乐库筛选 2026-12-07,R12):`[歌单名]`(重开弹层换歌单) + `[×]`(清除筛选);
 *  名字实时取自 playlists 流(R4:改歌单名键文案跟随);Row 收缩约束防长名推挤右侧 [选择]。 */
@Composable
private fun RowScope.FilterActiveKey(
    filterId: Long,
    playlists: List<PlaylistWithCount>,
    onOpenSheet: () -> Unit,
    onClear: () -> Unit,
) {
    val c = MplayerTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.weight(1f, fill = false),
    ) {
        TapText(
            text = "[${playlists.firstOrNull { it.playlist.id == filterId }?.playlist?.name ?: ""}]",
            style = MplayerType.sectionTab,
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis, // R12
            onClick = onOpenSheet,
        )
        TapText(
            text = "[×]",
            // 放大易点(2026-12-08 验收反馈「× 难选到」):18sp Bold 现成字号;inkDim 灰保留次级定位
            style = MplayerType.screenTitle,
            color = c.inkDim,
            // 间距脱开歌单名热区(× 热区 48dp 较 36dp 字形左溢 6dp,12dp 间距留 6dp 净缓冲防误触弹层)
            modifier = Modifier.padding(start = 12.dp),
            onClick = onClear,
        )
    }
}

/**
 * 曲库歌曲列表(乐库平铺/歌手/专辑/文件夹二级页/搜索五处共用,Round B 长按删除统一入口)。
 *
 * 长按删除交互契约(用户拍板设计;在线已下载行同款手势,见 OnlinePane):
 * - **长按歌曲行** → 该行右侧滑出「删除」按钮(行内,不跳页),点按钮执行删除;
 * - **展开态 = pane 级 [revealedKey]**:同一时间只允许一行展开,长按别行自动切换;
 * - **收起语义(本实现取的最小一致集,KDoc 存档)**:
 *   ① 展开行的行体点按 —— 仅收起,**不触发播放**(防误触);
 *   ② 滚动列表(`isScrollInProgress`)—— 自动收起;
 *   ③ 点列表背景空白处(行外任意位置)—— 收起;
 *   ④ 点「删除」—— 执行删除并收起;
 *   ⑤ 切 Tab / 进出搜索页 —— 组合重建,展开态归零。
 *   背景点按经 Box `clickable(indication = null)` 实现:子行先消费各自点按,
 *   只有未被子行消费的空白点按才会落进来收起,互不干扰。
 * - **防双击(M2)**:删除在途(IO 或系统确认窗)时,「删除」按钮再点 = no-op;
 *   pending 目标行 id 经 rememberSaveable 存活(M3),旋转/进程重建后确认窗结果
 *   仍能正确收尾。
 * - 删除分派(SongDeleter,全部外部调用 try/catch 隔离,失败只 toast 不崩):
 *   Android 11+ `createDeleteRequest` 系统确认窗(RESULT_OK 后系统已删 → 清 DB 行 + 重扫
 *   + toast「已删除」;RESULT_CANCELED no-op);Android 10 先直删、被分区存储拒绝 →
 *   异常自带确认窗;Android 9 及以下已授 WRITE_EXTERNAL_STORAGE 直删。
 *
 * @param onSongFileDeleted 文件删除成功后的 DB 收尾回调(见 [LibraryViewModel.onSongFileDeleted])。
 */
@Composable
private fun LibrarySongList(
    tracks: List<TrackEntity>,
    onPlayTrack: (List<TrackEntity>, Int) -> Unit,
    onSongFileDeleted: (Long) -> Unit,
    playback: PlaybackUiState,
    locatePlaying: Boolean = false,
    // 「+歌单」回调(添加到歌单 2026-12-07):null(默认)= 仅删除按钮;非 null 时行滑出区双按钮
    onAddToPlaylist: ((TrackEntity) -> Unit)? = null,
    // ---- 批量选区(歌单批量 2026-12-07) ----
    miniBarVisible: Boolean = false,
    batchWriting: Boolean = false,
    // D5:搜索页传 query,词变更即清空勾选并退选区(其余调用点默认 null)
    resetKey: Any? = null,
    onBatchAddToPlaylist: ((trackIds: List<Long>, onFinished: (Int, Int) -> Unit) -> Unit)? = null,
    // 头行左侧槽位(乐库筛选 2026-12-07):乐库 Flat 传筛选键,搜索态传指示键(C1),分组二级不传(R8)
    headerLeft: (@Composable RowScope.() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    // 返回乐库/二级页时定位到正在播放的行(进入组合后首次命中即定位;切歌不跟随,见 spec)
    // key 含 playback.currentUri:冷启动快照恢复的 currentUri 晚于乐库 Ready 到达,靠重触发补定位
    // located 用 remember 非 saveable:旋转后重定位一次,补偿列表位置随组合销毁丢失(有意取舍,终审 Minor 2)
    var located by remember { mutableStateOf(false) }
    LaunchedEffect(locatePlaying, playback.currentUri) {
        if (!locatePlaying || located) return@LaunchedEffect
        val i = currentTrackIndexIn(tracks, playback)
        if (i >= 0) {
            listState.scrollToItem(i)
            located = true
        }
    }
    var revealedKey by remember { mutableStateOf<String?>(null) }

    // 选区状态:remember 非 saveable——切 Tab/离页组合销毁即归零(D5 幽灵选区契约的一半);
    // 旋转丢选区与 revealedKey 同款取舍(M5)
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
    fun enterSelection() { selectMode = true; revealedKey = null } // 进选区先收滑出(D2,并入收起契约)
    fun exitSelection() { selectMode = false; selectedIds = emptySet() }
    fun toggleSelect(id: Long) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    // D5 幽灵修剪:勾选后曲目被外部删除/重扫 → 选区自动收缩,n/m 恒真实、无悬空写入(技术评审 I3)
    LaunchedEffect(tracks) {
        if (selectMode) selectedIds = selectedIds intersect tracks.map { it.id }.toSet()
    }
    // D5:resetKey 变化即退选区(无条件)——搜索页首组合时选区必然为空(组合即销毁重建),无条件退 no-op 等价;
    // 乐库 Flat 借此实现「筛选变更(清除/换歌单)连带退选区」(R9,筛选 resetKey=filterPlaylistId)
    LaunchedEffect(resetKey) { exitSelection() }

    // D4:返回键=退选区不退页面;组合顺序晚于 LibraryScreen:190 与 MainActivity:74 → 优先级最高
    BackHandler(enabled = selectMode) { exitSelection() }

    // M3:系统确认窗在途的 DB 行 id,经 rememberSaveable 存活 —— 旋转/进程重建后结果
    // 回调才到达,若不持久则文件已删而 DB 行未清(DOWNLOADED 幽灵行)。只存行 id:
    // uri 在 launch 前已消费,回调收尾只需要 trackId(简化且天然可 saveable)。
    var pendingConfirmTrackId by rememberSaveable { mutableStateOf<Long?>(null) }
    // M2 防双击:IO 删除进行中或系统确认窗在途时,删除按钮再点 = no-op(防重复
    // launch、pending 目标被覆盖、第二个 RESULT_OK 落空丢清理)。Confirm 分支保持
    // true(窗在途),结果回调统一复位;Dirty-uri 提前 return 不置位。
    var deleteInFlight by remember { mutableStateOf(false) }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    // 系统确认窗结果(Android 11+ / Android 10 恢复窗共用这一个 launcher):
    // RESULT_OK = 系统已删 → 清 DB 行 + 重扫 + toast;RESULT_CANCELED = 用户反悔,no-op
    val confirmLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val confirmedTrackId = pendingConfirmTrackId
        pendingConfirmTrackId = null
        deleteInFlight = false // M2:确认窗了结(确认或取消),删除通道恢复
        if (confirmedTrackId != null && result.resultCode == Activity.RESULT_OK) {
            revealedKey = null
            toast("已删除")
            onSongFileDeleted(confirmedTrackId)
        }
    }

    fun deleteTrack(track: TrackEntity) {
        if (deleteInFlight) return // M2:上一笔删除未了结,吞掉重复点按
        // sourceUri 由扫描器按 MediaStore 行构造(content://media/...),解析失败 = 脏行,
        // 走失败分支(尚未进入删除流程,不置 in-flight 位)
        val uri = runCatching { track.sourceUri.toUri() }.getOrNull() ?: return toast("删除失败")
        deleteInFlight = true
        val deleter = SongDeleter(context.contentResolver)
        scope.launch {
            // MediaStore binder 调用切 IO;状态写回与 toast 已回到 Main
            val outcome = withContext(Dispatchers.IO) {
                when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> deleter.deleteWithConfirm(uri)
                    Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> deleter.deleteOnQ(uri)
                    else -> deleter.deleteDirect(uri)
                }
            }
            when (outcome) {
                is SongDeleteOutcome.Confirm -> {
                    pendingConfirmTrackId = track.id
                    confirmLauncher.launch(IntentSenderRequest.Builder(outcome.sender).build())
                    // deleteInFlight 保持 true:系统确认窗在途,结果回调统一复位
                }

                SongDeleteOutcome.Deleted -> {
                    revealedKey = null
                    toast("已删除")
                    onSongFileDeleted(track.id)
                    deleteInFlight = false
                }

                SongDeleteOutcome.Failed -> {
                    toast("删除失败")
                    deleteInFlight = false
                }
            }
        }
    }

    // 滚动收起:进入滚动状态即收起展开行(状态在 pane 级,滚动不丢、只收)
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) revealedKey = null
    }

    val c = MplayerTheme.colors
    Box(
        Modifier
            .fillMaxSize()
            // 背景点按收起(无 ripple;行内点按被子行先行消费,只有空白点按落到这里)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { revealedKey = null },
    ) {
        Column(Modifier.fillMaxSize()) {
            // 头行固定于 LazyColumn 之外(技术评审 I4:作 item[0] 会使 scrollToItem 定位 +1 错位,禁止)
            if (onBatchAddToPlaylist != null || headerLeft != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // R11:选区态隐藏筛选键(内聚组件,调用方零感知;S1 先例同款思路)
                    if (!selectMode) {
                        // 扩展函数类型 invoke 须显式传 RowScope receiver
                        headerLeft?.invoke(this)
                    }
                    Spacer(Modifier.weight(1f))
                    if (onBatchAddToPlaylist != null) {
                        TapText(
                            text = if (selectMode) "[全选]" else "[选择]",
                            style = MplayerType.sectionTab,
                            color = c.ink,
                            onClick = {
                                if (!selectMode) {
                                    enterSelection()
                                } else if (selectedIds.size == tracks.size) {
                                    selectedIds = emptySet() // D6:全选再点=清空
                                } else {
                                    selectedIds = tracks.map { it.id }.toSet()
                                }
                            },
                        )
                    }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f), // Column 内必须 weight(原先独占 Box)
                contentPadding = PaddingValues(
                    // I2:选区态增高,防末行被操作栏遮挡([全选] 想选的末行必须可点)
                    bottom = if (selectMode) BottomListPadding + SelectionBarHeight + 16.dp else BottomListPadding,
                ),
            ) {
                // 稳定 key = DB 行 id:重扫后行位移不破复合态;reveal 以同串键控,身份稳定
                itemsIndexed(tracks, key = { _, item -> "t${item.id}" }) { i, track ->
                    val rowKey = "t${track.id}"
                    val revealRow: () -> Unit = { revealedKey = rowKey }
                    TrackRow(
                        index = i,
                        track = track,
                        // onClick 原样不动:选区态点行切换由 TrackRow 变体内部 rowClick 承担(选区态不可达)
                        onClick = {
                            if (revealedKey == rowKey) revealedKey = null else onPlayTrack(tracks, i)
                        },
                        // D2;lambda 先提为具名值:if-else 内联 lambda 会被推断成 Unit?(Kotlin 推断局限)
                        onLongClick = if (selectMode) null else revealRow,
                        selectMode = selectMode,
                        selected = track.id in selectedIds,
                        onToggleSelect = { toggleSelect(track.id) },
                        revealed = revealedKey == rowKey,
                        onDelete = { deleteTrack(track) },
                        onAddToPlaylist = onAddToPlaylist?.let { handler ->
                            {
                                // 评审 I1:先收起本行滑出再上抛(弹层关闭后行不残留展开态;先例:删除按钮)
                                revealedKey = null
                                handler(track)
                            }
                        },
                        isCurrent = playback.isCurrentTrack(track.sourceUri),
                        currentPaused = !playback.isPlaying,
                        downloadedBadge = track.isDownloadedCopy,
                    )
                    HorizontalRule()
                }
            }
        }
        if (selectMode && onBatchAddToPlaylist != null) {
            SelectionBar(
                countText = "已选 ${selectedIds.size}/${tracks.size}", // S6 n/m 锚点
                miniBarVisible = miniBarVisible,
                onCancel = { exitSelection() },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                // S3 写入态:仅动作键禁用+文案变[写入中…];[取消]/返回恒可用(M1)
                TapText(
                    text = if (batchWriting) "[写入中…]" else "[加入歌单]",
                    enabled = !batchWriting && selectedIds.isNotEmpty(),
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    onClick = {
                        // 乐库完成语义:退选区(与详情页「清勾不退」的差异全在 onFinished 闭包,评审 C2)
                        onBatchAddToPlaylist(selectedIds.toList()) { _, _ -> exitSelection() }
                    },
                )
            }
        }
    }
}

/** 分组二级页:`← 组名` + 组内曲目(复用 TrackRow,长按删除同乐库)。 */
@Composable
private fun GroupTrackListPane(
    groupName: String,
    tracks: List<TrackEntity>,
    onBack: () -> Unit,
    onPlayTrack: (List<TrackEntity>, Int) -> Unit,
    onSongFileDeleted: (Long) -> Unit,
    playback: PlaybackUiState,
    onAddToPlaylist: ((TrackEntity) -> Unit)? = null,
    // ---- 批量选区(歌单批量 2026-12-07) ----
    miniBarVisible: Boolean = false,
    batchWriting: Boolean = false,
    onBatchAddToPlaylist: ((trackIds: List<Long>, onFinished: (Int, Int) -> Unit) -> Unit)? = null,
) {
    val c = MplayerTheme.colors
    if (tracks.isEmpty()) {
        PaneMessage("暂无曲目")
        return
    }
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
            Text(text = groupName, style = MplayerType.screenTitle, color = c.ink)
        }
        HorizontalRule()
        LibrarySongList(tracks, onPlayTrack, onSongFileDeleted, playback, locatePlaying = true, onAddToPlaylist = onAddToPlaylist, miniBarVisible = miniBarVisible, batchWriting = batchWriting, onBatchAddToPlaylist = onBatchAddToPlaylist)
    }
}

/** 搜索页(等宽输入 + 实时结果;spec F1 全局搜索;歌曲行长按删除同乐库)。 */
@Composable
private fun SearchPane(
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    state: LibraryUiState,
    onPlayTrack: (List<TrackEntity>, Int) -> Unit,
    onSongFileDeleted: (Long) -> Unit,
    playback: PlaybackUiState,
    onAddToPlaylist: ((TrackEntity) -> Unit)? = null,
    // ---- 批量选区(歌单批量 2026-12-07) ----
    miniBarVisible: Boolean = false,
    batchWriting: Boolean = false,
    onBatchAddToPlaylist: ((trackIds: List<Long>, onFinished: (Int, Int) -> Unit) -> Unit)? = null,
    // C1(乐库筛选 2026-12-07):搜索态筛选已挂时的头行指示键(null=不显示)
    filterHeader: (@Composable RowScope.() -> Unit)? = null,
    // R2/D3(乐库筛选 2026-12-07):搜索 ∩ 歌单——筛选挂时搜索结果按曲目 id 集过滤(null=未挂筛选)
    filterTrackIds: Set<Long>? = null,
) {
    val c = MplayerTheme.colors
    var query by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TapText(
                text = "←",
                style = MplayerType.screenTitle,
                color = c.ink,
                onClick = onClose,
            )
            MplayerTextField(
                value = query,
                onValueChange = {
                    query = it
                    onQueryChange(it)
                },
                placeholder = {
                    Text(text = "搜索", style = MplayerType.sectionTab, color = c.inkDim)
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        HorizontalRule()

        val all = (state as? LibraryUiState.Ready)?.tracks ?: emptyList()
        // R2/D3:筛选挂时搜索结果取交集(∩ 歌单曲目集);空结果仍走「无匹配结果」(搜索词或筛选所致,语义不变)
        val tracks = filterTrackIds?.let { ids -> all.filter { it.id in ids } } ?: all
        if (tracks.isEmpty()) {
            // 空态照常渲染筛选头(修 bug 2026-12-08 同根因:搜索 ∩ 筛选无匹配时头消失→无法清除)
            Column(Modifier.fillMaxSize()) {
                if (filterHeader != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 扩展函数类型 invoke 须显式传 RowScope receiver(头行先例同款)
                        filterHeader.invoke(this)
                    }
                }
                Box(Modifier.weight(1f)) { PaneMessage("无匹配结果") }
            }
        } else {
            LibrarySongList(tracks, onPlayTrack, onSongFileDeleted, playback, onAddToPlaylist = onAddToPlaylist, miniBarVisible = miniBarVisible, batchWriting = batchWriting, resetKey = query, onBatchAddToPlaylist = onBatchAddToPlaylist, headerLeft = filterHeader)
        }
    }
}

@Composable
private fun PaneMessage(message: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = message, style = MplayerType.sectionTab, color = MplayerTheme.colors.inkDim)
    }
}

@Composable
private fun PermissionDeniedPane(onGrant: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "未授权存储权限",
            style = MplayerType.sectionTab,
            color = MplayerTheme.colors.inkDim,
        )
        TapText(
            text = "[授予权限]",
            style = MplayerType.sectionTab,
            color = MplayerTheme.colors.ink,
            onClick = onGrant,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}
