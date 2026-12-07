package com.mplayer.local.ui.playlist

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.playback.PlaybackUiState
import com.mplayer.local.playback.isCurrentTrack
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.components.TrackRow
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType
import kotlinx.coroutines.launch

/**
 * 歌单详情(设计 §6「列表」二级页):
 * 整表加入队列、逐条试播、移出条目(position 保留空洞)。
 */
@Composable
fun PlaylistDetailScreen(
    playlistId: Long,
    model: PlaylistsViewModel,
    playlistName: String,
    onBack: () -> Unit,
    onPlayTrack: (List<TrackEntity>, Int) -> Unit,
    playback: PlaybackUiState = PlaybackUiState(),
) {
    val entries by model.entriesWithTracks(playlistId).collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val c = MplayerTheme.colors
    // track 与其 entry 配对后按下标遍历,点播索引与列表严格对齐(终审 M3)
    val rows = entries.mapNotNull { e -> e.track?.let { t -> e to t } }
    val tracks = rows.map { it.second }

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
            )
            TapText(
                text = "[加入队列]",
                style = MplayerType.sectionTab,
                color = c.ink,
                onClick = {
                    scope.launch { model.enqueue(playlistId) }
                },
            )
        }
        HorizontalRule()

        if (rows.isEmpty()) {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "歌单为空", style = MplayerType.sectionTab, color = c.inkDim)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                // 详情页有迷你条悬浮:底部留白统一引用共享常量
                contentPadding = PaddingValues(bottom = BottomListPadding),
            ) {
                itemsIndexed(rows) { i, (entry, track) ->
                    // trailing 显式命名:TrackRow 末参现是 onDelete(长按删除),尾随 lambda 会被误绑
                    TrackRow(
                        i,
                        track,
                        onClick = { onPlayTrack(tracks, i) },
                        isCurrent = playback.isCurrentTrack(track.sourceUri),
                        currentPaused = !playback.isPlaying,
                        trailing = {
                            TapText(
                                text = "[移出]",
                                style = MplayerType.sectionTab,
                                color = c.inkDim,
                                onClick = { model.removeEntry(playlistId, entry.entry.trackId) },
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        },
                    )
                    HorizontalRule()
                }
            }
        }
    }
}
