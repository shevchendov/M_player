package com.mplayer.local

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mplayer.local.playback.PlaybackController
import com.mplayer.local.ui.library.LibraryScreen
import com.mplayer.local.ui.nav.Navigator
import com.mplayer.local.ui.nav.Route
import com.mplayer.local.ui.nowplaying.NowPlayingScreen
import com.mplayer.local.ui.playlist.PlaylistDetailScreen
import com.mplayer.local.ui.playlist.PlaylistsViewModel
import com.mplayer.local.ui.theme.MplayerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MplayerTheme {
                val navigator = remember { Navigator() }
                val controller = remember { PlaybackController(this) }
                LaunchedEffect(Unit) { controller.connect() }
                DisposableEffect(Unit) {
                    onDispose { controller.disconnect() }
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
                        // Task 6 前过渡:整表加入队列 = 从头播放该表;Task 6 换 controller.enqueueAll
                        enqueueAll = { tracks -> controller.playTracks(tracks, 0) },
                    )
                })
                val playlists by playlistsModel.playlists.collectAsStateWithLifecycle(initialValue = emptyList())

                Box(Modifier.fillMaxSize().background(MplayerTheme.colors.paper)) {
                    when (route) {
                        Route.Library -> LibraryScreen(
                            currentTitle = playback.title,
                            currentArtist = playback.artist,
                            isPlaying = playback.isPlaying,
                            queueSize = playback.queueSize,
                            onPlayTrack = { tracks, index -> controller.playTracks(tracks, index) },
                            onTogglePlayPause = { controller.togglePlayPause() },
                            onOpenNowPlaying = { navigator.open(Route.NowPlaying) },
                            onOpenPlaylist = { navigator.open(Route.PlaylistDetail(it)) },
                            playlistsModel = playlistsModel,
                        )

                        Route.NowPlaying -> NowPlayingScreen(
                            onBack = { navigator.back() },
                        )

                        is Route.PlaylistDetail -> PlaylistDetailScreen(
                            playlistId = (route as Route.PlaylistDetail).playlistId,
                            model = playlistsModel,
                            playlistName = playlists
                                .firstOrNull { it.id == (route as Route.PlaylistDetail).playlistId }
                                ?.name ?: "PLAYLIST",
                            onBack = { navigator.back() },
                            onPlayTrack = { tracks, index -> controller.playTracks(tracks, index) },
                        )

                        // 队列编辑页 Task 9 接入,先渲染空壳保穷尽
                        Route.QueueEditor -> Box(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}
