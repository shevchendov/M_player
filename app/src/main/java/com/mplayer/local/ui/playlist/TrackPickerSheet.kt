package com.mplayer.local.ui.playlist

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.ui.components.MplayerTextField
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 选歌器弹层(歌单加歌 2026-12-08):歌单详情页「[+ 添加歌曲]」入口的全库多选弹层。
 * 纯 UI 哑组件(spec R2/A1):tracks/existingIds 由调用方注入,确认只上抛选中 id 列表,
 * 写入与 toast 由调用方执行;托管在 PlaylistDetailScreen 本地(A2 豁免「单点托管」范式——
 * 范式精神是防多入口双实例,本弹层仅歌单详情页一个入口,且 ModalBottomSheet 自持窗口层级无虞)。
 *
 * 覆盖层范式沿用 AddToPlaylistSheet(2026-12-07 先例):RectangleShape+ink 边框/dragHandle=null/
 * skipPartiallyExpanded=true/「每次出现即新建」假设(remember 无 key,关层即重置——勾选清零 R3)。
 *
 * 关键行为(spec R3/R4,与乐库选区的关键差异):
 * - 勾选**跨搜索累计**:selectedIds 独立于 query 存活,搜 A 勾 1 再搜 B 勾 2 确认 3 首
 *   (乐库 D5「词变清空选区」在此是反模式——选歌器的心智是"攒一批",不随搜索清空);
 * - 已在歌单的行置灰 + 「已在」标签,禁勾选(事前防重 R4),仍参与搜索过滤;
 * - 确认键 N=0 禁用(R2,对齐 [加入其他歌单] enabled 语义)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackPickerSheet(
    tracks: List<TrackEntity>,
    existingIds: Set<Long>,
    onConfirm: (List<Long>) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MplayerTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    // 勾选跨搜索累计(R3):独立 remember,勿随 query 重置
    var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
    // 确认防抖(对齐 AddToPlaylistSheet 终审 Minor 1):同帧双击一票否决
    var confirming by remember { mutableStateOf(false) }

    // R6:title/artist contains 忽略大小写,artist null 安全;已在歌单的行仍参与过滤(R4)
    val visible = tracks.filter { t ->
        query.isBlank() ||
            t.title.contains(query, ignoreCase = true) ||
            (t.artist?.contains(query, ignoreCase = true) ?: false)
    }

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
                .fillMaxHeight(0.9f) // R2:列表区撑高至约 90% 屏高(对齐 AddToPlaylistSheet 先例)
                .border(width = 1.dp, color = c.ink),
        ) {
            Text(
                text = "添加歌曲",
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            MplayerTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(text = "搜索歌曲/歌手", style = MplayerType.sectionTab, color = c.inkDim)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )
            when {
                tracks.isEmpty() -> PickerEmptyText("曲库为空", Modifier.weight(1f)) // R6
                visible.isEmpty() -> PickerEmptyText("无匹配", Modifier.weight(1f)) // R6
                else -> LazyColumn(Modifier.weight(1f)) {
                    items(visible, key = { it.id }) { track ->
                        PickerRow(
                            track = track,
                            pickable = track.id !in existingIds,
                            selected = track.id in selectedIds,
                            onToggle = {
                                selectedIds = if (track.id in selectedIds) {
                                    selectedIds - track.id
                                } else {
                                    selectedIds + track.id
                                }
                            },
                        )
                    }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f)) // 确认键右置:对齐 [选择]/[加入其他歌单] 的右缘动作键惯例
                TapText(
                    text = "[加入 ${selectedIds.size} 首]",
                    // R2:N=0 禁用(对齐 [加入其他歌单] enabled 语义);防抖同帧封死
                    enabled = selectedIds.isNotEmpty() && !confirming,
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    onClick = {
                        if (!confirming) {
                            confirming = true
                            onConfirm(selectedIds.toList()) // 关层即写(R5):调用方先关层再异步写入
                        }
                    },
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
    }
}

/** 弹层空态文案(库空「曲库为空」/搜索无结果「无匹配」,R6)。 */
@Composable
private fun PickerEmptyText(text: String, modifier: Modifier) {
    val c = MplayerTheme.colors
    Text(
        text = text,
        style = MplayerType.sectionTab,
        color = c.inkDim,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 24.dp),
    )
}

/**
 * 选歌行(A3:不复用 TrackRow——其条件维度已多,轻量自建;勾选框为 SelectBox 第二份实现,
 * 视觉规格对齐:20dp 直角、选中 ink 实心、未选 paper 底 + ink 边框,禁 Material Checkbox)。
 * 已在歌单的行:置灰(inkDim) + 「已在」标签 + clickable(enabled=false) 禁勾(R4)。
 */
@Composable
private fun PickerRow(
    track: TrackEntity,
    pickable: Boolean,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val c = MplayerTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = pickable) { onToggle() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(20.dp)
                .background(if (selected) c.ink else c.paper)
                .border(width = 1.dp, color = c.ink),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MplayerType.trackTitle,
                color = if (pickable) c.ink else c.inkDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist ?: "<unknown>",
                style = MplayerType.sectionTab,
                color = c.inkDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!pickable) {
            Text(
                text = "已在",
                style = MplayerType.sectionTab,
                color = c.inkDim,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}
