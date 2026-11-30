package com.mplayer.local.ui.queue

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mplayer.local.playback.QueueItemUi
import com.mplayer.local.playback.QueueOps
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/** 队列编辑 VM:直通 QueueOps(主线程);无自有状态。 */
class QueueViewModel(private val ops: QueueOps) {
    val items = ops.queueItems

    fun move(from: Int, to: Int) = ops.moveItem(from, to)
    fun removeAt(index: Int) = ops.removeAt(index)
    fun clear() = ops.clear()
    fun jumpTo(index: Int) = ops.jumpTo(index)
}

/**
 * 队列编辑页(设计 §6 草图③,spec F2 队列管理):
 * [正在播放] 标记、试播(点行切曲)、↑↓ 移动、[移除]、[清空队列] 二次点击确认;空态 EMPTY QUEUE。
 */
@Composable
fun QueueScreen(
    controller: QueueOps,
    onBack: () -> Unit,
) {
    val model = remember { QueueViewModel(controller) }
    val items by model.items.collectAsStateWithLifecycle()
    val c = MplayerTheme.colors

    // 清空确认:第一次点击进入待确认态,第二次点击才真正清空
    var confirmClear by remember { mutableStateOf(false) }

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
                text = "QUEUE ${items.size}",
                style = MplayerType.screenTitle,
                color = c.ink,
                modifier = Modifier.weight(1f),
            )
            if (items.isNotEmpty()) {
                Text(
                    text = if (confirmClear) "[确认清空?]" else "[清空队列]",
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    modifier = Modifier.clickable {
                        if (confirmClear) {
                            model.clear()
                            confirmClear = false
                        } else {
                            confirmClear = true
                        }
                    },
                )
            }
        }
        HorizontalRule()

        if (items.isEmpty()) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(text = "EMPTY QUEUE", style = MplayerType.sectionTab, color = c.inkDim)
            }
        } else {
            // 稳定 key(终审 M1):uri + 该 uri 的出现序次;同曲重复入队也不冲突,
            // move/remove 后同 uri 条目身份近似保持(规避 index-key 丢失动画的问题)
            val keyOf: (QueueItemUi) -> String = { item ->
                val occurrence = items.take(item.index + 1).count { it.uri == item.uri }
                "${item.uri ?: "no-uri"}#$occurrence"
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(items, key = keyOf) { item ->
                    QueueRow(
                        item = item,
                        isLast = item.index == items.lastIndex,
                        onJump = { model.jumpTo(item.index) },
                        onUp = { model.move(item.index, item.index - 1) },
                        onDown = { model.move(item.index, item.index + 1) },
                        onRemove = { model.removeAt(item.index) },
                    )
                    HorizontalRule()
                }
            }
        }
    }
}

@Composable
private fun QueueRow(
    item: QueueItemUi,
    isLast: Boolean,
    onJump: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = MplayerTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onJump)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // spec §6 装饰:当前曲目 [正在播放] 前缀
        val prefix = if (item.isCurrent) "[正在播放] " else ""
        Column(Modifier.weight(1f)) {
            Text(
                text = "$prefix${item.title}",
                style = MplayerType.trackTitle,
                color = c.ink,
                maxLines = 1,
            )
            Text(
                text = item.artist ?: "—",
                style = MplayerType.trackMeta,
                color = c.inkDim,
                maxLines = 1,
            )
        }
        if (item.index > 0) {
            Text(
                text = "↑",
                style = MplayerType.sectionTab,
                color = c.ink,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .clickable(onClick = onUp),
            )
        }
        if (!isLast) {
            Text(
                text = "↓",
                style = MplayerType.sectionTab,
                color = c.ink,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .clickable(onClick = onDown),
            )
        }
        Text(
            text = "[移除]",
            style = MplayerType.sectionTab,
            color = c.inkDim,
            modifier = Modifier.clickable(onClick = onRemove),
        )
    }
}
