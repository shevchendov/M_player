package com.mplayer.local

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import com.mplayer.local.playback.PlaybackController
import com.mplayer.local.ui.library.LibraryScreen
import com.mplayer.local.ui.theme.MplayerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MplayerTheme {
                val controller = remember { PlaybackController(this) }
                LaunchedEffect(Unit) { controller.connect() }
                DisposableEffect(Unit) {
                    onDispose { controller.disconnect() }
                }
                val playback by controller.state.collectAsStateWithLifecycle()

                Box(Modifier.fillMaxSize().background(MplayerTheme.colors.paper)) {
                    LibraryScreen(
                        currentTitle = playback.title,
                        currentArtist = playback.artist,
                        isPlaying = playback.isPlaying,
                        queueSize = playback.queueSize,
                        onPlayTrack = { tracks, index -> controller.playTracks(tracks, index) },
                        onTogglePlayPause = { controller.togglePlayPause() },
                    )
                }
            }
        }
    }
}
