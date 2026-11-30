package com.mplayer.local.ui.queue

import com.mplayer.local.playback.QueueItemUi
import com.mplayer.local.playback.buildQueueItems
import com.mplayer.local.playback.validIndex
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueOpTest {

    // ---- buildQueueItems(纯函数;fake timeline 数据) ----

    @Test
    fun build_marks_current_and_defaults() {
        val items = buildQueueItems(
            count = 3,
            titleAt = { i -> if (i == 1) "B" else null },
            artistAt = { i -> if (i == 2) "C" else null },
            currentIndex = 1,
            uriAt = { i -> "u$i" },
        )
        assertEquals(
            listOf(
                QueueItemUi(0, "—", null, false, "u0"),
                QueueItemUi(1, "B", null, true, "u1"),
                QueueItemUi(2, "—", "C", false, "u2"),
            ),
            items,
        )
        assertTrue(items[1].isCurrent)
        assertFalse(items[0].isCurrent)
    }

    @Test
    fun build_empty_queue() {
        assertTrue(buildQueueItems(0, { null }, { null }, 0).isEmpty())
    }

    @Test
    fun build_current_out_of_range_marks_nothing() {
        val items = buildQueueItems(2, { "t" }, { null }, currentIndex = 9)
        assertEquals(listOf(false, false), items.map { it.isCurrent })
    }

    // ---- validIndex(越界钳制纯函数;controller move/remove 复用) ----

    @Test
    fun valid_index_bounds() {
        assertFalse(validIndex(-1, 3))
        assertTrue(validIndex(0, 3))
        assertTrue(validIndex(2, 3))
        assertFalse(validIndex(3, 3))
        assertFalse(validIndex(0, 0))
    }

    // ---- QueueViewModel(直通验证,fake QueueOps 记录调用) ----

    private class FakeOps : com.mplayer.local.playback.QueueOps {
        val calls = mutableListOf<String>()
        override val queueItems = MutableStateFlow(emptyList<QueueItemUi>())
        override fun moveItem(from: Int, to: Int) { calls += "move($from,$to)" }
        override fun removeAt(index: Int) { calls += "remove($index)" }
        override fun clear() { calls += "clear" }
        override fun jumpTo(index: Int) { calls += "jump($index)" }
    }

    @Test
    fun vm_delegates_to_ops() {
        val ops = FakeOps()
        val vm = QueueViewModel(ops)
        vm.move(0, 2)
        vm.removeAt(1)
        vm.clear()
        vm.jumpTo(3)
        assertEquals(listOf("move(0,2)", "remove(1)", "clear", "jump(3)"), ops.calls)
        assertTrue(vm.items.value.isEmpty())
    }
}
