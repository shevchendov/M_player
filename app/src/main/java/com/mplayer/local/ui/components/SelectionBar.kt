package com.mplayer.local.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/** 选区模式底部操作栏高度;库内列表 contentPadding 联动引用(技术评审 I2 末行遮挡公式)。 */
val SelectionBarHeight = 48.dp

/**
 * 选区模式底部操作栏(歌单批量 2026-12-07):app 首个持久底栏范式。
 * - 层级规则(评审 D1):叠于迷你条**上方**——I1 铁律:根 Box safeDrawingPadding 已吃导航栏 inset,
 *   **禁加 navigationBarsPadding**;仅避让迷你条本体+shadow(8dp)。
 * - [actions] = 动作槽位(组合槽,加分建议 3):调用方插 TapText 动作键(乐库 [加入歌单]/
 *   详情页 [加入其他歌单] [移出]);写入态文案与禁用也由调用方控制(状态归调用方所有)。
 * - 视觉:paper 底 + 顶缘 1dp ink 分隔线(直角线条风),高 SelectionBarHeight。
 */
@Composable
fun SelectionBar(
    countText: String,
    miniBarVisible: Boolean,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit,
) {
    val c = MplayerTheme.colors
    Column(
        modifier
            .fillMaxWidth()
            // 避让公式(评审 D1+I1):迷你条可见时让出本体+shadow;根布局 safeDrawingPadding 已吃掉导航栏 inset
            .padding(bottom = if (miniBarVisible) MiniPlayerBarHeight + 8.dp else 0.dp)
            .background(c.paper),
    ) {
        HorizontalRule()
        Row(
            Modifier
                .fillMaxWidth()
                .height(SelectionBarHeight)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = countText, style = MplayerType.sectionTab, color = c.ink)
            Spacer(Modifier.weight(1f))
            actions()
            Spacer(Modifier.width(12.dp))
            TapText(
                text = "[取消]",
                style = MplayerType.sectionTab,
                color = c.ink,
                onClick = onCancel,
            )
        }
    }
}
