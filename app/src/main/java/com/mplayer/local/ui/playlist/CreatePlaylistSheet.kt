package com.mplayer.local.ui.playlist

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import com.mplayer.local.ui.components.MplayerTextField
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 新建歌单弹层(创建重构 2026-12-08):歌单 Tab 顶部 [新建歌单] 键的名字输入弹层。
 * 纯 UI 哑组件(spec R2/A1):onCreate 已收到 trim 后的非空名字,创建与跳转由调用方注入。
 * 托管在 PlaylistsScreen 本地(A2 豁免「单点托管」第 3 次——仅歌单 Tab 一个入口,
 * ModalBottomSheet 自持窗口层级无虞)。
 *
 * 范式沿用 AddToPlaylistSheet/TrackPickerSheet 先例:RectangleShape+ink 边框/dragHandle=null/
 * skipPartiallyExpanded=true/「每次出现即新建」假设(remember 无 key,关层即重置——输入清零 R5);
 * confirming 防抖(同帧双击一票否决,R4)。内容两行自适应 wrap,不抄列表弹层的 0.9 屏高。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatePlaylistSheet(
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MplayerTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember { mutableStateOf("") }
    // 确认防抖(R4):同帧双击一票否决(TrackPickerSheet 先例)
    var confirming by remember { mutableStateOf(false) }
    // 自动聚焦(R2):弹层出现即弹键盘,一步到位
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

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
                .border(width = 1.dp, color = c.ink),
        ) {
            Text(
                text = "新建歌单",
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            MplayerTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = {
                    Text(text = "输入歌单名", style = MplayerType.sectionTab, color = c.inkDim)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f)) // 确认键右置:对齐 [创建]/[加入] 右缘动作键惯例
                TapText(
                    text = "[创建]",
                    // R4:空名禁用 + 防抖封死同帧双击
                    enabled = name.isNotBlank() && !confirming,
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    onClick = {
                        if (!confirming) {
                            confirming = true
                            onCreate(name.trim()) // 关层与跳转由调用方执行(R2)
                        }
                    },
                )
            }
        }
    }
}
