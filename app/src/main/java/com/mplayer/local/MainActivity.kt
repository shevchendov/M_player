package com.mplayer.local

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mplayer.local.lyrics.LyricsResolver
import com.mplayer.local.lyrics.OnlineLyrics
import com.mplayer.local.playback.PlaybackController
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.data.subsonic.SubsonicIds
import com.mplayer.local.ui.components.MiniPlayerBar
import com.mplayer.local.ui.library.LibraryScreen
import com.mplayer.local.ui.nav.Navigator
import com.mplayer.local.ui.nav.Route
import com.mplayer.local.ui.nowplaying.NowPlayingScreen
import com.mplayer.local.ui.playlist.AddToPlaylistSheet
import com.mplayer.local.ui.playlist.PlaylistDetailScreen
import com.mplayer.local.ui.playlist.PlaylistsViewModel
import com.mplayer.local.ui.queue.QueueScreen
import com.mplayer.local.ui.settings.SettingsScreen
import com.mplayer.local.ui.theme.MplayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 批量加入请求(歌单批量 2026-12-07):trackIds + 完成回调;onFinished(added, existed) 的续接语义
 *  (退选区 / 清勾不退)由调用点闭包表达,MainActivity 零特判(评审 C2)。 */
private data class BatchAddRequest(val trackIds: List<Long>, val onFinished: (Int, Int) -> Unit)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 15+(targetSdk 36)强制 edge-to-edge:显式启用统一各版本行为,
        // 状态栏/手势区露出纸色背景,内容经 safeDrawingPadding 落入安全区
        // (真机反馈修复:顶栏搜索键压在状态栏下点不到、迷你条压在手势区难点)。
        // 固定白天模式配套(评审 I3):状态栏+导航栏都显式深色图标+透明 scrim——
        // 系统深色下 auto 样式给白图标,白底 app 上不可见;scrim 仅 API<35 生效,API 35+ 图标由 isDark flag 控制
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        setContent {
            MplayerTheme {
                // 终审 I2:Navigator 升级 ViewModel、Controller 进程级单例,旋转/uiMode 变更后栈与状态不丢
                val navigator: Navigator = viewModel(initializer = { Navigator() })
                val controller = ServiceLocator.playbackController(this)
                LaunchedEffect(Unit) { controller.connect() }
                DisposableEffect(Unit) {
                    onDispose { } // 连接随进程存活;singleton 不在 Activity dispose 时断开
                }
                val playback by controller.state.collectAsStateWithLifecycle()
                val route by navigator.current.collectAsStateWithLifecycle()

                // 系统返回键优先弹路由栈;栈底时走系统默认(退出)
                // ⚠ 注册顺序契约(批量 2026-12-07):本 BackHandler 必须保持在 when(route) 之前组合(最先注册=最低优先),
                // 子级页/选区 BackHandler 依赖「后注册者优先」压过它;重排到 when(route) 之后 = 优先级反转且编译期无感知
                BackHandler(enabled = navigator.canGoBack) { navigator.back() }

                // 播放列表 VM:Activity 级单例,曲库「列表」Tab 与详情页共享
                val playlistsModel: PlaylistsViewModel = viewModel(initializer = {
                    val appContext = applicationContext
                    PlaylistsViewModel(
                        tracksProvider = { ServiceLocator.database(appContext).trackDao().listAll() },
                        dao = ServiceLocator.database(appContext).playlistDao(),
                        entryDao = ServiceLocator.database(appContext).playlistEntryDao(),
                        onlineEntryDao = ServiceLocator.database(appContext).playlistOnlineEntryDao(),
                        // 整表加入队列(混排):追加到当前队列尾部,不打断播放
                        enqueueAll = { entries -> controller.enqueueEntries(entries) },
                    )
                })
                val playlists by playlistsModel.playlists.collectAsStateWithLifecycle(initialValue = emptyList())

                // 「添加到歌单」弹层托管(2026-12-07):addSheetTrack=被操作目标曲,非空渲染唯一弹层实例;
                // 乐库滑出与播放页顶栏两入口都只 set 此状态(设计修订:单点托管,勿各 Screen 自持)。
                // remember 非 saveable:旋转关弹层,自用可接受(评审 M2 备注)
                val toastContext = LocalContext.current
                var addSheetTrack by remember { mutableStateOf<TrackEntity?>(null) }
                fun showAddedToast(name: String) {
                    Toast.makeText(toastContext, "已加入〈$name〉", Toast.LENGTH_SHORT).show()
                }
                // 批量加入弹层托管(歌单批量 2026-12-07):与单曲 addSheetTrack 并行、天然互斥
                // (选区禁滑出 → addSheetTrack 不可能同时置位);单曲链路代码零改动
                var addSheetTracks by remember { mutableStateOf<BatchAddRequest?>(null) }
                // 在线曲「+歌单」托管(v0.5.0 修订 3,与本地 addSheetTrack 同款范式、天然互斥):
                // OnlinePane 长按滑出唯一入口;写入走 T5 混排原语(addOnlineTrack,存 songId 快照)
                var addSheetSourceTrack by remember { mutableStateOf<SourceTrack?>(null) }
                var batchWriting by remember { mutableStateOf(false) } // 批量写入态:下发两 Screen 供动作键禁用(S3)
                fun showBatchToast(added: Int, existed: Int, name: String) {
                    // toast 三分支(评审 D3 硬性契约):全重复不能说「已加入 0 首」
                    val msg = when {
                        existed == 0 -> "已加入 $added 首到〈$name〉"
                        added == 0 -> "〈$name〉已包含所选 ${added + existed} 首"
                        else -> "已加入 $added 首，$existed 首已存在"
                    }
                    Toast.makeText(toastContext, msg, Toast.LENGTH_SHORT).show()
                }
                // 播放页入口反查(评审 C2 方案 b):currentUri → findByUri(sourceUri 唯一索引);
                // 本地曲 currentUri=sourceUri 精确命中(歌词链路 lookupTrackInfo 先例);在线伪 uri 查不到→null;
                // 杀进程恢复 currentUri 来自快照 uri → 天然命中(播放/快照/恢复链路零改动)
                var nowPlayingTrack by remember { mutableStateOf<TrackEntity?>(null) }
                val nowPlayingLocalUri = playback.currentUri
                    ?.takeIf { SubsonicIds.fromMediaId(playback.currentMediaId) == null }
                LaunchedEffect(nowPlayingLocalUri) {
                    nowPlayingTrack = nowPlayingLocalUri?.let { uri ->
                        runCatching {
                            ServiceLocator.database(applicationContext).trackDao().findByUri(uri)
                        }.getOrNull()
                    }
                }

                // 歌词解析器(F3):lrc 生产端 = 同名.lrc / 同标题.lrc,文件 I/O 切 IO 线程
                val lyricsResolver = remember {
                    LyricsResolver { dataPath, titleHint ->
                        withContext(Dispatchers.IO) {
                            val file = File(dataPath)
                            val dir = file.parentFile ?: return@withContext null
                            val baseName = file.nameWithoutExtension
                            val candidates = buildList {
                                add(File(dir, "$baseName.lrc"))
                                titleHint?.takeIf { it.isNotBlank() && it != baseName }?.let {
                                    add(File(dir, "$it.lrc"))
                                }
                            }
                            candidates.firstOrNull { it.exists() }?.readBytes()
                        }
                    }
                }
                // URI → (dataPath, title) 反查(sourceUri 唯一索引;Room suspend DAO 自切 IO)
                val lookupTrackInfo: suspend (String) -> Pair<String, String?>? = { uri ->
                    runCatching { ServiceLocator.database(applicationContext).trackDao().findByUri(uri) }
                        .getOrNull()
                        ?.let { track -> track.dataPath?.let { dp -> dp to track.title } }
                }

                // 在线歌词链最后一级(v0.5.0 Subsonic):仅对 sub: mediaId 生效
                val onlineLyricsResolver = remember {
                    OnlineLyrics { songId ->
                        ServiceLocator.subsonicRepository(applicationContext).fetchLyrics(songId)
                    }
                }

                // 迷你条可见性单点判定(M7):MiniPlayerBar 渲染与选区底栏避让共用,防判定漂移
                val miniBarVisible = route != Route.NowPlaying && route != Route.QueueEditor &&
                    (playback.title != null || playback.queueSize > 0)

                // background 在 safeDrawingPadding 之前:系统栏区域铺纸色,内容整体避让状态栏/手势区/刘海
                Box(Modifier.fillMaxSize().background(MplayerTheme.colors.paper).safeDrawingPadding()) {
                    when (route) {
                        Route.Library -> LibraryScreen(
                            onPlayTrack = { tracks, index -> controller.playTracks(tracks, index) },
                            onOpenPlaylist = { navigator.open(Route.PlaylistDetail(it)) },
                            playlistsModel = playlistsModel,
                            onOpenSettings = { navigator.open(Route.Settings) },
                            // 在线曲目入队播放(M3 Task 8):零网络,直链播放期再解析
                            onPlaySource = { tracks, index -> controller.playSourceTracks(tracks, index) },
                            playback = playback,
                            onAddToPlaylist = { track -> addSheetTrack = track },
                            // 在线曲长按 [+歌单](修订 3):MainActivity 单点托管分流(T6)
                            onAddOnlineToPlaylist = { track -> addSheetSourceTrack = track },
                            miniBarVisible = miniBarVisible,
                            batchWriting = batchWriting,
                            onBatchAddToPlaylist = { ids, onFinished ->
                                addSheetTracks = BatchAddRequest(ids, onFinished)
                            },
                        )

                        Route.NowPlaying -> NowPlayingScreen(
                            state = playback,
                            controller = controller,
                            resolver = lyricsResolver,
                            lookupDataPath = lookupTrackInfo,
                            onBack = { navigator.back() },
                            onOpenQueue = { navigator.open(Route.QueueEditor) },
                            // [+ 歌单] 入口按曲源分流(评审 C2 方案 b + 2026-12-30 F3):
                            // 本地曲 = 现状查 DB;在线曲(sub: mediaId)= songId 快照入弹层,
                            // 元数据取 PlaybackUiState(在线 MediaItem 自带,断点恢复同款);
                            // 都不是(无曲目/异常)→ null 隐藏;点按瞬间反查未完成为 no-op(亚毫秒级)
                            onAddToPlaylist = if (nowPlayingLocalUri != null) {
                                { addSheetTrack = nowPlayingTrack }
                            } else if (SubsonicIds.fromMediaId(playback.currentMediaId) != null) {
                                {
                                    val songId = SubsonicIds.fromMediaId(playback.currentMediaId)
                                    if (songId != null) {
                                        addSheetSourceTrack = SourceTrack(
                                            sourceId = SubsonicIds.SOURCE_ID,
                                            trackId = songId,
                                            title = playback.title ?: "在线曲目",
                                            artist = playback.artist,
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            onlineLyrics = { mediaId -> onlineLyricsResolver.resolve(mediaId) },
                        )

                        Route.QueueEditor -> QueueScreen(
                            controller = controller,
                            onBack = { navigator.back() },
                        )

                        Route.Settings -> SettingsScreen(
                            onBack = { navigator.back() },
                        )

                        is Route.PlaylistDetail -> PlaylistDetailScreen(
                            playlistId = (route as Route.PlaylistDetail).playlistId,
                            model = playlistsModel,
                            playlistName = playlists
                                .firstOrNull { it.id == (route as Route.PlaylistDetail).playlistId }
                                ?.name ?: "歌单",
                            onBack = { navigator.back() },
                            onPlayEntries = { entries, index -> controller.playEntries(entries, index) },
                            playback = playback,
                            miniBarVisible = miniBarVisible,
                            batchWriting = batchWriting,
                            onBatchAddToPlaylist = { ids, onFinished ->
                                addSheetTracks = BatchAddRequest(ids, onFinished)
                            },
                        )
                    }

                    // 全局迷你播放条:曲库/歌单详情页显示(播放页/队列页自带上下文,不重复)。
                    // 恢复暂停态(无元数据)时也显示,保证断点续播入口(M1 I2;M2 上提到根布局覆盖详情页)
                    if (miniBarVisible) {
                        MiniPlayerBar(
                            title = playback.title ?: "—",
                            artist = playback.artist,
                            isPlaying = playback.isPlaying,
                            onTogglePlayPause = { controller.togglePlayPause() },
                            onSkipNext = { controller.next() },
                            onOpen = { navigator.open(Route.NowPlaying) },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }

                    // 「添加到歌单」弹层(2026-12-07):MainActivity 统一托管的唯一实例;
                    // ModalBottomSheet 自持窗口覆盖层,组合内位置不影响覆盖范围
                    addSheetTrack?.let { track ->
                        AddToPlaylistSheet(
                            playlists = playlists,
                            onPick = { playlist ->
                                playlistsModel.addToPlaylistAsync(playlist.id, track.id) {
                                    showAddedToast(playlist.name)
                                    addSheetTrack = null
                                }
                            },
                            onCreateAndAdd = { name ->
                                // 评审 I3:toast 用输入框名字(createEmpty 回调只回 pid,Room Flow 异步发射拿不到)
                                // 评审缺陷 3:留原地不跳详情页(收歌流不被跳转打断)
                                playlistsModel.createEmptyAndAddAsync(name, track.id) {
                                    showAddedToast(name)
                                    addSheetTrack = null
                                }
                            },
                            onDismiss = { addSheetTrack = null },
                        )
                    }

                    // 在线曲「添加到歌单」弹层(v0.5.0 修订 3,T6):同一哑组件、平行托管实例;
                    // 写入走 T5 混排原语(addOnlineTrackAsync/createEmptyAndAddOnlineAsync,存 songId 快照)
                    addSheetSourceTrack?.let { track ->
                        AddToPlaylistSheet(
                            playlists = playlists,
                            onPick = { playlist ->
                                playlistsModel.addOnlineTrackAsync(playlist.id, track) {
                                    showAddedToast(playlist.name)
                                    addSheetSourceTrack = null
                                }
                            },
                            onCreateAndAdd = { name ->
                                // 评审 I3 同款:toast 用输入框名字;留原地不跳详情页
                                playlistsModel.createEmptyAndAddOnlineAsync(name, track) {
                                    showAddedToast(name)
                                    addSheetSourceTrack = null
                                }
                            },
                            onDismiss = { addSheetSourceTrack = null },
                        )
                    }

                    // 批量「添加到歌单」弹层(歌单批量 2026-12-07):与单曲同一哑组件、同一托管范式;
                    // 点选即关层开写,SelectionBar 显示[写入中…](S3),完成后 toast+onFinished 续接
                    addSheetTracks?.let { req ->
                        AddToPlaylistSheet(
                            playlists = playlists,
                            onPick = { playlist ->
                                batchWriting = true
                                addSheetTracks = null // 关层即写:操作栏接棒展示写入态
                                playlistsModel.addTracksAsync(playlist.id, req.trackIds) { added, existed ->
                                    batchWriting = false
                                    showBatchToast(added, existed, playlist.name)
                                    req.onFinished(added, existed)
                                }
                            },
                            onCreateAndAdd = { name ->
                                batchWriting = true
                                addSheetTracks = null
                                playlistsModel.createEmptyAndAddTracksAsync(name, req.trackIds) { added, existed ->
                                    batchWriting = false
                                    showBatchToast(added, existed, name) // 新建场景 toast 用输入名(对齐单曲 I3)
                                    req.onFinished(added, existed)
                                }
                            },
                            onDismiss = { addSheetTracks = null }, // 逃逸不退选区:勾选保留,可改主意再点
                        )
                    }
                }
            }
        }
    }
}
