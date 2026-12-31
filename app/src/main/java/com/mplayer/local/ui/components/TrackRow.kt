package com.mplayer.local.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

fun formatTime(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%02d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/** 进度比例(闭区间 [0,1]);duration 无效(≤0)返回 0,不抛异常。 */
fun progressFraction(positionMs: Long, durationMs: Long): Float {
    if (durationMs <= 0) return 0f
    return (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

/** 长按删除按钮宽度:64dp 热区(行高经 IntrinsicSize 对齐内容,≥48dp 移动端标准)。 */
private val REVEAL_BUTTON_WIDTH = 64.dp

/** 滑出区单个操作:(label, onClick) 有序对;**破坏类动作恒居列表尾**(=最右缘,空间语义「越右越破坏」)。 */
data class RevealAction(val label: String, val onClick: () -> Unit)

/**
 * 长按滑出操作行容器(Round B 统一手势;按钮居**行右缘**):包裹行内容,行处于展开态时
 * **右侧滑出**操作按钮(行内,不跳页),点按钮执行对应操作;未展开时零占位,行内容保持原布局。
 *
 * - [revealed] = 本行是否展开;同一列表同时只允许一行展开(调用方以 pane 级
 *   `revealedKey` 键控,展开另一行前先收起上一行);
 * - [actions] = 滑出按钮集(2026-12-08 actions 化,rule of three:乐库/在线/歌单三消费方):
 *   渲染顺序 = 列表顺序,破坏类动作(删除/移出)恒居列表尾——最右缘空间语义不变;
 * - 长按手势**不在本容器** —— 由调用方挂在行内容上(`combinedClickable`),且仅对有
 *   可操作产物的行提供;
 * - [content] = 原行内容:在容器 Row 内占 `weight(1f)`,宽度被按钮挤压即「滑出」动画
 *   (内容向左让位,按钮自右缘向左展开 —— expandFrom/shrinkTowards 均 End)。
 *
 * 视觉:ink 边框 + paper 底 + ink 文字(线条美学,无 material 默认色)。
 */
@Composable
fun RevealableRow(
    revealed: Boolean,
    actions: List<RevealAction>,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    // IntrinsicSize.Min:按钮高度与行内容一致(内容行自带 10dp 上下 padding,热区 ≥48dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        AnimatedVisibility(
            visible = revealed,
            // 右缘锚定:按钮自行右缘向左展开/收回(内容向左让位),方向与右侧布局一致
            enter = expandHorizontally(expandFrom = Alignment.End) + fadeIn(),
            exit = shrinkHorizontally(shrinkTowards = Alignment.End) + fadeOut(),
        ) {
            Row {
                actions.forEach { RevealButton(label = it.label, onClick = it.onClick) }
            }
        }
    }
}

/** 滑出区单个操作按钮(64dp 热区 + ink 边框 + paper 底 + ink 文字);删除/+歌单共用。 */
@Composable
private fun RevealButton(label: String, onClick: () -> Unit) {
    val c = MplayerTheme.colors
    Box(
        Modifier
            .width(REVEAL_BUTTON_WIDTH)
            .fillMaxHeight()
            .background(c.paper)
            .border(width = 1.dp, color = c.ink)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, style = MplayerType.trackMeta, color = c.ink, maxLines = 1)
    }
}

/**
 * 曲目行:序号 标题 艺术家 时长(纯文字,设计 F1);trailing 供歌单详情等附加操作。
 *
 * Round B 长按滑出(可选,默认关闭):
 * - [onLongClick] 非 null → 行改挂 `combinedClickable`(点按 = [onClick],长按 = 展开);
 *   行被 [RevealableRow] 包裹,[revealed] 时右侧滑出操作按钮;
 * - [onAddToPlaylist] 可选透传(添加到歌单 2026-12-07):非 null 时滑出区多一枚「+歌单」按钮
 *   (删除恒居最右缘);null(默认)单按钮零变化;
 * - [deleteLabel] = 删除位按钮文案(默认「删除」):歌单详情行传「移出」
 *   (长按统一 2026-12-08 —— Round B「歌单详情不启用长按(歌单记录 ≠ 歌曲文件)」的旧裁决
 *   由用户拍板反转,理由 = 全局手势统一,spec A2);
 * - 展开行的收起语义由调用方实现(推荐最小集,见 LibrarySongList/OnlinePane KDoc):
 *   行体点按仅收起不触发播放、长按别行切换、滚动收起、点删除执行并收起;
 * - [onLongClick] null(默认)→ 原纯点按行,零行为变化。
 *
 * 当前播放高亮(设计 2026-12-07 now-playing-highlight):
 * - [isCurrent] = 本行是当前播放曲(含暂停) → 序号位换指示符 + 标题加粗;
 * - [currentPaused] = isCurrent 时 true 显示暂停符 ‖,false(播放中)显示 ▶;
 * - ▶ 追加 \uFE0E 强制文本样式(U+25B6 是 emoji 参考字符,防彩色 emoji 劫持,
 *   先例 LibraryScreen 齿轮 ⚙\uFE0E);‖(U+2016)非 emoji 参考字符,裸用;
 * - 指示符走字体 fallback 字宽不可控 → 序号 Text 补 maxLines = 1 防折行撑高行。
 *
 * 选区模式(歌单批量 2026-12-07):[selectMode] = true 时点行=勾/取消([onToggleSelect]),
 * 行首自绘 20dp 直角勾选框([selected] 为真时 ink 实心,禁 Material Checkbox),长按滑出
 * **整体禁用**(评审 D2:两套选择范式不打架);▶/‖ 在 TrackRowContent 序号列原位不动(S2 列对齐);
 * 默认 false 零变化。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    index: Int,
    track: TrackEntity,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    revealed: Boolean = false,
    onDelete: (() -> Unit)? = null,
    deleteLabel: String = "删除",
    onAddToPlaylist: (() -> Unit)? = null,
    isCurrent: Boolean = false,
    currentPaused: Boolean = false,
    selectMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: (() -> Unit)? = null,
    /** 「已下载」弱化角标(2026-12-31 改版):本地音乐列表中服务器下载副本的来源标记;
     *  默认 false 零变化(歌单详情/其他共用处不显示)。 */
    downloadedBadge: Boolean = false,
) {
    val c = MplayerTheme.colors
    // 选区模式(歌单批量 2026-12-07):点行=勾/取消(onToggleSelect 缺省时退回 onClick 防御),
    // 长按滑出整体禁用(D2)——有效回调统一在此收口,两分支只认 row*
    val rowClick: () -> Unit = if (selectMode) (onToggleSelect ?: onClick) else onClick
    val rowLongClick: (() -> Unit)? = if (selectMode) null else onLongClick
    if (rowLongClick == null) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = rowClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectMode) {
                SelectBox(selected = selected)
                Spacer(Modifier.width(8.dp))
            }
            TrackRowContent(index, track, trailing, isCurrent, currentPaused, downloadedBadge)
        }
    } else {
        // 具名局部值收口可空回调(Kotlin 智能转换限制 Ruling),再构造 actions 破坏类居尾
        val onDeleteNN = checkNotNull(onDelete) { "长按展开的行必须提供 onDelete(否则按钮无意义)" }
        val addToPlaylist = onAddToPlaylist
        val revealActions = buildList {
            if (addToPlaylist != null) add(RevealAction("+歌单", addToPlaylist))
            add(RevealAction(deleteLabel, onDeleteNN))
        }
        RevealableRow(revealed = revealed, actions = revealActions) {
            Row(
                Modifier
                    .weight(1f)
                    .combinedClickable(onClick = rowClick, onLongClick = rowLongClick)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackRowContent(index, track, trailing, isCurrent, currentPaused, downloadedBadge)
            }
        }
    }
}

/** 选区勾选框(歌单批量 2026-12-07):20dp 直角方框、1dp ink 边框,选中 ink 实心(黑白灰铁律,禁 Material 对勾)。 */
@Composable
private fun SelectBox(selected: Boolean) {
    val c = MplayerTheme.colors
    Box(
        Modifier
            .size(20.dp)
            .background(if (selected) c.ink else c.paper)
            .border(width = 1.dp, color = c.ink),
    )
}

/** 行内容主体(序号/播放指示符 + 标题/艺术家 + 时长 + trailing),供普通/长按两形态复用;RowScope 内调用。 */
@Composable
private fun RowScope.TrackRowContent(
    index: Int,
    track: TrackEntity,
    trailing: (@Composable () -> Unit)?,
    isCurrent: Boolean = false,
    currentPaused: Boolean = false,
    downloadedBadge: Boolean = false,
) {
    val c = MplayerTheme.colors
    Text(
        if (isCurrent) (if (currentPaused) "‖" else "▶\uFE0E") else "%02d".format(index + 1),
        style = MplayerType.trackMeta,
        color = if (isCurrent) c.ink else c.inkDim,
        maxLines = 1,
        modifier = Modifier.width(28.dp),
    )
    Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                track.title,
                style = if (isCurrent) MplayerType.trackTitle.copy(fontWeight = FontWeight.Bold) else MplayerType.trackTitle,
                color = c.ink,
                maxLines = 1,
                // fill=false:标题短时角标紧跟标题,标题长时截断让位,角标恒可见
                modifier = Modifier.weight(1f, fill = false),
            )
            if (downloadedBadge) {
                Text(
                    "已下载",
                    style = MplayerType.trackMeta,
                    color = c.inkDim,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        Text(track.artist ?: "—", style = MplayerType.trackMeta, color = c.inkDim, maxLines = 1)
    }
    Text(formatTime(track.durationMs), style = MplayerType.time, color = c.inkDim)
    trailing?.invoke()
}
