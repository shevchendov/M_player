package com.mplayer.local.ui.playlist

import androidx.compose.foundation.clickable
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
) {
    val entries by model.entriesWithTracks(playlistId).collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val c = MplayerTheme.colors
    val tracks = entries.mapNotNull { it.track }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "←",
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier
                    .padding(end = 16.dp)
                    .clickable(onClick = onBack),
            )
            Text(
                text = playlistName,
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "[加入队列]",
                style = MplayerType.sectionTab,
                color = c.ink,
                modifier = Modifier.clickable {
                    scope.launch { model.enqueue(playlistId) }
                },
            )
        }
        HorizontalRule()

        if (tracks.isEmpty()) {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "EMPTY QUEUE", style = MplayerType.sectionTab, color = c.inkDim)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                itemsIndexed(entries) { i, row ->
                    val track = row.track ?: return@itemsIndexed
                    TrackRow(i, track, onClick = { onPlayTrack(tracks, i) }) {
                        Text(
                            text = "[移出]",
                            style = MplayerType.sectionTab,
                            color = c.inkDim,
                            modifier = Modifier
                                .padding(start = 12.dp)
                                .clickable { model.removeEntry(playlistId, row.entry.trackId) },
                        )
                    }
                    HorizontalRule()
                }
            }
        }
    }
}
