package com.mplayer.local.ui.playlist

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import com.mplayer.local.data.db.PlaylistEntity
import com.mplayer.local.ui.components.MplayerTextField
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 「添加到歌单」选歌单弹层(2026-12-07):**app 首个覆盖层范式**——后续覆盖层以本组件为先例。
 * 纯 UI 哑组件:点按歌单/新建动作全部由调用方(MainActivity 统一托管)执行,本组件只收集输入上抛;
 * 显隐由调用方状态控制(传入即显示,移出组合即关闭)。
 *
 * 风格钉死(计划评审 I2,均为与 M3 默认值刻意不同的三处):
 * - `shape = RectangleShape` + ink 边框:app 直角硬边美学,M3 默认圆角大圆弧不采用;
 * - `dragHandle = null`:M3 默认顶部灰色把柄条违反黑白灰铁律;下滑关闭手势挂在 sheet 内容上,
 *   删把柄**不影响**下滑/点遮罩/返回键三条逃逸路径;
 * - `skipPartiallyExpanded = true`:默认 false 会先停在半屏挡位,~90% 高度目标(评审瑕疵 3,
 *   50+ 歌单滚动与空态同时受益)第一眼就不符。
 *
 * 结构:标题 + 歌单列表(点选即 [onPick]) + 空态引导文案 + 底部常驻新建行
 * ([onCreateAndAdd] 收名字 trim 值;成功后行为——toast/关层/不跳转——由调用方负责,收歌流不跳页)。
 *
 * 按「每次出现即新建」假设编写(remember 无 key,组合销毁即重置),勿改为常驻组合+参数显隐(终审 Minor 3)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    playlists: List<PlaylistEntity>,
    onPick: (PlaylistEntity) -> Unit,
    onCreateAndAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MplayerTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var newName by remember { mutableStateOf("") }
    // 提交态防抖(终审 Minor 1):同帧双击会走过期点击处理器重复建单,一票否决
    var creating by remember { mutableStateOf(false) }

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
                text = "添加到歌单",
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            if (playlists.isEmpty()) {
                // 空态(评审瑕疵 6):weight(1f) 撑满中部,把新建行推到底部
                Text(
                    text = "暂无歌单，在下方输入名字新建",
                    style = MplayerType.sectionTab,
                    color = c.inkDim,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 16.dp, vertical = 24.dp),
                )
            } else {
                LazyColumn(Modifier.weight(1f)) {
                    items(playlists, key = { it.id }) { playlist ->
                        Text(
                            text = playlist.name,
                            style = MplayerType.trackTitle,
                            color = c.ink,
                            maxLines = 1,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = { onPick(playlist) })
                                .padding(horizontal = 16.dp, vertical = 14.dp),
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
                MplayerTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = {
                        Text(text = "输入歌单名", style = MplayerType.sectionTab, color = c.inkDim)
                    },
                    modifier = Modifier.weight(1f),
                )
                TapText(
                    text = "[+新建并加入]",
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    enabled = newName.isNotBlank(),
                    onClick = {
                        // 防抖(终审 Minor 1):批量场景重复建单 = 重复 toast,首帧即封死
                        if (!creating) {
                            creating = true
                            onCreateAndAdd(newName.trim())
                            newName = "" // 清输入框;关层由调用方在写入成功回调后执行
                        }
                    },
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
    }
}
