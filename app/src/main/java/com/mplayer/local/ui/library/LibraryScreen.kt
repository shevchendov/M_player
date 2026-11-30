package com.mplayer.local.ui.library

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mplayer.local.ServiceLocator
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.data.scanner.LibraryRepository
import com.mplayer.local.ui.components.MiniPlayerBar
import com.mplayer.local.ui.components.TrackRow
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

private fun requiredPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

private fun hasAllPermissions(context: android.content.Context): Boolean =
    requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

/** 曲库主页(设计草图①)。 */
@Composable
fun LibraryScreen(
    currentTitle: String? = null,
    currentArtist: String? = null,
    isPlaying: Boolean = false,
    onPlayTrack: (List<TrackEntity>, Int) -> Unit = { _, _ -> },
    onTogglePlayPause: () -> Unit = {},
) {
    val context = LocalContext.current
    val model: LibraryViewModel = viewModel(initializer = {
        val appContext = context.applicationContext
        LibraryViewModel(
            tracksFlow = ServiceLocator.database(appContext).trackDao().all(),
            refresh = {
                LibraryRepository(ServiceLocator.database(appContext).trackDao())
                    .refreshLibrary(appContext)
            },
        )
    })
    val state by model.state.collectAsStateWithLifecycle()

    val permissions = remember { requiredPermissions() }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result -> model.onPermissionResult(granted = result.values.all { it }) }

    LaunchedEffect(Unit) {
        if (hasAllPermissions(context)) model.onPermissionResult(granted = true)
        else launcher.launch(permissions)
    }

    val c = MplayerTheme.colors
    Box(Modifier.fillMaxSize().background(c.paper)) {
        Column(Modifier.fillMaxSize()) {
            // 顶栏:M_PLAYER(极客风 logo,设计草图①)
            Text(
                text = "M_PLAYER",
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier.padding(16.dp),
            )
            HorizontalRule()

            // Tab 占位(本期仅「乐库」可用,M2 起逐个启用)
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                listOf("乐库", "在线", "文件夹", "列表").forEachIndexed { i, label ->
                    Text(
                        text = label,
                        style = MplayerType.sectionTab,
                        color = if (i == 0) c.ink else c.inkDim,
                        modifier = Modifier
                            .padding(end = 20.dp)
                            .clickable(enabled = false) {},
                    )
                }
            }
            HorizontalRule()

            when (val s = state) {
                is LibraryUiState.PermissionDenied -> PermissionDeniedPane(
                    onGrant = { launcher.launch(permissions) },
                )

                LibraryUiState.Loading -> PaneMessage("[扫描中…]")

                is LibraryUiState.Ready ->
                    if (s.tracks.isEmpty()) {
                        PaneMessage("NO TRACKS")
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            itemsIndexed(s.tracks) { i, track ->
                                TrackRow(i, track) { onPlayTrack(s.tracks, i) }
                            }
                        }
                    }
            }
        }

        // 底部迷你播放条(Task 7 接线后显示)
        if (currentTitle != null) {
            MiniPlayerBar(
                title = currentTitle,
                artist = currentArtist,
                isPlaying = isPlaying,
                onTogglePlayPause = onTogglePlayPause,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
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
            text = "PERMISSION DENIED",
            style = MplayerType.sectionTab,
            color = MplayerTheme.colors.inkDim,
        )
        Text(
            text = "[授予权限]",
            style = MplayerType.sectionTab,
            color = MplayerTheme.colors.ink,
            modifier = Modifier
                .padding(top = 16.dp)
                .clickable(onClick = onGrant),
        )
    }
}
