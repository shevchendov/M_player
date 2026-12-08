package com.mplayer.local.ui.playlist

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.mplayer.local.ui.components.MplayerTextField
import com.mplayer.local.ui.components.RevealAction
import com.mplayer.local.ui.components.RevealableRow
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 歌单页(原「列表」Tab,2026-12-07 改名,spec F2):
 * 新建(空/全部加入)、行点击进入歌单详情、行内显示歌曲数(R7);
 * 长按滑出 [改名][删除](长按统一 2026-12-08,R1:两段确认删除,常驻按钮移除)。
 */
@Composable
fun PlaylistsScreen(
    model: PlaylistsViewModel,
    onOpenPlaylist: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playlists by model.playlistsWithCount.collectAsStateWithLifecycle(initialValue = emptyList())
    val c = MplayerTheme.colors

    // 删除二次确认(终审 M7):第一次点击变 [确认删除?],再点才真删
    var confirmDeleteId by remember { mutableStateOf<Long?>(null) }

    var newName by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<Long?>(null) }
    var editName by remember { mutableStateOf("") }

    // 长按滑出(长按统一 2026-12-08,R1/R4):pane 级单行展开,键 = playlist.id;
    // 收起契约对齐乐库:点展开行仅收起 / 滚动收起 / 背景点按收起 / 改名行激活收起
    val listState = rememberLazyListState()
    var revealedKey by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) revealedKey = null
    }

    Column(
        modifier
            .fillMaxSize()
            // 背景点按收起(R4④):行内点按被子行先行消费,只有空白点按落到这里(乐库同款)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { revealedKey = null },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MplayerTextField(
                value = newName,
                onValueChange = { newName = it },
                placeholder = {
                    Text(text = "输入歌单名", style = MplayerType.sectionTab, color = c.inkDim)
                },
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            TapText(
                text = "[+空歌单]",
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
                Text(text = "暂无歌单", style = MplayerType.sectionTab, color = c.inkDim)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(bottom = BottomListPadding),
            ) {
                items(playlists, key = { it.playlist.id }) { pl ->
                    HorizontalRule()
                    if (editingId == pl.playlist.id) {
                        PlaylistRenameRow(
                            initial = pl.playlist.name,
                            onDone = { name ->
                                model.rename(pl.playlist.id, name)
                                editingId = null
                            },
                        )
                    } else {
                        PlaylistRow(
                            playlist = pl.playlist,
                            trackCount = pl.trackCount,
                            revealed = revealedKey == pl.playlist.id,
                            confirmDelete = confirmDeleteId == pl.playlist.id,
                            // R4②:展开态点行仅收起,不进详情
                            onRowClick = {
                                if (revealedKey == pl.playlist.id) revealedKey = null else onOpenPlaylist(pl.playlist.id)
                            },
                            onReveal = { revealedKey = pl.playlist.id },
                            onRename = {
                                editName = pl.playlist.name
                                editingId = pl.playlist.id
                                revealedKey = null // R4⑥:改名行激活收起滑出
                            },
                            onDelete = {
                                if (confirmDeleteId == pl.playlist.id) {
                                    model.delete(pl.playlist.id)
                                    confirmDeleteId = null
                                    revealedKey = null // R3:执行后收起
                                } else {
                                    confirmDeleteId = pl.playlist.id
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 歌单行(长按统一 2026-12-08,R1):长按滑出 [改名][删除](删除恒居最右缘;R3 两段确认平移);
 * 点行进详情;展开态点行仅收起(R4②);常驻按钮移除,平时零占位。
 * 收起/展开状态由 pane 级 revealedKey 键控,本组件只收语义回调(乐库 TrackRow 同款分层)。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistRow(
    playlist: PlaylistEntity,
    trackCount: Int,
    revealed: Boolean,
    confirmDelete: Boolean,
    onRowClick: () -> Unit,
    onReveal: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = MplayerTheme.colors
    RevealableRow(
        revealed = revealed,
        // R1:双按钮,删除恒居尾(=最右缘);R3:两段确认文案平移进按钮
        actions = listOf(
            RevealAction("改名", onRename),
            RevealAction(if (confirmDelete) "确认删除?" else "删除", onDelete),
        ),
    ) {
        Row(
            Modifier
                .weight(1f)
                .combinedClickable(onClick = onRowClick, onLongClick = onReveal)
                // vertical 16dp:整行热区 ≥48dp(移动端标准)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = playlist.name,
                style = MplayerType.trackTitle,
                color = c.ink,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            // 行内歌曲数(R7,歌单 Tab 2026-12-07):名称右侧灰色小字
            Text(
                text = "$trackCount 首",
                style = MplayerType.sectionTab,
                color = c.inkDim,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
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
        MplayerTextField(
            value = value,
            onValueChange = { value = it },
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
