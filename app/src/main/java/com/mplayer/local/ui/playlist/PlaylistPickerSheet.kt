package com.mplayer.local.ui.playlist

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import com.mplayer.local.data.db.PlaylistWithCount
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 歌单筛选选择弹层(乐库歌单筛选 2026-12-07):纯选择语义,无新建行——与 AddToPlaylistSheet
 * 「添加」语义分离(设计技术要点);容器范式同款(RectangleShape/paper/ink 边框,配色铁律)。
 * - 行 = [●](当前筛选歌单标记,评审 I2) + 歌单名 + 右侧灰 N 首(Task 1 allWithCount,R7);
 * - [selectedId] 以 id 比对(R4:状态存 id 不存名);
 * - 按「每次出现即新建」假设编写(remember 无 key),勿改常驻组合+参数显隐(终审 Minor 3 同款约束)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPickerSheet(
    playlists: List<PlaylistWithCount>,
    selectedId: Long?,
    onPick: (PlaylistWithCount) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MplayerTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RectangleShape,
        containerColor = c.paper,
        dragHandle = null,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .border(width = 1.dp, color = c.ink),
        ) {
            Text(
                text = "选择歌单",
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            if (playlists.isEmpty()) {
                // 空态防御(R5 下理论不可达:无歌单不显示筛选键)
                Text(
                    text = "暂无歌单",
                    style = MplayerType.sectionTab,
                    color = c.inkDim,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                )
            } else {
                LazyColumn(Modifier.weight(1f)) {
                    items(playlists, key = { it.playlist.id }) { pl ->
                        HorizontalRule()
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(onClick = { onPick(pl) })
                                // vertical 14dp:整行热区 ≥48dp(移动端标准,对齐 PlaylistRow 16dp 档)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (pl.playlist.id == selectedId) {
                                // 当前筛选歌单标记(评审 I2)
                                Text(text = "● ", style = MplayerType.trackTitle, color = c.ink)
                            }
                            Text(
                                text = pl.playlist.name,
                                style = MplayerType.trackTitle,
                                color = c.ink,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${pl.trackCount} 首",
                                style = MplayerType.sectionTab,
                                color = c.inkDim,
                            )
                        }
                    }
                    item { HorizontalRule() }
                }
            }
            // 底部呼吸留白:列表内容不被弹层底缘贴死
            Spacer(Modifier.padding(bottom = 8.dp))
        }
    }
}
