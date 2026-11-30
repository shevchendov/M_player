package com.mplayer.local.ui.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mplayer.local.data.db.PlaylistEntity
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 播放列表页(设计草图「列表」Tab,spec F2):
 * 新建(空/全部加入)、改名、删除;行点击进入歌单详情。
 */
@Composable
fun PlaylistsScreen(
    model: PlaylistsViewModel,
    onOpenPlaylist: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playlists by model.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
    val c = MplayerTheme.colors

    // 删除二次确认(终审 M7):第一次点击变 [确认删除?],再点才真删
    var confirmDeleteId by remember { mutableStateOf<Long?>(null) }

    var newName by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<Long?>(null) }
    var editName by remember { mutableStateOf("") }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = newName,
                onValueChange = { newName = it },
                singleLine = true,
                placeholder = {
                    Text(text = "NEW PLAYLIST NAME", style = MplayerType.sectionTab, color = c.inkDim)
                },
                textStyle = MplayerType.trackTitle.copy(color = c.ink),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = c.paper,
                    unfocusedContainerColor = c.paper,
                    focusedIndicatorColor = c.ink,
                    unfocusedIndicatorColor = c.inkDim,
                    cursorColor = c.ink,
                ),
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            TapText(
                text = "[+空列表]",
                style = MplayerType.sectionTab,
                color = c.ink,
                enabled = newName.isNotBlank(),
                onClick = {
                    model.createEmptyAsync(newName.trim()) { onOpenPlaylist(it) }
                    newName = ""
                },
                modifier = Modifier.padding(end = 24.dp),
            )
            TapText(
                text = "[全部加入]",
                style = MplayerType.sectionTab,
                color = c.ink,
                enabled = newName.isNotBlank(),
                onClick = {
                    model.createWithAllTracksAsync(newName.trim()) { onOpenPlaylist(it) }
                    newName = ""
                },
            )
        }

        if (playlists.isEmpty()) {
            Row(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                Text(text = "NO PLAYLISTS", style = MplayerType.sectionTab, color = c.inkDim)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = BottomListPadding),
            ) {
                items(playlists, key = { it.id }) { pl ->
                    HorizontalRule()
                    if (editingId == pl.id) {
                        PlaylistRenameRow(
                            initial = pl.name,
                            onDone = { name ->
                                model.rename(pl.id, name)
                                editingId = null
                            },
                        )
                    } else {
                        PlaylistRow(
                            playlist = pl,
                            confirmDelete = confirmDeleteId == pl.id,
                            onOpen = { onOpenPlaylist(pl.id) },
                            onRename = {
                                editName = pl.name
                                editingId = pl.id
                            },
                            onDelete = {
                                if (confirmDeleteId == pl.id) {
                                    model.delete(pl.id)
                                    confirmDeleteId = null
                                } else {
                                    confirmDeleteId = pl.id
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistRow(
    playlist: PlaylistEntity,
    confirmDelete: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = MplayerTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            // vertical 16dp:整行热区 ≥48dp(移动端标准)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = playlist.name,
            style = MplayerType.trackTitle,
            color = c.ink,
            modifier = Modifier.weight(1f),
        )
        TapText(
            text = "[改名]",
            style = MplayerType.sectionTab,
            color = c.inkDim,
            onClick = onRename,
            modifier = Modifier.padding(end = 16.dp),
        )
        TapText(
            text = if (confirmDelete) "[确认删除?]" else "[删除]",
            style = MplayerType.sectionTab,
            color = c.inkDim,
            onClick = onDelete,
        )
    }
}

@Composable
private fun PlaylistRenameRow(initial: String, onDone: (String) -> Unit) {
    val c = MplayerTheme.colors
    var value by remember { mutableStateOf(initial) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextField(
            value = value,
            onValueChange = { value = it },
            singleLine = true,
            textStyle = MplayerType.trackTitle.copy(color = c.ink),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = c.paper,
                unfocusedContainerColor = c.paper,
                focusedIndicatorColor = c.ink,
                unfocusedIndicatorColor = c.inkDim,
                cursorColor = c.ink,
            ),
            modifier = Modifier.weight(1f),
        )
        TapText(
            text = "[确定]",
            style = MplayerType.sectionTab,
            color = c.ink,
            onClick = { onDone(value) },
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}
