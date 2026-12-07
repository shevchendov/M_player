package com.mplayer.local

import android.os.Bundle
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mplayer.local.lyrics.LyricsResolver
import com.mplayer.local.lyrics.OnlineLyrics
import com.mplayer.local.playback.PlaybackController
import com.mplayer.local.data.source.HttpUrlTransport
import com.mplayer.local.ui.components.MiniPlayerBar
import com.mplayer.local.ui.library.LibraryScreen
import com.mplayer.local.ui.nav.Navigator
import com.mplayer.local.ui.nav.Route
import com.mplayer.local.ui.nowplaying.NowPlayingScreen
import com.mplayer.local.ui.playlist.PlaylistDetailScreen
import com.mplayer.local.ui.playlist.PlaylistsViewModel
import com.mplayer.local.ui.queue.QueueScreen
import com.mplayer.local.ui.settings.SettingsScreen
import com.mplayer.local.ui.settings.SettingsViewModel
import com.mplayer.local.ui.theme.MplayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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
                BackHandler(enabled = navigator.canGoBack) { navigator.back() }

                // 播放列表 VM:Activity 级单例,曲库「列表」Tab 与详情页共享
                val playlistsModel: PlaylistsViewModel = viewModel(initializer = {
                    val appContext = applicationContext
                    PlaylistsViewModel(
                        tracksProvider = { ServiceLocator.database(appContext).trackDao().listAll() },
                        dao = ServiceLocator.database(appContext).playlistDao(),
                        entryDao = ServiceLocator.database(appContext).playlistEntryDao(),
                        // 整表加入队列:追加到当前队列尾部,不打断播放
                        enqueueAll = { tracks -> controller.enqueueAll(tracks) },
                    )
                })
                val playlists by playlistsModel.playlists.collectAsStateWithLifecycle(initialValue = emptyList())

                // 设置页 VM(M3 Task 7):音源配置读写 + 测试连接;配置保存后失效在线直链缓存
                val settingsModel: SettingsViewModel = viewModel(initializer = {
                    val appContext = applicationContext
                    SettingsViewModel(
                        store = ServiceLocator.sourceConfigStore(appContext),
                        manager = ServiceLocator.sourceManager(appContext),
                        transport = HttpUrlTransport(),
                        onConfigChanged = {
                            // appContext 已在闭包外解析为局部值,闭包只捕获 Application 上下文
                            ServiceLocator.onlineUriResolver(appContext).clearCache()
                        },
                    )
                })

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

                // 在线歌词链最后一级(M3 Task 5):仅对 mplayer-src: 伪 uri 生效
                val onlineLyricsResolver = remember {
                    OnlineLyrics { sourceId, trackId ->
                        ServiceLocator.sourceManager(applicationContext)
                            .fetchLyricsFor(sourceId, trackId)
                    }
                }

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
                        )

                        Route.NowPlaying -> NowPlayingScreen(
                            state = playback,
                            controller = controller,
                            resolver = lyricsResolver,
                            lookupDataPath = lookupTrackInfo,
                            onBack = { navigator.back() },
                            onOpenQueue = { navigator.open(Route.QueueEditor) },
                            onlineLyrics = { uri -> onlineLyricsResolver.resolve(uri) },
                        )

                        Route.QueueEditor -> QueueScreen(
                            controller = controller,
                            onBack = { navigator.back() },
                        )

                        Route.Settings -> SettingsScreen(
                            onBack = { navigator.back() },
                            model = settingsModel,
                        )

                        is Route.PlaylistDetail -> PlaylistDetailScreen(
                            playlistId = (route as Route.PlaylistDetail).playlistId,
                            model = playlistsModel,
                            playlistName = playlists
                                .firstOrNull { it.id == (route as Route.PlaylistDetail).playlistId }
                                ?.name ?: "歌单",
                            onBack = { navigator.back() },
                            onPlayTrack = { tracks, index -> controller.playTracks(tracks, index) },
                            playback = playback,
                        )
                    }

                    // 全局迷你播放条:曲库/歌单详情页显示(播放页/队列页自带上下文,不重复)。
                    // 恢复暂停态(无元数据)时也显示,保证断点续播入口(M1 I2;M2 上提到根布局覆盖详情页)
                    if (route != Route.NowPlaying && route != Route.QueueEditor &&
                        (playback.title != null || playback.queueSize > 0)
                    ) {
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
                }
            }
        }
    }
}
