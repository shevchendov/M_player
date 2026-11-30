package com.mplayer.local.playback

import com.mplayer.local.data.queue.QueueSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRestoreTest {

    private val allReadable = UriReadable { true }
    private val readableSet = setOf("u://ok-1", "u://ok-2", "u://ok-3")
    private val onlyOkReadable = UriReadable { it in readableSet }

    private fun snapshot(
        uris: List<String>,
        index: Int = 0,
        positionMs: Long = 5_000,
        repeatMode: Int = 1,
        shuffleOn: Boolean = false,
    ) = QueueSnapshot(uris, index, positionMs, repeatMode, shuffleOn)

    @Test
    fun restore_returns_queue_when_all_uris_readable() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1", "u://ok-2", "u://ok-3"), index = 1, positionMs = 84_000, repeatMode = 2, shuffleOn = true),
            allReadable,
        )
        assertTrue(restored != null)
        assertEquals(3, restored!!.trackUris.size)
        assertEquals(1, restored.currentIndex)
        assertEquals(84_000, restored.positionMs)
        assertEquals(2, restored.repeatMode)
        assertTrue(restored.shuffleOn)
    }

    @Test
    fun index_maps_back_when_bad_items_before_index() {
        // [A(死),B,C,D] index=3(D)→ good=[B,C,D],应恢复到 D(index 2)而非 C
        val restored = QueueRestore.restore(
            snapshot(listOf("u://dead", "u://ok-1", "u://ok-2", "u://ok-3"), index = 3),
            onlyOkReadable,
        )
        assertTrue(restored != null)
        assertEquals(listOf("u://ok-1", "u://ok-2", "u://ok-3"), restored!!.trackUris)
        assertEquals(2, restored.currentIndex)
    }

    @Test
    fun index_unchanged_when_bad_items_after_index() {
        // [A,B,C(死),D] index=1(B)→ good=[A,B,D],B 位置不变
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1", "u://ok-2", "u://dead", "u://ok-3"), index = 1),
            onlyOkReadable,
        )
        assertTrue(restored != null)
        assertEquals(listOf("u://ok-1", "u://ok-2", "u://ok-3"), restored!!.trackUris)
        assertEquals(1, restored.currentIndex)
    }

    @Test
    fun bad_uris_are_silently_removed() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1", "u://dead", "u://ok-2"), index = 0),
            onlyOkReadable,
        )
        assertTrue(restored != null)
        assertEquals(listOf("u://ok-1", "u://ok-2"), restored!!.trackUris)
    }

    @Test
    fun index_clamped_when_out_of_range_after_removal() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1", "u://ok-2"), index = 99),
            allReadable,
        )
        assertEquals(1, restored!!.currentIndex)
    }

    @Test
    fun index_clamped_to_zero_when_negative() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1"), index = -3),
            allReadable,
        )
        assertEquals(0, restored!!.currentIndex)
    }

    @Test
    fun returns_null_when_all_uris_bad() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://dead-1", "u://dead-2")),
            onlyOkReadable,
        )
        assertNull(restored)
    }

    @Test
    fun returns_null_when_no_snapshot() {
        assertNull(QueueRestore.restore(snapshot = null, readable = allReadable))
    }

    @Test
    fun negative_position_coerced_to_zero() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1"), positionMs = -5),
            allReadable,
        )
        assertEquals(0, restored!!.positionMs)
    }
}
