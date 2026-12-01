package com.mplayer.local.playback

import com.mplayer.local.data.queue.QueueSnapshot
import com.mplayer.local.data.source.OnlineTrackId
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

    // ---- mediaIds 感知(Task 5:在线曲跳过本地可读性探测) ----

    private val pseudoUri = OnlineTrackId.pseudoUri("jamendo", "42")
    private val onlineMediaId = OnlineTrackId.mediaId("jamendo", "42")

    @Test
    fun online_entries_skip_readable_check_and_are_kept() {
        // 伪 uri 本就不可读(canRead 全 false):带 src: mediaId 的条目须保留
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf(pseudoUri),
                currentIndex = 0,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                mediaIds = listOf(onlineMediaId),
            ),
            UriReadable { false },
        )
        assertEquals(listOf(pseudoUri), restored!!.trackUris)
        assertEquals(listOf(onlineMediaId), restored.mediaIds)
    }

    @Test
    fun local_entries_still_checked_when_media_ids_present() {
        // 混合队列:本地条目仍走 readable,坏本地剔除,在线条目无视探测保留
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf("u://dead", pseudoUri, "u://ok"),
                currentIndex = 0,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                titles = listOf("a", "b", "c"),
                mediaIds = listOf(null, onlineMediaId, null),
            ),
            UriReadable { it == "u://ok" },
        )
        assertEquals(listOf(pseudoUri, "u://ok"), restored!!.trackUris)
        assertEquals(listOf(onlineMediaId, null), restored.mediaIds)
        assertEquals(listOf("b", "c"), restored.titles)
    }

    @Test
    fun index_shifts_forward_when_dead_local_before_current() {
        // [local(死), online, local-ok] index=2 → good=[online, local-ok],currentIndex 前移到 1
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf("u://dead", pseudoUri, "u://ok"),
                currentIndex = 2,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                mediaIds = listOf(null, onlineMediaId, null),
            ),
            UriReadable { it == "u://ok" },
        )
        assertEquals(listOf(pseudoUri, "u://ok"), restored!!.trackUris)
        assertEquals(1, restored.currentIndex)
    }

    @Test
    fun index_clamped_for_online_only_queue() {
        // 全在线队列:剔除语义不变,越界 index 照旧钳制
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf(pseudoUri, OnlineTrackId.pseudoUri("webdav", "a/b")),
                currentIndex = 99,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                mediaIds = listOf(onlineMediaId, "src:webdav:a/b"),
            ),
            UriReadable { false },
        )
        assertEquals(1, restored!!.currentIndex)
    }

    @Test
    fun v1_snapshot_with_empty_media_ids_behaves_as_local_only() {
        // v1 旧快照(空 mediaIds)全部走本地探测:既有剔除/前移语义零回归
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf("u://ok-1", "u://dead", "u://ok-2"),
                currentIndex = 2,
                positionMs = 5_000,
                repeatMode = 1,
                shuffleOn = false,
            ),
            onlyOkReadable,
        )
        assertEquals(listOf("u://ok-1", "u://ok-2"), restored!!.trackUris)
        assertEquals(1, restored.currentIndex)
        // 与 trackUris 等长,本地条目位为 null(而非空列表):与 captureSnapshot 的存储形态对齐
        assertEquals(listOf<String?>(null, null), restored.mediaIds)
    }
}
