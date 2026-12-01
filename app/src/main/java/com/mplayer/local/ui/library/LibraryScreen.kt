package com.mplayer.local.ui.library

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mplayer.local.ServiceLocator
import com.mplayer.local.data.db.GroupBy
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.data.scanner.LibraryRepository
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.components.TrackRow
import com.mplayer.local.ui.online.OnlinePane
import com.mplayer.local.ui.online.OnlineViewModel
import com.mplayer.local.ui.playlist.PlaylistsScreen
import com.mplayer.local.ui.playlist.PlaylistsViewModel
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

private fun audioPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

private fun notificationPermission(): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null

/**
 * M3-2 遗留:公共 Music 目录的 File API 写入(API <= 28 分支,引擎重做后 <29 落盘仍走此路径)
 * 需要 WRITE_EXTERNAL_STORAGE。与 READ 同组:首次授权一次弹窗覆盖,已授权组则静默补授;
 * 结果不门控曲库(下载失败自收敛为 FAILED)。API >= 29 走 MediaStore 插入,无需该权限。
 */
private fun downloadWritePermission(): String? =
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) Manifest.permission.WRITE_EXTERNAL_STORAGE else null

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

/** 「列表」Tab 下标(TABS 中的固定位置;渲染 PlaylistsPane)。 */
private const val TAB_PLAYLISTS = 4

/** 「在线」Tab 下标(TABS 中的固定位置;渲染 OnlinePane)。 */
private const val TAB_ONLINE = 5

private val TABS = listOf(
    LibraryTab("乐库", Mode.Flat, true),
    LibraryTab("歌手", Mode.Grouped(GroupBy.ARTIST), true),
    LibraryTab("专辑", Mode.Grouped(GroupBy.ALBUM), true),
    LibraryTab("文件夹", Mode.Grouped(GroupBy.FOLDER), true),
    LibraryTab("列表", null, true),
    LibraryTab("在线", null, true),
)

private fun modeForTab(index: Int): Mode = TABS[index].mode ?: Mode.Flat

/** 曲库主页(设计草图①;M2 三视图 + 搜索,spec F1)。迷你条已上移 MainActivity(全局覆盖)。 */
@Composable
fun LibraryScreen(
    onPlayTrack: (List<TrackEntity>, Int) -> Unit = { _, _ -> },
    onOpenPlaylist: (Long) -> Unit = {},
    playlistsModel: PlaylistsViewModel? = null,
    onOpenSettings: () -> Unit = {},
    onPlaySource: (List<SourceTrack>, Int) -> Unit = { _, _ -> },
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
    // 在线 Tab VM(M3 Round A):manager/download/快照/已下载登记/暂停/断点恢复/删除走 ServiceLocator,播放入队经 onPlaySource
    val onlineModel: OnlineViewModel = viewModel(initializer = {
        val appContext = context.applicationContext
        OnlineViewModel(
            manager = ServiceLocator.sourceManager(appContext),
            playSource = onPlaySource,
            download = { track, key -> ServiceLocator.trackDownloader(appContext).download(track, key) },
            snapshot = { ServiceLocator.trackDownloader(appContext).snapshot() },
            downloadedKeys = { ServiceLocator.trackDownloader(appContext).downloadedKeys() },
            restoreInterrupted = { ServiceLocator.trackDownloader(appContext).restoreInterrupted() },
            pauseDownload = { key -> ServiceLocator.trackDownloader(appContext).pause(key) },
            deleteDownloaded = { key -> ServiceLocator.trackDownloader(appContext).deleteDownloaded(key) },
        )
    })
    val state by model.state.collectAsStateWithLifecycle()
    val mode by model.mode.collectAsStateWithLifecycle()
    val nav by model.nav.collectAsStateWithLifecycle()

    val audio = remember { audioPermissions() }
    val audioLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result -> model.onPermissionResult(granted = result.values.all { it }) }

    // 通知权限独立申请、独立处理:拒绝只影响通知显示,不门控曲库(设计 Task 9 意图)
    val notifyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    // M3-2:下载落公共 Music 目录所需 WRITE(API≤29),独立申请、结果不门控曲库
    val writeLauncher = rememberLauncherForActivityResult(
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
        downloadWritePermission()?.let { writeLauncher.launch(it) }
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
            // 顶栏:M_PLAYER + 搜索入口(极客风,设计草图①)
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
                // 搜索入口:22sp 字形 + 48dp 热区(真机反馈:原 18sp 贴状态栏且难点)
                TapText(
                    text = "⌕",
                    style = MplayerType.screenTitle.copy(fontSize = 22.sp),
                    color = c.ink,
                    onClick = model::openSearch,
                )
                // 设置入口:22sp 字形 + 48dp 热区,顶栏最右(M3 Task 7;Tab 行不占位)
                // 齿轮 U+2699 存在 emoji 呈现变体,追加 \uFE0E 强制文本样式(真机 emoji 劫持风险,双保险)
                TapText(
                    text = "⚙\uFE0E",
                    style = MplayerType.screenTitle.copy(fontSize = 22.sp),
                    color = c.ink,
                    onClick = onOpenSettings,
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
                )
            } else {
            // Tab 行(下划线式选中态,设计 §6);横向可滚动防窄屏/大字体溢出(终审 M9)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    TABS.forEachIndexed { i, tab ->
                        val active = i == nav.selectedTab
                        Text(
                            text = if (active) "[${tab.label}]" else tab.label,
                            style = MplayerType.sectionTab,
                            color = if (active) c.ink else c.inkDim,
                            modifier = Modifier
                                .padding(end = 16.dp)
                                .clickable(enabled = tab.enabled) {
                                    model.setTab(i)
                                    model.setMode(modeForTab(i))
                                },
                        )
                    }
                }
                HorizontalRule()

                if (nav.selectedTab == TAB_PLAYLISTS) {
                    // 「列表」Tab:播放列表管理(spec F2)
                    if (playlistsModel != null) {
                        PlaylistsScreen(model = playlistsModel, onOpenPlaylist = onOpenPlaylist)
                    } else {
                        PaneMessage("暂无歌单")
                    }
                } else if (nav.selectedTab == TAB_ONLINE) {
                    // 「在线」Tab(M3 Task 8):搜索/浏览/播放/下载(顶部 Tab 行保留)
                    OnlinePane(model = onlineModel, onOpenSettings = onOpenSettings)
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
                                    // 平铺乐库
                                    if (tracks.isEmpty()) {
                                        PaneMessage("暂无曲目")
                                    } else {
                                        LazyColumn(
                                            Modifier.fillMaxSize(),
                                            // 底部留白:迷你播放条悬浮时不遮挡最后曲目(I8)
                                            contentPadding = PaddingValues(bottom = BottomListPadding),
                                        ) {
                                            itemsIndexed(tracks) { i, track ->
                                                TrackRow(i, track, onClick = { onPlayTrack(tracks, i) })
                                            }
                                        }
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
}

/** 分组二级页:`← 组名` + 组内曲目(复用 TrackRow)。 */
@Composable
private fun GroupTrackListPane(
    groupName: String,
    tracks: List<TrackEntity>,
    onBack: () -> Unit,
    onPlayTrack: (List<TrackEntity>, Int) -> Unit,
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
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = BottomListPadding),
        ) {
            itemsIndexed(tracks) { i, track ->
                TrackRow(i, track, onClick = { onPlayTrack(tracks, i) })
            }
        }
    }
}

/** 搜索页(等宽输入 + 实时结果;spec F1 全局搜索)。 */
@Composable
private fun SearchPane(
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    state: LibraryUiState,
    onPlayTrack: (List<TrackEntity>, Int) -> Unit,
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
            TextField(
                value = query,
                onValueChange = {
                    query = it
                    onQueryChange(it)
                },
                singleLine = true,
                placeholder = {
                    Text(text = "搜索", style = MplayerType.sectionTab, color = c.inkDim)
                },
                textStyle = MplayerType.trackTitle.copy(color = c.ink),
                visualTransformation = VisualTransformation.None,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = c.paper,
                    unfocusedContainerColor = c.paper,
                    focusedIndicatorColor = c.ink,
                    unfocusedIndicatorColor = c.inkDim,
                    cursorColor = c.ink,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        HorizontalRule()

        val tracks = (state as? LibraryUiState.Ready)?.tracks ?: emptyList()
        if (tracks.isEmpty()) {
            PaneMessage("无匹配结果")
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = BottomListPadding),
            ) {
                itemsIndexed(tracks) { i, track ->
                    TrackRow(i, track, onClick = { onPlayTrack(tracks, i) })
                }
            }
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
